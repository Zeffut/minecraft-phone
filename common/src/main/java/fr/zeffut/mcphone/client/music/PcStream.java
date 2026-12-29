package fr.zeffut.mcphone.client.music;

import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.client.net.PhoneNet;
import io.github.jaredmdobson.concentus.OpusApplication;
import io.github.jaredmdobson.concentus.OpusDecoder;
import io.github.jaredmdobson.concentus.OpusEncoder;
import io.github.jaredmdobson.concentus.OpusSignal;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;

/**
 * Son du PC en écoute de groupe : l'hôte capture ce que joue son ordinateur (Windows : le son des applis sauf celui
 * du jeu ; Linux : PulseAudio / PipeWire), le compresse en Opus et l'envoie par le relais ; les invités le jouent
 * avec un petit tampon anti-saccades.
 * Trame binaire : [7][n° de séquence u16][nombre de paquets u8] puis pour chaque paquet [taille u16][Opus 20 ms].
 */
public final class PcStream {
    public static final byte FRAME = 7;
    static final int RATE = 48000, CH = 2, FRAME_SAMPLES = 960; // 20 ms
    static final int FRAME_BYTES = FRAME_SAMPLES * CH * 2;
    static final int PER_MSG = 5; // 100 ms par message relais

    private PcStream() {}

    // ======================================================================================
    // Hôte : capture + envoi
    // ======================================================================================

    private static volatile Process proc;
    private static volatile Thread capThread;
    private static volatile boolean wanted;
    private static volatile String captureProblem;
    private static volatile boolean excludesGame;
    private static volatile long lastFrameSent;
    private static volatile long failedAt;

    /** Pourquoi le son du PC ne peut pas être partagé (null si ça marche ou pas encore essayé). */
    public static String captureProblem() { return captureProblem; }

    /** Le son est-il en train d'être envoyé (une trame il y a moins d'une seconde) ? */
    public static boolean sending() { return capThread != null && System.currentTimeMillis() - lastFrameSent < 1500; }

    /** Windows : le son du jeu (et des appels) est-il exclu de la capture ? */
    public static boolean excludesGame() { return excludesGame; }

    public static boolean supported() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return !os.contains("mac");
    }

    /** Appelé à chaque tick par l'hôte : démarre / arrête la capture selon le besoin. */
    public static void host(boolean need) { host(need, ""); }

    /** Pareil, avec l'appli qui joue la musique (identifiant SMTC / MPRIS) : seule elle est captée (pas Discord, ni le jeu). */
    public static void host(boolean need, String app) {
        wanted = need;
        String a = app == null ? "" : app;
        // L'appli de musique a changé (Spotify -> navigateur…) : on relance la capture sur la nouvelle.
        if (need && capThread != null && !a.equals(capApp)) stopCapture();
        capApp = a;
        if (!need) {
            if (capThread != null && System.currentTimeMillis() - lastWantedAt > 2000) stopCapture();
            return;
        }
        lastWantedAt = System.currentTimeMillis();
        if (capThread != null || !supported()) {
            if (!supported()) captureProblem = fr.zeffut.mcphone.client.ui.I18n.N_("Le partage du son du PC n'est pas disponible sur Mac.");
            return;
        }
        if (System.currentTimeMillis() - failedAt < 15000) return;
        Thread t = new Thread(PcStream::captureLoop, "MCPhone-SonPC");
        t.setDaemon(true);
        capThread = t;
        t.start();
    }

    private static volatile long lastWantedAt;
    private static volatile String capApp = "";
    private static volatile int captureMode = -1;

    /** Mode de la capture en cours (Windows) : 2 = seulement l'appli de musique, 3 = tout sauf le jeu et Discord, 1 = tout sauf le jeu, 0 = tout le PC. */
    public static int captureMode() { return captureMode; }

    public static void stopCapture() {
        Process p = proc;
        if (p != null) p.destroy();
        proc = null;
        capThread = null;
    }

    private static Process startCapture() throws IOException {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            Path script = Files.createTempFile("mcphone-loopback", ".ps1");
            try (InputStream in = PcStream.class.getResourceAsStream("/assets/mcphone/scripts/loopback.ps1")) {
                if (in == null) throw new IOException("script de capture absent");
                Files.write(script, in.readAllBytes());
            }
            script.toFile().deleteOnExit();
            String sysRoot = System.getenv().getOrDefault("SystemRoot", "C:\\Windows");
            Path ps = Path.of(sysRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
            return new ProcessBuilder(Files.exists(ps) ? ps.toString() : "powershell.exe", "-NoProfile", "-NonInteractive", "-MTA",
                    "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-File", script.toString(),
                    String.valueOf(ProcessHandle.current().pid()), capApp.isBlank() ? "-" : capApp).start();
        }
        // Linux (PulseAudio ou PipeWire-Pulse) : seulement le flux de l'appli de musique si on le trouve, sinon
        // le moniteur de la sortie par défaut.
        String stream = linuxStream(capApp);
        if (stream != null) {
            PhoneMod.LOG.info("Capture du son du PC : seulement l'appli de musique (flux {})", stream);
            return new ProcessBuilder("parec", "--raw", "--format=s16le", "--rate=" + RATE, "--channels=" + CH,
                    "--latency-msec=20", "--monitor-stream=" + stream).start();
        }
        return new ProcessBuilder("parec", "--raw", "--format=s16le", "--rate=" + RATE, "--channels=" + CH,
                "--latency-msec=20", "-d", "@DEFAULT_MONITOR@").start();
    }

    /** Index du flux PulseAudio (sink-input) de l'appli de musique, d'après son nom MPRIS (spotify, firefox.instance…). */
    static String linuxStream(String app) {
        if (app == null || app.isBlank()) return null;
        String want = app.toLowerCase(Locale.ROOT);
        int dot = want.indexOf('.');
        if (dot > 0) want = want.substring(0, dot);
        if (want.contains("discord")) return null;
        try {
            Process p = new ProcessBuilder("pactl", "list", "sink-inputs").redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
            String idx = null;
            for (String line : out.split("\n")) {
                String l = line.trim();
                if (l.startsWith("Sink Input #")) idx = l.substring("Sink Input #".length()).trim();
                else if (idx != null && (l.startsWith("application.name") || l.startsWith("application.process.binary")
                        || l.startsWith("application.id")) && l.toLowerCase(Locale.ROOT).contains(want)) return idx;
            }
        } catch (Exception ignored) { }
        return null;
    }

    private static void captureLoop() {
        Thread me = Thread.currentThread();
        Process p = null;
        try {
            p = startCapture();
            proc = p;
            final Process fp = p;
            Thread err = new Thread(() -> {
                try (var r = new java.io.BufferedReader(new java.io.InputStreamReader(fp.getErrorStream()))) {
                    for (String l; (l = r.readLine()) != null; ) PhoneMod.LOG.info("Capture son PC : {}", l);
                } catch (Exception ignored) { }
            }, "MCPhone-SonPC-err");
            err.setDaemon(true);
            err.start();
            DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(p.getInputStream(), 1 << 16));
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.contains("win")) {
                byte[] magic = new byte[5];
                in.readFully(magic);
                if (magic[0] != 'M' || magic[1] != 'C' || magic[2] != 'P' || magic[3] != 'L') throw new IOException("réponse inattendue du script");
                captureMode = magic[4];
                excludesGame = magic[4] >= 1;
                PhoneMod.LOG.info("Capture du son du PC : {}", magic[4] == 2 ? "seulement l'appli de musique" : magic[4] == 3 ? "applis sans le jeu ni Discord"
                        : magic[4] == 1 ? "applis sans le jeu (Windows trop ancien : Discord compris)" : "tout le son du PC");
            }
            captureProblem = null;
            OpusEncoder enc = new OpusEncoder(RATE, CH, OpusApplication.OPUS_APPLICATION_AUDIO);
            enc.setBitrate(96000);
            enc.setComplexity(5);
            enc.setSignalType(OpusSignal.OPUS_SIGNAL_MUSIC);
            byte[] raw = new byte[FRAME_BYTES];
            short[] pcm = new short[FRAME_SAMPLES * CH];
            byte[] pkt = new byte[1500];
            ByteBuffer msg = ByteBuffer.allocate(4 + PER_MSG * (2 + 1500));
            int seq = 0, n = 0;
            msg.put(FRAME).putShort((short) 0).put((byte) 0);
            while (capThread == me) {
                in.readFully(raw);
                for (int i = 0; i < pcm.length; i++) pcm[i] = (short) ((raw[2 * i] & 0xFF) | (raw[2 * i + 1] << 8));
                int len = enc.encode(pcm, 0, FRAME_SAMPLES, pkt, 0, pkt.length);
                msg.putShort((short) len).put(pkt, 0, len);
                if (++n == PER_MSG) {
                    msg.putShort(1, (short) seq++).put(3, (byte) n);
                    msg.flip();
                    ByteBuffer out = ByteBuffer.allocate(msg.remaining()).put(msg);
                    out.flip();
                    if (wanted) {
                        PhoneNet.sendBinary(out);
                        lastFrameSent = System.currentTimeMillis();
                    }
                    msg.clear();
                    msg.put(FRAME).putShort((short) 0).put((byte) 0);
                    n = 0;
                }
            }
        } catch (Exception e) {
            if (capThread == me) {
                PhoneMod.LOG.warn("Capture du son du PC impossible : {}", e.toString());
                captureProblem = fr.zeffut.mcphone.client.ui.I18n.N_("Impossible de capturer le son du PC.");
                failedAt = System.currentTimeMillis();
            }
        } finally {
            if (p != null) p.destroy();
            if (capThread == me) capThread = null;
        }
    }

    // ======================================================================================
    // Invité : réception + lecture
    // ======================================================================================

    private static final ArrayBlockingQueue<short[]> queue = new ArrayBlockingQueue<>(80);
    private static volatile Thread playThread;
    private static volatile long lastFrameAt;
    private static OpusDecoder decoder;
    private static int lastSeq = -1;
    private static volatile long framesPlayed, underruns;
    private static volatile double level;
    private static volatile boolean listen;

    /** Le son du PC de l'hôte arrive-t-il ? */
    public static boolean receiving() { return System.currentTimeMillis() - lastFrameAt < 1500; }

    /** Niveau sonore récent du flux reçu (0..1), pour l'animation et les tests. */
    public static double level() { return level; }

    public static long framesPlayed() { return framesPlayed; }

    public static long underruns() { return underruns; }

    private static volatile short[] lastPcm;
    static volatile boolean noOutput;

    /** Fréquence dominante approximative du dernier bloc joué (passages par zéro, canal gauche) : pour les tests. */
    public static double frequency() {
        short[] p = lastPcm;
        if (p == null) return 0;
        int z = 0;
        for (int i = CH; i < p.length; i += CH) if ((p[i - CH] < 0) != (p[i] < 0)) z++;
        return z / 2.0 * RATE / (p.length / (double) CH);
    }

    /** Trame binaire reçue du relais (fil réseau). */
    public static void onFrame(ByteBuffer data) {
        if (!listen || data.remaining() < 3) return;
        int seq = data.getShort() & 0xFFFF;
        int n = data.get() & 0xFF;
        try {
            synchronized (PcStream.class) {
                if (decoder == null) decoder = new OpusDecoder(RATE, CH);
                if (lastSeq >= 0) {
                    int lost = (seq - lastSeq - 1) & 0xFFFF;
                    if (lost > 0 && lost < 20) for (int i = 0; i < lost * PER_MSG; i++) offer(plc());
                }
                lastSeq = seq;
                for (int i = 0; i < n && data.remaining() >= 2; i++) {
                    int len = data.getShort() & 0xFFFF;
                    if (len > data.remaining()) return;
                    byte[] b = new byte[len];
                    data.get(b);
                    short[] pcm = new short[FRAME_SAMPLES * CH];
                    decoder.decode(b, 0, len, pcm, 0, FRAME_SAMPLES, false);
                    offer(pcm);
                }
            }
            lastFrameAt = System.currentTimeMillis();
            ensurePlayer();
        } catch (Exception e) {
            PhoneMod.LOG.debug("Trame son PC ignorée", e);
        }
    }

    private static short[] plc() {
        short[] pcm = new short[FRAME_SAMPLES * CH];
        try { decoder.decode(null, 0, 0, pcm, 0, FRAME_SAMPLES, false); } catch (Exception ignored) { }
        return pcm;
    }

    private static void offer(short[] pcm) {
        // Trop de retard accumulé (> 1,2 s) : on rattrape en jetant les plus anciens.
        while (queue.size() > 60) queue.poll();
        queue.offer(pcm);
    }

    /** Active ou coupe la réception (invité dans une écoute dont la source est le PC de l'hôte). */
    public static void listen(boolean on) {
        listen = on;
        if (!on) {
            queue.clear();
            synchronized (PcStream.class) { decoder = null; lastSeq = -1; }
            level = 0;
        }
    }

    private static void ensurePlayer() {
        if (playThread != null) return;
        synchronized (PcStream.class) {
            if (playThread != null) return;
            Thread t = new Thread(PcStream::playLoop, "MCPhone-SonPC-lecture");
            t.setDaemon(true);
            playThread = t;
            t.start();
        }
    }

    private static void playLoop() {
        Thread me = Thread.currentThread();
        AudioFormat fmt = new AudioFormat(RATE, 16, CH, true, false);
        Player.Out out;
        try {
            SourceDataLine l = fr.zeffut.mcphone.client.music.AudioOut.line(fmt);
            l.open(fmt, FRAME_BYTES * 6);
            out = new Player.LineOut(l, CH * 2);
            noOutput = false;
        } catch (Exception e) {
            out = new Player.NullOut(RATE, CH * 2);
            noOutput = true;
        }
        byte[] bytes = new byte[FRAME_BYTES];
        boolean buffering = true;
        float gain = Player.volume();
        Loudness norm = new Loudness();
        try {
            out.start();
            while (playThread == me) {
                if (!listen || System.currentTimeMillis() - lastFrameAt > 4000) {
                    if (queue.isEmpty()) break;
                }
                if (buffering) {
                    // Tampon de départ ~300 ms : absorbe la gigue du réseau.
                    if (queue.size() < 15) { Thread.sleep(10); continue; }
                    buffering = false;
                }
                short[] pcm = queue.poll();
                if (pcm == null) { underruns++; buffering = true; continue; }
                float target = Player.volume() * norm.next(pcm, pcm.length);
                double sum = 0;
                for (int i = 0; i < pcm.length; i++) {
                    if (i % CH == 0) gain += (target - gain) * 0.002f;
                    int v = Loudness.limit(pcm[i] * gain);
                    sum += (double) pcm[i] * pcm[i];
                    bytes[2 * i] = (byte) v;
                    bytes[2 * i + 1] = (byte) (v >> 8);
                }
                level = level * 0.8 + 0.2 * Math.min(1, Math.sqrt(sum / pcm.length) / 8000);
                int off = 0;
                while (off < bytes.length && playThread == me) off += out.write(bytes, off, bytes.length - off);
                framesPlayed++;
                lastPcm = pcm;
            }
        } catch (Exception e) {
            PhoneMod.LOG.debug("Lecture du son PC arrêtée", e);
        } finally {
            out.close();
            level = 0;
            synchronized (PcStream.class) { if (playThread == me) playThread = null; }
        }
    }
}
