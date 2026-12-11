package fr.zeffut.mcphone.update;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;

/**
 * Petit programme lancé à la fermeture du jeu (processus séparé, sans Minecraft) : attend que le jeu soit
 * fermé puis remplace l'ancien jar par le nouveau.
 * Usage : java -cp &lt;dossier ou jar&gt; fr.zeffut.mcphone.update.Swapper pid ancien.jar nouveau.jar destination.jar journal
 *
 * Ordre choisi pour ne jamais laisser le dossier mods sans le mod, ni avec deux versions à la fois :
 *  1. copie (et non déplacement) du nouveau jar vers « destination.jar.part » : sous Windows le nouveau jar peut
 *     être verrouillé (ancienne version de l'updater qui lançait ce programme depuis ce même jar, antivirus) ;
 *     une copie ne demande que la lecture. Fabric/NeoForge ignorent les fichiers qui ne finissent pas par .jar ;
 *  2. suppression de l'ancien jar (réessayée tant que Windows le verrouille) ;
 *  3. renommage du .part en .jar.
 * Si l'ancien jar reste verrouillé trop longtemps, on abandonne en le gardant (nouvel essai au prochain lancement).
 * Ce fichier ne doit dépendre d'aucune autre classe du mod : il est copié seul hors du jar avant d'être lancé.
 */
public final class Swapper {
    private Swapper() {}

    public static void main(String[] a) throws Exception {
        long pid = Long.parseLong(a[0]);
        Path old = Path.of(a[1]), fresh = Path.of(a[2]), dest = Path.of(a[3]);
        Path log = a.length > 4 ? Path.of(a[4]) : null;
        Path part = dest.resolveSibling(dest.getFileName() + ".part");
        log(log, "attente de la fermeture du jeu (pid " + pid + ")");
        ProcessHandle.of(pid).ifPresent(p -> {
            try { p.onExit().get(); } catch (Exception ignored) { }
        });
        long until = System.currentTimeMillis() + 180_000;
        boolean copied = false;
        Exception last = null;
        while (System.currentTimeMillis() < until) {
            try {
                if (!copied) {
                    if (!Files.exists(fresh)) { log(log, "nouveau jar absent, abandon"); return; }
                    Files.copy(fresh, part, StandardCopyOption.REPLACE_EXISTING);
                    if (Files.size(part) != Files.size(fresh)) throw new IllegalStateException("copie incomplète");
                    copied = true;
                }
                if (!old.equals(dest)) Files.deleteIfExists(old);
                move(part, dest);
                log(log, "mise à jour installée : " + dest.getFileName());
                try { Files.deleteIfExists(fresh); } catch (Exception ignored) { } // nettoyé au prochain lancement sinon
                return;
            } catch (Exception e) {
                last = e;
                Thread.sleep(1000);
            }
        }
        // Délai dépassé.
        if (Files.exists(old) && !old.equals(dest)) {
            try { Files.deleteIfExists(part); } catch (Exception ignored) { }
            log(log, "échec, ancienne version conservée (nouvel essai au prochain lancement) : " + last);
        } else {
            // L'ancien jar est parti : on installe le nouveau coûte que coûte.
            try {
                if (copied) move(part, dest); else Files.copy(fresh, dest, StandardCopyOption.REPLACE_EXISTING);
                log(log, "mise à jour installée (tardivement) : " + dest.getFileName());
            } catch (Exception e) {
                log(log, "échec : " + e);
            }
        }
    }

    private static void move(Path from, Path to) throws Exception {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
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
