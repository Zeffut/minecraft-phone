package fr.zeffut.mcphone.client.data;

import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;

/** Photos du téléphone (dossier screenshots/mcphone) et captures F2, avec miniatures chargées en tâche de fond. */
public final class Photos {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mcphone-photos");
        t.setDaemon(true);
        return t;
    });
    private static final Map<String, BufferedImage> THUMBS = new ConcurrentHashMap<>();
    private static final Map<String, BufferedImage> FULL = new ConcurrentHashMap<>();
    private static final Set<String> LOADING = ConcurrentHashMap.newKeySet();
    private static List<File> cache;
    private static long cacheTime;
    private static boolean cacheAll;

    private Photos() {}

    public static File phoneDir() {
        return new File(new File(Minecraft.getInstance().gameDirectory, "screenshots"), "mcphone");
    }

    public static File screenshotsDir() { return new File(Minecraft.getInstance().gameDirectory, "screenshots"); }

    /** Liste des photos (les plus récentes d'abord). all = inclure les captures F2. */
    public static List<File> list(boolean all) {
        long now = System.currentTimeMillis();
        if (cache != null && cacheAll == all && now - cacheTime < 2000) return cache;
        List<File> out = new ArrayList<>();
        addPngs(phoneDir(), out);
        if (all) addPngs(screenshotsDir(), out);
        out.sort(Comparator.comparingLong(File::lastModified).reversed());
        cache = out; cacheTime = now; cacheAll = all;
        return out;
    }

    public static void invalidate() { cache = null; }

    private static void addPngs(File dir, List<File> out) {
        File[] fs = dir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".png") || n.toLowerCase(Locale.ROOT).endsWith(".jpg"));
        if (fs != null) out.addAll(Arrays.asList(fs));
    }

    /** Miniature (~200 px) ou null pendant le chargement. */
    public static BufferedImage thumb(File f) { return load(f, THUMBS, 200); }

    /** Image réduite pour l'affichage plein écran (~800 px). */
    public static BufferedImage full(File f) { return load(f, FULL, 800); }

    private static BufferedImage load(File f, Map<String, BufferedImage> map, int max) {
        String key = f.getAbsolutePath() + "@" + f.lastModified();
        BufferedImage img = map.get(key);
        if (img != null) return img;
        String lk = max + key;
        if (LOADING.add(lk)) {
            IO.execute(() -> {
                try {
                    // Vignettes : gardées compressées (JPEG ~10 Ko) sur le disque, pour ne pas relire les grandes photos.
                    File tf = max <= 200 ? new File(Storage.thumbs().toFile(), Integer.toHexString(key.hashCode()) + "_" + f.length() + ".jpg") : null;
                    if (tf != null && tf.exists()) {
                        BufferedImage t = ImageIO.read(tf);
                        if (t != null) { map.put(key, t); return; }
                    }
                    BufferedImage src = ImageIO.read(f);
                    if (src != null) {
                        BufferedImage sc = scale(src, max);
                        map.put(key, sc);
                        if (tf != null) {
                            tf.getParentFile().mkdirs();
                            java.nio.file.Files.write(tf.toPath(), fr.zeffut.mcphone.client.net.Media.jpeg(sc, 0.75f));
                        }
                    }
                } catch (Exception e) {
                    PhoneMod.LOG.debug("Lecture de {} impossible", f, e);
                } finally {
                    LOADING.remove(lk);
                }
            });
        }
        if (map.size() > 300) map.clear();
        return null;
    }

    public static BufferedImage scale(BufferedImage src, int max) {
        double s = Math.min(1, (double) max / Math.max(src.getWidth(), src.getHeight()));
        int w = Math.max(1, (int) (src.getWidth() * s)), h = Math.max(1, (int) (src.getHeight() * s));
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    /** Exécute une tâche lourde (effet de photo…) sur le fil des photos. */
    public static void background(Runnable r) { IO.execute(r); }

    /** Enregistre une photo en tâche de fond ; callback avec le fichier (ou null). */
    public static void save(BufferedImage img, java.util.function.Consumer<File> done) {
        IO.execute(() -> {
            File dir = phoneDir();
            dir.mkdirs();
            // Qualité (Réglages > Stockage) : efficace = JPEG 1600 px, haute = JPEG 2560 px, maximale = PNG sans perte.
            int q = PhoneData.get().settings.photoQuality;
            String ext = q >= 2 ? ".png" : ".jpg";
            String name = new SimpleDateFormat("yyyy-MM-dd_HH.mm.ss").format(new Date());
            File f = new File(dir, name + ext);
            for (int i = 2; f.exists(); i++) f = new File(dir, name + "_" + i + ext);
            try {
                if (q >= 2) ImageIO.write(img, "png", f);
                else java.nio.file.Files.write(f.toPath(), fr.zeffut.mcphone.client.net.Media.jpeg(scale(img, q == 0 ? 1600 : 2560), q == 0 ? 0.82f : 0.92f));
                invalidate();
                File ff = f;
                Minecraft.getInstance().execute(() -> done.accept(ff));
            } catch (Exception e) {
                PhoneMod.LOG.warn("Photo non enregistrée", e);
                Minecraft.getInstance().execute(() -> done.accept(null));
            }
        });
    }

    /** Enregistre un fichier déjà encodé (photo reçue par message) dans la galerie, sauf s'il y est déjà. */
    public static void saveBytes(byte[] data, String name) {
        try {
            File dir = phoneDir();
            dir.mkdirs();
            File f = new File(dir, name);
            if (f.exists()) return;
            java.nio.file.Files.write(f.toPath(), data);
            invalidate();
        } catch (Exception e) {
            PhoneMod.LOG.warn("Photo reçue non enregistrée", e);
        }
    }

    public static boolean delete(File f) {
        boolean ok = f.delete();
        invalidate();
        return ok;
    }
}
