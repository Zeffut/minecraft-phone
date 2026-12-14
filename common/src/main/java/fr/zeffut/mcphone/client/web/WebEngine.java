package fr.zeffut.mcphone.client.web;

import fr.zeffut.mcphone.PhoneMod;
import org.cef.CefApp;
import org.cef.CefClient;
import org.cef.CefSettings;
import org.cef.SystemBootstrap;
import org.cef.handler.CefAppHandlerAdapter;

import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Moteur web du téléphone : un vrai Chromium (JCEF), téléchargé au premier lancement d'une app web
 * (≈ 150-170 Mo, une seule fois pour toutes les instances du jeu) puis démarré sans fenêtre.
 * Les pages sont dessinées hors écran ({@link WebView}).
 */
public final class WebEngine {
    /** Version des fichiers natifs : doit correspondre exactement à jcef-api embarqué dans le jar. */
    public static final String TAG = "jcef-17e805a+cef-152.0.6+g708dc14+chromium-152.0.7977.83";
    private static final String[] MIRRORS = {
            "https://repo1.maven.org/maven2",
            "https://repo.maven.apache.org/maven2",
            "https://maven-central.storage-download.googleapis.com/maven2",
    };
    /** Navigateur mobile : les sites servent leur version téléphone. */
    public static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/152.0.0.0 Mobile Safari/537.36";

    public enum State { IDLE, DOWNLOADING, EXTRACTING, STARTING, READY, ERROR, UNSUPPORTED }

    private static volatile State state = State.IDLE;
    private static volatile double progress;
    private static volatile long downloaded, total;
    private static volatile String error;
    private static volatile CefApp app;
    private static Thread worker;

    private WebEngine() {}

    public static State state() { return state; }
    /** Avancement du téléchargement (0..1), ou -1 s'il est inconnu. */
    public static double progress() { return progress; }
    public static long downloaded() { return downloaded; }
    public static long total() { return total; }
    public static String error() { return error; }
    public static boolean ready() { return state == State.READY; }

    /** Déjà téléchargé sur ce PC (rien à télécharger au prochain lancement). */
    public static boolean installed() {
        Path d = installDir();
        return d != null && Files.exists(d.resolve("mcphone.ok"));
    }

    /** Plateforme des fichiers natifs (ex. windows-amd64), ou null si Chromium n'est pas proposé ici. */
    static String platform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String a = arch.equals("amd64") || arch.equals("x86_64") ? "amd64" : arch.equals("aarch64") || arch.equals("arm64") ? "arm64" : null;
        if (a == null) return null;
        if (os.contains("win")) return "windows-" + a;
        if (os.contains("linux")) return "linux-" + a;
        // macOS : Chromium doit tourner sur le fil principal de l'application, déjà pris par le jeu.
        return null;
    }

    /** Dossier commun à toutes les instances du jeu (le gros téléchargement n'est fait qu'une fois). */
    static Path baseDir() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String home = System.getProperty("user.home", ".");
        Path base;
        if (os.contains("win")) {
            String local = System.getenv("LOCALAPPDATA");
            base = Paths.get(local != null && !local.isEmpty() ? local : home, "mcphone");
        } else {
            String xdg = System.getenv("XDG_CACHE_HOME");
            base = Paths.get(xdg != null && !xdg.isEmpty() ? xdg : home + "/.cache", "mcphone");
        }
        String override = System.getProperty("mcphone.web.dir", System.getenv("MCPHONE_WEB_DIR"));
        return override != null && !override.isEmpty() ? Paths.get(override) : base;
    }

    static Path installDir() {
        String p = platform();
        return p == null ? null : baseDir().resolve("chromium").resolve(p + "-" + TAG.replaceAll("[^A-Za-z0-9.+-]", "_"));
    }

    /** Démarre le moteur (téléchargement si besoin) en arrière-plan. Sans effet s'il tourne déjà. */
    public static synchronized void start() {
        if (state == State.READY || state == State.DOWNLOADING || state == State.EXTRACTING || state == State.STARTING) return;
        if (platform() == null) { state = State.UNSUPPORTED; return; }
        error = null;
        progress = -1;
        state = installed() ? State.STARTING : State.DOWNLOADING;
        worker = new Thread(WebEngine::run, "mcphone-web");
        worker.setDaemon(true);
        worker.start();
    }

    private static void run() {
        try {
            Path dir = installDir();
            if (!installed()) install(dir);
            state = State.STARTING;
            init(dir);
            state = State.READY;
            PhoneMod.LOG.info("Moteur web prêt ({})", app.getVersion() != null ? app.getVersion().getChromeVersion() : TAG);
        } catch (Throwable t) {
            PhoneMod.LOG.error("Moteur web indisponible", t);
            error = t.getMessage() != null ? t.getMessage() : t.toString();
            state = State.ERROR;
        }
    }

    // ---- Téléchargement ---------------------------------------------------------------------------

    private static void install(Path dir) throws Exception {
        state = State.DOWNLOADING;
        String plat = platform();
        String art = "jcef-natives-" + plat;
        String tag = java.net.URLEncoder.encode(TAG, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%2B");
        Files.createDirectories(dir.getParent());
        Path jar = dir.getParent().resolve(art + ".jar.part");
        HttpClient http = HttpClient.newBuilder().proxy(java.net.ProxySelector.getDefault()).followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build();
        Exception last = null;
        boolean ok = false;
        for (String m : MIRRORS) {
            String url = m + "/me/friwi/" + art + "/" + tag + "/" + art + "-" + tag + ".jar";
            try {
                String sha1 = null;
                try {
                    HttpResponse<String> s = http.send(HttpRequest.newBuilder(URI.create(url + ".sha1")).timeout(Duration.ofSeconds(20)).build(),
                            HttpResponse.BodyHandlers.ofString());
                    if (s.statusCode() == 200) sha1 = s.body().trim().split("\\s+")[0].toLowerCase(Locale.ROOT);
                } catch (Exception ignored) { }
                download(http, url, jar);
                if (sha1 != null && !sha1.equals(sha1(jar))) throw new IOException("Fichier corrompu (empreinte SHA-1 différente)");
                ok = true;
                break;
            } catch (Exception e) {
                last = e;
                PhoneMod.LOG.warn("Téléchargement du moteur web depuis {} impossible : {}", m, e.toString());
            }
        }
        if (!ok) throw new IOException("Téléchargement impossible : " + (last != null ? last.getMessage() : "?"), last);
        state = State.EXTRACTING;
        progress = -1;
        Path tmp = dir.resolveSibling(dir.getFileName() + ".tmp");
        deleteTree(tmp);
        Files.createDirectories(tmp);
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(Files.newInputStream(jar)))) {
            ZipEntry e;
            boolean found = false;
            while ((e = zip.getNextEntry()) != null) {
                if (e.getName().endsWith(".tar.gz")) {
                    untar(new GZIPInputStream(zip, 1 << 16), tmp);
                    found = true;
                    break;
                }
            }
            if (!found) throw new IOException("Archive du moteur web invalide");
        }
        Files.writeString(tmp.resolve("mcphone.ok"), TAG);
        deleteTree(dir);
        Files.move(tmp, dir, StandardCopyOption.ATOMIC_MOVE);
        Files.deleteIfExists(jar);
        // Anciennes versions du moteur : place libérée.
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir.getParent())) {
            for (Path p : ds) if (!p.equals(dir) && p.getFileName().toString().startsWith(plat + "-")) deleteTree(p);
        } catch (Exception ignored) { }
    }

    private static void download(HttpClient http, String url, Path to) throws Exception {
        HttpResponse<InputStream> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(30)).build(),
                HttpResponse.BodyHandlers.ofInputStream());
        if (r.statusCode() != 200) { r.body().close(); throw new IOException("HTTP " + r.statusCode()); }
        total = r.headers().firstValueAsLong("content-length").orElse(-1);
        downloaded = 0;
        try (InputStream in = r.body(); OutputStream out = new BufferedOutputStream(Files.newOutputStream(to), 1 << 16)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                downloaded += n;
                progress = total > 0 ? Math.min(1, downloaded / (double) total) : -1;
            }
        }
    }

    private static String sha1(Path f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        try (InputStream in = Files.newInputStream(f)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return HexFormat.of().formatHex(md.digest());
    }

    /** Lecteur tar minimal (fichiers et dossiers, noms longs GNU/ustar). */
    private static void untar(InputStream in, Path dest) throws IOException {
        byte[] hdr = new byte[512];
        String longName = null;
        while (true) {
            if (in.readNBytes(hdr, 0, 512) < 512) break;
            boolean empty = true;
            for (byte b : hdr) if (b != 0) { empty = false; break; }
            if (empty) break;
            String name = str(hdr, 0, 100);
            long size = octal(hdr, 124, 12);
            int mode = (int) octal(hdr, 100, 8);
            char type = (char) hdr[156];
            String prefix = str(hdr, 345, 155);
            if (!prefix.isEmpty() && hdr[257] == 'u') name = prefix + "/" + name;
            if (longName != null) { name = longName; longName = null; }
            long padded = (size + 511) / 512 * 512;
            if (type == 'L') {
                byte[] b = in.readNBytes((int) padded);
                longName = str(b, 0, (int) size);
                continue;
            }
            Path out = dest.resolve(name).normalize();
            if (!out.startsWith(dest)) throw new IOException("Chemin invalide dans l'archive : " + name);
            if (type == '5') {
                Files.createDirectories(out);
            } else if (type == '0' || type == 0) {
                Files.createDirectories(out.getParent());
                try (OutputStream o = new BufferedOutputStream(Files.newOutputStream(out), 1 << 16)) {
                    long left = size;
                    byte[] buf = new byte[1 << 16];
                    while (left > 0) {
                        int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                        if (n < 0) throw new EOFException();
                        o.write(buf, 0, n);
                        left -= n;
                    }
                }
                if ((mode & 0111) != 0) out.toFile().setExecutable(true, false);
                in.skipNBytes(padded - size);
                continue;
            }
            in.skipNBytes(padded);
        }
    }

    private static String str(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && end < b.length && b[end] != 0) end++;
        return new String(b, off, end - off, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static long octal(byte[] b, int off, int len) {
        String s = str(b, off, len).trim();
        return s.isEmpty() ? 0 : Long.parseLong(s, 8);
    }

    private static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) return;
        try (var walk = Files.walk(p)) {
            for (Path q : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(q);
        }
    }

    // ---- Démarrage ----------------------------------------------------------------------------------

    private static void init(Path dir) throws Exception {
        boolean win = platform().startsWith("windows");
        // Bibliothèques natives chargées depuis le dossier du moteur (même chargeur de classes que org.cef).
        SystemBootstrap.setLoader(name -> {
            File f = dir.resolve(System.mapLibraryName(name)).toFile();
            if (f.exists()) System.load(f.getAbsolutePath());
            else {
                try { System.loadLibrary(name); } catch (UnsatisfiedLinkError ignored) { }
            }
        });
        try { System.loadLibrary("jawt"); } catch (UnsatisfiedLinkError e) { PhoneMod.LOG.debug("jawt : {}", e.getMessage()); }
        if (win) {
            System.load(dir.resolve("chrome_elf.dll").toAbsolutePath().toString());
            System.load(dir.resolve("libcef.dll").toAbsolutePath().toString());
            System.load(dir.resolve("jcef.dll").toAbsolutePath().toString());
        } else {
            System.load(dir.resolve("libjcef.so").toAbsolutePath().toString());
        }
        List<String> args = new ArrayList<>(List.of(
                "--no-first-run", "--no-default-browser-check", "--disable-gpu", "--disable-gpu-compositing",
                "--autoplay-policy=no-user-gesture-required", "--disable-features=Translate,MediaRouter,HardwareMediaKeyHandling",
                "--hide-scrollbars", "--password-store=basic", "--use-mock-keychain"));
        if (!win) args.add("--no-sandbox");
        String proxy = System.getenv("MCPHONE_WEB_PROXY"); // tests en conteneur : proxy HTTP obligatoire
        if (proxy != null && !proxy.isEmpty()) args.add("--proxy-server=" + proxy);
        String[] a = args.toArray(new String[0]);
        if (!CefApp.startup(a)) throw new IllegalStateException("Chromium n'a pas démarré (startup)");
        if (!win) System.load(dir.resolve("libcef.so").toAbsolutePath().toString());

        CefSettings s = new CefSettings();
        s.windowless_rendering_enabled = true;
        s.user_agent = USER_AGENT;
        Path profile = net.minecraft.client.Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcphone").resolve("web");
        Files.createDirectories(profile);
        s.root_cache_path = profile.toAbsolutePath().toString();
        s.cache_path = profile.resolve("profile").toAbsolutePath().toString();
        s.persist_session_cookies = true;
        s.log_severity = CefSettings.LogSeverity.LOGSEVERITY_ERROR;
        s.log_file = profile.resolve("chromium.log").toAbsolutePath().toString();
        s.locale = locale();
        s.browser_subprocess_path = dir.resolve(win ? "jcef_helper.exe" : "jcef_helper").toAbsolutePath().toString();
        s.resources_dir_path = dir.toAbsolutePath().toString();
        s.locales_dir_path = dir.resolve("locales").toAbsolutePath().toString();

        CountDownLatch ready = new CountDownLatch(1);
        CefApp.addAppHandler(new CefAppHandlerAdapter(a) {
            @Override public void stateHasChanged(CefApp.CefAppState st) {
                if (st == CefApp.CefAppState.INITIALIZED) ready.countDown();
            }
        });
        app = CefApp.getInstance(a, s);
        // JCEF n'initialise Chromium qu'à la création du premier client : on le fait tout de suite pour savoir s'il démarre.
        CefClient warm = app.createClient();
        if (CefApp.getState() != CefApp.CefAppState.INITIALIZED && !ready.await(60, TimeUnit.SECONDS)) {
            StringBuilder dump = new StringBuilder();
            for (var e : Thread.getAllStackTraces().entrySet()) {
                String n = e.getKey().getName();
                if (!n.contains("AWT") && !n.contains("mcphone-web") && !n.contains("cef") && !n.contains("Render")) continue;
                dump.append("\n").append(n).append(" ").append(e.getKey().getState());
                for (StackTraceElement el : e.getValue()) dump.append("\n    at ").append(el);
            }
            PhoneMod.LOG.error("Chromium ne répond pas (état {}) :{}", CefApp.getState(), dump);
            throw new IllegalStateException("Chromium ne répond pas");
        }
        warm.dispose();
        Runtime.getRuntime().addShutdownHook(new Thread(WebEngine::shutdown, "mcphone-web-stop"));
    }

    private static String locale() {
        try {
            String code = net.minecraft.client.Minecraft.getInstance().getLanguageManager().getSelected(); // ex. fr_fr
            String[] p = code.split("_");
            return p.length == 2 ? p[0] + "-" + p[1].toUpperCase(Locale.ROOT) : p[0];
        } catch (Throwable t) {
            return "en-US";
        }
    }

    /** Nouveau client Chromium (un par vue). */
    static CefClient newClient() {
        if (app == null) throw new IllegalStateException("Moteur web non démarré");
        return app.createClient();
    }

    /** Arrête Chromium (fermeture du jeu). */
    public static void shutdown() {
        CefApp a = app;
        if (a == null) return;
        app = null;
        state = State.IDLE;
        Thread t = new Thread(() -> { try { a.dispose(); } catch (Throwable ignored) { } }, "mcphone-web-dispose");
        t.setDaemon(true);
        t.start();
        try { t.join(3000); } catch (InterruptedException ignored) { }
    }
}
