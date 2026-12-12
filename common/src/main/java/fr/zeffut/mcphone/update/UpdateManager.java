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
 * Mise à jour automatique depuis les releases GitHub du mod. Au lancement, EarlyUpdate s'en charge avant le jeu
 * (téléchargement, remplacement, relance). Ici, le filet de sécurité pendant la partie : cherche une version plus récente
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
    private UpdateManager() {}

    /** Chemin du jar du mod (donné par le loader) ; absent en développement. */
    public static void setOwnJar(Path p) { ownJar = p; }

    public static Status status() { return status; }

    public static String latest() { return latest; }

    public static String error() { return error; }

    /** Version Modrinth / CurseForge : pas de mise à jour automatique. */
    public static boolean storeBuild() { return EarlyUpdate.storeBuild(); }

    public static String loader() { return EarlyUpdate.loader(); }

    public static String mcVersion() { return EarlyUpdate.mcVersion(); }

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

    /** Tick client : vérification dès le démarrage du jeu (sans rien demander au joueur). */
    public static void tick() {
        if (!started) { started = true; check(); }
    }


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
        if (EarlyUpdate.handledVersion != null) { latest = EarlyUpdate.handledVersion; status = Status.READY; return; } // déjà programmée au lancement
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

    private static void run(Path jar) throws Exception {
        String current = PhoneMod.version().replaceAll("\\+.*", "");
        Object[] found = EarlyUpdate.best(EarlyUpdate.fetchReleases(Duration.ofSeconds(15)), current);
        if (found == null) { status = Status.UP_TO_DATE; return; }
        String best = (String) found[0];
        JsonObject bestAsset = (JsonObject) found[1];
        latest = best;
        status = Status.DOWNLOADING;
        String name = bestAsset.get("name").getAsString();
        Path dir = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcphone").resolve("update");
        Path dest = EarlyUpdate.download(bestAsset, dir, Duration.ofMinutes(2));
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

    static JsonObject pick(JsonArray assets) { return EarlyUpdate.pick(assets); }

    static int compare(String a, String b) { return EarlyUpdate.compare(a, b); }

    /** À la fermeture du jeu : lance le processus qui remplacera le jar. */
    static void install() {
        Path jar = selfJar();
        Path fresh = pendingJar;
        if (jar == null || fresh == null || !Files.exists(fresh)) return;
        try {
            EarlyUpdate.startSwapper(jar, fresh, jar.resolveSibling(pendingName), fresh.resolveSibling("update.log"), false, null);
        } catch (Exception e) {
            PhoneMod.LOG.warn("Installation de la mise à jour impossible", e);
        }
    }
}
