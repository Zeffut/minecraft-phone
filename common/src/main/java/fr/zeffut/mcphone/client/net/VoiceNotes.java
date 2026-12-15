package fr.zeffut.mcphone.client.net;

import fr.zeffut.mcphone.PhoneMod;
import io.github.jaredmdobson.concentus.OpusApplication;
import io.github.jaredmdobson.concentus.OpusDecoder;
import io.github.jaredmdobson.concentus.OpusEncoder;
import io.github.jaredmdobson.concentus.OpusSignal;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Messages vocaux de l'app Messages : enregistrement au micro (Opus 24 kHz, 40 ms par paquet), fichier compact
 * ({@code config/mcphone/voice/<id>.mcv}), forme d'onde et lecture.
 * <p>Le message lui-même est une bulle dont le texte commence par {@link #PREFIX} et porte la durée et la forme d'onde ;
 * le son voyage comme une photo : en pair-à-pair uniquement, avec la file locale, jamais stocké sur le relais.
 */
public final class VoiceNotes {
    /** Début du texte d'un message vocal : {@code \u0001voice:<ms>:<barres a..z>}. */
    public static final String PREFIX = "\u0001voice:";
    public static final int BARS = 44;
    public static final long MAX_MS = 120_000, MIN_MS = 700;
    private static final byte[] MAGIC = {'M', 'V', '1'};
    private static final int RATE = VoiceIO.RATE, FRAME = VoiceIO.FRAME, OUT_RATE = 48000, OUT_FRAME = 1920;
    private static final Map<String, float[]> WAVES = new ConcurrentHashMap<>();
    private static final Map<Long, Boolean> AVAILABLE = new ConcurrentHashMap<>();
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mcphone-vocal-io");
        t.setDaemon(true);
        return t;
    });
    private static final Player PLAYER = new Player();

    /** Un enregistrement terminé : fichier, durée, forme d'onde (0..1). */
    public record Clip(byte[] data, long ms, float[] bars) {}

    private VoiceNotes() {}

    public static Player player() { return PLAYER; }

    // ---- Le message (texte de la bulle) ---------------------------------------------------------

    public static boolean is(Online.Msg m) { return m != null && m.body() != null && m.body().startsWith(PREFIX); }

    static String body(long ms, float[] bars) {
        StringBuilder b = new StringBuilder(PREFIX).append(ms).append(':');
        for (float v : bars) b.append((char) ('a' + Math.round(Math.max(0, Math.min(1, v)) * 25)));
        return b.toString();
    }

    /** Durée en millisecondes. */
    public static long duration(Online.Msg m) {
        try {
            String s = m.body().substring(PREFIX.length());
            int c = s.indexOf(':');
            return Math.max(0, Math.min(MAX_MS + 5000, Long.parseLong(c < 0 ? s : s.substring(0, c))));
        } catch (Exception e) {
            return 0;
        }
    }

    /** Forme d'onde (valeurs 0..1). */
    public static float[] wave(Online.Msg m) {
        return WAVES.computeIfAbsent(m.body(), body -> {
            int c = body.indexOf(':', PREFIX.length());
            String w = c < 0 ? "" : body.substring(c + 1);
            int n = Math.min(64, w.length());
            float[] out = new float[Math.max(1, n)];
            for (int i = 0; i < n; i++) out[i] = Math.max(0, Math.min(25, w.charAt(i) - 'a')) / 25f;
            return out;
        });
    }

    /** « 0:07 ». */
    public static String clock(double seconds) {
        int s = (int) Math.max(0, Math.round(seconds));
        return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60;
    }

    // ---- Fichiers ---------------------------------------------------------------------------------

    public static Path dir() { return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcphone").resolve("voice"); }

    /** Fichier du son : messages vocaux (id > 0) ou enregistrements du Dictaphone (id < 0, voir {@link #memoDir()}). */
    public static Path file(long mid) { return mid < 0 ? memoDir().resolve((-mid) + ".mcv") : dir().resolve(mid + ".mcv"); }

    /** Enregistrements du Dictaphone : {@code config/mcphone/memos/<id>.mcv}. */
    public static Path memoDir() { return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcphone").resolve("memos"); }

    /** Le son de ce message est-il sur le disque ? (sinon il arrive, ou attend que l'expéditeur revienne en ligne) */
    public static boolean available(long mid) {
        return AVAILABLE.computeIfAbsent(mid, id -> Files.exists(file(id)));
    }

    static void markAvailable(long mid) { AVAILABLE.put(mid, true); }

    /** Message vocal reçu en entier (thread du jeu). */
    static void storeReceived(long mid, byte[] bytes) {
        if (bytes.length < MAGIC.length || bytes[0] != MAGIC[0] || bytes[1] != MAGIC[1] || bytes[2] != MAGIC[2]) {
            PhoneMod.LOG.info("Message vocal {} illisible, ignoré", mid);
            return;
        }
        IO.execute(() -> {
            try {
                Files.createDirectories(dir());
                Path tmp = dir().resolve(mid + ".tmp");
                Files.write(tmp, bytes);
                Files.move(tmp, file(mid), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                AVAILABLE.put(mid, true);
            } catch (Exception e) {
                PhoneMod.LOG.warn("Message vocal {} non enregistré", mid, e);
            }
        });
    }

    /** Écrit un enregistrement du Dictaphone (id > 0) sur le disque, en arrière-plan. */
    public static void saveMemo(long id, byte[] bytes) {
        long key = -Math.abs(id);
        AVAILABLE.put(key, true);
        IO.execute(() -> {
            try {
                Files.createDirectories(memoDir());
                Path tmp = memoDir().resolve(Math.abs(id) + ".tmp");
                Files.write(tmp, bytes);
                Files.move(tmp, file(key), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception e) {
                AVAILABLE.remove(key);
                PhoneMod.LOG.warn("Enregistrement {} non sauvegardé", id, e);
            }
        });
    }

    /** Supprime un enregistrement du Dictaphone. */
    public static void deleteMemo(long id) {
        long key = -Math.abs(id);
        if (PLAYER.playing(key)) PLAYER.stop();
        AVAILABLE.remove(key);
        IO.execute(() -> {
            try { Files.deleteIfExists(file(key)); } catch (Exception e) { PhoneMod.LOG.debug("Suppression de l'enregistrement {}", id, e); }
        });
    }

    private static List<byte[]> packets(byte[] data) {
        List<byte[]> out = new ArrayList<>();
        ByteBuffer b = ByteBuffer.wrap(data);
        if (data.length < 3) return out;
        b.position(3);
        while (b.remaining() >= 2) {
            int len = b.getShort() & 0xFFFF;
            if (len == 0 || len > b.remaining()) break;
            byte[] p = new byte[len];
            b.get(p);
            out.add(p);
        }
        return out;
    }

    /** Décode tout un message vocal en PCM 48 kHz (tests, vérifications). */
    public static short[] decodeAll(long mid) throws Exception {
        List<byte[]> packets = packets(Files.readAllBytes(file(mid)));
        OpusDecoder dec = new OpusDecoder(OUT_RATE, 1);
        short[] out = new short[packets.size() * OUT_FRAME];
        short[] pcm = new short[OUT_FRAME * 3];
        int o = 0;
        for (byte[] p : packets) {
            int n = dec.decode(p, 0, p.length, pcm, 0, OUT_FRAME, false);
            System.arraycopy(pcm, 0, out, o, Math.min(n, out.length - o));
            o += n;
        }
        return java.util.Arrays.copyOf(out, Math.min(o, out.length));
    }

    // ---- Enregistrement ---------------------------------------------------------------------------

    /** Lance l'enregistrement (null si le micro est pris par un appel). */
    public static Recording record() { return record(MAX_MS); }

    /** Lance un enregistrement d'au plus {@code maxMs} (Dictaphone : bien plus long qu'un message). */
    public static Recording record(long maxMs) {
        if (Calls.get().active()) return null;
        Recording r = new Recording(maxMs);
        r.start();
        return r;
    }

    public static final class Recording {
        private final VoiceIO io = new VoiceIO();
        private final ByteArrayOutputStream data = new ByteArrayOutputStream();
        private final List<Float> levels = new ArrayList<>();
        private OpusEncoder enc;
        private volatile boolean stopped, paused;
        private volatile float level;
        private final long maxMs;
        private int frames;
        public final long startedAt = System.currentTimeMillis();

        private Recording(long maxMs) { this.maxMs = maxMs; }

        /** Pause (le micro reste ouvert, rien n'est enregistré). */
        public void pause(boolean p) { paused = p; if (p) level = 0; }

        public boolean paused() { return paused; }

        private void start() {
            data.write(MAGIC, 0, MAGIC.length);
            try {
                enc = new OpusEncoder(RATE, 1, OpusApplication.OPUS_APPLICATION_VOIP);
                enc.setSignalType(OpusSignal.OPUS_SIGNAL_VOICE);
                enc.setBitrate(24000);
                enc.setComplexity(8);
                enc.setUseVBR(true);
            } catch (Exception e) {
                PhoneMod.LOG.warn("Encodeur Opus indisponible", e);
                stopped = true;
                return;
            }
            io.capture(this::frame);
        }

        private void frame(short[] pcm) {
            double sum = 0;
            for (short s : pcm) sum += (double) s * s;
            double rms = Math.sqrt(sum / pcm.length) / 32768.0;
            // -52 dBFS (silence) → 0, -12 dBFS (voix forte) → 1
            float lv = (float) Math.max(0, Math.min(1, (20 * Math.log10(rms + 1e-9) + 52) / 40));
            byte[] buf = new byte[600];
            synchronized (this) {
                if (stopped || paused || frames * 40L >= maxMs) return;
                try {
                    int len = enc.encode(pcm, 0, FRAME, buf, 0, buf.length);
                    if (len <= 0) return;
                    data.write(len >> 8);
                    data.write(len);
                    data.write(buf, 0, len);
                } catch (Exception e) {
                    PhoneMod.LOG.debug("Encodage du message vocal", e);
                    return;
                }
                frames++;
                levels.add(lv);
            }
            level = level * 0.4f + lv * 0.6f;
        }

        /** Durée enregistrée (ms). */
        public synchronized long ms() { return frames * 40L; }

        /** Niveau actuel du micro (0..1), pour l'animation. */
        public float level() { return stopped || paused ? 0 : level; }

        /** Les n derniers niveaux (forme d'onde en direct), du plus ancien au plus récent ; 0 avant le début. */
        public synchronized float[] recent(int n) {
            float[] out = new float[n];
            for (int i = 0; i < n; i++) {
                int k = levels.size() - n + i;
                out[i] = k >= 0 ? levels.get(k) : 0;
            }
            return out;
        }

        public boolean full() { return ms() >= maxMs; }

        /** Erreur du micro (introuvable, indisponible), ou null. */
        public String error() { return io.micError(); }

        public void cancel() {
            synchronized (this) { stopped = true; }
            io.stop();
        }

        /** Arrête et rend le message (null s'il est trop court). */
        public Clip finish() { return finish(BARS); }

        /** Arrête et rend l'enregistrement avec {@code nBars} barres de forme d'onde (null s'il est trop court). */
        public Clip finish(int nBars) {
            float[] all;
            byte[] bytes;
            long ms;
            synchronized (this) {
                stopped = true;
                ms = frames * 40L;
                all = new float[levels.size()];
                for (int i = 0; i < all.length; i++) all[i] = levels.get(i);
                bytes = data.toByteArray();
            }
            io.stop();
            if (ms < MIN_MS) return null;
            return new Clip(bytes, ms, bars(all, nBars));
        }

        /** Réduit les niveaux à BARS barres, normalisées pour remplir la bulle. */
        private static float[] bars(float[] lv, int BARS) {
            float[] out = new float[BARS];
            float max = 0;
            for (int i = 0; i < BARS; i++) {
                int a = i * lv.length / BARS, b = Math.max(a + 1, (i + 1) * lv.length / BARS);
                float peak = 0, sum = 0;
                for (int k = a; k < b && k < lv.length; k++) { peak = Math.max(peak, lv[k]); sum += lv[k]; }
                out[i] = peak * 0.6f + sum / Math.max(1, b - a) * 0.4f;
                max = Math.max(max, out[i]);
            }
            for (int i = 0; i < BARS; i++) out[i] = max < 0.05f ? 0.08f : Math.max(0.08f, out[i] / max);
            return out;
        }
    }

    // ---- Lecture ----------------------------------------------------------------------------------

    /** Lecteur unique (un seul message vocal à la fois). Les positions sont en secondes. */
    public static final class Player {
        private static final AudioFormat FORMAT = new AudioFormat(OUT_RATE, 16, 1, true, false);
        private volatile long current;
        private volatile double from, pos;
        private volatile boolean ended;
        private volatile int generation;
        private boolean pausedMusic;
        private Consumer<Long> onEnd;

        /** Ce message est-il en cours de lecture ? */
        public boolean playing(long mid) { return mid != 0 && current == mid; }

        /** Position de lecture (s) de ce message (0 s'il ne joue pas). */
        public double position(long mid) { return current == mid ? pos : 0; }

        public boolean any() { return current != 0; }

        /** Fin de lecture naturelle (thread du jeu) : enchaîner le suivant, etc. */
        public void onEnd(Consumer<Long> c) { onEnd = c; }

        public void stop() {
            generation++;
            current = 0;
            resumeMusic();
        }

        /** Lit le message depuis {@code fromSec}. */
        public void play(long mid, double fromSec) {
            int gen = ++generation;
            current = mid;
            from = Math.max(0, fromSec);
            pos = from;
            ended = false;
            var music = fr.zeffut.mcphone.client.music.Player.get();
            if (music.playing()) { music.pause(); pausedMusic = true; }
            Thread t = new Thread(() -> run(mid, gen), "mcphone-vocal-lecture");
            t.setDaemon(true);
            t.start();
        }

        /** Appelé à chaque tick : fin de lecture. */
        public void tick() {
            if (ended && current != 0) {
                long mid = current;
                ended = false;
                current = 0;
                resumeMusic();
                if (onEnd != null) onEnd.accept(mid);
            }
        }

        private void resumeMusic() {
            if (pausedMusic) {
                pausedMusic = false;
                var music = fr.zeffut.mcphone.client.music.Player.get();
                if (music.paused()) music.resume();
            }
        }

        private static float volume() {
            try {
                return Minecraft.getInstance().options.getFinalSoundSourceVolume(SoundSource.VOICE);
            } catch (Throwable e) {
                return 1f;
            }
        }

        private void run(long mid, int gen) {
            SourceDataLine line = null;
            try {
                List<byte[]> packets = packets(Files.readAllBytes(file(mid)));
                int start = (int) Math.min(packets.size(), Math.round(from / 0.04));
                OpusDecoder dec = new OpusDecoder(OUT_RATE, 1);
                short[] pcm = new short[OUT_FRAME * 3];
                byte[] bytes = new byte[OUT_FRAME * 3 * 2];
                // Quelques paquets avant le point de départ : le décodeur se met en route sans « clic ».
                for (int i = Math.max(0, start - 3); i < start; i++) dec.decode(packets.get(i), 0, packets.get(i).length, pcm, 0, OUT_FRAME, false);
                try {
                    line = fr.zeffut.mcphone.client.music.AudioOut.line(FORMAT);
                    line.open(FORMAT, OUT_RATE / 5 * 2); // 200 ms
                    line.start();
                } catch (Throwable e) {
                    line = null; // pas de carte son (tests) : on cadence nous-mêmes
                }
                long t0 = System.nanoTime();
                int written = 0;
                for (int i = start; i < packets.size() && generation == gen; i++) {
                    byte[] p = packets.get(i);
                    int n = dec.decode(p, 0, p.length, pcm, 0, OUT_FRAME, false);
                    float v = volume();
                    for (int k = 0; k < n; k++) {
                        double s = pcm[k] * v;
                        if (i == start && k < 240) s *= k / 240.0; // fondu d'entrée (5 ms)
                        int x = (int) Math.max(-32768, Math.min(32767, s));
                        bytes[k * 2] = (byte) x;
                        bytes[k * 2 + 1] = (byte) (x >> 8);
                    }
                    if (line != null) {
                        line.write(bytes, 0, n * 2);
                        pos = from + line.getLongFramePosition() / (double) OUT_RATE;
                    } else {
                        written += n;
                        long due = t0 + written * 1_000_000_000L / OUT_RATE, d = due - System.nanoTime();
                        if (d > 0) Thread.sleep(d / 1_000_000, (int) (d % 1_000_000));
                        pos = from + written / (double) OUT_RATE;
                    }
                }
                if (line != null && generation == gen) {
                    line.drain();
                    pos = from + line.getLongFramePosition() / (double) OUT_RATE;
                }
                if (generation == gen) ended = true;
            } catch (Throwable e) {
                PhoneMod.LOG.warn("Lecture du message vocal impossible", e);
                if (generation == gen) ended = true;
            } finally {
                if (line != null) { line.stop(); line.close(); }
            }
        }
    }
}
