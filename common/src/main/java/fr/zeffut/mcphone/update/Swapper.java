package fr.zeffut.mcphone.update;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;

/**
 * Petit programme lancé à la fermeture du jeu (processus séparé, sans Minecraft) : attend que le jeu soit
 * fermé et que l'ancien jar ne soit plus verrouillé (Windows), le supprime, puis met le nouveau jar à sa place.
 * Usage : java -cp nouveau.jar fr.zeffut.mcphone.update.Swapper pid ancien.jar nouveau.jar destination.jar journal
 */
public final class Swapper {
    private Swapper() {}

    public static void main(String[] a) throws Exception {
        long pid = Long.parseLong(a[0]);
        Path old = Path.of(a[1]), fresh = Path.of(a[2]), dest = Path.of(a[3]);
        Path log = a.length > 4 ? Path.of(a[4]) : null;
        log(log, "attente de la fermeture du jeu (pid " + pid + ")");
        ProcessHandle.of(pid).ifPresent(p -> {
            try { p.onExit().get(); } catch (Exception ignored) { }
        });
        // Le jar peut rester verrouillé quelques secondes après la fermeture (antivirus, launcher…).
        long until = System.currentTimeMillis() + 180_000;
        while (true) {
            try {
                if (!Files.exists(fresh)) { log(log, "nouveau jar absent, abandon"); return; }
                Files.deleteIfExists(old);
                Files.move(fresh, dest, StandardCopyOption.REPLACE_EXISTING);
                log(log, "mise à jour installée : " + dest.getFileName());
                return;
            } catch (Exception e) {
                if (System.currentTimeMillis() > until) { log(log, "échec : " + e); return; }
                Thread.sleep(1000);
            }
        }
    }

    static void log(Path log, String msg) {
        if (log == null) return;
        try {
            Files.writeString(log, Instant.now() + " " + msg + System.lineSeparator(),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Exception ignored) { }
    }
}
