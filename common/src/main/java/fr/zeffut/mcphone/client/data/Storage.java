package fr.zeffut.mcphone.client.data;

import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.client.net.Media;
import fr.zeffut.mcphone.client.net.Online;
import net.minecraft.client.Minecraft;

import java.io.File;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * Stockage du téléphone (Réglages > Stockage) : espace utilisé par catégorie, nettoyage du cache,
 * suppression automatique des anciens médias et messages.
 */
public final class Storage {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mcphone-storage");
        t.setDaemon(true);
        return t;
    });
    private static volatile Usage last;
    private static volatile boolean scanning;
    private static long lastPurge;

    private Storage() {}

    /** Une catégorie de la barre d'espace utilisé. */
    public record Part(String name, long bytes, int files, java.awt.Color color) {}

    public record Usage(List<Part> parts, long total, long free, long when) {}

    public static Usage last() { return last; }

    public static boolean scanning() { return scanning; }

    static Path root() { return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcphone"); }

    public static Path heads() { return root().resolve("heads2"); }

    public static Path thumbs() { return root().resolve("thumbs"); }

    /** Calcule l'espace utilisé en tâche de fond (résultat dans {@link #last()}). */
    public static void scan() {
        if (scanning) return;
        scanning = true;
        int msgCount = Online.get().messages.size();
        long msgChars = 0;
        for (Online.Msg m : Online.get().messages) msgChars += (m.body() == null ? 0 : m.body().length()) + 60;
        long msgBytes = msgChars;
        IO.execute(() -> {
            try {
                long[] own = new long[2], recv = new long[2];
                File[] photos = Photos.phoneDir().listFiles();
                if (photos != null) for (File f : photos) {
                    if (!f.isFile()) continue;
                    long[] t = f.getName().startsWith("Messages_") ? recv : own;
                    t[0] += f.length();
                    t[1]++;
                }
                long[] media = sizeOf(Media.dir()), voice = sizeOf(fr.zeffut.mcphone.client.net.VoiceNotes.dir()), heads = sizeOf(heads()), th = sizeOf(thumbs());
                long json = 0;
                try { json = Files.size(root().resolve("phone.json")); } catch (Exception ignored) { }
                List<Part> parts = new ArrayList<>();
                parts.add(new Part(fr.zeffut.mcphone.client.ui.I18n.N_("Photos"), own[0], (int) own[1], new java.awt.Color(0xFFD60A)));
                parts.add(new Part(fr.zeffut.mcphone.client.ui.I18n.N_("Médias reçus"), recv[0] + media[0] + voice[0], (int) (recv[1] + media[1] + voice[1]), new java.awt.Color(0x34C759)));
                parts.add(new Part(fr.zeffut.mcphone.client.ui.I18n.N_("Messages"), msgBytes + json, msgCount, new java.awt.Color(0x0A84FF)));
                parts.add(new Part(fr.zeffut.mcphone.client.ui.I18n.N_("Cache"), heads[0] + th[0], (int) (heads[1] + th[1]), new java.awt.Color(0x8E8E93)));
                long total = 0;
                for (Part p : parts) total += p.bytes();
                long free = 0;
                try { free = Files.getFileStore(Minecraft.getInstance().gameDirectory.toPath()).getUsableSpace(); } catch (Exception ignored) { }
                last = new Usage(parts, total, free, System.currentTimeMillis());
            } catch (Exception e) {
                PhoneMod.LOG.debug("Calcul du stockage impossible", e);
            } finally {
                scanning = false;
            }
        });
    }

    private static long[] sizeOf(Path dir) {
        long[] out = new long[2];
        if (!Files.isDirectory(dir)) return out;
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) { out[0] += a.size(); out[1]++; return FileVisitResult.CONTINUE; }
            });
        } catch (Exception ignored) { }
        return out;
    }

    /** Vide le cache (têtes de skin, vignettes, photos de messages qui peuvent être retéléchargées). */
    public static void clearCache(Consumer<Long> done) {
        IO.execute(() -> {
            long freed = 0;
            freed += deleteAll(heads(), null);
            freed += deleteAll(thumbs(), null);
            freed += deleteAll(Media.dir(), null);
            long f = freed;
            Minecraft.getInstance().execute(() -> {
                Media.clearMemory();
                fr.zeffut.mcphone.client.net.SkinHeads.clearMemory();
                scan();
                done.accept(f);
            });
        });
    }

    /** Supprime les fichiers d'un dossier (plus vieux que before ms si non nul). Retourne les octets libérés. */
    private static long deleteAll(Path dir, Long before) {
        long[] freed = {0};
        if (!Files.isDirectory(dir)) return 0;
        try (var s = Files.list(dir)) {
            s.forEach(f -> {
                try {
                    if (!Files.isRegularFile(f)) return;
                    if (before != null && Files.getLastModifiedTime(f).toMillis() >= before) return;
                    long n = Files.size(f);
                    Files.delete(f);
                    freed[0] += n;
                } catch (Exception ignored) { }
            });
        } catch (Exception ignored) { }
        return freed[0];
    }

    /** Date limite des messages et médias gardés (0 = tout garder). */
    public static long cutoff() {
        int d = PhoneData.get().settings.keepDays;
        return d <= 0 ? 0 : System.currentTimeMillis() - d * 86_400_000L;
    }

    /**
     * Suppression automatique (au plus une fois par heure, ou tout de suite si force) : photos reçues et cache
     * plus anciens que la durée choisie ; doublons du cache déjà rangés dans la galerie.
     */
    public static void autoClean(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastPurge < 3_600_000L) return;
        lastPurge = now;
        long cut = cutoff();
        IO.execute(() -> {
            try {
                // Doublons : une photo reçue rangée dans la galerie n'a pas besoin d'une copie dans le cache.
                File[] cached = Media.dir().toFile().listFiles();
                if (cached != null) for (File f : cached) {
                    if (new File(Photos.phoneDir(), "Messages_" + f.getName()).exists()) f.delete();
                }
                // Vignettes orphelines ou trop nombreuses.
                File[] th = thumbs().toFile().listFiles();
                if (th != null && th.length > 600) {
                    Arrays.sort(th, Comparator.comparingLong(File::lastModified));
                    for (int i = 0; i < th.length - 400; i++) th[i].delete();
                }
                if (cut > 0) {
                    deleteAll(Media.dir(), cut);
                    deleteAll(fr.zeffut.mcphone.client.net.VoiceNotes.dir(), cut); // messages vocaux aussi vieux que les messages supprimés
                    File[] photos = Photos.phoneDir().listFiles((d, n) -> n.startsWith("Messages_"));
                    if (photos != null) for (File f : photos) if (f.lastModified() < cut) f.delete();
                    Photos.invalidate();
                }
            } catch (Exception e) {
                PhoneMod.LOG.debug("Nettoyage du stockage impossible", e);
            }
        });
    }

    public static String format(long bytes) {
        if (bytes <= 0) return fr.zeffut.mcphone.client.ui.I18n.tr("%.0f Ko", 0.0);
        if (bytes < 1024) return fr.zeffut.mcphone.client.ui.I18n.tr("%d o", bytes);
        if (bytes < 1024 * 1024) return fr.zeffut.mcphone.client.ui.I18n.tr("%.0f Ko", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return fr.zeffut.mcphone.client.ui.I18n.tr("%.1f Mo", bytes / 1048576.0);
        return fr.zeffut.mcphone.client.ui.I18n.tr("%.2f Go", bytes / 1073741824.0);
    }
}
