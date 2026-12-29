package fr.zeffut.mcphone.client.net;

import static fr.zeffut.mcphone.client.ui.I18n.N_;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.trn;

import com.google.gson.JsonElement;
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
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Appels vocaux et FaceTime, à deux ou à plusieurs (jusqu'à 6), avec double appel (mise en attente,
 * basculer, fusionner), messagerie vocale et « ne pas déranger ». La signalisation passe par le relais ;
 * la voix et l'image aussi, ou en direct (pair-à-pair) pour un appel à deux entre contacts.
 */
public final class Calls {
    public enum State { NONE, OUTGOING, INCOMING, ACTIVE }

    /** Un participant : state = ringing / active / held. */
    public record Member(Online.Person person, String state, int slot) {}

    /** Un appel (une « salle » du relais) vu de chez nous. */
    public static final class Call {
        public String id = "";
        public boolean video;
        public String key = "";
        public String me = "active";
        public int mySlot;
        public List<Member> members = new ArrayList<>();
        public boolean outgoing;
        public long createdAt = System.currentTimeMillis(), connectedAt, ringStart = System.currentTimeMillis();
        public boolean dndHandled;
        /** Refusé par « Ne pas déranger » : jamais montré (ni écran d'appel, ni notification, ni sonnerie). */
        public boolean silenced;

        /** Les autres participants. */
        public List<Member> others() {
            List<Member> l = new ArrayList<>();
            for (Member m : members) if (m.slot != mySlot) l.add(m);
            return l;
        }

        public boolean connected() {
            for (Member m : others()) if (m.state.equals("active") || m.state.equals("held")) return true;
            return false;
        }

        public boolean group() { return others().size() > 1; }

        /** Le participant principal (celui qui appelle, ou le premier connecté). */
        public Online.Person main() {
            List<Member> o = others();
            for (Member m : o) if (!m.state.equals("ringing")) return m.person;
            return o.isEmpty() ? null : o.get(0).person;
        }

        public String title() {
            List<Member> o = others();
            if (o.isEmpty()) return "";
            Online on = Online.get();
            if (o.size() == 1) return on.displayName(o.get(0).person.number());
            if (o.size() == 2) return tr("%s et %s", on.displayName(o.get(0).person.number()), on.displayName(o.get(1).person.number()));
            return tr("%s et %d autres", on.displayName(o.get(0).person.number()), o.size() - 1);
        }
    }

    private static final Calls INSTANCE = new Calls();
    // Ancien format (JPEG image par image), pour parler aux versions ≤ 0.12 : image légère.
    private static final int VIDEO_HEIGHT = 288, VIDEO_HEIGHT_DIRECT = 432, VIDEO_HEIGHT_GROUP = 216;
    private static final long VIDEO_INTERVAL = 140, VIDEO_INTERVAL_DIRECT = 66, VIDEO_INTERVAL_GROUP = 200;
    private static final float QUALITY = 0.55f, QUALITY_DIRECT = 0.72f;
    /**
     * H.264 : paliers de qualité {hauteur, intervalle ms, QP}. On descend d'un palier quand la connexion ou le
     * processeur ne suivent pas (la voix reste prioritaire), on remonte quand tout va bien.
     */
    private static final int[][] LEVELS = {
            {640, 66, 26}, {640, 80, 29}, {560, 90, 30}, {480, 100, 31}, {400, 125, 33}, {320, 160, 35}, {256, 200, 37}};
    private static final int LEVEL_RELAY = 1, LEVEL_GROUP = 4;
    private static final long RING_TIMEOUT = 40_000;
    public static final int VOICEMAIL_MAX = 30;

    private final Map<String, Call> calls = new LinkedHashMap<>();
    /** Appel lancé, en attente de la réponse du relais. */
    private Call pending;
    private boolean cameraOn = true;
    private boolean speaker = true;
    private final Map<Integer, Boolean> camOff = new ConcurrentHashMap<>();
    private final VoiceIO voice = new VoiceIO();
    private final Map<Integer, BufferedImage> remoteFrames = new ConcurrentHashMap<>();
    private volatile BufferedImage localFrame;
    private long lastVideoSent;
    private volatile boolean encoding;
    // H.264
    private VideoCodec.Encoder encoder = new VideoCodec.Encoder();
    private final Map<Integer, VideoCodec.Decoder> decoders = new ConcurrentHashMap<>();
    /** Participants (par emplacement) qui savent lire le H.264. */
    private final Set<Integer> h264Peers = ConcurrentHashMap.newKeySet();
    private final Set<Integer> opusPeers = ConcurrentHashMap.newKeySet();
    private volatile boolean opusAll;
    private final Map<Integer, Long> lastKeyRequest = new ConcurrentHashMap<>();
    private long lastHello;
    private volatile int level = LEVEL_RELAY, bad, cpuSlow;
    private long levelCheck, lastBad, lastCpuSlow;
    /** Processeur chargé : on espace les images (la résolution, elle, ne bouge pas pour si peu). */
    private volatile double intervalScale = 1;
    private int badWindows;
    /** Décodage des images reçues, hors du fil réseau (le son n'attend jamais la vidéo) et hors du rendu. */
    private final java.util.concurrent.ExecutorService videoRx = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mcphone-video-rx");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private final java.util.concurrent.atomic.AtomicInteger rxBacklog = new java.util.concurrent.atomic.AtomicInteger();
    private String endReason;
    private long endAt;
    private String endName;
    private long lastRing;
    private volatile DirectLink direct;
    private String directCall = "";
    private volatile int soloSlot = -1;

    // Messagerie vocale
    /** Numéro à qui laisser un message (proposé quelques secondes après un appel sans réponse). */
    private String vmTarget;
    private String missReason;
    private volatile boolean recording;
    private long recordStart;
    private final ByteArrayOutputStream recorded = new ByteArrayOutputStream();
    public final List<Voicemail> voicemails = new ArrayList<>();
    public record Voicemail(long id, long ts, int secs, Online.Person peer) {}
    private final VoicemailPlayer player = new VoicemailPlayer();

    private Calls() {
        PhoneNet.setBinaryHandler(this::onBinary);
        PhoneNet.urgent = () -> !calls.isEmpty();
    }

    /** Coupure du relais pendant un appel : depuis quand (0 = connecté), et attente de l'état après reconnexion. */
    private long offlineSince, resyncUntil, lastStateAt;
    private static final long RECONNECT_GRACE = 22_000;

    /** Le relais est-il en train de se reconnecter pendant l'appel ? (affiché « Reconnexion… ») */
    public boolean reconnecting() { return offlineSince > 0; }

    public static Calls get() { return INSTANCE; }

    // ---- Lecture --------------------------------------------------------------------------------

    public Call current() {
        if (pending != null) return pending;
        for (Call c : calls.values()) if (c.me.equals("active")) return c;
        return null;
    }

    public Call held() {
        for (Call c : calls.values()) if (c.me.equals("held")) return c;
        return null;
    }

    public Call incoming() {
        for (Call c : calls.values()) if (c.me.equals("ringing") && !c.silenced) return c;
        return null;
    }

    /** Double appel : ça sonne alors qu'on est déjà en ligne (ou qu'un appel est en attente). */
    public Call waiting() { return (current() != null || held() != null) ? incoming() : null; }

    public State state() {
        Call c = current();
        if (c != null) return c.connected() ? State.ACTIVE : State.OUTGOING;
        if (incoming() != null) return State.INCOMING;
        if (held() != null) return State.ACTIVE; // seul l'appel en attente reste : on l'affiche
        return State.NONE;
    }

    public boolean active() { return state() != State.NONE || recording; }

    /** L'appel affiché : en cours, sinon entrant, sinon en attente. */
    public Call shown() {
        Call c = current();
        if (c != null) return c;
        c = incoming();
        return c != null ? c : held();
    }

    public Online.Person peer() { Call c = shown(); return c == null ? null : c.main(); }

    public boolean video() { Call c = shown(); return c != null && c.video; }

    public boolean cameraOn() { return cameraOn; }

    public boolean speaker() { return speaker; }

    public void toggleSpeaker() { speaker = !speaker; voice.setGain(speaker ? 1f : 0.45f); }

    public boolean peerCameraOn() { return camOff.isEmpty() || camOff.values().stream().anyMatch(v -> !v); }

    public boolean cameraOn(int slot) { return !camOff.getOrDefault(slot, false); }

    public BufferedImage remoteFrame() {
        for (BufferedImage i : remoteFrames.values()) return i;
        return null;
    }

    public Map<Integer, BufferedImage> remoteFrames() { return remoteFrames; }

    public BufferedImage localFrame() { return localFrame; }

    public VoiceIO voice() { return voice; }

    /** Change de micro pendant un appel : la capture redémarre au prochain tick sur le nouveau micro. */
    public void restartMic() { if (voice.running() && !recording) voice.stop(); }

    /** L'appel passe-t-il en direct (pair-à-pair) plutôt que par le relais ? */
    public boolean direct() { DirectLink d = direct; return d != null && d.up(); }

    public long seconds() {
        Call c = current();
        if (c == null) c = held();
        return c != null && c.connectedAt > 0 ? (System.currentTimeMillis() - c.connectedAt) / 1000 : 0;
    }

    /** Raison de fin du dernier appel (affichée quelques secondes, plus longtemps si on peut laisser un message). */
    public String endReason() {
        long keep = vmTarget != null ? 9000 : 3500;
        return endReason != null && System.currentTimeMillis() - endAt < keep && state() == State.NONE ? endReason : null;
    }

    public String endName() { return endName; }

    public String voicemailTarget() { return endReason() != null ? vmTarget : null; }

    public boolean recording() { return recording; }

    /** Statistiques de lecture du son (tests / diagnostic) : lues, trous, masquées, jetées. */
    public int[] voiceStats() {
        return new int[]{voice.statPlayed.get(), voice.statGaps.get(), voice.statConcealed.get(), voice.statDropped.get()};
    }

    public void resetVoiceStats() {
        voice.statPlayed.set(0); voice.statGaps.set(0); voice.statConcealed.set(0); voice.statDropped.set(0);
    }

    public int recordSeconds() { return recording ? (int) ((System.currentTimeMillis() - recordStart) / 1000) : 0; }

    public VoicemailPlayer player() { return player; }

    // ---- Actions ------------------------------------------------------------------------------------

    public void call(String number, boolean withVideo) {
        if (!PhoneNet.online()) { Online.get().error(N_("Hors ligne : impossible d'appeler")); return; }
        if (recording) cancelVoicemail();
        vmTarget = null;
        Call p = new Call();
        p.video = withVideo;
        p.outgoing = true;
        p.mySlot = 0;
        Online.Person who = Online.get().people.getOrDefault(number, new Online.Person("", Online.get().displayName(number), number, false));
        p.members.add(new Member(Online.get().me, "active", 0));
        p.members.add(new Member(who, "ringing", 1));
        pending = p;
        cameraOn = true;
        lastRing = 0;
        PhoneNet.send(Map.of("t", "call", "to", number, "video", withVideo));
    }

    /** Répond ; s'il y a déjà un appel, il est mis en attente. */
    public void answer() { answer("hold"); }

    public void answerEnd() { answer("end"); }

    private void answer(String mode) {
        Call c = incoming();
        if (c == null) return;
        if (c.video) cameraOn = true;
        PhoneNet.send(Map.of("t", "answer", "id", c.id, "mode", mode));
    }

    /** Raccroche l'appel affiché (ou refuse l'appel entrant). */
    public void hangup() {
        if (pending != null) {
            Call p = pending;
            pending = null;
            PhoneNet.send(Map.of("t", "hangup"));
            log(p, false);
            showEnd(N_("Appel terminé"), p.title());
            return;
        }
        Call c = current();
        if (c == null) c = incoming();
        if (c == null) c = held();
        if (c != null) PhoneNet.send(Map.of("t", "hangup", "id", c.id));
    }

    /** Refuse le double appel (l'appel en cours continue). */
    public void decline() {
        Call c = incoming();
        if (c != null) PhoneNet.send(Map.of("t", "hangup", "id", c.id));
    }

    public void swap() { PhoneNet.send(Map.of("t", "swap")); }

    public void merge() { PhoneNet.send(Map.of("t", "merge")); }

    /** Ajoute quelqu'un à l'appel en cours. */
    public void add(String number) { PhoneNet.send(Map.of("t", "add", "to", number)); }

    public void toggleCamera() {
        cameraOn = !cameraOn;
        PhoneNet.send(Map.of("t", "call_video", "on", cameraOn));
    }

    // ---- Messagerie vocale ----------------------------------------------------------------------------

    public void startVoicemail() {
        if (vmTarget == null || recording || state() != State.NONE) return;
        recording = true;
        recordStart = System.currentTimeMillis();
        synchronized (recorded) { recorded.reset(); }
        voice.record(frame -> { synchronized (recorded) { recorded.write(frame, 1, frame.length - 1); } });
    }

    public void sendVoicemail() {
        if (!recording) return;
        voice.stop();
        recording = false;
        byte[] data;
        synchronized (recorded) { data = recorded.toByteArray(); }
        int secs = Math.max(1, data.length / VoiceIO.RATE_LOW);
        if (data.length >= VoiceIO.FRAME_LOW * 5 && vmTarget != null) {
            PhoneNet.send(Map.of("t", "voicemail", "to", vmTarget, "secs", secs, "data", Base64.getEncoder().encodeToString(data)));
        }
        vmTarget = null;
        endReason = null;
    }

    public void cancelVoicemail() {
        if (recording) voice.stop();
        recording = false;
        vmTarget = null;
        endReason = null;
    }

    public void dismissEnd() { vmTarget = null; endReason = null; }

    public void playVoicemail(Voicemail v) {
        if (player.playing(v.id())) { player.stop(); return; }
        player.request(v.id());
        PhoneNet.send(Map.of("t", "vm_get", "id", v.id()));
    }

    public void deleteVoicemail(Voicemail v) {
        player.stop();
        PhoneNet.send(Map.of("t", "vm_del", "id", v.id()));
    }

    // ---- Messages du relais -------------------------------------------------------------------------

    void handle(String t, JsonObject m) {
        switch (t) {
            case "call_state" -> onState(m);
            case "call_end" -> {
                String id = Online.str(m, "id");
                Call c = id.isEmpty() ? pending : calls.remove(id);
                if (c == null) return;
                if (c == pending) pending = null;
                boolean wasRinging = c.me.equals("ringing");
                log(c, wasRinging);
                String reason = Online.str(m, "reason");
                if (m.has("vm")) vmTarget = Online.str(m, "vm");
                else if (missReason != null && c.outgoing && !c.connected()) reason = missReason;
                else vmTarget = null;
                missReason = null;
                if (state() == State.NONE && !c.silenced) showEnd(reason, c.title());
                if (wasRinging && !"Appel refusé".equals(reason)) {
                    PhoneOS.get().badge("phone", 1);
                    PhoneOS.get().notify("phone", c.title(), tr("Appel manqué"));
                }
                afterChange();
            }
            case "call_missed" -> {
                Online.Person p = Online.get().person(m.getAsJsonObject("peer"));
                Call c = current();
                // Dans un appel déjà lancé à plusieurs, un invité qui ne répond pas : simple message.
                if (c != null && c.connected()) Online.get().error(Online.str(m, "reason"));
                else if (c != null && !c.group()) { missReason = Online.str(m, "reason"); vmTarget = p.number(); }
            }
            case "call_moved" -> {
                calls.remove(Online.str(m, "from"));
                afterChange();
            }
            case "call_video" -> camOff.put(m.get("slot").getAsInt(), !m.get("on").getAsBoolean());
            case "p2p" -> {
                DirectLink d = direct;
                Call c = current();
                if (d == null || c == null || !c.id.equals(Online.str(m, "id")) || !m.has("cands")) return;
                List<String> cands = new ArrayList<>();
                for (JsonElement e : m.getAsJsonArray("cands")) cands.add(e.getAsString());
                d.addRemote(cands);
            }
            case "voicemails" -> {
                voicemails.clear();
                for (JsonElement e : m.getAsJsonArray("list")) voicemails.add(vm(e.getAsJsonObject()));
            }
            case "voicemail" -> {
                Voicemail v = vm(m.getAsJsonObject("vm"));
                voicemails.add(0, v);
                PhoneOS.get().badge("phone", 1);
                PhoneOS.get().notify("phone", Online.get().displayName(v.peer().number()), tr("Nouveau message vocal (%d s)", v.secs()));
            }
            case "vm_sent" -> PhoneOS.get().notify("phone", tr("Message vocal envoyé"),
                    tr("À %s", Online.get().displayName(Online.get().person(m.getAsJsonObject("peer")).number())));
            case "vm_data" -> {
                try {
                    player.play(m.get("id").getAsLong(), Base64.getDecoder().decode(Online.str(m, "data")));
                } catch (Exception ignored) { }
            }
            default -> { }
        }
    }

    private Voicemail vm(JsonObject o) {
        return new Voicemail(o.get("id").getAsLong(), o.get("ts").getAsLong(), o.get("secs").getAsInt(), Online.get().person(o.getAsJsonObject("peer")));
    }

    private void lostConnection() {
        offlineSince = 0;
        resyncUntil = 0;
        calls.clear();
        pending = null;
        afterChange();
        showEnd(N_("Connexion perdue"), endName);
    }

    private void onState(JsonObject m) {
        resyncUntil = 0;
        lastStateAt = System.currentTimeMillis();
        String id = Online.str(m, "id");
        Call c = calls.get(id);
        boolean isNew = c == null;
        if (c == null) {
            c = new Call();
            c.id = id;
            // Notre appel en attente de réponse du relais.
            if (pending != null && "active".equals(Online.str(m, "me"))) { c.outgoing = true; c.createdAt = pending.createdAt; pending = null; }
            calls.put(id, c);
        }
        String before = c.me;
        boolean wasConnected = c.connected();
        c.video = m.get("video").getAsBoolean();
        c.key = Online.str(m, "key");
        c.me = Online.str(m, "me");
        c.mySlot = m.get("slot").getAsInt();
        c.members.clear();
        for (JsonElement e : m.getAsJsonArray("members")) {
            JsonObject o = e.getAsJsonObject();
            c.members.add(new Member(Online.get().person(o), Online.str(o, "state"), o.get("slot").getAsInt()));
        }
        if (c.connected() && !wasConnected && c.connectedAt == 0) c.connectedAt = System.currentTimeMillis();
        if (c.me.equals("ringing")) {
            if (isNew) onRing(c);
            else if (c.silenced) refuseDnd(c); // le refus s'est perdu (coupure du relais) : on le renvoie
        }
        if (c.silenced) return; // l'écran (fin d'un autre appel, app ouverte…) ne doit pas bouger
        if (!before.equals(c.me) && c.me.equals("active") && c.video) cameraOn = true;
        endReason = null;
        afterChange();
    }

    private void onRing(Call c) {
        c.ringStart = System.currentTimeMillis();
        lastRing = 0;
        Online.Person who = c.main();
        String num = who == null ? "" : who.number();
        // Ne pas déranger : refus automatique (sauf favoris), l'appelant peut laisser un message.
        if (PhoneData.get().settings.dnd && !PhoneData.get().favorites.contains(num)) {
            c.dndHandled = c.silenced = true;
            refuseDnd(c);
            return;
        }
        // Le téléphone ne sort jamais tout seul : PhoneOverlay montre la notification d'appel tant que ça sonne.
        // Double appel : l'île montre déjà l'appel en cours, on prévient avec une notification classique.
        boolean waiting = current() != null || held() != null;
        if (waiting) PhoneHud.notify(c.video ? "facetime" : "phone", c.title(),
                tr("%s : sors ton téléphone (%s)", tr("Double appel"), fr.zeffut.mcphone.client.PhoneKeys.TOGGLE_PHONE.getTranslatedKeyMessage().getString()));
    }

    private static void refuseDnd(Call c) { PhoneNet.send(Map.of("t", "hangup", "id", c.id, "why", "dnd")); }

    /** Démarre / arrête le micro, la liaison directe et l'image selon l'appel en cours. */
    private void afterChange() {
        Call c = current();
        boolean talking = c != null && !c.id.isEmpty() && c.connected();
        if (talking && !voice.running()) voice.start(this::sendMedia, this::direct, this::opusOk);
        else if (!talking && voice.running() && !recording) voice.stop();
        // Direct seulement à deux.
        boolean wantDirect = talking && !c.group() && c.others().get(0).state().equals("active");
        if (!wantDirect || !c.id.equals(directCall)) closeDirect();
        if (wantDirect && direct == null) openDirect(c);
        soloSlot = talking && !c.group() ? c.others().get(0).slot() : -1;
        if (!talking) {
            remoteFrames.clear(); camOff.clear(); localFrame = null;
            decoders.clear(); h264Peers.clear(); opusPeers.clear(); lastKeyRequest.clear(); lastHello = 0;
            encoder = new VideoCodec.Encoder();
            level = LEVEL_RELAY;
            intervalScale = 1;
            fr.zeffut.mcphone.client.VideoTextures.clearAll();
            if (fr.zeffut.mcphone.client.Selfie.inCall()) fr.zeffut.mcphone.client.Selfie.stop();
        } else {
            Set<Integer> slots = new HashSet<>();
            for (Member mb : c.others()) slots.add(mb.slot());
            remoteFrames.keySet().retainAll(slots);
            camOff.keySet().retainAll(slots);
            decoders.keySet().retainAll(slots);
            h264Peers.retainAll(slots);
            opusPeers.retainAll(slots);
        }
    }

    private void showEnd(String reason, String name) {
        endReason = reason == null || reason.isEmpty() ? N_("Appel terminé") : reason;
        endName = name;
        endAt = System.currentTimeMillis();
    }

    private void log(Call c, boolean missed) {
        Online.Person p = c.main();
        if (p == null || c.dndHandled && !missed) return;
        PhoneData.CallLog log = new PhoneData.CallLog();
        log.number = p.number();
        log.outgoing = c.outgoing;
        log.video = c.video;
        log.missed = missed;
        log.ts = System.currentTimeMillis();
        log.seconds = c.connectedAt > 0 ? (int) ((System.currentTimeMillis() - c.connectedAt) / 1000) : 0;
        log.group = c.others().size() > 1 ? c.others().size() : 0;
        PhoneData.get().calls.add(0, log);
        while (PhoneData.get().calls.size() > 100) PhoneData.get().calls.remove(PhoneData.get().calls.size() - 1);
        PhoneData.save();
    }

    // ---- Tick / image -------------------------------------------------------------------------------

    /** Tick client : sonneries, délais, envoi de l'image en FaceTime. */
    public void tick() {
        long now = System.currentTimeMillis();
        Call in = incoming();
        Call cur = current();
        if (in != null && !in.dndHandled) {
            if (cur != null || held() != null) {
                if (now - lastRing > 3000) { lastRing = now; PhoneOS.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1.6f, 0.35f); }
            } else if (now - lastRing > fr.zeffut.mcphone.client.Tones.ringtone().length()) { lastRing = now; ring(); }
            if (now - in.ringStart > RING_TIMEOUT) { in.dndHandled = true; PhoneNet.send(Map.of("t", "hangup", "id", in.id, "why", "timeout")); }
        } else if (cur != null && !cur.connected() && now - lastRing > 3000) {
            lastRing = now;
            PhoneOS.playSound(SoundEvents.NOTE_BLOCK_BELL.value(), 0.8f, 0.25f);
        }
        if (cur != null && !cur.connected() && now - cur.createdAt > RING_TIMEOUT + 8000) hangup(); // pas de réponse
        // Coupure du relais : l'appel est gardé (le son continue s'il passe en direct) pendant la reconnexion.
        if (!PhoneNet.online() && (!calls.isEmpty() || pending != null)) {
            if (offlineSince == 0) offlineSince = now;
            if (pending != null || now - offlineSince > RECONNECT_GRACE) lostConnection();
        } else if (offlineSince > 0) {
            // Le relais doit nous renvoyer l'état de l'appel (sinon il s'est terminé entre-temps). Il a pu arriver
            // avant ce tick : dans ce cas, rien à attendre.
            if (lastStateAt < offlineSince) resyncUntil = now + 6000;
            offlineSince = 0;
        }
        if (resyncUntil > 0 && now > resyncUntil) { resyncUntil = 0; if (!calls.isEmpty()) lostConnection(); }
        if (recording && now - recordStart > VOICEMAIL_MAX * 1000L) sendVoicemail();
        if (cur != null && cur.connected()) {
            // « Je sais lire le H.264 et l'Opus » : régulièrement (aussi en appel audio), pour ceux qui arrivent.
            // Plus souvent au début pour passer vite en Opus.
            long helloEvery = cur.connectedAt > 0 && now - cur.connectedAt < 6000 ? 500 : 2000;
            if (now - lastHello > helloEvery) { lastHello = now; sendMedia(withType((byte) 2, VideoCodec.HELLO)); }
            if (cur.video) adapt(cur, now);
        }
        opusAll = computeOpus();
        if (cur != null && cur.connected() && cur.video && cameraOn) {
            int h = useH264(cur) ? LEVELS[level][0] : direct() ? VIDEO_HEIGHT_DIRECT : cur.group() ? VIDEO_HEIGHT_GROUP : VIDEO_HEIGHT;
            FrameGrabber.wantStream(h, this::onLocalFrame);
        }
    }

    private void ring() {
        fr.zeffut.mcphone.client.Tones.play(fr.zeffut.mcphone.client.Tones.ringtone(), 1f); // sonnerie choisie dans Réglages
    }

    private void onLocalFrame(BufferedImage img) {
        if (img == null) return;
        localFrame = img;
        long now = System.currentTimeMillis();
        Call c = current();
        if (c == null || !c.connected()) return;
        boolean dir = direct(), group = c.group();
        if (useH264(c)) { sendH264(img, now, dir); return; }
        long interval = dir ? VIDEO_INTERVAL_DIRECT : group ? VIDEO_INTERVAL_GROUP : VIDEO_INTERVAL;
        if (encoding || now - lastVideoSent < interval) return;
        lastVideoSent = now;
        encoding = true;
        int maxH = group ? VIDEO_HEIGHT_GROUP : VIDEO_HEIGHT;
        Thread t = new Thread(() -> {
            try {
                BufferedImage src = img;
                if (!dir && img.getHeight() > maxH) src = scale(img, maxH);
                byte[] jpg = jpeg(src, dir ? QUALITY_DIRECT : QUALITY);
                byte[] frame = new byte[jpg.length + 1];
                frame[0] = 2;
                System.arraycopy(jpg, 0, frame, 1, jpg.length);
                sendVideo(frame);
            } catch (Exception ignored) {
            } finally {
                encoding = false;
            }
        }, "mcphone-video");
        t.setDaemon(true);
        t.start();
    }

    // ---- H.264 ----------------------------------------------------------------------------------------

    /** Images H.264 décodées depuis le début (tests). */
    public static final java.util.concurrent.atomic.AtomicInteger H264_DECODED = new java.util.concurrent.atomic.AtomicInteger();

    /** L'appel en cours utilise-t-il le H.264 ? */
    /** Tous les autres participants savent lire l'Opus (voix). */
    private boolean opusOk() { return opusAll; }

    private boolean computeOpus() {
        Call c = current();
        if (c == null || !c.connected()) return false;
        for (Member m : c.others()) if (m.state().equals("active") && !opusPeers.contains(m.slot())) return false;
        return true;
    }

    public boolean opus() { return opusAll; }

    public boolean h264() { Call c = current(); return c != null && useH264(c); }

    public int videoLevel() { return level; }

    /** Tous les autres participants savent-ils lire le H.264 ? (sinon : JPEG, comme avant) */
    private boolean useH264(Call c) {
        List<Member> o = c.others();
        if (o.isEmpty()) return false;
        for (Member m : o) if (!h264Peers.contains(m.slot())) return false;
        return true;
    }

    private void sendH264(BufferedImage img, long now, boolean dir) {
        int[] lv = LEVELS[level];
        if (encoding || now - lastVideoSent < lv[1] * intervalScale) return;
        // Connexion saturée : la précédente image n'est pas encore partie. On saute celle-ci (la voix passe).
        if (!dir && PhoneNet.videoBusy()) { bad++; return; }
        lastVideoSent = now;
        encoding = true;
        int height = lv[0], qp = lv[2], interval = lv[1];
        Thread t = new Thread(() -> {
            try {
                long t0 = System.nanoTime();
                encoder.setQp(qp);
                byte[] frame = encoder.encode(img, height);
                if ((System.nanoTime() - t0) / 1_000_000 > interval * 0.7) cpuSlow++; // le processeur ne suit pas
                if (!sendVideo(withType((byte) 2, frame))) { bad++; encoder.requestKey(); }
            } catch (Throwable e) {
                fr.zeffut.mcphone.PhoneMod.LOG.debug("Encodage vidéo : {}", e.toString());
            } finally {
                encoding = false;
            }
        }, "mcphone-video");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    /**
     * Ajuste la qualité toutes les 2 s. Réseau saturé (2 fenêtres de suite) : résolution / compression d'un cran.
     * Processeur chargé : on espace seulement les images. On remonte lentement (10 s sans souci).
     */
    private void adapt(Call c, long now) {
        if (now - levelCheck < 2000) return;
        levelCheck = now;
        int min = c.group() ? LEVEL_GROUP : direct() ? 0 : LEVEL_RELAY;
        int b = bad, slow = cpuSlow;
        bad = 0;
        cpuSlow = 0;
        badWindows = b >= 3 ? badWindows + 1 : 0;
        if (badWindows >= 2) { level = Math.min(LEVELS.length - 1, Math.max(level, min) + 1); lastBad = now; badWindows = 0; }
        else if (b == 0 && now - lastBad > 10_000 && level > min) { level--; lastBad = now - 5000; }
        if (level < min) level = min;
        if (slow >= 3) { intervalScale = Math.min(2.0, intervalScale * 1.2); lastCpuSlow = now; }
        else if (slow == 0 && now - lastCpuSlow > 6000) intervalScale = Math.max(1.0, intervalScale / 1.1);
    }

    private static byte[] withType(byte type, byte[] payload) {
        byte[] f = new byte[payload.length + 1];
        f[0] = type;
        System.arraycopy(payload, 0, f, 1, payload.length);
        return f;
    }

    /** Image vidéo : direct si possible, sinon relais (une seule à la fois en attente, la voix passe d'abord). */
    private boolean sendVideo(byte[] frame) {
        DirectLink d = direct;
        if (d != null && d.up() && d.send(frame[0], Arrays.copyOfRange(frame, 1, frame.length))) return true;
        if (frame.length > 64_000) return false;
        return PhoneNet.sendVideo(ByteBuffer.wrap(frame));
    }

    private void onVideo(int slot, byte[] bytes) {
        if (VideoCodec.isHello(bytes)) { h264Peers.add(slot); if (VideoCodec.helloVersion(bytes) >= 2) opusPeers.add(slot); return; }
        if (VideoCodec.isKeyRequest(bytes)) { encoder.requestKey(); bad++; return; }
        // Trop de retard au décodage : on lâche, et on redemande une image complète.
        if (rxBacklog.get() > 8) { decoders.remove(slot); requestKey(slot); return; }
        rxBacklog.incrementAndGet();
        videoRx.execute(() -> {
            try {
                BufferedImage img;
                if (VideoCodec.isH264(bytes)) {
                    VideoCodec.Decoder dec = decoders.computeIfAbsent(slot, k -> new VideoCodec.Decoder());
                    img = dec.decode(bytes);
                    if (img == null && dec.needKey()) requestKey(slot);
                    if (img != null) H264_DECODED.incrementAndGet();
                } else img = ImageIO.read(new ByteArrayInputStream(bytes)); // ancienne version : JPEG
                if (img != null && voice.running()) {
                    remoteFrames.put(slot, img);
                    fr.zeffut.mcphone.client.VideoTextures.submit(slot, img);
                }
            } catch (Exception ignored) {
            } finally {
                rxBacklog.decrementAndGet();
            }
        });
    }

    private void requestKey(int slot) {
        long now = System.currentTimeMillis();
        Long last = lastKeyRequest.get(slot);
        if (last != null && now - last < 500) return;
        lastKeyRequest.put(slot, now);
        sendMedia(withType((byte) 2, VideoCodec.KEY_REQUEST));
    }

    // ---- Transport : direct si possible, sinon relais -------------------------------------------------

    /** Trame [type][données] : par la liaison directe si elle est active, sinon par le relais. */
    private void sendMedia(byte[] frame) {
        DirectLink d = direct;
        if (d != null && d.up() && d.send(frame[0], Arrays.copyOfRange(frame, 1, frame.length))) {
            // Liaison directe qui faiblit : la voix part aussi par le relais (doublons ignorés grâce aux numéros
            // de séquence Opus), pour ne rien perdre pendant la bascule.
            if (!(frame[0] == 1 && opusAll && d.shaky())) return;
        }
        if (frame.length > 64_000) return; // trop gros pour le relais
        PhoneNet.sendBinary(ByteBuffer.wrap(frame));
    }

    private void openDirect(Call c) {
        closeDirect();
        if (c.key == null || c.key.length() != 32 || !PhoneData.get().settings.directCalls) return;
        Online.Person peer = c.main();
        // Seulement avec un contact : l'autre voit ton adresse IP.
        if (peer == null || !(Online.get().isContact(peer.number()) || Online.get().isFriendUuid(peer.uuid()))) return;
        String callId = c.id;
        directCall = callId;
        direct = DirectLink.open(c.key, (type, data) -> onMedia(type, soloSlot, data), cands -> Minecraft.getInstance().execute(() -> {
            Call now = current();
            if (now != null && callId.equals(now.id)) PhoneNet.send(Map.of("t", "p2p", "cands", cands));
        }));
    }

    private void closeDirect() {
        DirectLink d = direct;
        direct = null;
        directCall = "";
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
        byte type = data.get();
        if (type == fr.zeffut.mcphone.client.music.PcStream.FRAME) { fr.zeffut.mcphone.client.music.PcStream.onFrame(data); return; }
        if (type == 3 || type == 4) {
            if (!data.hasRemaining()) return;
            int slot = data.get() & 0xFF;
            onMedia((byte) (type - 2), slot, data);
        } else onMedia(type, soloSlot, data);
    }

    // Tests : réseau dégradé simulé à la réception (MCPHONE_CHAOS="perte%,gigue_ms").
    private static final double[] CHAOS = chaos();
    private static final java.util.concurrent.ScheduledExecutorService CHAOS_DELAY = CHAOS == null ? null
            : java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "mcphone-chaos"); t.setDaemon(true); return t; });

    private static double[] chaos() {
        String c = System.getenv("MCPHONE_CHAOS");
        if (c == null || c.isBlank()) return null;
        String[] p = c.split(",");
        return new double[]{Double.parseDouble(p[0]) / 100.0, p.length > 1 ? Double.parseDouble(p[1]) : 0};
    }

    private void onMedia(byte type, int slot, ByteBuffer data) {
        if (CHAOS != null) {
            java.util.concurrent.ThreadLocalRandom r = java.util.concurrent.ThreadLocalRandom.current();
            if (r.nextDouble() < CHAOS[0]) return;
            ByteBuffer copy = ByteBuffer.allocate(data.remaining()).put(data.duplicate());
            copy.flip();
            CHAOS_DELAY.schedule(() -> onMediaNow(type, slot, copy), (long) (r.nextDouble() * CHAOS[1]), java.util.concurrent.TimeUnit.MILLISECONDS);
            return;
        }
        onMediaNow(type, slot, data);
    }

    private void onMediaNow(byte type, int slot, ByteBuffer data) {
        if (!voice.running()) return;
        if (type == 1) voice.play(slot, data);
        else if (type == 2) {
            byte[] bytes = new byte[data.remaining()];
            data.get(bytes);
            if (bytes.length > 0) onVideo(slot, bytes);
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
