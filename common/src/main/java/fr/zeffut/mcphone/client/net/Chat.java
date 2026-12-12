package fr.zeffut.mcphone.client.net;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Messagerie pair-à-pair (0.14), pensée pour beaucoup de joueurs : le relais ne transporte plus les messages entre
 * clients 0.14, il ne fait que la signalisation et garder une copie chiffrée des textes.
 * <ul>
 *   <li>Les deux amis en ligne : textes, réactions, accusés, « écrit… » et photos passent par une liaison directe UDP
 *   chiffrée ({@link DirectLink}, ouverte à la demande, fermée après une minute sans rien à dire), avec accusés et
 *   retransmissions ; les photos sont découpées en morceaux de 8 Ko acquittés un par un.</li>
 *   <li>Sinon : file locale persistante chez l'expéditeur ({@code config/mcphone/chat/<uuid>.json}), remise en direct dès
 *   que les deux se croisent en ligne (le relais prévient l'expéditeur au retour du destinataire).</li>
 *   <li>En plus, pour les textes seulement : une copie chiffrée de bout en bout gardée 7 jours au plus par le relais
 *   (illisible par lui), remise au destinataire à sa connexion et effacée dès son accusé.</li>
 *   <li>Photos : jamais stockées sur le relais. Si la liaison directe ne s'établit pas (NAT symétrique) alors que les
 *   deux sont en ligne, elles passent par le tunnel de secours du relais (trames chiffrées relayées, jamais stockées).</li>
 * </ul>
 * Tout est fait sur le thread du jeu (les paquets UDP y sont renvoyés).
 */
public final class Chat {
    /** Les ids et identifiants de message au-delà de cette valeur sont ceux de la messagerie pair-à-pair (jamais du relais). */
    public static final long LOCAL_BASE = 1L << 40;
    static final byte CTRL = 0x30, ACK = 0x31, SEG = 0x32, SACK = 0x33;
    private static final int SEG_SIZE = 8000, WINDOW = 4;
    private static final long RESEND_MS = 800, BOX_AFTER_MS = 3000, IDLE_MS = 60_000, LINK_TIMEOUT_MS = 12_000;
    private static final Gson GSON = new GsonBuilder().create();
    private static final Chat INSTANCE = new Chat();
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mcphone-chat");
        t.setDaemon(true);
        return t;
    });

    /** Un envoi en attente de remise à UN destinataire (persistant). */
    static final class Out {
        String peer, kind, json, file, boxMid;
        long mid, created;
        boolean boxed;
        transient boolean boxPending;
        transient int seq = -1;
        transient long sentAt, boxAt;
    }

    private static final class Inflight {
        final byte[] frame; final Out out; long lastSent; int tries; final boolean once;
        Inflight(byte[] frame, Out out, boolean once) { this.frame = frame; this.out = out; this.once = once; }
    }

    private static final class FileOut {
        final Out out; final byte[] data; final long fid; final int count; final boolean[] acked; final long[] sentAt;
        long lastProgress = System.currentTimeMillis(); boolean announced;
        FileOut(Out out, byte[] data, long fid) {
            this.out = out; this.data = data; this.fid = fid;
            this.count = Math.max(1, (data.length + SEG_SIZE - 1) / SEG_SIZE);
            this.acked = new boolean[count]; this.sentAt = new long[count];
        }
        int done() { int n = 0; for (boolean b : acked) if (b) n++; return n; }
    }

    private static final class FileIn {
        byte[][] parts; int got; JsonObject meta; long last = System.currentTimeMillis();
    }

    /** État (non persistant) de la relation directe avec un ami. */
    private static final class Peer {
        final String number;
        DirectLink link; String sid; boolean initiator; long openedAt;
        boolean answered, tunnel, everUp;
        long backoffUntil, backoff = 15_000, lastUse = System.currentTimeMillis();
        int seq;
        final Map<Integer, Inflight> inflight = new LinkedHashMap<>();
        FileOut fout;
        final Map<Long, FileIn> fin = new HashMap<>();
        Peer(String number) { this.number = number; }
        boolean up() { return link != null && link.up(); }
        boolean ready() { return up() || tunnel && PhoneNet.online(); }
    }

    // ---- Données persistantes ----
    private String owner;
    private final List<Online.Msg> stored = new ArrayList<>();
    private final Set<Long> storedMids = new HashSet<>();
    private final List<Out> outbox = new ArrayList<>();
    private final Map<Long, LinkedHashMap<String, String>> reactions = new HashMap<>();
    /** Accusés de lecture pair-à-pair : numéro -> {identifiant lu jusqu'à, heure}. */
    public final Map<String, long[]> reads = new HashMap<>();
    private final Set<Long> failed = new HashSet<>();
    /** Messages vocaux reçus déjà écoutés, et les miens écoutés par le destinataire (« Écouté »). */
    private final Set<Long> heard = new HashSet<>(), heardBy = new HashSet<>();
    /** Version de la photo de chaque groupe. */
    private final Map<String, Long> gpicVer = new HashMap<>();
    private long lastId, lastMid;
    private boolean dirty;
    private long lastSave;

    // ---- Exécution ----
    private final Map<String, Peer> peers = new HashMap<>();
    private final List<JsonObject> deferredBox = new ArrayList<>();
    private long lastFlush;

    private Chat() {}

    public static Chat get() { return INSTANCE; }

    public static boolean isP2p(long id) { return id >= LOCAL_BASE; }

    private static Online on() { return Online.get(); }

    /** Envoi d'un fichier par morceaux (jamais de copie sur le relais). */
    private static boolean fileKind(String k) { return "photo".equals(k) || "voice".equals(k) || "gpic".equals(k); }

    /** Envoi qui correspond à une bulle (état « Distribué », échec…). */
    private static boolean bubbleKind(String k) { return "msg".equals(k) || "photo".equals(k) || "voice".equals(k); }

    private static String me() { Online.Person p = on().me; return p == null ? "" : p.number(); }

    // ---- Persistance ------------------------------------------------------------------------------------

    private static Path dir() { return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcphone").resolve("chat"); }

    static Path outFile(long mid) { return dir().resolve("out").resolve(mid + ".jpg"); }

    public static Path groupPhotoFile(String grp) { return dir().resolve("groups").resolve(grp.replaceAll("[^A-Za-z0-9]", "") + ".jpg"); }

    /** Connexion au relais : charge les données du compte (une seule fois par compte). */
    void onAuth(String uuid) {
        // Reconnexion : les copies non confirmées seront renvoyées, les envois en vol repartiront.
        for (Out o : outbox) { o.boxPending = false; o.seq = -1; }
        if (uuid.equals(owner)) return;
        owner = uuid;
        stored.clear(); storedMids.clear(); outbox.clear(); reactions.clear(); reads.clear(); failed.clear(); gpicVer.clear(); heard.clear(); heardBy.clear();
        closeAll();
        Path f = dir().resolve(uuid + ".json");
        if (!Files.exists(f)) return;
        try {
            JsonObject o = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
            lastId = o.has("lastId") ? o.get("lastId").getAsLong() : 0;
            lastMid = o.has("lastMid") ? o.get("lastMid").getAsLong() : 0;
            long cut = fr.zeffut.mcphone.client.data.Storage.cutoff();
            for (JsonElement e : o.getAsJsonArray("msgs")) {
                JsonObject m = e.getAsJsonObject();
                Online.Msg x = new Online.Msg(m.get("id").getAsLong(), str(m, "src"), str(m, "dst"), str(m, "body"), m.get("ts").getAsLong(),
                        num(m, "media"), m.has("grp") ? m.get("grp").getAsString() : null, 0, 0, m.get("mid").getAsLong());
                if (cut > 0 && x.ts() < cut) continue;
                stored.add(x);
                storedMids.add(x.mid());
            }
            if (o.has("outbox")) for (JsonElement e : o.getAsJsonArray("outbox")) outbox.add(GSON.fromJson(e, Out.class));
            if (o.has("reactions")) for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("reactions").entrySet()) {
                LinkedHashMap<String, String> r = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> x : e.getValue().getAsJsonObject().entrySet()) r.put(x.getKey(), x.getValue().getAsString());
                reactions.put(Long.parseLong(e.getKey()), r);
            }
            if (o.has("reads")) for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("reads").entrySet()) {
                JsonArray a = e.getValue().getAsJsonArray();
                reads.put(e.getKey(), new long[]{a.get(0).getAsLong(), a.get(1).getAsLong()});
            }
            if (o.has("failed")) for (JsonElement e : o.getAsJsonArray("failed")) failed.add(e.getAsLong());
            if (o.has("heard")) for (JsonElement e : o.getAsJsonArray("heard")) heard.add(e.getAsLong());
            if (o.has("heardBy")) for (JsonElement e : o.getAsJsonArray("heardBy")) heardBy.add(e.getAsLong());
            if (o.has("gpic")) for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("gpic").entrySet()) gpicVer.put(e.getKey(), e.getValue().getAsLong());
        } catch (Exception e) {
            PhoneMod.LOG.warn("Messages locaux illisibles", e);
        }
    }

    private void save() {
        if (owner == null) return;
        dirty = false;
        lastSave = System.currentTimeMillis();
        JsonObject o = new JsonObject();
        o.addProperty("v", 1);
        o.addProperty("lastId", lastId);
        o.addProperty("lastMid", lastMid);
        JsonArray msgs = new JsonArray();
        int from = Math.max(0, stored.size() - 5000);
        for (int i = from; i < stored.size(); i++) {
            Online.Msg m = stored.get(i);
            JsonObject j = new JsonObject();
            j.addProperty("id", m.id()); j.addProperty("mid", m.mid()); j.addProperty("src", m.src()); j.addProperty("dst", m.dst());
            j.addProperty("body", m.body()); j.addProperty("ts", m.ts());
            if (m.media() != 0) j.addProperty("media", m.media());
            if (m.grp() != null) j.addProperty("grp", m.grp());
            msgs.add(j);
        }
        o.add("msgs", msgs);
        o.add("outbox", GSON.toJsonTree(outbox));
        JsonObject r = new JsonObject();
        for (Map.Entry<Long, LinkedHashMap<String, String>> e : reactions.entrySet()) {
            if (e.getValue().isEmpty()) continue;
            JsonObject x = new JsonObject();
            e.getValue().forEach(x::addProperty);
            r.add(String.valueOf(e.getKey()), x);
        }
        o.add("reactions", r);
        JsonObject rd = new JsonObject();
        reads.forEach((k, v) -> { JsonArray a = new JsonArray(); a.add(v[0]); a.add(v[1]); rd.add(k, a); });
        o.add("reads", rd);
        JsonArray fl = new JsonArray();
        failed.forEach(fl::add);
        o.add("failed", fl);
        JsonArray hd = new JsonArray();
        heard.forEach(hd::add);
        o.add("heard", hd);
        JsonArray hb = new JsonArray();
        heardBy.forEach(hb::add);
        o.add("heardBy", hb);
        JsonObject gp = new JsonObject();
        gpicVer.forEach(gp::addProperty);
        o.add("gpic", gp);
        String json = o.toString();
        Path f = dir().resolve(owner + ".json");
        IO.execute(() -> {
            try {
                Files.createDirectories(f.getParent());
                Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
                Files.writeString(tmp, json);
                Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                PhoneMod.LOG.warn("Messages locaux non enregistrés", e);
            }
        });
    }

    private void touch() { dirty = true; }

    /** Après la synchronisation du relais : ajoute les messages, réactions et accusés pair-à-pair à l'affichage. */
    void mergeInto(Online o) {
        o.messages.removeIf(m -> isP2p(m.id()));
        o.messages.addAll(stored);
        o.messages.sort(Comparator.comparingLong(Online.Msg::id));
        for (Map.Entry<Long, LinkedHashMap<String, String>> e : reactions.entrySet()) o.reactions.put(e.getKey(), e.getValue());
    }

    // ---- Capacités --------------------------------------------------------------------------------------

    /** Clé publique d'un ami 0.14 (null : ancien client, pas ami ou relais sans pair-à-pair). */
    String pk(String number) {
        if (!E2E.ready() || !on().has("p2p")) return null;
        return on().pks.get(number);
    }

    /** Destinataires d'une conversation (sans moi). */
    private List<String> targets(String key) { return on().others(key); }

    /** Cette conversation passe-t-elle par la messagerie pair-à-pair ? (tous les destinataires sont des amis 0.14) */
    public boolean capable(String key) {
        if (on().me == null || !E2E.ready() || !on().has("p2p")) return false;
        if (Online.isGroupKey(key) && on().group(key) == null) return false;
        List<String> t = targets(key);
        if (t.isEmpty()) return false;
        for (String n : t) if (pk(n) == null) return false;
        return true;
    }

    private long nextId() { lastId = Math.max(System.currentTimeMillis() << 10, lastId + 1); return lastId; }

    private long nextMid() {
        lastMid = Math.max((System.currentTimeMillis() << 10) | (long) (Math.random() * 1024), lastMid + 1);
        return lastMid;
    }

    // ---- Envoi ------------------------------------------------------------------------------------------

    private Online.Msg store(Online.Msg m) {
        stored.add(m);
        storedMids.add(m.mid());
        on().messages.add(m);
        touch();
        return m;
    }

    private Out queue(String peer, String kind, long mid, JsonObject json, String file) {
        Out o = new Out();
        o.peer = peer; o.kind = kind; o.mid = mid; o.json = json.toString(); o.file = file; o.created = System.currentTimeMillis();
        o.boxMid = mid != 0 && ("msg".equals(kind)) ? String.valueOf(mid) : "e" + E2E.randomHex(8);
        outbox.add(o);
        touch();
        return o;
    }

    public Online.Msg sendText(String key, String body) {
        String grp = Online.isGroupKey(key) ? key.substring(2) : null;
        long mid = nextMid(), ts = System.currentTimeMillis();
        Online.Msg m = store(new Online.Msg(nextId(), me(), grp != null ? "" : key, body, ts, 0, grp, 0, 0, mid));
        JsonObject j = new JsonObject();
        j.addProperty("k", "msg"); j.addProperty("mid", mid); j.addProperty("ts", ts); j.addProperty("body", body);
        if (grp != null) j.addProperty("grp", grp);
        for (String n : targets(key)) queue(n, "msg", mid, j, null);
        flushSoon();
        return m;
    }

    /** Photo : affichée tout de suite, compressée en tâche de fond puis mise en file pour chaque destinataire. */
    public void sendPhoto(String key, BufferedImage img, Runnable after) {
        String grp = Online.isGroupKey(key) ? key.substring(2) : null;
        long mid = nextMid(), ts = System.currentTimeMillis();
        Media.put(mid, img);
        store(new Online.Msg(nextId(), me(), grp != null ? "" : key, "[Photo]", ts, mid, grp, 0, 0, mid));
        List<String> to = targets(key);
        encoding.add(mid);
        Media.encode(img, enc -> {
            encoding.remove(mid);
            if (enc == null) { failed.add(mid); touch(); on().error(fr.zeffut.mcphone.client.ui.I18n.N_("Photo trop lourde")); if (after != null) after.run(); return; }
            byte[] bytes = Base64.getDecoder().decode(enc.base64());
            Path f = outFile(mid);
            IO.execute(() -> {
                try { Files.createDirectories(f.getParent()); Files.write(f, bytes); Media.cache(mid, bytes); } catch (Exception e) { PhoneMod.LOG.warn("Photo non mise en file", e); }
            });
            JsonObject j = new JsonObject();
            j.addProperty("k", "photo"); j.addProperty("mid", mid); j.addProperty("ts", ts);
            j.addProperty("w", enc.w()); j.addProperty("h", enc.h()); j.addProperty("size", bytes.length);
            if (grp != null) j.addProperty("grp", grp);
            for (String n : to) { Out o = queue(n, "photo", mid, j, f.toString()); o.boxed = false; }
            pendingBytes.put(mid, bytes);
            flushSoon();
            if (after != null) after.run();
        });
    }

    /** Message vocal enregistré : affiché tout de suite, gardé sur le disque et mis en file pour chaque destinataire. */
    public Online.Msg sendVoice(String key, VoiceNotes.Clip clip) {
        String grp = Online.isGroupKey(key) ? key.substring(2) : null;
        long mid = nextMid(), ts = System.currentTimeMillis();
        String body = VoiceNotes.body(clip.ms(), clip.bars());
        Path f = VoiceNotes.file(mid);
        try { Files.createDirectories(f.getParent()); Files.write(f, clip.data()); } catch (Exception e) { PhoneMod.LOG.warn("Message vocal non enregistré", e); }
        VoiceNotes.markAvailable(mid);
        Online.Msg m = store(new Online.Msg(nextId(), me(), grp != null ? "" : key, body, ts, 0, grp, 0, 0, mid));
        JsonObject j = new JsonObject();
        j.addProperty("k", "voice"); j.addProperty("mid", mid); j.addProperty("ts", ts); j.addProperty("body", body);
        j.addProperty("size", clip.data().length);
        if (grp != null) j.addProperty("grp", grp);
        for (String n : targets(key)) { Out o = queue(n, "voice", mid, j, f.toString()); o.boxed = false; }
        pendingBytes.put(mid, clip.data());
        flushSoon();
        return m;
    }

    /** Message vocal reçu, écouté pour la première fois : l'expéditeur voit « Écouté ». */
    public void markHeard(Online.Msg m) {
        if (m.mid() == 0 || on().mine(m) || !heard.add(m.mid())) return;
        touch();
        if (pk(m.src()) == null) return;
        JsonObject j = new JsonObject();
        j.addProperty("k", "heard"); j.addProperty("mid", m.mid());
        queue(m.src(), "heard", 0, j, null);
        flushSoon();
    }

    /** Message vocal reçu pas encore écouté (pastille bleue). */
    public boolean unheard(Online.Msg m) { return m.mid() != 0 && !on().mine(m) && !heard.contains(m.mid()); }

    /** Mon message vocal a-t-il été écouté ? */
    public boolean heardBy(long mid) { return heardBy.contains(mid); }

    /** Photos en cours de compression (pas encore dans la file) : affichées « Envoi… ». */
    private final Set<Long> encoding = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Octets des photos en cours d'envoi (évite de relire le fichier). */
    private final Map<Long, byte[]> pendingBytes = new HashMap<>();

    public void react(Online.Msg target, String emoji, List<String> parties) {
        long canon = target.canon();
        LinkedHashMap<String, String> r = reactions.computeIfAbsent(canon, k -> new LinkedHashMap<>());
        if (emoji.isEmpty()) r.remove(me()); else { r.remove(me()); r.put(me(), emoji); }
        on().reactions.put(canon, r);
        JsonObject j = new JsonObject();
        j.addProperty("k", "react"); j.addProperty("target", canon); j.addProperty("emoji", emoji);
        if (target.isGroup()) j.addProperty("grp", target.grp());
        for (String n : parties) {
            // Une seule réaction en attente par message et par destinataire.
            outbox.removeIf(o -> o.peer.equals(n) && "react".equals(o.kind) && o.mid == canon && !o.boxed && o.seq < 0);
            queue(n, "react", canon, j, null);
        }
        touch();
        flushSoon();
    }

    public void read(String peer, long upTo) {
        outbox.removeIf(o -> o.peer.equals(peer) && "read".equals(o.kind) && o.seq < 0 && !o.boxPending);
        JsonObject j = new JsonObject();
        j.addProperty("k", "read"); j.addProperty("upTo", upTo);
        queue(peer, "read", 0, j, null);
        flushSoon();
    }

    /** « Écrit… » en direct si la liaison est ouverte ; false sinon (le relais s'en charge, sans rien stocker). */
    public boolean typing(String key, boolean on) {
        List<String> t = targets(key);
        boolean all = !t.isEmpty();
        for (String n : t) { Peer p = peers.get(n); if (p == null || !p.up()) all = false; }
        if (!all) return false;
        JsonObject j = new JsonObject();
        j.addProperty("k", "typing"); j.addProperty("on", on);
        if (Online.isGroupKey(key)) j.addProperty("grp", key.substring(2));
        for (String n : t) sendCtrl(peers.get(n), j.toString(), null, true);
        return true;
    }

    /** Ouverture d'une conversation : on prépare la liaison directe (réponses plus rapides). */
    public void warm(String key) {
        if (!capable(key)) return;
        for (String n : targets(key)) { Peer p = peer(n); p.lastUse = System.currentTimeMillis(); connect(p); }
    }

    public void setGroupPhoto(String key, BufferedImage img) {
        if (!Online.isGroupKey(key)) return;
        String grp = key.substring(2);
        Media.encode(fr.zeffut.mcphone.client.data.Photos.scale(img, 400), enc -> {
            if (enc == null) return;
            byte[] bytes = Base64.getDecoder().decode(enc.base64());
            long ver = System.currentTimeMillis();
            saveGroupPhoto(grp, bytes, ver);
            queueGroupPhoto(grp, targets(key));
            flushSoon();
        });
    }

    /** Envoie la photo du groupe à ces membres (nouveaux membres compris). */
    public void queueGroupPhoto(String grp, List<String> to) {
        Long ver = gpicVer.get(grp);
        Path f = groupPhotoFile(grp);
        if (ver == null || !Files.exists(f)) return;
        JsonObject j = new JsonObject();
        j.addProperty("k", "gpic"); j.addProperty("grp", grp); j.addProperty("ver", ver);
        for (String n : to) {
            if (n.equals(me()) || pk(n) == null) continue;
            outbox.removeIf(o -> o.peer.equals(n) && "gpic".equals(o.kind) && grp.equals(jsonOf(o).get("grp").getAsString()));
            queue(n, "gpic", 0, j, f.toString());
        }
    }

    private void saveGroupPhoto(String grp, byte[] bytes, long ver) {
        gpicVer.put(grp, ver);
        touch();
        GroupPhotos.put(grp, bytes);
        Path f = groupPhotoFile(grp);
        // Écrit tout de suite (quelques dizaines de Ko) : queueGroupPhoto lit ce fichier juste après.
        try { Files.createDirectories(f.getParent()); Files.write(f, bytes); } catch (Exception e) { PhoneMod.LOG.warn("Photo du groupe non enregistrée", e); }
    }

    // ---- État des envois (affichage) ----------------------------------------------------------------------

    public enum Status { NONE, SENDING, WAITING, SENT, DELIVERED, FAILED }

    public Status status(Online.Msg m) {
        if (m.mid() == 0 || !on().mine(m)) return Status.NONE;
        if (failed.contains(m.mid())) return Status.FAILED;
        if (encoding.contains(m.mid())) return Status.SENDING;
        boolean any = false, waiting = false, sending = false, allBoxed = true;
        for (Out o : outbox) {
            if (o.mid != m.mid() || !bubbleKind(o.kind)) continue;
            any = true;
            Peer p = peers.get(o.peer);
            if ("photo".equals(o.kind) || "voice".equals(o.kind)) {
                if (p != null && p.fout != null && p.fout.out == o) sending = true; else waiting = true;
            } else if (!o.boxed) {
                allBoxed = false;
                if (!PhoneNet.online() && (p == null || !p.up())) waiting = true; else sending = true;
            }
        }
        if (!any) return Status.DELIVERED;
        if (sending) return Status.SENDING;
        if (waiting) return Status.WAITING;
        return allBoxed ? Status.SENT : Status.SENDING;
    }

    /** Progression de l'envoi d'une photo (0..1), ou -1. */
    public double progress(long mid) {
        for (Peer p : peers.values()) if (p.fout != null && p.fout.out.mid == mid) return p.fout.done() / (double) p.fout.count;
        return -1;
    }

    /** Photo reçue en cours de transfert : progression (0..1), ou -1. */
    public double incoming(long mid) {
        for (Peer p : peers.values()) { FileIn f = p.fin.get(mid); if (f != null && f.parts != null) return f.got / (double) f.parts.length; }
        return -1;
    }

    public boolean isFailed(Online.Msg m) { return m.mid() != 0 && failed.contains(m.mid()); }

    /** Réessaie un envoi refusé (après être devenus amis). */
    public void retry(Online.Msg m) {
        if (!failed.remove(m.mid())) return;
        String key = on().keyOf(m);
        JsonObject j = new JsonObject();
        if (VoiceNotes.is(m)) {
            Path f = VoiceNotes.file(m.mid());
            if (!Files.exists(f)) { failed.add(m.mid()); return; }
            j.addProperty("k", "voice"); j.addProperty("mid", m.mid()); j.addProperty("ts", m.ts()); j.addProperty("body", m.body());
            if (m.grp() != null) j.addProperty("grp", m.grp());
            for (String n : targets(key)) queue(n, "voice", m.mid(), j, f.toString());
        } else if (m.media() != 0) {
            Path f = outFile(m.mid());
            if (!Files.exists(f)) { failed.add(m.mid()); return; }
            j.addProperty("k", "photo"); j.addProperty("mid", m.mid()); j.addProperty("ts", m.ts());
            BufferedImage img = Media.image(m.media());
            j.addProperty("w", img == null ? 1 : img.getWidth()); j.addProperty("h", img == null ? 1 : img.getHeight());
            if (m.grp() != null) j.addProperty("grp", m.grp());
            for (String n : targets(key)) queue(n, "photo", m.mid(), j, f.toString());
        } else {
            j.addProperty("k", "msg"); j.addProperty("mid", m.mid()); j.addProperty("ts", m.ts()); j.addProperty("body", m.body());
            if (m.grp() != null) j.addProperty("grp", m.grp());
            for (String n : targets(key)) queue(n, "msg", m.mid(), j, null);
        }
        flushSoon();
    }

    // ---- Boucle -----------------------------------------------------------------------------------------

    private void flushSoon() { lastFlush = 0; }

    private Peer peer(String n) { return peers.computeIfAbsent(n, Peer::new); }

    /** Compteurs (tests, diagnostic) : messages reçus en direct, par la copie du relais, par le tunnel. */
    public int rxDirect, rxBox, rxTunnel, filesIn, filesOut;

    /** Tick client (20 fois par seconde). */
    public void tick() {
        if (owner == null) return;
        if (PhoneNet.testOffline) { if (!peers.isEmpty()) closeAll(); return; }
        long now = System.currentTimeMillis();
        // Retransmissions.
        for (Peer p : peers.values()) {
            if (!p.ready()) continue;
            for (Iterator<Map.Entry<Integer, Inflight>> it = p.inflight.entrySet().iterator(); it.hasNext(); ) {
                Inflight f = it.next().getValue();
                if (now - f.lastSent < RESEND_MS) continue;
                if (f.once || f.tries >= 12) { it.remove(); if (f.out != null) f.out.seq = -1; continue; }
                f.tries++;
                f.lastSent = now;
                transmit(p, f.frame);
            }
            pumpFile(p, now);
        }
        if (now - lastFlush >= 1000) { lastFlush = now; flush(now); }
        if (dirty && now - lastSave > 2000) save();
    }

    private void flush(long now) {
        // Copies chiffrées en retard : le destinataire est absent, ou la liaison directe n'a pas répondu à temps.
        Set<String> want = new HashSet<>();
        for (Out o : new ArrayList<>(outbox)) {
            if (failed.contains(o.mid) && bubbleKind(o.kind)) continue;
            Peer p = peer(o.peer);
            want.add(o.peer);
            boolean text = !fileKind(o.kind);
            if (text && !o.boxed && !o.boxPending && PhoneNet.online()) {
                boolean late = o.sentAt > 0 && now - o.sentAt > BOX_AFTER_MS;
                if (!p.ready() || late) box(o);
            }
            if (p.ready() && o.seq < 0 && text) sendCtrl(p, o.json, o, false);
        }
        for (Map.Entry<String, Peer> e : peers.entrySet()) {
            Peer p = e.getValue();
            boolean needed = want.contains(e.getKey());
            if (needed && p.link == null && !p.tunnel && now >= p.backoffUntil && PhoneNet.online()) connect(p);
            if (p.up()) p.everUp = true;
            // Liaison perdue (l'ami est parti) : on la ferme ; on réessaiera plus tard (ou à son retour, prévenu par le relais).
            if (p.link != null && p.everUp && !p.up()) { drop(p, true); continue; }
            // Pas de réponse à temps alors que l'ami est en ligne : tunnel de secours par le relais.
            if (p.link != null && !p.up() && !p.everUp && p.answered && !p.tunnel && now - p.openedAt > LINK_TIMEOUT_MS) {
                PhoneMod.LOG.info("Messages : liaison directe impossible avec {}, tunnel du relais", p.number);
                p.tunnel = true;
            }
            if (p.link != null && !p.answered && now - p.openedAt > LINK_TIMEOUT_MS * 2) drop(p, true);
            if (p.up() || p.tunnel && p.ready()) { if (needed || !p.inflight.isEmpty()) p.lastUse = now; }
            if ((p.link != null || p.tunnel) && now - p.lastUse > IDLE_MS && p.fout == null && p.inflight.isEmpty()) drop(p, false);
            if (p.link != null && p.link.up()) { p.tunnel = false; p.backoff = 15_000; }
            p.fin.values().removeIf(f -> now - f.last > 120_000);
        }
    }

    private void drop(Peer p, boolean backoff) {
        if (p.link != null) p.link.close();
        p.link = null; p.sid = null; p.answered = false; p.tunnel = false; p.everUp = false;
        p.inflight.clear();
        for (Out o : outbox) if (o.peer.equals(p.number)) o.seq = -1;
        p.fout = null;
        if (backoff) { p.backoffUntil = System.currentTimeMillis() + p.backoff; p.backoff = Math.min(120_000, p.backoff * 2); }
    }

    private void closeAll() {
        for (Peer p : peers.values()) if (p.link != null) p.link.close();
        peers.clear();
        for (Out o : outbox) o.seq = -1;
    }

    /** Le relais n'a pas pu remettre une trame du tunnel : l'ami n'est plus là. */
    void onTunnelOff(String to) {
        Peer p = peers.get(to);
        if (p != null && p.tunnel) drop(p, true);
    }

    // ---- Liaison directe ---------------------------------------------------------------------------------

    private void connect(Peer p) {
        String pk = pk(p.number);
        if (pk == null || p.link != null || !PhoneNet.online()) return;
        String sid = E2E.randomHex(8);
        open(p, pk, sid, true, null);
    }

    private void open(Peer p, String pk, String sid, boolean initiator, List<String> remote) {
        String key = E2E.linkKey(pk, sid);
        if (key == null) return;
        p.sid = sid;
        p.initiator = initiator;
        p.answered = !initiator;
        p.openedAt = System.currentTimeMillis();
        String number = p.number;
        final DirectLink[] self = new DirectLink[1];
        self[0] = DirectLink.open(key, (type, data) -> {
            byte[] b = new byte[data.remaining()];
            data.get(b);
            Minecraft.getInstance().execute(() -> { Peer q = peers.get(number); if (q != null && q.link == self[0]) frame(q, type, b); });
        }, cands -> Minecraft.getInstance().execute(() -> {
            Peer q = peers.get(number);
            if (q == null || q.link != self[0]) return;
            JsonObject d = new JsonObject();
            d.addProperty("k", initiator ? "offer" : "answer");
            d.addProperty("sid", sid);
            JsonArray a = new JsonArray();
            cands.forEach(a::add);
            d.add("cands", a);
            PhoneNet.send(Map.of("t", "dsig", "to", number, "d", d));
        }));
        p.link = self[0];
        if (p.link != null && remote != null) p.link.addRemote(remote);
    }

    /** Signalisation reçue du relais. */
    void onSignal(String from, JsonObject d) {
        String k = Online.str(d, "k");
        Peer p = peer(from);
        String pk = pk(from);
        switch (k) {
            case "off" -> { if (p.link != null && !p.up()) drop(p, true); else p.backoffUntil = System.currentTimeMillis() + p.backoff; }
            case "here" -> { p.backoffUntil = 0; p.backoff = 15_000; flushSoon(); }
            case "offer" -> {
                if (pk == null) return;
                String sid = Online.str(d, "sid");
                List<String> cands = list(d);
                if (p.link != null && sid.equals(p.sid)) { p.link.addRemote(cands); return; }
                // Deux offres croisées : celle du plus petit numéro gagne.
                if (p.link != null && p.initiator && !p.up() && me().compareTo(from) < 0) return;
                if (p.link != null) drop(p, false);
                p.lastUse = System.currentTimeMillis();
                open(p, pk, sid, false, cands);
            }
            case "answer" -> {
                if (p.link != null && Online.str(d, "sid").equals(p.sid)) { p.answered = true; p.link.addRemote(list(d)); }
            }
            default -> { }
        }
    }

    private static List<String> list(JsonObject d) {
        List<String> out = new ArrayList<>();
        if (d.has("cands") && d.get("cands").isJsonArray()) for (JsonElement e : d.getAsJsonArray("cands")) out.add(e.getAsString());
        return out;
    }

    /** Envoie une trame [type][données] : liaison directe si active, sinon tunnel du relais (chiffré de bout en bout). */
    private void transmit(Peer p, byte[] frame) {
        if (p.up() && p.link.send(frame[0], Arrays.copyOfRange(frame, 1, frame.length))) return;
        if (!p.tunnel || !PhoneNet.online()) return;
        String pk = pk(p.number);
        if (pk == null) return;
        String b = E2E.seal(pk, "tun", frame, me() + ">" + p.number);
        if (b != null) PhoneNet.send(Map.of("t", "tun", "to", p.number, "b", b));
    }

    void onTunnel(String from, String b) {
        String pk = pk(from);
        if (pk == null) return;
        byte[] frame = E2E.open(pk, "tun", b, from + ">" + me());
        if (frame == null || frame.length < 1) return;
        Peer p = peer(from);
        p.tunnel = true;
        p.answered = true;
        p.lastUse = System.currentTimeMillis();
        frame(p, frame[0], Arrays.copyOfRange(frame, 1, frame.length));
    }

    private void sendCtrl(Peer p, String json, Out out, boolean once) {
        int seq = ++p.seq;
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        byte[] frame = ByteBuffer.allocate(5 + body.length).put(CTRL).putInt(seq).put(body).array();
        Inflight f = new Inflight(frame, out, once);
        f.lastSent = System.currentTimeMillis();
        p.inflight.put(seq, f);
        if (out != null) { out.seq = seq; if (out.sentAt == 0) out.sentAt = f.lastSent; }
        p.lastUse = f.lastSent;
        transmit(p, frame);
    }

    private void frame(Peer p, byte type, byte[] b) {
        if (!isFriend(p.number) || PhoneNet.testOffline) return;
        p.lastUse = System.currentTimeMillis();
        ByteBuffer buf = ByteBuffer.wrap(b);
        switch (type) {
            case CTRL -> {
                if (b.length < 4) return;
                int seq = buf.getInt();
                transmit(p, ByteBuffer.allocate(5).put(ACK).putInt(seq).array());
                try { app(p.number, JsonParser.parseString(new String(b, 4, b.length - 4, StandardCharsets.UTF_8)).getAsJsonObject(), false); }
                catch (Exception e) { PhoneMod.LOG.debug("Message direct illisible", e); }
            }
            case ACK -> {
                if (b.length < 4) return;
                Inflight f = p.inflight.remove(buf.getInt());
                if (f != null && f.out != null) delivered(f.out);
            }
            case SEG -> {
                if (b.length < 16) return;
                long fid = buf.getLong();
                int idx = buf.getInt(), count = buf.getInt();
                transmit(p, ByteBuffer.allocate(13).put(SACK).putLong(fid).putInt(idx).array());
                if (count <= 0 || count > 200 || idx < 0 || idx >= count) return;
                FileIn f = p.fin.computeIfAbsent(fid, x -> new FileIn());
                if (f.parts == null) f.parts = new byte[count][];
                if (f.parts.length != count || f.parts[idx] != null) return;
                f.parts[idx] = Arrays.copyOfRange(b, 16, b.length);
                f.got++;
                f.last = System.currentTimeMillis();
                if (f.got == count && f.meta != null) finish(p, fid, f);
            }
            case SACK -> {
                if (b.length < 12 || p.fout == null) return;
                long fid = buf.getLong();
                int idx = buf.getInt();
                FileOut fo = p.fout;
                if (fo.fid != fid || idx < 0 || idx >= fo.count || fo.acked[idx]) return;
                fo.acked[idx] = true;
                fo.lastProgress = System.currentTimeMillis();
                if (fo.done() == fo.count) { p.fout = null; filesOut++; delivered(fo.out); }
            }
            default -> { }
        }
    }

    // ---- Photos : envoi par morceaux acquittés -----------------------------------------------------------

    private void pumpFile(Peer p, long now) {
        if (p.fout == null) {
            Out next = null;
            for (Out o : outbox) if (o.peer.equals(p.number) && fileKind(o.kind) && !failed.contains(o.mid)) { next = o; break; }
            if (next == null) return;
            byte[] data = next.mid != 0 ? pendingBytes.get(next.mid) : null;
            if (data == null) {
                try { data = Files.readAllBytes(Path.of(next.file)); } catch (Exception e) { outbox.remove(next); touch(); return; }
            }
            long fid = "photo".equals(next.kind) || "voice".equals(next.kind) ? next.mid : (System.currentTimeMillis() << 10) | (long) (Math.random() * 1024);
            p.fout = new FileOut(next, data, fid);
        }
        FileOut fo = p.fout;
        if (!fo.announced) {
            JsonObject j = jsonOf(fo.out);
            j.addProperty("fid", fo.fid);
            j.addProperty("size", fo.data.length);
            sendCtrl(p, j.toString(), null, false);
            fo.announced = true;
        }
        if (now - fo.lastProgress > 30_000) { PhoneMod.LOG.info("Messages : envoi de photo interrompu vers {}", p.number); drop(p, true); return; }
        int inFlight = 0;
        for (int i = 0; i < fo.count; i++) if (!fo.acked[i] && fo.sentAt[i] > 0 && now - fo.sentAt[i] < RESEND_MS) inFlight++;
        for (int i = 0; i < fo.count && inFlight < WINDOW; i++) {
            if (fo.acked[i] || fo.sentAt[i] > 0 && now - fo.sentAt[i] < RESEND_MS) continue;
            int off = i * SEG_SIZE, len = Math.min(SEG_SIZE, fo.data.length - off);
            byte[] frame = ByteBuffer.allocate(17 + len).put(SEG).putLong(fo.fid).putInt(i).putInt(fo.count).put(fo.data, off, len).array();
            fo.sentAt[i] = now;
            transmit(p, frame);
            inFlight++;
        }
    }

    private void finish(Peer p, long fid, FileIn f) {
        p.fin.remove(fid);
        filesIn++;
        int len = 0;
        for (byte[] x : f.parts) len += x.length;
        ByteBuffer all = ByteBuffer.allocate(len);
        for (byte[] x : f.parts) all.put(x);
        byte[] bytes = all.array();
        JsonObject meta = f.meta;
        String k = Online.str(meta, "k");
        if ("gpic".equals(k)) {
            String grp = Online.str(meta, "grp");
            long ver = meta.get("ver").getAsLong();
            if (ver > gpicVer.getOrDefault(grp, 0L) && member(grp, p.number)) saveGroupPhoto(grp, bytes, ver);
            return;
        }
        long mid = meta.get("mid").getAsLong();
        if ("voice".equals(k)) VoiceNotes.storeReceived(mid, bytes);
        else Media.storeP2p(mid, bytes);
    }

    // ---- Remise -----------------------------------------------------------------------------------------

    private void delivered(Out o) {
        if (!outbox.remove(o)) return;
        touch();
        if (o.boxed || o.boxPending) PhoneNet.send(Map.of("t", "box_del", "to", o.peer, "mids", List.of(o.boxMid)));
        if ("voice".equals(o.kind)) {
            boolean more = false;
            for (Out x : outbox) if (x.mid == o.mid && "voice".equals(x.kind)) more = true;
            if (!more) pendingBytes.remove(o.mid); // le fichier reste : c'est aussi ma copie du message vocal
        }
        if ("photo".equals(o.kind)) {
            boolean more = false;
            for (Out x : outbox) if (x.mid == o.mid && "photo".equals(x.kind)) more = true;
            if (!more) {
                pendingBytes.remove(o.mid);
                Path f = outFile(o.mid);
                IO.execute(() -> { try { Files.deleteIfExists(f); } catch (Exception ignored) { } });
            }
        }
    }

    private void box(Out o) {
        String pk = pk(o.peer);
        if (pk == null) return;
        String c = E2E.seal(pk, "box", o.json.getBytes(StandardCharsets.UTF_8), "box|" + me() + ">" + o.peer);
        if (c == null) return;
        if (PhoneNet.send(Map.of("t", "box_put", "to", o.peer, "mid", o.boxMid, "c", c))) { o.boxPending = true; o.boxAt = System.currentTimeMillis(); }
    }

    void onBoxOk(String to, String mid) {
        for (Out o : outbox) if (o.peer.equals(to) && mid.equals(o.boxMid)) { o.boxed = true; o.boxPending = false; touch(); }
    }

    void onBoxDone(String to, JsonArray mids) {
        Set<String> s = new HashSet<>();
        for (JsonElement e : mids) s.add(e.getAsString());
        for (Out o : new ArrayList<>(outbox)) if (o.peer.equals(to) && s.contains(o.boxMid)) { o.boxed = false; o.boxPending = false; delivered(o); }
    }

    /** Refus du relais (pas amis) pour une copie : l'envoi échoue, la bulle propose d'ajouter l'ami. */
    boolean onRefused(String peer, String boxMid) {
        boolean hit = false;
        for (Out o : new ArrayList<>(outbox)) {
            if (!o.peer.equals(peer) || boxMid != null && !boxMid.equals(o.boxMid)) continue;
            if (bubbleKind(o.kind)) failed.add(o.mid);
            outbox.remove(o);
            hit = true;
        }
        if (hit) touch();
        return hit;
    }

    /** Copies chiffrées reçues du relais. */
    void onBox(JsonArray items) {
        List<Long> ack = new ArrayList<>();
        for (JsonElement e : items) {
            JsonObject it = e.getAsJsonObject();
            String from = Online.str(it, "from");
            String pk = pk(from);
            if (pk == null) { if (deferredBox.size() < 500) deferredBox.add(it); continue; }
            byte[] plain = E2E.open(pk, "box", Online.str(it, "c"), "box|" + from + ">" + me());
            if (plain != null && isFriend(from)) {
                try { app(from, JsonParser.parseString(new String(plain, StandardCharsets.UTF_8)).getAsJsonObject(), true); }
                catch (Exception ex) { PhoneMod.LOG.debug("Copie illisible", ex); }
            }
            ack.add(it.get("id").getAsLong());
        }
        if (!ack.isEmpty()) PhoneNet.send(Map.of("t", "box_ack", "ids", ack));
    }

    /** Une clé publique vient d'arriver : copies mises de côté à relire. */
    void retryDeferred() {
        if (deferredBox.isEmpty()) return;
        JsonArray a = new JsonArray();
        List<JsonObject> keep = new ArrayList<>();
        for (JsonObject o : deferredBox) if (pk(Online.str(o, "from")) != null) a.add(o); else keep.add(o);
        deferredBox.clear();
        deferredBox.addAll(keep);
        if (!a.isEmpty()) onBox(a);
    }

    // ---- Réception --------------------------------------------------------------------------------------

    private boolean isFriend(String number) {
        Online o = on();
        if (!o.socialSeen) return o.isContact(number);
        for (Online.Person p : o.friends) if (p.number().equals(number)) return true;
        return false;
    }

    private boolean member(String grp, String number) {
        Online.Group g = on().groups.get(grp);
        return g == null || g.members().contains(number) && g.members().contains(me());
    }

    private void app(String from, JsonObject j, boolean viaBox) {
        String k = Online.str(j, "k");
        String grp = j.has("grp") && !j.get("grp").isJsonNull() ? j.get("grp").getAsString() : null;
        if (grp != null && !member(grp, from)) return;
        long now = System.currentTimeMillis();
        switch (k) {
            case "msg", "photo", "voice" -> {
                long mid = j.get("mid").getAsLong();
                if (!isP2p(mid)) return;
                boolean file = !"msg".equals(k);
                if (storedMids.contains(mid)) {
                    if (file && j.has("fid")) expectFile(from, j);
                    return;
                }
                long ts = Math.min(j.get("ts").getAsLong(), now);
                boolean photo = "photo".equals(k);
                String body = Online.str(j, "body");
                if ("voice".equals(k) && !body.startsWith(VoiceNotes.PREFIX)) return;
                if ("msg".equals(k) && body.startsWith(VoiceNotes.PREFIX)) body = body.substring(1); // pas de faux message vocal
                Peer src = peers.get(from);
                if (viaBox) rxBox++; else if (src != null && src.up()) rxDirect++; else rxTunnel++;
                if (file && viaBox) return; // jamais de photo ni de message vocal par le relais
                Online.Msg m = new Online.Msg(nextId(), from, grp != null ? "" : me(), photo ? "[Photo]" : body, ts,
                        photo ? mid : 0, grp, 0, 0, mid);
                stored.add(m);
                storedMids.add(mid);
                touch();
                on().incoming(m, false);
                if (file && j.has("fid")) expectFile(from, j);
            }
            case "react" -> {
                long target = j.get("target").getAsLong();
                String emoji = Online.str(j, "emoji");
                LinkedHashMap<String, String> r = reactions.computeIfAbsent(target, x -> new LinkedHashMap<>());
                r.remove(from);
                if (!emoji.isEmpty()) r.put(from, emoji);
                on().reactions.put(target, r);
                touch();
                on().reacted(target, from, emoji);
            }
            case "read" -> {
                long upTo = j.get("upTo").getAsLong();
                long[] cur = reads.get(from);
                if (cur == null || cur[0] < upTo) { reads.put(from, new long[]{upTo, now}); touch(); }
            }
            case "typing" -> on().typingFrom(from, grp, j.get("on").getAsBoolean());
            case "heard" -> {
                long mid = j.get("mid").getAsLong();
                for (Online.Msg x : stored) if (x.mid() == mid && x.src().equals(me())) { if (heardBy.add(mid)) touch(); break; }
            }
            case "gpic" -> { if (j.has("fid")) expectFile(from, j); }
            default -> { }
        }
    }

    private void expectFile(String from, JsonObject j) {
        Peer p = peer(from);
        long fid = j.get("fid").getAsLong();
        FileIn f = p.fin.computeIfAbsent(fid, x -> new FileIn());
        f.meta = j;
        if (f.parts != null && f.got == f.parts.length) finish(p, fid, f);
    }

    private static JsonObject jsonOf(Out o) { return JsonParser.parseString(o.json).getAsJsonObject(); }

    // ---- Divers -------------------------------------------------------------------------------------------

    /** Messages en file vers ce numéro (tests, Réglages). */
    public int queued(String peer) { int n = 0; for (Out o : outbox) if (o.peer.equals(peer)) n++; return n; }

    public int queuedTotal() { return outbox.size(); }

    /** La liaison directe avec cet ami est-elle ouverte ? (tests) */
    public boolean directUp(String number) { Peer p = peers.get(number); return p != null && p.up(); }

    public boolean tunnel(String number) { Peer p = peers.get(number); return p != null && p.tunnel; }

    /** Suppression auto : messages locaux plus anciens que la durée choisie. */
    public void dropOld(long cut) {
        if (cut <= 0) return;
        if (stored.removeIf(m -> m.ts() > 0 && m.ts() < cut)) touch();
    }

    /** Fin de partie : on enregistre ce qui doit l'être. */
    public void flushNow() { if (dirty) save(); }

    private static String str(JsonObject o, String k) { return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : ""; }

    private static long num(JsonObject o, String k) { return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsLong() : 0; }

    /** Photo d'un groupe (mise en cache en mémoire). */
    public static final class GroupPhotos {
        private static final Map<String, BufferedImage> CACHE = new HashMap<>();
        private static final Set<String> LOADED = new HashSet<>();

        static void put(String grp, byte[] bytes) {
            try { BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes)); if (img != null) CACHE.put(grp, img); } catch (Exception ignored) { }
            LOADED.add(grp);
        }

        public static BufferedImage get(String grp) {
            if (LOADED.add(grp)) {
                Path f = groupPhotoFile(grp);
                if (Files.exists(f)) try { CACHE.put(grp, ImageIO.read(f.toFile())); } catch (Exception ignored) { }
            }
            return CACHE.get(grp);
        }
    }
}
