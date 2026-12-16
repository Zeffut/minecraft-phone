package fr.zeffut.mcphone.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
 * Outils de mise à jour partagés (liste des releases GitHub, choix du bon jar, téléchargement vérifié, programme de
 * remplacement). Aucune classe de Minecraft ici. Jusqu'à la 0.25.1, cette classe mettait aussi le mod à jour au
 * lancement en fermant puis relançant le jeu ; ce redémarrage a été retiré (voir run).
 */
public final class EarlyUpdate {
    static final String RELEASES = "https://api.github.com/repos/Zeffut/minecraft-phone/releases?per_page=20";
    private static final Logger LOG = LoggerFactory.getLogger("mcphone-update");
    static final Properties BUILD = new Properties();

    static {
        try (InputStream in = EarlyUpdate.class.getResourceAsStream("/mcphone-build.properties")) {
            if (in != null) BUILD.load(in);
        } catch (Exception ignored) { }
    }

    private EarlyUpdate() {}

    static String loader() { return BUILD.getProperty("loader", "fabric"); }

    static String mcVersion() { return BUILD.getProperty("mc", ""); }

    static boolean storeBuild() { return "true".equals(BUILD.getProperty("store")); }

    /**
     * Point d'entrée des loaders (pre-launch Fabric, constructeur NeoForge). Ne fait plus rien depuis la 0.25.2 :
     * fermer le jeu pour le relancer à jour faisait réapparaître le launcher, comme après un crash. La mise à jour
     * se fait maintenant pendant la partie (UpdateManager, avec une petite fenêtre de progression), s'installe à la
     * fermeture du jeu et sert dès le lancement suivant. Ne lève jamais d'exception.
     */
    public static void run(Path gameDir, Path ownJar, String version) {
        // Volontairement vide : plus aucun redémarrage du jeu.
    }

    /** Lit « autoUpdate » dans config/mcphone/phone.json sans charger le reste du mod. */
    private static boolean autoUpdateEnabled(Path gameDir) {
        try {
            Path f = gameDir.resolve("config").resolve("mcphone").resolve("phone.json");
            if (!Files.exists(f)) return true;
            JsonObject o = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
            JsonObject s = o.has("settings") && o.get("settings").isJsonObject() ? o.getAsJsonObject("settings") : o;
            return !s.has("autoUpdate") || s.get("autoUpdate").getAsBoolean();
        } catch (Exception e) {
            return true;
        }
    }

    static HttpClient http(Duration connect) {
        return HttpClient.newBuilder().connectTimeout(connect).followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    static JsonArray fetchReleases(Duration timeout) throws Exception {
        String url = System.getenv().getOrDefault("MCPHONE_UPDATE_URL", RELEASES);
        HttpResponse<String> r = http(timeout).send(HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                .header("Accept", "application/vnd.github+json").header("User-Agent", "mcphone-updater").build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new IllegalStateException("GitHub " + r.statusCode());
        return JsonParser.parseString(r.body()).getAsJsonArray();
    }

    /** {version, asset} de la meilleure release plus récente que la nôtre, ou null. */
    static Object[] best(JsonArray releases, String current) {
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
        return best == null ? null : new Object[] { best, bestAsset };
    }

    /** Télécharge et vérifie le jar ; renvoie son chemin dans le dossier de mise à jour. */
    static Path download(JsonObject asset, Path dir, Duration timeout) throws Exception {
        return download(asset, dir, timeout, null);
    }

    /** Idem, en signalant le nombre d'octets reçus au fur et à mesure (progress peut être null). */
    static Path download(JsonObject asset, Path dir, Duration timeout, java.util.function.LongConsumer progress) throws Exception {
        String name = asset.get("name").getAsString();
        Files.createDirectories(dir);
        Path part = dir.resolve(name + ".part"), dest = dir.resolve(name);
        if (Files.exists(dest) && asset.has("size") && Files.size(dest) == asset.get("size").getAsLong() && valid(dest)) return dest;
        HttpResponse<InputStream> d = http(Duration.ofSeconds(10)).send(HttpRequest.newBuilder(URI.create(asset.get("browser_download_url").getAsString()))
                .timeout(timeout).header("User-Agent", "mcphone-updater").build(), HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = d.body()) {
            if (d.statusCode() != 200) throw new IllegalStateException("téléchargement " + d.statusCode());
            try (var out = Files.newOutputStream(part)) {
                byte[] buf = new byte[32768];
                long got = 0;
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    got += n;
                    if (progress != null) progress.accept(got);
                }
            }
        }
        long size = asset.has("size") ? asset.get("size").getAsLong() : -1;
        if (size > 0 && Files.size(part) != size) throw new IllegalStateException("fichier incomplet");
        if (!valid(part)) throw new IllegalStateException("jar invalide");
        Files.move(part, dest, StandardCopyOption.REPLACE_EXISTING);
        return dest;
    }

    /** C'est bien notre mod, pour le bon loader. */
    private static boolean valid(Path jar) {
        try (ZipFile z = new ZipFile(jar.toFile())) {
            String meta = loader().equals("neoforge") ? "META-INF/neoforge.mods.toml" : "fabric.mod.json";
            return z.getEntry(meta) != null && z.getEntry("fr/zeffut/mcphone/update/Swapper.class") != null;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Lance le programme de remplacement (processus séparé, depuis une copie de sa seule classe : lancé depuis le
     * nouveau jar, Windows verrouillerait ce jar). Il attend la fermeture du jeu, remplace le jar, et relance si demandé.
     */
    static Process startSwapper(Path jar, Path fresh, Path dest, Path log, boolean relaunch, Path ready) throws Exception {
        String java = ProcessHandle.current().info().command().orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        Path javaw = Path.of(java).resolveSibling("javaw.exe"); // pas de fenêtre de console sous Windows
        if (Files.exists(javaw)) java = javaw.toString();
        String cp = fresh.toString();
        try {
            Path dir = fresh.resolveSibling("swapper");
            Path cls = dir.resolve("fr/zeffut/mcphone/update/Swapper.class");
            Files.createDirectories(cls.getParent());
            try (InputStream in = EarlyUpdate.class.getResourceAsStream("/fr/zeffut/mcphone/update/Swapper.class")) {
                if (in == null) throw new IllegalStateException("Swapper.class introuvable");
                Files.copy(in, cls, StandardCopyOption.REPLACE_EXISTING);
            }
            cp = dir.toString();
        } catch (Exception e) {
            LOG.warn("Copie du programme de mise à jour impossible, lancement depuis le jar", e);
        }
        Process p = new ProcessBuilder(java, "-cp", cp, "fr.zeffut.mcphone.update.Swapper",
                String.valueOf(ProcessHandle.current().pid()), jar.toString(), fresh.toString(), dest.toString(), log.toString(),
                relaunch ? "relaunch" : "-", System.getProperty("user.dir"), ready == null ? "-" : ready.toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        Swapper.log(log, "remplacement programmé : " + jar.getFileName() + " → " + dest.getFileName() + (relaunch ? " (avec relance)" : ""));
        return p;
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
}
