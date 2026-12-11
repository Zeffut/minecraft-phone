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
    private static final int VIDEO_HEIGHT = 288;
    private static final long VIDEO_INTERVAL = 140; // ~7 images / s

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
                voice.start(frame -> PhoneNet.sendBinary(ByteBuffer.wrap(frame)));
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
        if (state == State.ACTIVE && video && cameraOn) FrameGrabber.wantStream(VIDEO_HEIGHT, this::onLocalFrame);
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
        if (encoding || now - lastVideoSent < VIDEO_INTERVAL || state != State.ACTIVE) return;
        lastVideoSent = now;
        encoding = true;
        Thread t = new Thread(() -> {
            try {
                byte[] jpg = jpeg(img, 0.55f);
                ByteBuffer frame = ByteBuffer.allocate(jpg.length + 1);
                frame.put((byte) 2).put(jpg).flip();
                PhoneNet.sendBinary(frame);
            } catch (Exception ignored) {
            } finally {
                encoding = false;
            }
        }, "mcphone-video");
        t.setDaemon(true);
        t.start();
    }

    private void onBinary(ByteBuffer data) {
        if (!data.hasRemaining()) return;
        byte type = data.get();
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
