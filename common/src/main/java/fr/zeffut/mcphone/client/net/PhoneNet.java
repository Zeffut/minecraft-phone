package fr.zeffut.mcphone.client.net;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/**
 * Connexion WebSocket au relais en ligne (Cloudflare). Entièrement côté client : marche en solo et sur
 * n'importe quel serveur, et relie des joueurs qui ne sont pas sur le même serveur.
 * Authentification par la session Minecraft (comme un serveur en « online-mode »), sans mot de passe.
 */
public final class PhoneNet {
    /** Adresse du relais. Remplaçable avec -Dmcphone.relay=ws://... (tests). */
    public static final String DEFAULT_RELAY = "wss://mcphone.tom77ds.workers.dev/ws";
    private static final Gson GSON = new Gson();
    /** Les envois WebSocket doivent être séquentiels : une file dédiée. */
    private static final java.util.concurrent.ExecutorService SENDER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mcphone-net");
        t.setDaemon(true);
        return t;
    });

    public enum Status { OFFLINE, CONNECTING, ONLINE, ERROR }

    private static volatile Status status = Status.OFFLINE;
    private static volatile String error = "";
    private static WebSocket socket;
    private static long nextAttempt;
    private static int failures;
    private static long leftWorldAt = -1;
    private static Consumer<ByteBuffer> binaryHandler = b -> {};

    private PhoneNet() {}

    public static Status status() { return status; }

    public static String error() { return error; }

    public static boolean online() { return status == Status.ONLINE; }

    public static String relayUrl() {
        String env = System.getenv("MCPHONE_RELAY");
        String custom = fr.zeffut.mcphone.client.data.PhoneData.get().settings.relay;
        String fallback = custom != null && !custom.isBlank() ? custom.trim() : DEFAULT_RELAY;
        return System.getProperty("mcphone.relay", env != null && !env.isBlank() ? env : fallback);
    }

    public static void setBinaryHandler(Consumer<ByteBuffer> h) { binaryHandler = h; }

    /** Tests : simule un joueur hors ligne (plus de relais ni de liaison directe) tant que c'est vrai. */
    public static volatile boolean testOffline;

    /** Tick client : se connecte quand le joueur est dans un monde, se déconnecte un peu après en être sorti. */
    public static void tick(Minecraft mc) {
        long now = System.currentTimeMillis();
        if (mc.player == null) {
            if (leftWorldAt < 0) leftWorldAt = now;
            if (socket != null && now - leftWorldAt > 60_000) disconnect();
            return;
        }
        leftWorldAt = -1;
        if (testOffline) { if (socket != null) disconnect(); return; }
        if (socket == null && status != Status.CONNECTING && now >= nextAttempt) connect();
    }

    /** Force une nouvelle tentative de connexion tout de suite. */
    public static void retry() {
        nextAttempt = 0;
        failures = 0;
        if (status == Status.ERROR) status = Status.OFFLINE;
    }

    private static void connect() {
        status = Status.CONNECTING;
        StringBuilder buf = new StringBuilder();
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
                .newWebSocketBuilder()
                .buildAsync(URI.create(relayUrl()), new WebSocket.Listener() {
                    @Override
                    public void onOpen(WebSocket ws) {
                        socket = ws;
                        ws.request(1);
                    }

                    @Override
                    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                        buf.append(data);
                        if (last) {
                            String s = buf.toString();
                            buf.setLength(0);
                            handle(ws, s);
                        }
                        ws.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
                        ByteBuffer copy = ByteBuffer.allocate(data.remaining());
                        copy.put(data).flip();
                        try { binaryHandler.accept(copy); } catch (Exception e) { PhoneMod.LOG.debug("Trame ignorée", e); }
                        ws.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
                        closed(ws, code == 4000 ? "Connecté sur un autre ordinateur" : "Connexion fermée");
                        return null;
                    }

                    @Override
                    public void onError(WebSocket ws, Throwable e) {
                        closed(ws, "Relais injoignable");
                    }
                })
                .exceptionally(e -> {
                    if (status == Status.CONNECTING && socket == null) closed(null, "Relais injoignable");
                    return null;
                });
    }

    private static void closed(WebSocket ws, String reason) {
        // Fermeture tardive d'une ancienne connexion (ex. coupée volontairement) : ne touche pas à la connexion
        // courante, sinon on se reconnecte, le relais coupe la précédente (4000) et ça boucle.
        if (ws != null && socket != ws && (socket != null || status == Status.CONNECTING)) return;
        socket = null;
        if (status == Status.ERROR) { /* garde le message d'erreur d'authentification */ }
        else { status = Status.OFFLINE; error = reason; }
        failures++;
        nextAttempt = System.currentTimeMillis() + Math.min(120_000, 3_000L * (1L << Math.min(5, failures)));
        Minecraft.getInstance().execute(() -> Online.get().onDisconnected());
    }

    public static void disconnect() {
        WebSocket ws = socket;
        socket = null;
        status = Status.OFFLINE;
        if (ws != null) ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
    }

    private static void handle(WebSocket ws, String text) {
        JsonObject m;
        try { m = JsonParser.parseString(text).getAsJsonObject(); } catch (Exception e) { return; }
        String t = m.has("t") ? m.get("t").getAsString() : "";
        switch (t) {
            case "challenge" -> CompletableFuture.runAsync(() -> authenticate(ws, m.get("serverId").getAsString()));
            case "auth_ok" -> {
                status = Status.ONLINE;
                failures = 0;
                error = "";
            }
            case "auth_err" -> {
                status = Status.ERROR;
                error = m.get("reason").getAsString();
                nextAttempt = System.currentTimeMillis() + 10 * 60_000;
            }
            default -> { }
        }
        Minecraft.getInstance().execute(() -> { Presence.handle(t, m); Online.get().handle(t, m); });
    }

    private static void authenticate(WebSocket ws, String serverId) {
        socket = ws;
        Minecraft mc = Minecraft.getInstance();
        User user = mc.getUser();
        if (!Boolean.getBoolean("mcphone.offline") && System.getenv("MCPHONE_OFFLINE") == null) {
            try {
                mc.services().sessionService().joinServer(user.getProfileId(), user.getAccessToken(), serverId);
            } catch (Exception e) {
                PhoneMod.LOG.info("Session Minecraft non vérifiée pour le relais : {}", e.getMessage());
            }
        }
        java.util.Map<String, Object> msg = new java.util.HashMap<>();
        msg.put("t", "auth");
        msg.put("name", user.getName());
        msg.put("uuid", user.getProfileId().toString().replace("-", ""));
        // 0.14 : messagerie pair-à-pair, clé publique X25519 pour le chiffrement de bout en bout (ignoré par un ancien relais).
        E2E.load(user.getProfileId().toString().replace("-", ""));
        if (E2E.ready()) { msg.put("p2p", 1); msg.put("pk", E2E.publicKey()); }
        // Preuve d'identité sans jeton : certificat de profil signé par Mojang (celui des messages signés du chat)
        // + signature du défi avec la clé privée du joueur. Le relais vérifie les deux sans appeler Mojang.
        try {
            java.util.Optional<net.minecraft.world.entity.player.ProfileKeyPair> kp =
                    mc.getProfileKeyPairManager().prepareKeyPair().get(15, java.util.concurrent.TimeUnit.SECONDS);
            if (kp.isPresent()) {
                net.minecraft.world.entity.player.ProfilePublicKey.Data d = kp.get().publicKey().data();
                java.util.Base64.Encoder b64 = java.util.Base64.getEncoder();
                msg.put("keyExpires", d.expiresAt().toEpochMilli());
                msg.put("key", b64.encodeToString(d.key().getEncoded()));
                msg.put("keySig", b64.encodeToString(d.keySignature()));
                byte[] sig = net.minecraft.util.Signer.from(kp.get().privateKey(), "SHA256withRSA")
                        .sign(("mcphone:" + serverId).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                msg.put("sig", b64.encodeToString(sig));
            } else {
                PhoneMod.LOG.info("Pas de certificat de profil Mojang disponible pour le relais");
            }
        } catch (Exception e) {
            PhoneMod.LOG.info("Certificat de profil indisponible pour le relais : {}", e.toString());
        }
        send(msg);
    }

    /** Envoie un message JSON (objet ou Map). Ignoré si hors ligne. */
    public static boolean send(Object msg) {
        WebSocket ws = socket;
        if (ws == null) return false;
        String json = msg instanceof JsonObject j ? j.toString() : GSON.toJson(msg);
        SENDER.execute(() -> {
            try { ws.sendText(json, true).get(); } catch (Exception ignored) { }
        });
        return true;
    }

    // Trames d'appel : la voix passe toujours avant la vidéo (chaque tâche d'envoi prend d'abord le son en attente).
    private static final java.util.concurrent.ConcurrentLinkedQueue<ByteBuffer> AUDIO_Q = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final java.util.concurrent.atomic.AtomicReference<ByteBuffer> VIDEO_Q = new java.util.concurrent.atomic.AtomicReference<>();
    private static volatile boolean videoSending;

    /** Envoie une trame binaire de son d'un appel (prioritaire). */
    public static void sendBinary(ByteBuffer data) {
        WebSocket ws = socket;
        if (ws == null || status != Status.ONLINE) return;
        if (AUDIO_Q.size() > 50) AUDIO_Q.poll(); // connexion bloquée : on garde le son le plus récent
        AUDIO_Q.add(data);
        SENDER.execute(PhoneNet::drainMedia);
    }

    /** Une image vidéo est-elle encore en attente d'envoi ? (signe que la connexion sature) */
    public static boolean videoBusy() { return videoSending || VIDEO_Q.get() != null; }

    /** Envoie une image vidéo ; false (rien n'est envoyé) si la précédente n'est pas encore partie. */
    public static boolean sendVideo(ByteBuffer data) {
        WebSocket ws = socket;
        if (ws == null || status != Status.ONLINE) return false;
        if (!VIDEO_Q.compareAndSet(null, data)) return false;
        SENDER.execute(PhoneNet::drainMedia);
        return true;
    }

    private static void drainMedia() {
        WebSocket ws = socket;
        ByteBuffer b = AUDIO_Q.poll();
        boolean video = false;
        if (b == null) {
            videoSending = true;
            b = VIDEO_Q.getAndSet(null);
            video = b != null;
            if (!video) videoSending = false;
        }
        if (b == null || ws == null) { videoSending = false; return; }
        try { ws.sendBinary(b, true).get(); } catch (Exception ignored) {
        } finally { if (video) videoSending = false; }
    }
}
