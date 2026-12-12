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
 * Mise à jour au lancement, avant que Minecraft ne démarre (comme Essential) : appelée très tôt par le loader
 * (pre-launch Fabric, constructeur NeoForge), elle cherche une version plus récente et, s'il y en a une, la
 * télécharge, ferme ce lancement, remplace le jar et relance le jeu à l'identique avec la nouvelle version.
 * Le joueur ne voit aucune question : le jeu s'ouvre directement à jour.
 * Aucune classe de Minecraft ici : on est appelé avant qu'elles ne soient chargées.
 * En cas de souci (réseau lent, relance impossible…), on laisse le jeu démarrer et la mise à jour classique
 * (installation à la fermeture) prend le relais.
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

    /** Une mise à jour est déjà téléchargée et son installation programmée (pour UpdateManager). */
    static volatile String handledVersion;

    private EarlyUpdate() {}

    static String loader() { return BUILD.getProperty("loader", "fabric"); }

    static String mcVersion() { return BUILD.getProperty("mc", ""); }

    static boolean storeBuild() { return "true".equals(BUILD.getProperty("store")); }

    /** Point d'entrée des loaders. Ne lève jamais d'exception. */
    public static void run(Path gameDir, Path ownJar, String version) {
        try {
            String forced = System.getenv("MCPHONE_UPDATE_SELF"); // tests
            if (forced != null && !forced.isBlank()) ownJar = Path.of(forced);
            if (storeBuild() || ownJar == null || !Files.isRegularFile(ownJar) || !ownJar.toString().endsWith(".jar")) return;
            if (System.getenv("MCPHONE_NO_EARLY_UPDATE") != null || !autoUpdateEnabled(gameDir)) return;
            Path dir = gameDir.resolve("config").resolve("mcphone").resolve("update");
            Files.createDirectories(dir);
            // Garde-fou contre une boucle de relances : au plus une tentative toutes les 10 minutes.
            Path stamp = dir.resolve("early.stamp");
            if (Files.exists(stamp) && System.currentTimeMillis() - Files.getLastModifiedTime(stamp).toMillis() < 600_000) {
                LOG.info("Mise à jour au lancement déjà tentée il y a peu, on démarre normalement");
                return;
            }
            String current = version.replaceAll("\\+.*", "");
            long t0 = System.currentTimeMillis();
            JsonArray releases = fetchReleases(Duration.ofSeconds(4));
            Object[] best = best(releases, current);
            if (best == null) { LOG.info("Minecraft Phone {} est à jour ({} ms)", current, System.currentTimeMillis() - t0); return; }
            String v = (String) best[0];
            JsonObject asset = (JsonObject) best[1];
            String name = asset.get("name").getAsString();
            LOG.info("Minecraft Phone {} disponible : téléchargement avant le lancement du jeu", v);
            Path fresh = download(asset, dir, Duration.ofSeconds(90));
            Files.writeString(stamp, v);
            Path dest = ownJar.resolveSibling(name);
            Path ready = dir.resolve("relaunch.ready");
            Files.deleteIfExists(ready);
            Process p = startSwapper(ownJar, fresh, dest, dir.resolve("update.log"), true, ready);
            handledVersion = v;
            // On attend que le programme de remplacement ait noté la ligne de commande du jeu (pour le relancer).
            long until = System.currentTimeMillis() + 15_000;
            String state = null;
            while (System.currentTimeMillis() < until && p.isAlive()) {
                if (Files.exists(ready)) { state = Files.readString(ready).trim(); if (!state.isEmpty()) break; }
                Thread.sleep(50);
            }
            if (!"ok".equals(state)) {
                // Relance impossible : le remplacement se fera à la fermeture du jeu (le programme attend déjà).
                LOG.warn("Relance automatique indisponible ({}), la {} s'installera à la fermeture du jeu", state, v);
                return;
            }
            LOG.info("Mise à jour {} prête ({} ms) : redémarrage du jeu avec la nouvelle version", v, System.currentTimeMillis() - t0);
            System.exit(0);
        } catch (Throwable e) {
            LOG.warn("Mise à jour au lancement impossible, démarrage normal : {}", e.toString());
        }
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
        String name = asset.get("name").getAsString();
        Files.createDirectories(dir);
        Path part = dir.resolve(name + ".part"), dest = dir.resolve(name);
        if (Files.exists(dest) && asset.has("size") && Files.size(dest) == asset.get("size").getAsLong() && valid(dest)) return dest;
        HttpResponse<Path> d = http(Duration.ofSeconds(10)).send(HttpRequest.newBuilder(URI.create(asset.get("browser_download_url").getAsString()))
                .timeout(timeout).header("User-Agent", "mcphone-updater").build(), HttpResponse.BodyHandlers.ofFile(part));
        if (d.statusCode() != 200) throw new IllegalStateException("téléchargement " + d.statusCode());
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
