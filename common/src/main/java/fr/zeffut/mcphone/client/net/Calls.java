package fr.zeffut.mcphone.client.net;

import com.google.gson.JsonObject;
import fr.zeffut.mcphone.client.FrameGrabber;
import fr.zeffut.mcphone.client.PhoneHud;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundEvents;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Map;

/**
 * Appels vocaux et FaceTime, relayés par le serveur en ligne : voix (micro / haut-parleur) et, en FaceTime,
 * l'image du jeu de chaque joueur (ce qu'il voit, sans son téléphone ni son interface).
 */
public final class Calls {
    public enum State { NONE, OUTGOING, INCOMING, ACTIVE }

    private static final Calls INSTANCE = new Calls();
    // Par le relais : image légère (le plan gratuit Cloudflare a des limites). En direct : bien meilleure.
    private static final int VIDEO_HEIGHT = 288, VIDEO_HEIGHT_DIRECT = 432;
    private static final long VIDEO_INTERVAL = 140, VIDEO_INTERVAL_DIRECT = 66; // ~7 puis ~15 images / s
    private static final float QUALITY = 0.55f, QUALITY_DIRECT = 0.72f;

    private State state = State.NONE;
    private String id = "";
    private Online.Person peer;
    private boolean video;
    private boolean cameraOn = true;
    private boolean peerCameraOn = true;
    private long startedAt, stateAt;
    private final VoiceIO voice = new VoiceIO();
    private volatile BufferedImage remoteFrame;
    private volatile BufferedImage localFrame;
    private long lastVideoSent;
    private volatile boolean encoding;
    private String endReason;
    private long endAt;
    private long lastRing;
    private volatile DirectLink direct;

    private Calls() {
        PhoneNet.setBinaryHandler(this::onBinary);
    }

    public static Calls get() { return INSTANCE; }

    public State state() { return state; }

    public boolean active() { return state != State.NONE; }

    public Online.Person peer() { return peer; }

    public boolean video() { return video; }

    public boolean cameraOn() { return cameraOn; }

    public boolean peerCameraOn() { return peerCameraOn; }

    public BufferedImage remoteFrame() { return remoteFrame; }

    public BufferedImage localFrame() { return localFrame; }

    public VoiceIO voice() { return voice; }

    /** L'appel passe-t-il en direct (pair-à-pair) plutôt que par le relais ? */
    public boolean direct() { DirectLink d = direct; return d != null && d.up(); }

    public long seconds() { return state == State.ACTIVE ? (System.currentTimeMillis() - startedAt) / 1000 : 0; }

    /** Raison de fin du dernier appel (affichée quelques secondes). */
    public String endReason() { return endReason != null && System.currentTimeMillis() - endAt < 3500 ? endReason : null; }

    // ---- Actions ------------------------------------------------------------------------------------

    public void call(String number, boolean withVideo) {
        if (!PhoneNet.online()) { Online.get().error("Hors ligne : impossible d'appeler"); return; }
        if (state != State.NONE) hangup();
        video = withVideo;
        cameraOn = true;
        peerCameraOn = true;
        peer = Online.get().people.getOrDefault(number, new Online.Person("", Online.get().displayName(number), number, false));
        setState(State.OUTGOING);
        isCaller = true;
        PhoneNet.send(Map.of("t", "call", "to", number, "video", withVideo));
    }

    public void answer() {
        if (state == State.INCOMING) PhoneNet.send(Map.of("t", "answer", "id", id));
    }

    public void hangup() {
        if (state == State.NONE) return;
        PhoneNet.send(Map.of("t", "hangup"));
        end("Appel terminé", state == State.INCOMING);
    }

    public void toggleCamera() {
        cameraOn = !cameraOn;
        PhoneNet.send(Map.of("t", "call_video", "on", cameraOn));
    }

    // ---- Messages du relais -------------------------------------------------------------------------

    void handle(String t, JsonObject m) {
        switch (t) {
            case "calling" -> {
                id = Online.str(m, "id");
                peer = Online.get().person(m.getAsJsonObject("peer"));
                video = m.get("video").getAsBoolean();
            }
            case "ring" -> {
                if (state != State.NONE) { PhoneNet.send(Map.of("t", "hangup")); return; }
                id = Online.str(m, "id");
                peer = Online.get().person(m.getAsJsonObject("peer"));
                video = m.get("video").getAsBoolean();
                cameraOn = true;
                peerCameraOn = true;
                isCaller = false;
                setState(State.INCOMING);
                // Comme dans GTA : le téléphone sort tout seul quand il sonne.
                if (Minecraft.getInstance().player != null) fr.zeffut.mcphone.client.PhoneState.setOpen(true);
                PhoneHud.notify(video ? "facetime" : "phone", Online.get().displayName(peer.number()),
                        (video ? "FaceTime" : "Appel") + " entrant : sors ton téléphone (flèche du haut)");
            }
            case "call_active" -> {
                setState(State.ACTIVE);
                startedAt = System.currentTimeMillis();
                voice.start(this::sendMedia, this::direct);
                openDirect(Online.str(m, "key"));
            }
            case "p2p" -> {
                DirectLink d = direct;
                if (d == null || state != State.ACTIVE || !m.has("cands")) return;
                java.util.List<String> cands = new java.util.ArrayList<>();
                for (var e : m.getAsJsonArray("cands")) cands.add(e.getAsString());
                d.addRemote(cands);
            }
            case "call_video" -> peerCameraOn = m.get("on").getAsBoolean();
            case "call_end" -> {
                if (state == State.NONE) return;
                if (m.has("id") && !id.isEmpty() && !Online.str(m, "id").equals(id) && state != State.OUTGOING) return;
                end(Online.str(m, "reason"), state == State.INCOMING);
            }
            default -> { }
        }
    }

    private void setState(State s) {
        state = s;
        stateAt = System.currentTimeMillis();
        lastRing = 0;
    }

    private void end(String reason, boolean missed) {
        if (peer != null) {
            PhoneData.CallLog log = new PhoneData.CallLog();
            log.number = peer.number();
            log.outgoing = isCaller;
            log.video = video;
            log.missed = missed;
            log.ts = System.currentTimeMillis();
            log.seconds = (int) seconds();
            PhoneData.get().calls.add(0, log);
            while (PhoneData.get().calls.size() > 100) PhoneData.get().calls.remove(PhoneData.get().calls.size() - 1);
            PhoneData.save();
            if (missed && !"Appel refusé".equals(reason) && !"Appel terminé".equals(reason)) {
                PhoneOS.get().badge("phone", 1);
            }
        }
        voice.stop();
        closeDirect();
        state = State.NONE;
        isCaller = false;
        remoteFrame = null;
        localFrame = null;
        endReason = reason;
        endAt = System.currentTimeMillis();
        id = "";
    }

    private boolean isCaller;

    // ---- Tick / image -------------------------------------------------------------------------------

    /** Tick client : sonneries, envoi de l'image en FaceTime. */
    public void tick() {
        long now = System.currentTimeMillis();
        if (state == State.INCOMING && now - lastRing > 1600) {
            lastRing = now;
            ring();
        } else if (state == State.OUTGOING && now - lastRing > 3000) {
            lastRing = now;
            PhoneOS.playSound(SoundEvents.NOTE_BLOCK_BELL.value(), 0.8f, 0.25f);
        }
        if ((state == State.INCOMING || state == State.OUTGOING) && now - stateAt > 45_000) hangup(); // pas de réponse
        if (!PhoneNet.online() && state != State.NONE) end("Connexion perdue", false);
        if (state == State.ACTIVE && video && cameraOn) FrameGrabber.wantStream(direct() ? VIDEO_HEIGHT_DIRECT : VIDEO_HEIGHT, this::onLocalFrame);
    }

    private void ring() {
        Minecraft mc = Minecraft.getInstance();
        PhoneOS.playSound(SoundEvents.NOTE_BLOCK_CHIME.value(), 1.4f, 0.7f);
        mc.execute(() -> PhoneOS.playSound(SoundEvents.NOTE_BLOCK_CHIME.value(), 1.7f, 0.7f));
    }

    private void onLocalFrame(BufferedImage img) {
        if (img == null) return;
        localFrame = img;
        long now = System.currentTimeMillis();
        boolean dir = direct();
        if (encoding || now - lastVideoSent < (dir ? VIDEO_INTERVAL_DIRECT : VIDEO_INTERVAL) || state != State.ACTIVE) return;
        lastVideoSent = now;
        encoding = true;
        Thread t = new Thread(() -> {
            try {
                BufferedImage src = img;
                if (!dir && img.getHeight() > VIDEO_HEIGHT) src = scale(img, VIDEO_HEIGHT);
                byte[] jpg = jpeg(src, dir ? QUALITY_DIRECT : QUALITY);
                byte[] frame = new byte[jpg.length + 1];
                frame[0] = 2;
                System.arraycopy(jpg, 0, frame, 1, jpg.length);
                sendMedia(frame);
            } catch (Exception ignored) {
            } finally {
                encoding = false;
            }
        }, "mcphone-video");
        t.setDaemon(true);
        t.start();
    }

    // ---- Transport : direct si possible, sinon relais -------------------------------------------------

    /** Trame [type][données] : par la liaison directe si elle est active, sinon par le relais. */
    private void sendMedia(byte[] frame) {
        DirectLink d = direct;
        if (d != null && d.up() && d.send(frame[0], java.util.Arrays.copyOfRange(frame, 1, frame.length))) return;
        if (frame.length > 64_000) return; // trop gros pour le relais
        PhoneNet.sendBinary(ByteBuffer.wrap(frame));
    }

    private void openDirect(String key) {
        closeDirect();
        if (key == null || key.length() != 32 || !PhoneData.get().settings.directCalls || peer == null) return;
        // Seulement avec un contact : l'autre voit ton adresse IP.
        boolean contact = Online.get().contacts.stream().anyMatch(c -> c.number().equals(peer.number()));
        if (!contact) return;
        String callId = id;
        direct = DirectLink.open(key, (type, data) -> onMedia(type, data), cands -> Minecraft.getInstance().execute(() -> {
            if (state == State.ACTIVE && callId.equals(id)) PhoneNet.send(Map.of("t", "p2p", "cands", cands));
        }));
    }

    private void closeDirect() {
        DirectLink d = direct;
        direct = null;
        if (d != null) d.close();
    }

    private static BufferedImage scale(BufferedImage img, int h) {
        int w = Math.max(1, img.getWidth() * h / img.getHeight());
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(img, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    private void onBinary(ByteBuffer data) {
        if (!data.hasRemaining()) return;
        onMedia(data.get(), data);
    }

    private void onMedia(byte type, ByteBuffer data) {
        if (state != State.ACTIVE) return;
        if (type == 1) voice.play(data);
        else if (type == 2) {
            byte[] bytes = new byte[data.remaining()];
            data.get(bytes);
            try {
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
                if (img != null) remoteFrame = img;
            } catch (Exception ignored) { }
        }
    }

    public static byte[] jpeg(BufferedImage img, float quality) throws Exception {
        ImageWriter w = ImageIO.getImageWritersByFormatName("jpg").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(out)) {
            w.setOutput(ios);
            ImageWriteParam p = w.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(quality);
            BufferedImage rgb = img;
            if (img.getType() != BufferedImage.TYPE_INT_RGB) {
                rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
                rgb.getGraphics().drawImage(img, 0, 0, null);
            }
            w.write(null, new IIOImage(rgb, null, null), p);
        } finally {
            w.dispose();
        }
        return out.toByteArray();
    }
}
