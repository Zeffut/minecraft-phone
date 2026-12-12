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
        boolean relaunch = a.length > 5 && a[5].equals("relaunch");
        Path cwd = a.length > 6 ? Path.of(a[6]) : null;
        // Relance demandée : on lit la ligne de commande du jeu tant qu'il tourne encore.
        Runnable restart = relaunch ? prepareRelaunch(pid, cwd, log) : null;
        // Mise à jour au lancement : le jeu attend ce signal pour se fermer (« ok ») ou continuer (« fail »).
        if (a.length > 7 && !a[7].equals("-")) {
            try { Files.writeString(Path.of(a[7]), restart != null ? "ok" : "fail"); } catch (Exception ignored) { }
        }
        log(log, "attente de la fermeture du jeu (pid " + pid + ")");
        ProcessHandle.of(pid).ifPresent(p -> {
            try { p.onExit().get(); } catch (Exception ignored) { }
        });
        try { swap(old, fresh, dest, part, log); }
        finally {
            if (restart != null) {
                try { restart.run(); log(log, "jeu relancé"); } catch (Exception e) { log(log, "relance impossible : " + e); }
            }
        }
    }

    /** Prépare la relance du jeu à l'identique (même commande, même dossier). Windows et Linux ; ailleurs, rien. */
    static Runnable prepareRelaunch(long pid, Path cwd, Path log) {
        String os = System.getProperty("os.name", "").toLowerCase();
        try {
            if (os.contains("win")) {
                String q = "[Console]::OutputEncoding=[Text.Encoding]::UTF8; $p=Get-CimInstance Win32_Process -Filter 'ProcessId=" + pid + "';"
                        + " $p.ExecutablePath; $p.CommandLine";
                Process pr = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", q).redirectErrorStream(true).start();
                String[] out = new String(pr.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\\r?\\n", 2);
                pr.waitFor();
                if (out.length < 2) { log(log, "ligne de commande du jeu introuvable"); return null; }
                String exe = out[0].trim(), cmd = out[1].trim();
                // On retire le programme (premier élément, entre guillemets ou non) : il reste les arguments tels quels.
                String args = cmd.startsWith("\"") ? cmd.substring(cmd.indexOf('"', 1) + 1) : cmd.contains(" ") ? cmd.substring(cmd.indexOf(' ')) : "";
                Path ps1 = Files.createTempFile("mcphone-relance", ".ps1");
                String dir = cwd != null ? cwd.toString() : ".";
                Files.writeString(ps1, "Start-Process -FilePath '" + exe.replace("'", "''") + "' -ArgumentList '" + args.trim().replace("'", "''")
                        + "' -WorkingDirectory '" + dir.replace("'", "''") + "'\r\n", java.nio.charset.StandardCharsets.UTF_8);
                return () -> {
                    try {
                        new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", ps1.toString())
                                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor();
                    } catch (Exception e) { throw new RuntimeException(e); }
                };
            }
            if (os.contains("linux")) {
                byte[] raw = Files.readAllBytes(Path.of("/proc/" + pid + "/cmdline"));
                java.util.List<String> args = new java.util.ArrayList<>();
                int start = 0;
                for (int i = 0; i < raw.length; i++) if (raw[i] == 0) { args.add(new String(raw, start, i - start, java.nio.charset.StandardCharsets.UTF_8)); start = i + 1; }
                if (args.isEmpty()) return null;
                return () -> {
                    try {
                        ProcessBuilder b = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
                        if (cwd != null) b.directory(cwd.toFile());
                        b.start();
                    } catch (Exception e) { throw new RuntimeException(e); }
                };
            }
        } catch (Exception e) {
            log(log, "préparation de la relance impossible : " + e);
        }
        return null;
    }

    private static void swap(Path old, Path fresh, Path dest, Path part, Path log) throws Exception {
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
