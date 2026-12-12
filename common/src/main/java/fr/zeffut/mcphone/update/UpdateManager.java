package fr.zeffut.mcphone.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.client.data.PhoneData;
import net.minecraft.client.Minecraft;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Properties;
import java.util.zip.ZipFile;

/**
 * Mise à jour automatique depuis les releases GitHub du mod : au démarrage, cherche une version plus récente
 * pour la même version du jeu et le même loader, la télécharge, et l'installe à la fermeture du jeu
 * (un petit processus séparé remplace le jar une fois le jeu fermé, même si Windows le verrouillait).
 * Désactivée dans les versions publiées sur Modrinth / CurseForge (leurs règles l'interdisent).
 */
public final class UpdateManager {
    public enum Status { IDLE, DISABLED, CHECKING, UP_TO_DATE, DOWNLOADING, READY, ERROR }

    private static final String RELEASES = "https://api.github.com/repos/Zeffut/minecraft-phone/releases?per_page=20";

    private static volatile Status status = Status.IDLE;
    private static volatile String latest = "";
    private static volatile String error = "";
    private static Path ownJar;
    private static Path pendingJar;
    private static String pendingName;
    private static boolean started, started2, hookInstalled;
    private static long firstTick;
    private static final Properties BUILD = new Properties();

    static {
        try (InputStream in = UpdateManager.class.getResourceAsStream("/mcphone-build.properties")) {
            if (in != null) BUILD.load(in);
        } catch (Exception ignored) { }
    }

    private UpdateManager() {}

    /** Chemin du jar du mod (donné par le loader) ; absent en développement. */
    public static void setOwnJar(Path p) { ownJar = p; }

    public static Status status() { return status; }

    public static String latest() { return latest; }

    public static String error() { return error; }

    /** Version Modrinth / CurseForge : pas de mise à jour automatique. */
    public static boolean storeBuild() { return "true".equals(BUILD.getProperty("store")); }

    public static String loader() { return BUILD.getProperty("loader", "fabric"); }

    public static String mcVersion() { return BUILD.getProperty("mc", ""); }

    /** Texte d'état pour les réglages. */
    public static String describe() {
        String v = "Version " + PhoneMod.version().replaceAll("\\+.*", "");
        return switch (status) {
            case DISABLED -> v + " · mise à jour automatique désactivée";
            case CHECKING -> v + " · recherche de mise à jour…";
            case UP_TO_DATE -> v + " · à jour";
            case DOWNLOADING -> v + " · téléchargement de la " + latest + "…";
            case READY -> v + " · " + latest + " installée à la fermeture du jeu";
            case ERROR -> v + " · mise à jour impossible (" + error + ")";
            default -> v;
        };
    }

    /** Tick client : vérification dès le démarrage du jeu, puis proposition de redémarrer depuis l'écran titre. */
    public static void tick() {
        if (!started) { started = true; check(); }
        if (status == Status.READY && !prompted) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.gui.screen() instanceof net.minecraft.client.gui.screens.TitleScreen title && mc.level == null) {
                prompted = true;
                mc.gui.setScreen(new net.minecraft.client.gui.screens.ConfirmScreen(yes -> {
                    if (yes) { relaunch = true; mc.stop(); }
                    else mc.gui.setScreen(title);
                }, net.minecraft.network.chat.Component.literal("Minecraft Phone " + latest + " est prête"),
                        net.minecraft.network.chat.Component.literal("Redémarrer maintenant pour l'installer ? Le jeu se ferme et se relance tout seul."
                                + " (Sinon, elle s'installera quand tu fermeras le jeu.)"),
                        net.minecraft.network.chat.Component.literal("Redémarrer maintenant"),
                        net.minecraft.network.chat.Component.literal("Plus tard")));
            }
        }
    }

    private static boolean prompted;
    private static volatile boolean relaunch;

    /**
     * Ménage au démarrage :
     *  - OneClient (et d'autres launchers) gardent une photo du dossier mods ; quand un jar suivi disparaît,
     *    ils le remettent en « .jar.disabled » au lancement suivant. On supprime ces copies désactivées de nos
     *    anciennes versions (le launcher les oublie ensuite) ;
     *  - jars téléchargés déjà installés ou périmés, .part abandonnés.
     */
    static void housekeeping(Path jar) {
        try {
            Path mods = jar.getParent();
            String prefix = "mcphone-" + loader() + "-";
            String own = jar.getFileName().toString();
            try (var files = Files.list(mods)) {
                for (Path f : (Iterable<Path>) files::iterator) {
                    String n = f.getFileName().toString();
                    if (!n.startsWith(prefix) || n.equals(own)) continue;
                    if (n.endsWith(".jar.disabled") || n.endsWith(".jar.part")) {
                        try { Files.deleteIfExists(f); PhoneMod.LOG.info("Ancienne version retirée : {}", n); } catch (Exception ignored) { }
                    }
                }
            }
            Path dir = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcphone").resolve("update");
            if (!Files.isDirectory(dir)) return;
            String current = PhoneMod.version().replaceAll("\\+.*", "");
            try (var files = Files.list(dir)) {
                for (Path f : (Iterable<Path>) files::iterator) {
                    String n = f.getFileName().toString();
                    if (n.endsWith(".part") || n.endsWith(".jar") && compare(versionOf(n), current) <= 0) {
                        try { Files.deleteIfExists(f); } catch (Exception ignored) { }
                    }
                }
            }
        } catch (Exception e) {
            PhoneMod.LOG.debug("Ménage de mise à jour : {}", e.toString());
        }
    }

    /** « mcphone-fabric-0.12.2+mc26.3.jar » → « 0.12.2 ». */
    static String versionOf(String name) {
        String s = name.replaceFirst("^mcphone-[a-z]+-", "").replaceFirst("\\.jar$", "");
        return s.replaceAll("\\+.*", "");
    }

    /** Vérifie (en arrière-plan) et télécharge la mise à jour s'il y en a une. */
    public static void check() {
        Path self = selfJar();
        if (self != null && !started2) { started2 = true; housekeeping(self); }
        if (storeBuild() || !PhoneData.get().settings.autoUpdate) { status = Status.DISABLED; return; }
        Path jar = selfJar();
        if (jar == null) { status = Status.DISABLED; return; } // développement : pas de jar à remplacer
        if (status == Status.CHECKING || status == Status.DOWNLOADING || status == Status.READY) return;
        status = Status.CHECKING;
        Thread t = new Thread(() -> {
            try {
                run(jar);
            } catch (Exception e) {
                status = Status.ERROR;
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                PhoneMod.LOG.warn("Mise à jour automatique : {}", e.toString());
            }
        }, "mcphone-update");
        t.setDaemon(true);
        t.start();
    }

    private static Path selfJar() {
        String forced = System.getenv("MCPHONE_UPDATE_SELF"); // tests
        if (forced != null && !forced.isBlank()) return Path.of(forced);
        Path p = ownJar;
        return p != null && Files.isRegularFile(p) && p.toString().endsWith(".jar") ? p : null;
    }

    private static HttpClient http() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    private static void run(Path jar) throws Exception {
        String url = System.getenv().getOrDefault("MCPHONE_UPDATE_URL", RELEASES);
        HttpResponse<String> r = http().send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                .header("Accept", "application/vnd.github+json").header("User-Agent", "mcphone-updater").build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new IllegalStateException("GitHub " + r.statusCode());
        JsonArray releases = JsonParser.parseString(r.body()).getAsJsonArray();
        String current = PhoneMod.version().replaceAll("\\+.*", "");
        String best = null;
        JsonObject bestAsset = null;
        for (JsonElement e : releases) {
            JsonObject rel = e.getAsJsonObject();
            if (rel.has("draft") && rel.get("draft").getAsBoolean()) continue;
            String v = rel.get("tag_name").getAsString().replaceFirst("^v", "");
            if (compare(v, current) <= 0 || best != null && compare(v, best) <= 0) continue;
            JsonObject asset = pick(rel.getAsJsonArray("assets"));
            if (asset == null) continue;
            best = v;
            bestAsset = asset;
        }
        if (best == null) { status = Status.UP_TO_DATE; return; }
        latest = best;
        status = Status.DOWNLOADING;
        String name = bestAsset.get("name").getAsString();
        Path dir = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcphone").resolve("update");
        Files.createDirectories(dir);
        Path part = dir.resolve(name + ".part"), dest = dir.resolve(name);
        HttpResponse<Path> d = http().send(HttpRequest.newBuilder(URI.create(bestAsset.get("browser_download_url").getAsString()))
                .timeout(Duration.ofMinutes(2)).header("User-Agent", "mcphone-updater").build(), HttpResponse.BodyHandlers.ofFile(part));
        if (d.statusCode() != 200) throw new IllegalStateException("téléchargement " + d.statusCode());
        long size = bestAsset.has("size") ? bestAsset.get("size").getAsLong() : -1;
        if (size > 0 && Files.size(part) != size) throw new IllegalStateException("fichier incomplet");
        // Vérifie que c'est bien notre mod, pour le bon loader.
        try (ZipFile z = new ZipFile(part.toFile())) {
            String meta = loader().equals("neoforge") ? "META-INF/neoforge.mods.toml" : "fabric.mod.json";
            if (z.getEntry(meta) == null || z.getEntry("fr/zeffut/mcphone/update/Swapper.class") == null) throw new IllegalStateException("jar invalide");
        }
        Files.move(part, dest, StandardCopyOption.REPLACE_EXISTING);
        synchronized (UpdateManager.class) {
            pendingJar = dest;
            pendingName = name;
            if (!hookInstalled) {
                hookInstalled = true;
                Runtime.getRuntime().addShutdownHook(new Thread(UpdateManager::install, "mcphone-update-install"));
            }
        }
        status = Status.READY;
        PhoneMod.LOG.info("Mise à jour {} téléchargée, installée à la fermeture du jeu", best);
        Minecraft.getInstance().execute(() -> fr.zeffut.mcphone.client.PhoneHud.notify("settings", "Mise à jour " + latest,
                "Téléchargée : elle sera installée quand tu fermeras le jeu."));
    }

    /** Jar de la release qui correspond à notre loader et à notre version du jeu. */
    static JsonObject pick(JsonArray assets) {
        String prefix = "mcphone-" + loader() + "-";
        String mc = mcVersion();
        JsonObject plain = null;
        for (JsonElement e : assets) {
            JsonObject a = e.getAsJsonObject();
            String n = a.get("name").getAsString();
            if (!n.startsWith(prefix) || !n.endsWith(".jar") || n.endsWith("-sources.jar") || n.contains("-dev")) continue;
            if (n.contains("+mc")) {
                if (!mc.isEmpty() && n.endsWith("+mc" + mc + ".jar")) return a;
            } else if (plain == null) plain = a; // ancien nommage sans version du jeu : même cible que nous
        }
        return plain;
    }

    /** Compare deux versions « 1.2.3 ». */
    static int compare(String a, String b) {
        String[] x = a.split("[.-]"), y = b.split("[.-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    private static int num(String s) {
        try { return Integer.parseInt(s.replaceAll("\\D.*", "")); } catch (Exception e) { return 0; }
    }

    /** À la fermeture du jeu : lance le processus qui remplacera le jar. */
    static void install() {
        Path jar = selfJar();
        Path fresh = pendingJar;
        if (jar == null || fresh == null || !Files.exists(fresh)) return;
        try {
            Path dest = jar.resolveSibling(pendingName);
            Path log = fresh.resolveSibling("update.log");
            String java = ProcessHandle.current().info().command().orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            // Sous Windows, javaw évite d'ouvrir une fenêtre de console.
            Path javaw = Path.of(java).resolveSibling("javaw.exe");
            if (Files.exists(javaw)) java = javaw.toString();
            // Le programme de remplacement tourne depuis une copie de sa seule classe, hors du nouveau jar :
            // lancé depuis le nouveau jar, Windows verrouillait ce jar et empêchait de le mettre en place.
            String cp = fresh.toString();
            try {
                Path dir = fresh.resolveSibling("swapper");
                Path cls = dir.resolve("fr/zeffut/mcphone/update/Swapper.class");
                Files.createDirectories(cls.getParent());
                try (InputStream in = UpdateManager.class.getResourceAsStream("/fr/zeffut/mcphone/update/Swapper.class")) {
                    if (in == null) throw new IllegalStateException("Swapper.class introuvable");
                    Files.copy(in, cls, StandardCopyOption.REPLACE_EXISTING);
                }
                cp = dir.toString();
            } catch (Exception e) {
                PhoneMod.LOG.warn("Copie du programme de mise à jour impossible, lancement depuis le jar", e);
            }
            new ProcessBuilder(java, "-cp", cp, Swapper.class.getName(),
                    String.valueOf(ProcessHandle.current().pid()), jar.toString(), fresh.toString(), dest.toString(), log.toString(),
                    relaunch ? "relaunch" : "-", System.getProperty("user.dir"))
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            Swapper.log(log, "jeu fermé, remplacement de " + jar.getFileName() + " par " + pendingName);
        } catch (Exception e) {
            PhoneMod.LOG.warn("Installation de la mise à jour impossible", e);
        }
    }
}
