package fr.zeffut.mcphone.client.music;

import fr.zeffut.mcphone.client.ui.I18n;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import fr.zeffut.mcphone.PhoneMod;

import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Musique du PC : lit ce qui joue sur l'ordinateur (Spotify, navigateur, Deezer…) et le pilote.
 * Windows : contrôles multimédias du système (SMTC) via Windows PowerShell. Linux : MPRIS (playerctl ou gdbus).
 * macOS : Spotify ou Musique via AppleScript. Ne tourne que lorsque l'app Musique (ou l'écoute en groupe) en a besoin.
 */
public final class PcMedia {
    /** État de la lecture sur le PC. {@code at} = horloge locale (ms) de la mesure de {@code pos}. */
    public record State(String app, String title, String artist, String album, boolean playing, double pos, double dur, long at,
                        boolean canNext, boolean canPrev, boolean canSeek) {
        public double position() {
            double p = playing ? pos + (System.currentTimeMillis() - at) / 1000.0 : pos;
            return dur > 0 ? Math.min(p, dur) : p;
        }

        public String key() { return app + "|" + title + "|" + artist; }

        public String appName() { return prettyApp(app); }
    }

    private static final PcMedia INSTANCE = new PcMedia();

    public static PcMedia get() { return INSTANCE; }

    private final Backend backend;
    private volatile State state;
    private volatile BufferedImage cover;
    private volatile byte[] coverBytes;
    private volatile String coverFor;
    private volatile String problem;
    private volatile long wantedUntil;
    private volatile Thread thread;
    private volatile boolean ready;
    private volatile long lastStart;

    private PcMedia() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        backend = System.getenv("MCPHONE_FAKE_PC") != null ? new Fake()
                : os.contains("win") ? new Windows() : os.contains("mac") ? new Mac() : new Linux();
    }

    public State state() { return state; }

    public BufferedImage cover() { return cover; }

    /** Pochette brute (JPEG/PNG) pour l'écoute en groupe. */
    public byte[] coverBytes() { return coverBytes; }

    /** Pourquoi rien n'est disponible (null si ça marche). */
    public String problem() { return problem; }

    public boolean ready() { return ready; }

    /** À appeler tant que l'état est affiché : démarre le pont et le garde en vie quelques secondes. */
    public void touch() {
        wantedUntil = System.currentTimeMillis() + 8000;
        Thread t = thread;
        if ((t == null || !t.isAlive()) && System.currentTimeMillis() - lastStart > (problem != null ? 15000 : 1500)) {
            lastStart = System.currentTimeMillis();
            t = new Thread(this::loop, "MCPhone-MusiquePC");
            t.setDaemon(true);
            thread = t;
            t.start();
        }
    }

    public void toggle() { command("toggle"); if (state != null) optimistic(!state.playing); }

    public void next() { command("next"); }

    public void prev() { command("prev"); }

    public void seek(double sec) { command("seek " + (long) Math.max(0, sec)); }

    private void optimistic(boolean playing) {
        State s = state;
        if (s != null) state = new State(s.app, s.title, s.artist, s.album, playing, s.position(), s.dur, System.currentTimeMillis(), s.canNext, s.canPrev, s.canSeek);
    }

    private void command(String c) {
        touch();
        Thread th = new Thread(() -> {
            try { backend.command(c); } catch (Exception e) { PhoneMod.LOG.debug("Commande musique PC", e); }
        }, "MCPhone-MusiquePC-cmd");
        th.setDaemon(true);
        th.start();
    }

    private void loop() {
        try {
            backend.run(this);
        } catch (Exception e) {
            PhoneMod.LOG.info("Musique du PC indisponible : {}", e.toString());
            if (problem == null) problem = I18n.N_("Impossible de lire la musique du PC.");
        } finally {
            ready = false;
            backend.stop();
        }
    }

    boolean wanted() { return System.currentTimeMillis() < wantedUntil; }

    void publish(State s) {
        ready = true;
        problem = null;
        if (s == null || (s.title == null || s.title.isBlank()) && !s.playing) {
            state = null;
            return;
        }
        State prev = state;
        state = s;
        if (prev == null || !prev.key().equals(s.key())) { cover = null; coverBytes = null; coverFor = null; }
    }

    void publishCover(String key, byte[] bytes) {
        BufferedImage img = Tags.image(bytes);
        if (img == null) return;
        coverBytes = bytes;
        cover = img;
        coverFor = key;
    }

    void fail(String why) { problem = why; state = null; }

    /** Pochette distante (URL de MPRIS / Spotify macOS), téléchargée une fois par morceau. */
    void coverUrl(String key, String url) {
        if (url == null || url.isBlank() || key.equals(coverFor)) return;
        coverFor = key;
        try {
            byte[] b;
            if (url.startsWith("file://")) b = Files.readAllBytes(Path.of(URI.create(url)));
            else if (url.startsWith("http")) {
                HttpResponse<byte[]> r = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
                        .send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8)).build(), HttpResponse.BodyHandlers.ofByteArray());
                b = r.statusCode() == 200 ? r.body() : null;
            } else b = null;
            if (b != null && b.length < 4_000_000) publishCover(key, b);
        } catch (Exception ignored) { }
    }

    static String prettyApp(String id) {
        if (id == null) return "PC";
        String s = id.toLowerCase(Locale.ROOT);
        if (s.contains("spotify")) return "Spotify";
        if (s.contains("chrome")) return "Chrome";
        if (s.contains("msedge") || s.contains("edge")) return "Edge";
        if (s.contains("firefox")) return "Firefox";
        if (s.contains("opera")) return "Opera";
        if (s.contains("brave")) return "Brave";
        if (s.contains("deezer")) return "Deezer";
        if (s.contains("vlc")) return "VLC";
        if (s.contains("zunemusic") || s.contains("media player")) return I18n.tr("Lecteur multimédia");
        if (s.contains("applemusic") || s.equals("music")) return "Apple Music";
        if (s.contains("tidal")) return "TIDAL";
        if (s.contains("discord")) return "Discord";
        // Applis web / navigateurs identifiés par un code haché (ex. F0DC299D809B9700).
        if (id.matches("[0-9A-Fa-f]{12,}")) return I18n.tr("Navigateur");
        String n = id.replaceAll("(?i)\\.exe$", "");
        int bang = n.indexOf('!');
        if (bang > 0) n = n.substring(0, bang);
        int dot = n.lastIndexOf('.');
        if (dot >= 0 && dot < n.length() - 1) n = n.substring(dot + 1);
        n = n.replaceAll("_[a-z0-9]{10,}$", "");
        return n.isEmpty() ? "PC" : Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    static double num(String s) {
        try { return Double.parseDouble(s.trim().replace(',', '.')); } catch (Exception e) { return 0; }
    }

    // ---- Implémentations ------------------------------------------------------------------------

    interface Backend {
        void run(PcMedia m) throws Exception;

        void command(String c) throws Exception;

        default void stop() {}
    }

    /** Tests automatiques (MCPHONE_FAKE_PC=1) : un lecteur fictif qui joue en continu. */
    static final class Fake implements Backend {
        private final long start = System.currentTimeMillis();

        @Override
        public void run(PcMedia m) throws Exception {
            while (m.wanted()) {
                // Le test allume le lecteur fictif au moment voulu (sinon il prendrait le pas sur le lecteur du téléphone).
                if (System.getProperty("mcphone.fakePc") == null) { m.publish(null); Thread.sleep(200); continue; }
                m.publish(new State(System.getenv().getOrDefault("MCPHONE_FAKE_PC_APP", "spotify"), "Son du PC de test", "Testeur", "", true, (System.currentTimeMillis() - start) / 1000.0, 600,
                        System.currentTimeMillis(), false, false, false));
                Thread.sleep(500);
            }
        }

        @Override
        public void command(String c) {}
    }

    /** Windows : script PowerShell (WinRT SMTC) qui tourne tant qu'on en a besoin. */
    static final class Windows implements Backend {
        private volatile Process proc;
        private volatile Writer stdin;

        @Override
        public void run(PcMedia m) throws Exception {
            Path script = Files.createTempFile("mcphone-smtc", ".ps1");
            try (InputStream in = PcMedia.class.getResourceAsStream("/assets/mcphone/scripts/smtc.ps1")) {
                if (in == null) throw new IOException("script SMTC absent");
                Files.write(script, in.readAllBytes());
            }
            script.toFile().deleteOnExit();
            String sysRoot = System.getenv().getOrDefault("SystemRoot", "C:\\Windows");
            Path ps = Path.of(sysRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
            ProcessBuilder pb = new ProcessBuilder(Files.exists(ps) ? ps.toString() : "powershell.exe",
                    "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-File", script.toString());
            pb.redirectErrorStream(false);
            Process p = pb.start();
            proc = p;
            stdin = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8);
            Thread err = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                    for (String l; (l = r.readLine()) != null; ) PhoneMod.LOG.debug("SMTC: {}", l);
                } catch (Exception ignored) { }
            }, "MCPhone-SMTC-err");
            err.setDaemon(true);
            err.start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                Thread watchdog = new Thread(() -> {
                    while (p.isAlive()) {
                        if (!m.wanted()) { p.destroy(); break; }
                        try { Thread.sleep(500); } catch (InterruptedException e) { break; }
                    }
                }, "MCPhone-SMTC-veille");
                watchdog.setDaemon(true);
                watchdog.start();
                for (String line; (line = r.readLine()) != null; ) {
                    line = line.trim();
                    if (!line.startsWith("{")) continue;
                    JsonObject o;
                    try { o = JsonParser.parseString(line).getAsJsonObject(); } catch (Exception e) { continue; }
                    if (o.has("error")) { m.fail(I18n.N_("Contrôle de la musique Windows indisponible.")); continue; }
                    if (o.has("ready")) { m.ready = true; continue; }
                    if (o.has("none")) { m.publish(null); continue; }
                    State s = new State(str(o, "app"), str(o, "title"), str(o, "artist"), str(o, "album"),
                            o.has("playing") && o.get("playing").getAsBoolean(), dbl(o, "pos"), dbl(o, "dur"), System.currentTimeMillis(),
                            bool(o, "canNext"), bool(o, "canPrev"), bool(o, "canSeek"));
                    m.publish(s);
                    if (o.has("cover")) {
                        try { m.publishCover(s.key(), Base64.getDecoder().decode(o.get("cover").getAsString())); } catch (Exception ignored) { }
                    }
                }
            } finally {
                p.destroy();
            }
            if (p.waitFor() != 0 && !m.ready && m.wanted()) m.fail(I18n.N_("Contrôle de la musique Windows indisponible (PowerShell)."));
        }

        @Override
        public void command(String c) throws Exception {
            Writer w = stdin;
            if (w == null) return;
            synchronized (this) { w.write(c + "\n"); w.flush(); }
        }

        @Override
        public void stop() {
            Process p = proc;
            if (p != null) p.destroy();
            proc = null;
            stdin = null;
        }

        private static String str(JsonObject o, String k) { return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : ""; }

        private static double dbl(JsonObject o, String k) { try { return o.has(k) ? o.get(k).getAsDouble() : 0; } catch (Exception e) { return 0; } }

        private static boolean bool(JsonObject o, String k) { try { return o.has(k) && o.get(k).getAsBoolean(); } catch (Exception e) { return false; } }
    }

    /** Lance une commande et renvoie sa sortie (null si échec). */
    static String exec(long timeoutMs, String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
            byte[] out = p.getInputStream().readAllBytes();
            if (!p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) { p.destroy(); return null; }
            return p.exitValue() == 0 ? new String(out, StandardCharsets.UTF_8) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Linux : MPRIS via playerctl, sinon gdbus. */
    static final class Linux implements Backend {
        private static final String SEP = "\u001f";
        private Boolean playerctl;
        private volatile String player; // nom D-Bus (gdbus)
        private volatile State last;

        @Override
        public void run(PcMedia m) throws Exception {
            if (playerctl == null) playerctl = exec(2000, "playerctl", "--version") != null;
            if (!playerctl && exec(2000, "gdbus", "help") == null) {
                m.fail(I18n.N_("Installe « playerctl » pour contrôler la musique du PC."));
                return;
            }
            while (m.wanted()) {
                State s = playerctl ? pollPlayerctl(m) : pollGdbus(m);
                last = s;
                m.ready = true;
                m.publish(s);
                Thread.sleep(800);
            }
        }

        private State pollPlayerctl(PcMedia m) {
            String fmt = String.join(SEP, "{{status}}", "{{playerName}}", "{{xesam:title}}", "{{xesam:artist}}", "{{xesam:album}}",
                    "{{position}}", "{{mpris:length}}", "{{mpris:artUrl}}");
            String out = exec(2000, "playerctl", "metadata", "--format", fmt);
            if (out == null) return null;
            String[] f = out.trim().split(SEP, -1);
            if (f.length < 8) return null;
            State s = new State(f[1], f[2], f[3], f[4], f[0].equalsIgnoreCase("Playing"), num(f[5]) / 1e6, num(f[6]) / 1e6,
                    System.currentTimeMillis(), true, true, true);
            if (!f[7].isBlank()) m.coverUrl(s.key(), f[7]);
            return s;
        }

        private static final Pattern NAME = Pattern.compile("'(org\\.mpris\\.MediaPlayer2\\.[^']+)'");

        private State pollGdbus(PcMedia m) {
            String names = exec(2000, "gdbus", "call", "--session", "--dest", "org.freedesktop.DBus", "--object-path", "/org/freedesktop/DBus",
                    "--method", "org.freedesktop.DBus.ListNames");
            if (names == null) return null;
            List<String> players = new ArrayList<>();
            Matcher mm = NAME.matcher(names);
            while (mm.find()) players.add(mm.group(1));
            State best = null;
            String bestName = null;
            for (String p : players) {
                String props = exec(2000, "gdbus", "call", "--session", "--dest", p, "--object-path", "/org/mpris/MediaPlayer2",
                        "--method", "org.freedesktop.DBus.Properties.GetAll", "org.mpris.MediaPlayer2.Player");
                if (props == null) continue;
                String status = g(props, "'PlaybackStatus': <'([^']*)'>");
                String title = g(props, "'xesam:title': <'((?:[^'\\\\]|\\\\.)*)'>");
                String artist = g(props, "'xesam:artist': <\\['((?:[^'\\\\]|\\\\.)*)'");
                String album = g(props, "'xesam:album': <'((?:[^'\\\\]|\\\\.)*)'>");
                String len = g(props, "'mpris:length': <(?:u?int64 )?(\\d+)>");
                String pos = g(props, "'Position': <(?:u?int64 )?(\\d+)>");
                String art = g(props, "'mpris:artUrl': <'([^']*)'>");
                State s = new State(p.substring("org.mpris.MediaPlayer2.".length()), title, artist, album, "Playing".equals(status),
                        num(pos) / 1e6, num(len) / 1e6, System.currentTimeMillis(), true, true, true);
                if (best == null || s.playing && !best.playing) { best = s; bestName = p; if (art != null) m.coverUrl(s.key(), art); }
            }
            player = bestName;
            return best;
        }

        private static String g(String s, String re) {
            Matcher x = Pattern.compile(re).matcher(s);
            return x.find() ? x.group(1).replace("\\'", "'") : "";
        }

        @Override
        public void command(String c) {
            if (Boolean.TRUE.equals(playerctl)) {
                if (c.startsWith("seek ")) exec(2000, "playerctl", "position", c.substring(5));
                else exec(2000, "playerctl", c.equals("toggle") ? "play-pause" : c.equals("next") ? "next" : "previous");
                return;
            }
            String p = player;
            if (p == null) return;
            String base = "org.mpris.MediaPlayer2.Player.";
            if (c.startsWith("seek ")) {
                State s = last;
                long delta = (long) ((num(c.substring(5)) - (s == null ? 0 : s.position())) * 1e6);
                exec(2000, "gdbus", "call", "--session", "--dest", p, "--object-path", "/org/mpris/MediaPlayer2", "--method", base + "Seek", String.valueOf(delta));
            } else {
                exec(2000, "gdbus", "call", "--session", "--dest", p, "--object-path", "/org/mpris/MediaPlayer2", "--method",
                        base + (c.equals("toggle") ? "PlayPause" : c.equals("next") ? "Next" : "Previous"));
            }
        }
    }

    /** macOS : Spotify ou Musique (AppleScript). */
    static final class Mac implements Backend {
        private volatile String app;

        private static final String SPOTIFY = """
                if application "Spotify" is running then
                  tell application "Spotify"
                    set t to current track
                    return (player state as string) & tab & (name of t) & tab & (artist of t) & tab & (album of t) & tab & (player position as string) & tab & ((duration of t) / 1000 as string) & tab & (artwork url of t)
                  end tell
                end if
                return ""
                """;
        private static final String MUSIC = """
                if application "Music" is running then
                  tell application "Music"
                    if player state is stopped then return ""
                    set t to current track
                    return (player state as string) & tab & (name of t) & tab & (artist of t) & tab & (album of t) & tab & (player position as string) & tab & (duration of t as string) & tab & ""
                  end tell
                end if
                return ""
                """;

        @Override
        public void run(PcMedia m) throws Exception {
            while (m.wanted()) {
                State s = poll(m, "Spotify", SPOTIFY);
                if (s == null || !s.playing) {
                    State mu = poll(m, "Music", MUSIC);
                    if (mu != null && (s == null || mu.playing)) s = mu;
                }
                app = s == null ? null : s.app;
                m.ready = true;
                m.publish(s);
                Thread.sleep(1000);
            }
        }

        private State poll(PcMedia m, String name, String script) {
            String out = exec(3000, "osascript", "-e", script);
            if (out == null || out.isBlank()) return null;
            String[] f = out.trim().split("\t", -1);
            if (f.length < 7) return null;
            State s = new State(name, f[1], f[2], f[3], f[0].equalsIgnoreCase("playing"), num(f[4]), num(f[5]), System.currentTimeMillis(), true, true, true);
            if (!f[6].isBlank()) m.coverUrl(s.key(), f[6]);
            return s;
        }

        @Override
        public void command(String c) {
            String a = app == null ? "Spotify" : app;
            String verb = c.startsWith("seek ") ? "set player position to " + c.substring(5)
                    : c.equals("toggle") ? "playpause" : c.equals("next") ? "next track" : "previous track";
            exec(3000, "osascript", "-e", "tell application \"" + a + "\" to " + verb);
        }
    }
}
