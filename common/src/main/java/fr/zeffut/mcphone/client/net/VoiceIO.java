package fr.zeffut.mcphone.client.net;

import fr.zeffut.mcphone.PhoneMod;
import io.github.jaredmdobson.concentus.OpusApplication;
import io.github.jaredmdobson.concentus.OpusDecoder;
import io.github.jaredmdobson.concentus.OpusEncoder;
import io.github.jaredmdobson.concentus.OpusSignal;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.ALC11;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Micro (capture OpenAL) et haut-parleur (javax.sound) pour les appels.
 *
 * <p>Envoi : capture à 24 kHz mono, trames de 40 ms, filtre anti-souffle (passe-haut) et réglage automatique du
 * volume du micro. Si tous les autres participants le savent (annonce « hello » v2), la voix part en <b>Opus</b>
 * (le codec des visios modernes et de Simple Voice Chat : bien meilleure qualité, correction d'erreurs intégrée
 * qui reconstitue un paquet perdu à partir du suivant, masquage des pertes). Sinon, G.711 µ-law comme les
 * anciennes versions (24 kHz en direct, 16 kHz par le relais). Le silence n'est pas envoyé.
 *
 * <p>Réception : un tampon anti-gigue par participant, rangé par numéro de séquence (les paquets UDP peuvent
 * arriver dans le désordre ou en double quand on bascule entre direct et relais). Il s'agrandit quand le réseau
 * est irrégulier et rétrécit quand il est calme. La lecture est cadencée par l'horloge et la carte son est
 * maintenue à un niveau constant : un paquet en retard est masqué au moment où il aurait dû être joué au lieu de
 * créer un trou (c'était la cause du grésillement). Sortie à 48 kHz, la fréquence native de la plupart des cartes.
 */
public final class VoiceIO {
    public static final int RATE = 24000, RATE_LOW = 16000, RATE_OUT = 48000;
    public static final int FRAME = 960; // 40 ms à 24 kHz
    public static final int FRAME_LOW = 640; // 40 ms à 16 kHz (relais, anciennes versions)
    public static final int FRAME_OUT = 1920; // 40 ms à 48 kHz
    private static final AudioFormat FORMAT = new AudioFormat(RATE_OUT, 16, 1, true, false);
    private static final double GATE_OPEN = 0.006, GATE_HOLD = 0.0035;
    private static final int HANGOVER = 8; // 320 ms
    /** Marqueur des trames Opus : [type 1]['O'][séquence u16][paquet Opus]. Jamais 640 ou 960 octets (tailles µ-law). */
    static final byte OPUS = 'O';
    /** Plusieurs trames Opus dans un seul message (par le relais : deux fois moins de messages, donc de coût). */
    static final byte PACKED = 'P';
    private static final int OPUS_MAX = 500;
    /** Niveau maintenu dans la carte son (ms) : marge contre les pauses du jeu (ramasse-miettes). */
    private static final int LINE_LEAD_MS = 80;
    private static final int MIN_TARGET = 2, MAX_TARGET = 8;

    private volatile int generation;
    private volatile boolean running;
    private volatile boolean muted;
    private volatile float gain = 1f;
    private volatile float level; // niveau du micro, 0..1, pour l'animation
    private final Map<Integer, Peer> peers = new ConcurrentHashMap<>();
    private String micError;
    private static final AtomicInteger WAV_COUNT = new AtomicInteger();
    private static boolean warnedOdd;

    /** Paquet en attente de lecture : Opus (encore compressé) ou PCM 48 kHz (µ-law déjà décodé). */
    private record Pkt(byte[] opus, short[] pcm) { }

    /** Tampon anti-gigue et décodeur d'un participant. */
    private static final class Peer {
        final TreeMap<Integer, Pkt> buf = new TreeMap<>();
        OpusDecoder dec;
        boolean opusMode;
        int highest = -1; // plus haute séquence étendue reçue
        int next = -1; // prochaine séquence à jouer
        boolean starved = true;
        long firstWait;
        int target = MIN_TARGET;
        int minTarget = MIN_TARGET; // 3 quand les trames arrivent groupées par deux (relais)
        long lastPacked;
        long lastGrow;
        int missing; // trames masquées d'affilée
        int legacySeq;
        short legacyPrev; // dernier échantillon de la trame µ-law précédente (rééchantillonnage continu)
        short[] last;
        volatile float level;
        boolean fadeIn;

        int extend(int seq16) {
            if (highest < 0) return seq16;
            int diff = (short) (seq16 - (highest & 0xFFFF));
            return highest + diff;
        }
    }

    // Statistiques (tests et diagnostic)
    public final AtomicInteger statPlayed = new AtomicInteger();
    public final AtomicInteger statGaps = new AtomicInteger();
    public final AtomicInteger statConcealed = new AtomicInteger();
    public final AtomicInteger statDropped = new AtomicInteger();

    public boolean running() { return running; }

    /** Muet dans le téléphone, ou dans Simple Voice Chat s'il est installé. */
    /** Micro du téléphone coupé (indépendant de Simple Voice Chat : son mute ne coupe pas les appels). */
    public boolean muted() { return muted; }


    public void setMuted(boolean m) { muted = m; }

    public void setGain(float g) { gain = g; }

    public float level() { return level; }

    /** Niveau de la voix d'un participant (0..1), pour l'animer quand il parle. */
    public float level(int slot) { Peer p = peers.get(slot); return p == null ? 0 : p.level; }

    public String micError() { return micError; }

    /** Appel : micro (envoyé trame par trame) + haut-parleur. hd = liaison directe ; opus = tous savent lire l'Opus. */
    public void start(Consumer<byte[]> onFrame, BooleanSupplier hd, BooleanSupplier opus) {
        if (running) return;
        int gen = begin();
        thread(() -> captureLoop(gen, new Sender(onFrame, hd, opus), true), "mcphone-micro");
        thread(() -> playLoop(gen), "mcphone-hautparleur");
    }

    /** Message vocal : micro seul, tout est gardé (pas de coupure des silences), en µ-law 16 kHz. */
    public void record(Consumer<byte[]> onFrame) {
        if (running) stop();
        int gen = begin();
        thread(() -> captureLoop(gen, new Sender(onFrame, () -> false, () -> false), false), "mcphone-messagerie");
    }

    /** Message vocal (Messages) : PCM 24 kHz nettoyé, trame par trame (40 ms), rien n'est coupé. */
    public void capture(Consumer<short[]> onPcm) {
        if (running) stop();
        int gen = begin();
        thread(() -> captureLoop(gen, onPcm::accept, false), "mcphone-vocal");
    }

    private int begin() {
        running = true;
        peers.clear();
        return ++generation;
    }

    private static void thread(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
    }

    public void stop() {
        running = false;
        generation++;
        peers.clear();
        level = 0;
    }

    // ---- Réception ------------------------------------------------------------------------------------

    /** Trame audio reçue d'un participant (slot = son emplacement dans l'appel). */
    public void play(int slot, ByteBuffer data) {
        int n = data.remaining();
        if (n == 0) return;
        Peer p = peers.computeIfAbsent(slot, k -> new Peer());
        int pos = data.position();
        if (n >= 6 && n != FRAME && n != FRAME_LOW && data.get(pos) == PACKED) { unpack(slot, data, pos, n); return; }
        boolean opus = n >= 4 && n != FRAME && n != FRAME_LOW && data.get(pos) == OPUS;
        if (!opus && n != FRAME && n != FRAME_LOW) {
            if (!warnedOdd) { warnedOdd = true; PhoneMod.LOG.info("Trame audio inattendue ignorée ({} octets, premier {})", n, data.get(pos)); }
            return;
        }
        synchronized (p) {
            if (opus != p.opusMode) { // changement de format (l'autre vient d'apprendre que l'on sait lire l'Opus)
                p.opusMode = opus;
                p.buf.clear();
                p.highest = -1;
                p.next = -1;
                p.starved = true;
            }
            int seq;
            Pkt pkt;
            if (opus) {
                seq = p.extend(((data.get(pos + 1) & 0xFF) << 8) | (data.get(pos + 2) & 0xFF));
                byte[] b = new byte[n - 3];
                data.position(pos + 3);
                data.get(b);
                pkt = new Pkt(b, null);
            } else {
                seq = ++p.legacySeq;
                pkt = new Pkt(null, legacyToPcm(p, data, n));
            }
            if (p.next >= 0 && seq < p.next) {
                // Arrivé après son heure : signe de gigue → le tampon grandit (au plus une fois par seconde).
                if (seq >= p.next - 3) grow(p, System.currentTimeMillis());
                return;
            }
            if (p.buf.containsKey(seq)) return; // doublon (envoyé en direct et par le relais pendant une bascule)
            p.buf.put(seq, pkt);
            if (seq > p.highest) p.highest = seq;
            if (p.starved && p.buf.size() == 1) p.firstWait = System.currentTimeMillis();
            while (p.buf.size() > 40) p.buf.pollFirstEntry();
        }
    }

    /** Paquet groupé (relais) : [‘P’][séquence u16][nombre][taille u16 + Opus]… → trames Opus séparées. */
    private void unpack(int slot, ByteBuffer data, int pos, int n) {
        Peer peer = peers.computeIfAbsent(slot, k -> new Peer());
        synchronized (peer) {
            peer.lastPacked = System.currentTimeMillis();
            if (peer.minTarget < 3) { peer.minTarget = 3; peer.target = Math.max(peer.target, 3); }
        }
        int seq = ((data.get(pos + 1) & 0xFF) << 8) | (data.get(pos + 2) & 0xFF);
        int count = data.get(pos + 3) & 0xFF, off = pos + 4, end = pos + n;
        for (int i = 0; i < count && off + 2 <= end; i++) {
            int len = ((data.get(off) & 0xFF) << 8) | (data.get(off + 1) & 0xFF);
            off += 2;
            if (len <= 0 || off + len > end) return;
            ByteBuffer one = ByteBuffer.allocate(len + 3);
            int s = (seq + i) & 0xFFFF;
            one.put(OPUS).put((byte) (s >> 8)).put((byte) s);
            for (int k = 0; k < len; k++) one.put(data.get(off + k));
            one.flip();
            off += len;
            play(slot, one);
        }
    }

    private void grow(Peer p, long now) {
        statGaps.incrementAndGet();
        if (now - p.lastGrow > 1000 && p.target < MAX_TARGET) { p.target++; p.lastGrow = now; }
    }

    /** µ-law (16 ou 24 kHz) → PCM 48 kHz, sans à-coup entre deux trames. */
    private static short[] legacyToPcm(Peer p, ByteBuffer data, int n) {
        short[] in = new short[n + 1];
        in[0] = p.legacyPrev;
        for (int i = 0; i < n; i++) in[i + 1] = ulawDecode(data.get());
        p.legacyPrev = in[n];
        int factor = n == FRAME_LOW ? 3 : 2; // 16 → 48 kHz ou 24 → 48 kHz
        short[] out = new short[n * factor];
        for (int i = 0; i < out.length; i++) {
            // Interpolation entre l'échantillon précédent (y compris la fin de la trame d'avant) et le suivant.
            int a = i / factor, r = i % factor;
            out[i] = (short) ((in[a] * (factor - r) + in[a + 1] * r) / factor);
        }
        return out;
    }

    /** Prochaine trame de 40 ms (48 kHz) d'un participant, ou null s'il ne parle pas. Appelé au rythme de la lecture. */
    private short[] pull(Peer p, long now) {
        synchronized (p) {
            if (p.starved) {
                if (p.buf.isEmpty()) return null;
                // On attend d'avoir la réserve voulue (ou un délai raisonnable) avant de démarrer.
                if (p.buf.size() < p.target && now - p.firstWait < 40L * p.target) return null;
                p.starved = false;
                p.next = p.buf.firstKey();
                p.missing = 0;
                p.fadeIn = true;
            }
            // Retard accumulé (rafale après un blocage) : on saute des trames pour revenir à la réserve voulue.
            while (p.buf.size() > p.target + 3) {
                p.buf.pollFirstEntry();
                statDropped.incrementAndGet();
                p.next = p.buf.firstKey();
                if (p.dec != null) p.dec.resetState();
                p.fadeIn = true;
            }
            short[] pcm;
            Pkt k = p.buf.remove(p.next);
            if (k != null) {
                pcm = decode(p, k.opus, k.pcm, false);
                p.missing = 0;
                statPlayed.incrementAndGet();
                if (p.minTarget > MIN_TARGET && now - p.lastPacked > 3000) p.minTarget = MIN_TARGET; // repassé en direct
                if (p.target > p.minTarget && now - p.lastGrow > 15_000) { p.target--; p.lastGrow = now; }
            } else {
                // Trame absente. Les suivantes sont là : perte → on la reconstitue (correction d'erreurs Opus
                // depuis le paquet suivant, sinon masquage). Rien derrière : fin de phrase, ou retard.
                boolean later = !p.buf.isEmpty();
                if (!later && p.missing >= 2) {
                    p.starved = true;
                    p.level = 0;
                    p.last = null;
                    if (p.dec != null) p.dec.resetState();
                    return null;
                }
                Pkt nx = p.buf.get(p.next + 1);
                pcm = p.opusMode ? decode(p, nx != null ? nx.opus : null, null, nx != null) : conceal(p.last);
                if (pcm == null) { p.starved = true; p.level = 0; return null; }
                p.missing++;
                statConcealed.incrementAndGet();
                if (!later && p.missing >= 2) fade(pcm, false); // va s'arrêter : fondu de sortie
            }
            p.next++;
            if (p.fadeIn) { fade(pcm, true); p.fadeIn = false; }
            p.last = pcm;
            return pcm;
        }
    }

    private static short[] conceal(short[] last) {
        if (last == null) return null;
        short[] pcm = last.clone();
        for (int i = 0; i < pcm.length; i++) pcm[i] = (short) (pcm[i] / 2);
        return pcm;
    }

    private static short[] decode(Peer p, byte[] opus, short[] pcm, boolean fec) {
        if (pcm != null) return pcm;
        try {
            if (p.dec == null) p.dec = new OpusDecoder(RATE_OUT, 1);
            short[] out = new short[FRAME_OUT];
            int n = opus == null ? p.dec.decode(null, 0, 0, out, 0, FRAME_OUT, false)
                    : p.dec.decode(opus, 0, opus.length, out, 0, FRAME_OUT, fec);
            if (n < FRAME_OUT && n > 0) { short[] o = new short[FRAME_OUT]; System.arraycopy(out, 0, o, 0, n); out = o; }
            return out;
        } catch (Exception e) {
            p.dec = null;
            return new short[FRAME_OUT];
        }
    }

    /**
     * Mixe les voix de tous les participants. Cadencé par l'horloge : la carte son est gardée à un niveau constant
     * (LINE_LEAD_MS), et chaque trame est produite à son heure (masquée si son paquet n'est pas arrivé).
     */
    private void playLoop(int gen) {
        SourceDataLine line = null;
        String wavPath = System.getenv("MCPHONE_RX_WAV");
        java.io.ByteArrayOutputStream wav = wavPath != null ? new java.io.ByteArrayOutputStream() : null;
        try {
            try {
                line = fr.zeffut.mcphone.client.music.AudioOut.line(FORMAT);
                line.open(FORMAT, RATE_OUT / 1000 * 2 * 300); // 300 ms de tampon (on n'en remplit que LINE_LEAD_MS)
                line.start();
            } catch (Throwable e) {
                if (wav == null) throw e;
                line = null; // tests sans carte son : on cadence nous-mêmes et on enregistre
            }
            byte[] bytes = new byte[FRAME_OUT * 2];
            int[] mix = new int[FRAME_OUT];
            long clock = System.nanoTime();
            boolean wasPlaying = false;
            while (generation == gen) {
                if (line != null) {
                    int queuedMs = (line.getBufferSize() - line.available()) / (RATE_OUT / 1000 * 2);
                    if (wasPlaying && queuedMs > LINE_LEAD_MS - 40) { Thread.sleep(4); continue; }
                } else {
                    long d = clock - System.nanoTime();
                    if (d > 0) { Thread.sleep(d / 1_000_000, (int) (d % 1_000_000)); continue; }
                    clock += 40_000_000L;
                    if (System.nanoTime() - clock > 200_000_000L) clock = System.nanoTime(); // très en retard : on recale
                }
                boolean any = false;
                java.util.Arrays.fill(mix, 0);
                long now = System.currentTimeMillis();
                for (Peer p : peers.values()) {
                    short[] pcm = pull(p, now);
                    if (pcm == null) continue;
                    double sum = 0;
                    for (int i = 0, m = Math.min(FRAME_OUT, pcm.length); i < m; i++) { mix[i] += pcm[i]; sum += (double) pcm[i] * pcm[i]; }
                    p.level = (float) Math.min(1, Math.sqrt(sum / FRAME_OUT) / 32768.0 * 6);
                    any = true;
                }
                if (!any && (wav == null || wav.size() == 0)) {
                    // Personne ne parle : la carte son se vide doucement, on vérifie toutes les 10 ms.
                    wasPlaying = false;
                    if (line != null) Thread.sleep(10);
                    continue;
                }
                wasPlaying = any;
                float g = gain;
                for (int i = 0; i < FRAME_OUT; i++) {
                    int v = softClip(Math.round(mix[i] * g));
                    bytes[i * 2] = (byte) v;
                    bytes[i * 2 + 1] = (byte) (v >> 8);
                }
                if (wav != null) wav.write(bytes, 0, bytes.length);
                if (line != null && any) line.write(bytes, 0, bytes.length);
            }
        } catch (Throwable e) {
            PhoneMod.LOG.warn("Haut-parleur indisponible pour l'appel", e);
        } finally {
            if (line != null) { line.stop(); line.close(); }
            if (wav != null && wav.size() > 0) writeWav(wavPath.replace("{n}", String.valueOf(WAV_COUNT.incrementAndGet())), wav.toByteArray());
        }
    }

    /** Limiteur doux : au-delà de ~75 % on compresse au lieu d'écrêter (pas de craquement à plusieurs voix). */
    private static int softClip(int v) {
        int a = Math.abs(v);
        if (a <= 24000) return v;
        double over = (a - 24000) / 8767.0;
        int c = (int) (24000 + 8767 * Math.tanh(over));
        return v < 0 ? -c : c;
    }

    /** Fondu de 5 ms en entrée (in) ou en sortie d'une trame. */
    private static void fade(short[] pcm, boolean in) {
        int n = Math.min(pcm.length, RATE_OUT / 200);
        for (int i = 0; i < n; i++) {
            int idx = in ? i : pcm.length - 1 - i;
            pcm[idx] = (short) (pcm[idx] * i / n);
        }
    }

    private static void writeWav(String path, byte[] pcm) {
        try (var out = new java.io.DataOutputStream(new java.io.FileOutputStream(path))) {
            out.writeBytes("RIFF"); out.writeInt(Integer.reverseBytes(36 + pcm.length)); out.writeBytes("WAVEfmt ");
            out.writeInt(Integer.reverseBytes(16)); out.writeShort(Short.reverseBytes((short) 1)); out.writeShort(Short.reverseBytes((short) 1));
            out.writeInt(Integer.reverseBytes(RATE_OUT)); out.writeInt(Integer.reverseBytes(RATE_OUT * 2));
            out.writeShort(Short.reverseBytes((short) 2)); out.writeShort(Short.reverseBytes((short) 16));
            out.writeBytes("data"); out.writeInt(Integer.reverseBytes(pcm.length)); out.write(pcm);
        } catch (Exception e) {
            PhoneMod.LOG.warn("Enregistrement de test impossible", e);
        }
    }

    // ---- Envoi ----------------------------------------------------------------------------------------

    /** Encodeur de la voix pour un appel (Opus si possible, sinon µ-law). */
    /** Destination des trames du micro (PCM 24 kHz, 40 ms). */
    private interface Sink {
        void send(short[] pcm);
        default void flush() {}
    }

    private final class Sender implements Sink {
        final Consumer<byte[]> onFrame;
        final BooleanSupplier hd, opus;
        OpusEncoder enc;
        boolean encHd;
        int seq;
        short prevIn; // continuité du rééchantillonnage 24 → 16 kHz

        Sender(Consumer<byte[]> onFrame, BooleanSupplier hd, BooleanSupplier opus) {
            this.onFrame = onFrame; this.hd = hd; this.opus = opus;
        }

        public void send(short[] pcm) {
            boolean direct = hd.getAsBoolean();
            if (opus.getAsBoolean()) {
                try {
                    if (enc == null || encHd != direct) {
                        if (enc == null) {
                            enc = new OpusEncoder(RATE, 1, OpusApplication.OPUS_APPLICATION_VOIP);
                            enc.setSignalType(OpusSignal.OPUS_SIGNAL_VOICE);
                            enc.setComplexity(5);
                            enc.setUseInbandFEC(true);
                            enc.setUseVBR(true);
                        }
                        encHd = direct;
                        // Par le relais (TCP : pas de perte mais de la gigue) : 24 kbit/s ; en direct (UDP) : 32 kbit/s
                        // et plus de correction d'erreurs.
                        enc.setBitrate(direct ? 32000 : 24000);
                        enc.setPacketLossPercent(direct ? 15 : 5);
                    }
                    byte[] buf = new byte[OPUS_MAX];
                    int len = enc.encode(pcm, 0, FRAME, buf, 0, OPUS_MAX);
                    if (len <= 0) return;
                    if (!direct) { // relais : deux trames par message
                        if (held == null) { held = Arrays.copyOf(buf, len); heldSeq = seq++ & 0xFFFF; return; }
                        byte[] a = held;
                        held = null;
                        byte[] out = new byte[1 + 4 + 2 + a.length + 2 + len];
                        out[0] = 1; out[1] = PACKED; out[2] = (byte) (heldSeq >> 8); out[3] = (byte) heldSeq; out[4] = 2;
                        out[5] = (byte) (a.length >> 8); out[6] = (byte) a.length;
                        System.arraycopy(a, 0, out, 7, a.length);
                        int o = 7 + a.length;
                        out[o] = (byte) (len >> 8); out[o + 1] = (byte) len;
                        System.arraycopy(buf, 0, out, o + 2, len);
                        seq++;
                        onFrame.accept(out);
                        return;
                    }
                    flush();
                    int s = seq++ & 0xFFFF;
                    byte[] out = new byte[len + 4];
                    out[0] = 1; // trame audio
                    out[1] = OPUS;
                    out[2] = (byte) (s >> 8);
                    out[3] = (byte) s;
                    System.arraycopy(buf, 0, out, 4, len);
                    onFrame.accept(out);
                    return;
                } catch (Exception e) {
                    PhoneMod.LOG.debug("Encodage Opus", e);
                    enc = null;
                }
            }
            short[] send = direct ? pcm : downsample(pcm);
            byte[] out = new byte[send.length + 1];
            out[0] = 1;
            for (int i = 0; i < send.length; i++) out[i + 1] = ulawEncode(send[i]);
            onFrame.accept(out);
        }

        byte[] held;
        int heldSeq;

        /** Fin de phrase : la trame mise de côté part seule. */
        public void flush() {
            byte[] a = held;
            if (a == null) return;
            held = null;
            byte[] out = new byte[a.length + 4];
            out[0] = 1; out[1] = OPUS; out[2] = (byte) (heldSeq >> 8); out[3] = (byte) heldSeq;
            System.arraycopy(a, 0, out, 4, a.length);
            onFrame.accept(out);
        }

        /** 24 → 16 kHz continu, avec un filtre passe-bas simple (évite le sifflement de repliement). */
        short[] downsample(short[] in) {
            short[] down = new short[FRAME_LOW];
            for (int j = 0; j < FRAME_LOW; j++) {
                int c = j * 3 / 2; // position j × 1,5 dans la trame d'entrée ; filtre [1 2 1] autour
                int a = c == 0 ? prevIn : in[c - 1], b = in[c], d = c + 1 < in.length ? in[c + 1] : in[c];
                down[j] = (short) ((a + 2 * b + d) / 4);
            }
            prevIn = in[in.length - 1];
            return down;
        }
    }

    /** Nettoyage du micro : passe-haut (souffle, bruit de bureau, « pop ») + réglage automatique du volume. */
    /** Micros disponibles (noms OpenAL). */
    public static java.util.List<String> microphones() {
        try {
            java.util.List<String> l = org.lwjgl.openal.ALUtil.getStringList(0L, ALC11.ALC_CAPTURE_DEVICE_SPECIFIER);
            return l == null ? java.util.List.of() : l;
        } catch (Throwable e) {
            return java.util.List.of();
        }
    }

    private static final class MicCleaner {
        double hpX, hpY; // passe-haut un pôle, ~100 Hz
        double agc = 1.0;

        void process(short[] pcm, boolean speech) {
            final double a = 0.974; // exp(-2π·100/24000)
            double sum = 0;
            for (int i = 0; i < pcm.length; i++) {
                double x = pcm[i];
                double y = a * (hpY + x - hpX);
                hpX = x;
                hpY = y;
                pcm[i] = (short) Math.max(-32768, Math.min(32767, y));
                sum += y * y;
            }
            // Volume automatique : vise ~-20 dBFS pendant la parole ; baisse vite (pas de saturation), remonte lentement.
            double rms = Math.sqrt(sum / pcm.length) / 32768.0;
            if (speech && rms > 0.003) {
                double want = Math.max(0.6, Math.min(5.0, 0.1 / rms));
                agc += (want - agc) * (want < agc ? 0.3 : 0.04);
            }
            for (int i = 0; i < pcm.length; i++) pcm[i] = (short) softClip((int) (pcm[i] * agc));
        }
    }

    private void captureLoop(int gen, Sink sender, boolean gate) {
        String fake = System.getenv("MCPHONE_FAKE_MIC");
        if (fake != null) { fakeMic(gen, sender, Double.parseDouble(fake), gate); return; }
        MicCleaner cleaner = new MicCleaner();
        long dev = 0;
        try {
            // Micro choisi dans les réglages du téléphone (indépendant de celui de Voice Chat), sinon celui par défaut.
            String want = fr.zeffut.mcphone.client.data.PhoneData.get().settings.micDevice;
            if (want != null && !want.isEmpty()) dev = ALC11.alcCaptureOpenDevice(want, RATE, AL10.AL_FORMAT_MONO16, FRAME * 8);
            if (dev == 0) dev = ALC11.alcCaptureOpenDevice((ByteBuffer) null, RATE, AL10.AL_FORMAT_MONO16, FRAME * 8);
            if (dev == 0) { micError = fr.zeffut.mcphone.client.ui.I18n.tr("Micro introuvable"); return; }
            ALC11.alcCaptureStart(dev);
            ByteBuffer buf = ByteBuffer.allocateDirect(FRAME * 2).order(ByteOrder.nativeOrder());
            ShortBuffer sb = buf.asShortBuffer();
            short[] pcm = new short[FRAME];
            int[] avail = new int[1];
            int hold = 0;
            micError = null;
            while (generation == gen) {
                ALC10.alcGetIntegerv(dev, ALC11.ALC_CAPTURE_SAMPLES, avail);
                if (avail[0] < FRAME) { Thread.sleep(5); continue; }
                // Retard de capture accumulé (jeu figé) : on jette le surplus pour garder la voix en temps réel.
                while (avail[0] >= FRAME * 4) {
                    ALC11.alcCaptureSamples(dev, buf, FRAME);
                    avail[0] -= FRAME;
                }
                ALC11.alcCaptureSamples(dev, buf, FRAME);
                sb.rewind();
                sb.get(pcm);
                double sum = 0;
                for (short s : pcm) sum += (double) s * s;
                double rms = Math.sqrt(sum / FRAME) / 32768.0;
                level = (float) Math.min(1, rms * 6);
                if (gate) {
                    if (muted) { hold = 0; sender.flush(); continue; }
                    if (rms >= GATE_OPEN || (hold > 0 && rms >= GATE_HOLD)) hold = HANGOVER;
                    else if (hold > 0) hold--;
                    if (hold == 0) { sender.flush(); continue; } // silence
                }
                short[] out = pcm.clone();
                cleaner.process(out, rms >= GATE_OPEN);
                sender.send(out);
            }
        } catch (Throwable e) {
            micError = fr.zeffut.mcphone.client.ui.I18n.tr("Micro indisponible");
            PhoneMod.LOG.warn("Capture du micro impossible", e);
        } finally {
            if (dev != 0) {
                try { ALC11.alcCaptureStop(dev); ALC11.alcCaptureCloseDevice(dev); } catch (Throwable ignored) { }
            }
        }
    }

    /** Tests : faux micro (voix synthétique : son modulé, avec des pauses comme une vraie conversation). */
    private void fakeMic(int gen, Sink sender, double freq, boolean gate) {
        long t0 = System.nanoTime(), n = 0;
        double phase = 0;
        try {
            while (generation == gen) {
                long due = t0 + n * 40_000_000L, d = due - System.nanoTime();
                if (d > 0) Thread.sleep(d / 1_000_000, (int) (d % 1_000_000));
                n++;
                short[] pcm = new short[FRAME];
                double sec = n * 0.04;
                boolean talking = (sec % 4) < 3; // 3 s de « parole », 1 s de silence
                for (int i = 0; i < FRAME; i++) {
                    double env = talking ? 0.6 + 0.4 * Math.sin(2 * Math.PI * 3 * (sec + i / (double) RATE)) : 0;
                    phase += 2 * Math.PI * freq / RATE;
                    pcm[i] = (short) (Math.sin(phase) * 9000 * env);
                }
                level = talking ? 0.5f : 0;
                if (!talking || muted) {
                    if (gate) { sender.flush(); continue; }
                    java.util.Arrays.fill(pcm, (short) 0); // message vocal : les silences sont gardés
                }
                sender.send(pcm);
            }
        } catch (InterruptedException ignored) { }
    }

    /** Rééchantillonnage linéaire d'une trame (messages vocaux). */
    static short[] resample(short[] in, int n) {
        short[] out = new short[n];
        double step = (double) in.length / n;
        for (int i = 0; i < n; i++) {
            double x = i * step;
            int a = (int) x;
            int b = Math.min(in.length - 1, a + 1);
            out[i] = (short) Math.round(in[a] + (in[b] - in[a]) * (x - a));
        }
        return out;
    }

    // ---- G.711 µ-law --------------------------------------------------------------------------------

    static byte ulawEncode(short sample) {
        int s = sample;
        int sign = (s >> 8) & 0x80;
        if (sign != 0) s = -s;
        if (s > 32635) s = 32635;
        s += 0x84;
        int exponent = 7;
        for (int mask = 0x4000; (s & mask) == 0 && exponent > 0; mask >>= 1) exponent--;
        int mantissa = (s >> (exponent + 3)) & 0x0F;
        return (byte) ~(sign | (exponent << 4) | mantissa);
    }

    static short ulawDecode(byte b) {
        int u = ~b & 0xFF;
        int sign = u & 0x80, exponent = (u >> 4) & 0x07, mantissa = u & 0x0F;
        int s = ((mantissa << 3) + 0x84) << exponent;
        s -= 0x84;
        return (short) (sign != 0 ? -s : s);
    }
}
