package fr.zeffut.mcphone.client.music;

import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.client.data.PhoneData;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.io.InputStream;

/**
 * Lecteur audio du téléphone (« écouteurs ») : décode dans son propre fil et joue sur la sortie son du PC.
 * Gère pause, reprise, avance rapide et la position exacte (indispensable pour l'écoute synchronisée).
 */
public final class Player {
    private static final Player INSTANCE = new Player();

    public static Player get() { return INSTANCE; }

    private volatile Track track;
    private volatile boolean paused;
    private volatile boolean loading;
    private volatile String error;
    private volatile double pendingSeek = -1;
    /** Position (s) au moment où rien n'est joué (avant chargement / en pause). */
    private volatile double basePos;
    private volatile long gen;
    private volatile Worker worker;
    /** Appelé (sur le fil du jeu) quand le morceau se termine tout seul. */
    public Runnable onEnd = () -> { };

    private Player() {}

    public Track track() { return track; }

    public boolean playing() { return track != null && !paused; }

    public boolean paused() { return track != null && paused; }

    public boolean loading() { return loading; }

    public String error() { return error; }

    public double duration() {
        Track t = track;
        Worker w = worker;
        if (w != null && w.duration > 0) return w.duration;
        return t == null ? 0 : t.duration;
    }

    /** Position de lecture en secondes. */
    public double position() {
        Worker w = worker;
        if (w == null || loading || paused) return basePos;
        if (pendingSeek >= 0) return pendingSeek;
        return Math.max(0, w.position());
    }

    /** Lance un morceau à partir de {@code start} secondes. */
    public synchronized void play(Track t, double start, boolean autoplay) {
        stopWorker();
        track = t;
        paused = !autoplay;
        error = null;
        basePos = Math.max(0, start);
        pendingSeek = -1;
        loading = true;
        long g = ++gen;
        Worker w = new Worker(t, g, basePos);
        worker = w;
        Thread th = new Thread(w, "MCPhone-Musique");
        th.setDaemon(true);
        th.start();
        Minecraft.getInstance().getMusicManager().stopPlaying();
    }

    public void pause() {
        if (track == null || paused) return;
        basePos = position();
        paused = true;
    }

    public void resume() {
        if (track == null) return;
        paused = false;
    }

    public void toggle() { if (paused) resume(); else pause(); }

    public void seek(double sec) {
        if (track == null) return;
        double d = duration();
        sec = Math.max(0, d > 0 ? Math.min(sec, d - 0.05) : sec);
        basePos = sec;
        pendingSeek = sec;
    }

    public synchronized void stop() {
        stopWorker();
        track = null;
        paused = false;
        loading = false;
        basePos = 0;
    }

    private void stopWorker() {
        gen++;
        worker = null;
    }

    /** Volume effectif : réglage du téléphone × volumes « Général » et « Disques » du jeu. */
    static float volume() {
        float v = PhoneData.get().settings.musicVolume;
        try {
            v *= Minecraft.getInstance().options.getFinalSoundSourceVolume(SoundSource.RECORDS);
        } catch (Exception ignored) { }
        return Math.max(0, Math.min(1, v));
    }

    static Decoder openDecoder(Track t) throws Exception {
        if (t.kind == Track.Kind.DISC) {
            try (InputStream in = Minecraft.getInstance().getResourceManager().open(t.sound)) {
                return Decoder.openOgg(in.readAllBytes());
            }
        }
        return Decoder.open(t.file);
    }

    /** Sortie audio : la carte son du PC, ou une sortie « muette » cadencée sur l'horloge (PC sans sortie son). */
    interface Out {
        void start();
        void stop();
        void flush();
        /** Écrit (bloque si le tampon est plein) ; renvoie le nombre d'octets écrits. */
        int write(byte[] b, int off, int len) throws InterruptedException;
        int queuedFrames();
        void drain() throws InterruptedException;
        void close();
    }

    static final class LineOut implements Out {
        final SourceDataLine l;
        final int frameBytes;

        LineOut(SourceDataLine l, int frameBytes) { this.l = l; this.frameBytes = frameBytes; }

        public void start() { l.start(); }
        public void stop() { l.stop(); }
        public void flush() { l.flush(); }
        public int write(byte[] b, int off, int len) throws InterruptedException {
            int avail = l.available() - l.available() % frameBytes;
            int w = l.write(b, off, Math.min(len, Math.max(frameBytes, avail)));
            if (w == 0) Thread.sleep(3);
            return w;
        }
        public int queuedFrames() { return (l.getBufferSize() - l.available()) / frameBytes; }
        public void drain() { l.drain(); }
        public void close() { try { l.stop(); l.flush(); l.close(); } catch (Exception ignored) { } }
    }

    static final class NullOut implements Out {
        final int rate, frameBytes;
        long end; // ms : fin de l'audio « en file »
        long frozen = -1;
        NullOut(int rate, int frameBytes) { this.rate = rate; this.frameBytes = frameBytes; }

        public void start() { if (frozen >= 0) { end = System.currentTimeMillis() + frozen; frozen = -1; } }
        public void stop() { if (frozen < 0) frozen = Math.max(0, end - System.currentTimeMillis()); }
        public void flush() { end = System.currentTimeMillis(); if (frozen >= 0) frozen = 0; }
        public int write(byte[] b, int off, int len) throws InterruptedException {
            long now = System.currentTimeMillis();
            if (end < now) end = now;
            long ahead = end - now - 170;
            if (ahead > 0) Thread.sleep(ahead);
            end += (long) (len / frameBytes) * 1000L / rate;
            return len;
        }
        public int queuedFrames() {
            long q = frozen >= 0 ? frozen : Math.max(0, end - System.currentTimeMillis());
            return (int) (q * rate / 1000);
        }
        public void drain() throws InterruptedException {
            long w = end - System.currentTimeMillis();
            if (w > 0) Thread.sleep(w);
        }
        public void close() {}
    }

    private static boolean warnedNoLine;
    /** La dernière lecture n'a trouvé aucune sortie son (lecture muette). */
    static volatile boolean noOutput;

    private final class Worker implements Runnable {
        final Track t;
        final long g;
        final double start;
        volatile double duration;
        volatile long framesDone;
        volatile Out out;
        volatile int rate = 44100, frameBytes = 4;

        Worker(Track t, long g, double start) {
            this.t = t;
            this.g = g;
            this.start = start;
        }

        boolean alive() { return gen == g; }

        double position() {
            Out o = out;
            long queued = o == null ? 0 : o.queuedFrames();
            return (framesDone - queued) / (double) rate;
        }

        @Override
        public void run() {
            Decoder d = null;
            Out l = null;
            boolean ended = false;
            try {
                d = openDecoder(t);
                duration = d.duration();
                if (duration > 0 && t.duration <= 0) t.duration = duration;
                rate = d.rate();
                int ch = d.channels();
                frameBytes = ch * 2;
                AudioFormat fmt = new AudioFormat(rate, 16, ch, true, false);
                try {
                    SourceDataLine sl = fr.zeffut.mcphone.client.music.AudioOut.line(fmt);
                    sl.open(fmt, rate / 6 * frameBytes); // ~170 ms de tampon : réactif à la pause
                    l = new LineOut(sl, frameBytes);
                    noOutput = false;
                } catch (Exception e) {
                    noOutput = true;
                    if (!warnedNoLine) PhoneMod.LOG.warn("Pas de sortie son disponible pour la musique ({}) : lecture muette", e.toString());
                    warnedNoLine = true;
                    l = new NullOut(rate, frameBytes);
                }
                double s = start;
                if (s > 0) d.seek(s);
                framesDone = (long) (s * rate);
                out = l;
                if (!alive()) return;
                loading = false;
                short[] buf = new short[(rate / 50) * ch]; // 20 ms
                byte[] bytes = new byte[buf.length * 2];
                float gain = volume();
                Loudness norm = new Loudness();
                boolean started = false;
                while (alive()) {
                    double seekTo = pendingSeek;
                    if (seekTo >= 0) {
                        pendingSeek = -1;
                        l.stop();
                        l.flush();
                        started = false;
                        d.seek(seekTo);
                        framesDone = (long) (seekTo * rate);
                    }
                    if (paused) {
                        if (started) { l.stop(); started = false; }
                        Thread.sleep(15);
                        continue;
                    }
                    int n = d.read(buf);
                    if (n < 0) { ended = true; break; }
                    float target = volume() * norm.next(buf, n);
                    for (int i = 0; i < n; i++) {
                        // Rampe de volume (évite les claquements quand on bouge le curseur).
                        if (i % ch == 0) gain += (target - gain) * 0.002f;
                        int v = Loudness.limit(buf[i] * gain);
                        bytes[2 * i] = (byte) v;
                        bytes[2 * i + 1] = (byte) (v >> 8);
                    }
                    int off = 0, len = n * 2;
                    while (off < len && alive() && pendingSeek < 0 && !paused) {
                        if (!started) { l.start(); started = true; }
                        off += l.write(bytes, off, len - off);
                    }
                    framesDone += off / frameBytes;
                }
                if (ended && alive()) {
                    if (!started) l.start();
                    l.drain();
                }
            } catch (Exception e) {
                PhoneMod.LOG.warn("Lecture impossible de {} : {}", t.title, e.toString());
                if (alive()) error = fr.zeffut.mcphone.client.ui.I18n.tr("Lecture impossible : %s", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                ended = false;
                if (alive()) paused = true;
            } finally {
                if (l != null) l.close();
                if (d != null) d.close();
                if (alive()) loading = false;
            }
            if (ended && alive()) {
                Minecraft.getInstance().execute(() -> {
                    if (gen == g) {
                        Runnable r = onEnd;
                        if (r != null) r.run();
                    }
                });
            }
        }
    }
}
