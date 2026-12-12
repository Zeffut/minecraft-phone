package fr.zeffut.mcphone.client.net;

import com.google.gson.JsonObject;
import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.client.data.Photos;
import net.minecraft.client.Minecraft;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Photos des messages : envoyées en JPEG réduit (base64) au relais, téléchargées à la demande, gardées en cache
 * dans {@code config/mcphone/media/} ; les photos reçues sont aussi rangées dans la galerie.
 */
public final class Media {
    /** Taille max (côté le plus long) et poids max (base64) d'une photo envoyée. */
    private static final int MAX_SIDE = 720, MAX_B64 = 380_000;
    private static final Map<Long, BufferedImage> IMAGES = new ConcurrentHashMap<>();
    private static final Set<Long> REQUESTED = ConcurrentHashMap.newKeySet();
    private static final Set<Long> MISSING = ConcurrentHashMap.newKeySet();
    /** Photos reçues pas encore téléchargées (téléchargement auto désactivé) : « Toucher pour télécharger ». */
    private static final Set<Long> MANUAL = ConcurrentHashMap.newKeySet();
    private static final Set<Long> FORCED = ConcurrentHashMap.newKeySet();
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mcphone-media");
        t.setDaemon(true);
        return t;
    });

    public record Encoded(String base64, int w, int h) {}

    private Media() {}

    public static Path dir() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcphone").resolve("media");
    }

    /** Copie rangée dans la galerie d'une photo reçue (évite de la garder deux fois). */
    private static Path galleryFile(long id) { return Photos.phoneDir().toPath().resolve("Messages_" + id + ".jpg"); }

    /** Vide le cache des photos de messages en mémoire (après « Vider le cache »). */
    public static void clearMemory() { IMAGES.keySet().removeIf(k -> k > 0); REQUESTED.clear(); MANUAL.clear(); }

    static void put(long id, BufferedImage img) { IMAGES.put(id, img); }

    static BufferedImage get(long id) { return IMAGES.get(id); }

    /** Photo d'un message (null pendant le chargement). */
    public static BufferedImage image(long id) {
        if (id == 0) return null;
        BufferedImage img = IMAGES.get(id);
        if (img != null || id < 0) return img;
        // Photo pair-à-pair : jamais demandée au relais ; lue sur le disque, sinon elle arrive (ou attend) en direct.
        if (Chat.isP2p(id)) {
            if (REQUESTED.add(id)) IO.execute(() -> {
                for (Path f : new Path[]{dir().resolve(id + ".jpg"), galleryFile(id), Chat.outFile(id)}) {
                    try {
                        if (Files.exists(f)) { BufferedImage b = ImageIO.read(f.toFile()); if (b != null) { IMAGES.put(id, b); return; } }
                    } catch (Exception ignored) { }
                }
                REQUESTED.remove(id);
            });
            return null;
        }
        if (REQUESTED.add(id)) {
            IO.execute(() -> {
                for (Path f : new Path[]{dir().resolve(id + ".jpg"), galleryFile(id)}) {
                    try {
                        if (Files.exists(f)) {
                            BufferedImage b = ImageIO.read(f.toFile());
                            if (b != null) { IMAGES.put(id, b); return; }
                        }
                    } catch (Exception e) {
                        PhoneMod.LOG.debug("Photo {} illisible", f, e);
                    }
                }
                Minecraft.getInstance().execute(() -> {
                    if (!fr.zeffut.mcphone.client.data.PhoneData.get().settings.autoDownload && !FORCED.contains(id) && !sentByMe(id)) MANUAL.add(id);
                    else PhoneNet.send(Map.of("t", "media_get", "id", id));
                });
            });
        }
        return null;
    }

    private static boolean sentByMe(long id) {
        Online on = Online.get();
        for (Online.Msg x : on.messages) if (x.media() == id) return on.mine(x);
        return false;
    }

    /** Photo reçue en attente d'un toucher pour être téléchargée. */
    public static boolean needsTap(long id) { return MANUAL.contains(id); }

    /** Télécharge maintenant une photo reçue (toucher sur la bulle). */
    public static void download(long id) {
        MANUAL.remove(id);
        FORCED.add(id);
        PhoneNet.send(Map.of("t", "media_get", "id", id));
    }

    /** La photo n'existe plus sur le relais (purgée après 30 jours). */
    public static boolean missing(long id) { return MISSING.contains(id); }

    /** Réessaie plus tard (ex. après reconnexion). */
    public static void retry(long id) { REQUESTED.remove(id); MISSING.remove(id); }

    /** Réponse du relais à media_get. */
    static void received(JsonObject m, Online on) {
        long id = m.get("id").getAsLong();
        if (m.get("data") == null || m.get("data").isJsonNull()) { MISSING.add(id); return; }
        String b64 = m.get("data").getAsString();
        boolean mine = false;
        for (Online.Msg x : on.messages) if (x.media() == id) { mine = on.mine(x); break; }
        // Rangée une seule fois dans la galerie (décidé ici, sur le thread du jeu).
        boolean toGallery = !mine && fr.zeffut.mcphone.client.data.PhoneData.get().galleryMedia.add(id);
        if (toGallery) fr.zeffut.mcphone.client.data.PhoneData.save();
        IO.execute(() -> {
            try {
                byte[] bytes = Base64.getDecoder().decode(b64);
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
                if (img == null) { MISSING.add(id); return; }
                IMAGES.put(id, img);
                // Photo reçue : rangée une seule fois dans la galerie, qui sert aussi de cache (pas de doublon).
                // Si elle a été supprimée de la galerie, elle reste seulement dans le cache des messages.
                if (toGallery) {
                    Photos.saveBytes(bytes, "Messages_" + id + ".jpg");
                } else {
                    Files.createDirectories(dir());
                    Files.write(dir().resolve(id + ".jpg"), bytes);
                }
            } catch (Exception e) {
                PhoneMod.LOG.debug("Photo {} non enregistrée", id, e);
            }
        });
    }

    /** Copie en cache d'une photo envoyée en pair-à-pair (appelé hors du thread du jeu). */
    static void cache(long id, byte[] jpg) throws Exception {
        Files.createDirectories(dir());
        Files.write(dir().resolve(id + ".jpg"), jpg);
    }

    /** Photo reçue en pair-à-pair, complète : affichée, rangée une seule fois dans la galerie. Thread du jeu. */
    static void storeP2p(long id, byte[] bytes) {
        boolean toGallery = fr.zeffut.mcphone.client.data.PhoneData.get().galleryMedia.add(id);
        if (toGallery) fr.zeffut.mcphone.client.data.PhoneData.save();
        IO.execute(() -> {
            try {
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
                if (img == null) return;
                IMAGES.put(id, img);
                REQUESTED.add(id);
                if (toGallery) Photos.saveBytes(bytes, "Messages_" + id + ".jpg");
                else cache(id, bytes);
            } catch (Exception e) {
                PhoneMod.LOG.debug("Photo {} non enregistrée", id, e);
            }
        });
    }

    /** Envoi confirmé : la photo locale prend l'id du relais (et va dans le cache). */
    static void adopt(long id, BufferedImage img, long tmp) {
        IMAGES.put(id, img);
        IO.execute(() -> {
            try {
                Files.createDirectories(dir());
                byte[] jpg = jpeg(img, 0.8f);
                Files.write(dir().resolve(id + ".jpg"), jpg);
            } catch (Exception e) {
                PhoneMod.LOG.debug("Photo {} non mise en cache", id, e);
            }
            IMAGES.remove(tmp);
        });
    }

    /** Réduit et compresse en tâche de fond ; le résultat est rendu sur le thread du jeu (null si impossible). */
    public static void encode(BufferedImage src, Consumer<Encoded> done) {
        IO.execute(() -> {
            Encoded out = null;
            try {
                int side = MAX_SIDE;
                float q = 0.78f;
                for (int i = 0; i < 6 && out == null; i++) {
                    BufferedImage img = Photos.scale(src, side);
                    String b64 = Base64.getEncoder().encodeToString(jpeg(img, q));
                    if (b64.length() <= MAX_B64) out = new Encoded(b64, img.getWidth(), img.getHeight());
                    else { side = (int) (side * 0.8); q = Math.max(0.5f, q - 0.08f); }
                }
            } catch (Exception e) {
                PhoneMod.LOG.warn("Photo non compressée", e);
            }
            Encoded r = out;
            Minecraft.getInstance().execute(() -> done.accept(r));
        });
    }

    public static byte[] jpeg(BufferedImage img, float quality) throws Exception {
        BufferedImage rgb = img;
        if (img.getType() != BufferedImage.TYPE_INT_RGB) {
            rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
            rgb.getGraphics().drawImage(img, 0, 0, null);
        }
        ImageWriter w = ImageIO.getImageWritersByFormatName("jpg").next();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bos)) {
            w.setOutput(out);
            ImageWriteParam p = w.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(quality);
            w.write(null, new IIOImage(rgb, null, null), p);
        } finally {
            w.dispose();
        }
        return bos.toByteArray();
    }
}
