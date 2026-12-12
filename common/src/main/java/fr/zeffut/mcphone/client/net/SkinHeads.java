package fr.zeffut.mcphone.client.net;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Têtes de skin des joueurs (visage 8x8 + calque du chapeau) pour les avatars des contacts.
 * Téléchargées depuis les serveurs de Mojang à partir de l'UUID, puis gardées en cache sur le disque (1 jour).
 */
public final class SkinHeads {
    private static final long TTL = 24 * 3600_000L;
    private static final Map<String, BufferedImage> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> PENDING = new ConcurrentHashMap<>();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "mcphone-skins");
        t.setDaemon(true);
        return t;
    });
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    private SkinHeads() {}

    /** Oublie les têtes en mémoire (après « Vider le cache ») : elles seront rechargées. */
    public static void clearMemory() { CACHE.clear(); PENDING.clear(); }

    /** Visage 8x8 (null tant qu'il n'est pas chargé, ou si le joueur n'a pas de skin connu). */
    public static BufferedImage face(String uuid) {
        if (uuid == null || !uuid.matches("[0-9a-fA-F]{32}")) return null;
        String id = uuid.toLowerCase();
        BufferedImage img = CACHE.get(id);
        if (img != null) return img;
        Long since = PENDING.get(id);
        if (since == null || System.currentTimeMillis() - since > 10 * 60_000L) {
            PENDING.put(id, System.currentTimeMillis());
            POOL.execute(() -> load(id));
        }
        return null;
    }

    private static Path file(String id) {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcphone").resolve("heads2").resolve(id + ".png"); // heads2 : anciennes têtes noires à refaire
    }

    private static void load(String id) {
        try {
            Path f = file(id);
            if (Files.exists(f) && System.currentTimeMillis() - Files.getLastModifiedTime(f).toMillis() < TTL) {
                BufferedImage img = ImageIO.read(f.toFile());
                if (img != null) { CACHE.put(id, img); return; }
            }
            BufferedImage skin = download(id);
            if (skin == null) {
                // Hors ligne : on garde l'ancienne tête si on en a une.
                if (Files.exists(f)) { BufferedImage img = ImageIO.read(f.toFile()); if (img != null) CACHE.put(id, img); }
                return;
            }
            BufferedImage face = crop(skin);
            Files.createDirectories(f.getParent());
            ImageIO.write(face, "png", f.toFile());
            CACHE.put(id, face);
        } catch (Exception e) {
            PhoneMod.LOG.debug("Tête de skin indisponible pour {}", id, e);
        }
    }

    /** Propriété « textures » du profil : d'abord la liste des joueurs du serveur (aucune requête), sinon Mojang. */
    private static String texturesOf(String id) throws Exception {
        try {
            var conn = Minecraft.getInstance().getConnection();
            java.util.UUID uuid = java.util.UUID.fromString(id.replaceFirst("(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})", "$1-$2-$3-$4-$5"));
            var info = conn == null ? null : conn.getPlayerInfo(uuid);
            if (info != null) for (var p : info.getProfile().properties().get("textures")) return p.value();
        } catch (Throwable ignored) { }
        HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create("https://sessionserver.mojang.com/session/minecraft/profile/" + id))
                .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200 || r.body().isBlank()) return null;
        JsonObject profile = JsonParser.parseString(r.body()).getAsJsonObject();
        for (var e : profile.getAsJsonArray("properties")) {
            JsonObject p = e.getAsJsonObject();
            if ("textures".equals(p.get("name").getAsString())) return p.get("value").getAsString();
        }
        return null;
    }

    private static BufferedImage download(String id) throws Exception {
        String value = texturesOf(id);
        if (value == null) return null;
        {
            JsonObject tex = JsonParser.parseString(new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("textures");
            if (tex == null || !tex.has("SKIN")) return null;
            String url = tex.getAsJsonObject("SKIN").get("url").getAsString();
            if (!url.startsWith("http://textures.minecraft.net/") && !url.startsWith("https://textures.minecraft.net/")) return null;
            HttpResponse<byte[]> img = HTTP.send(HttpRequest.newBuilder(URI.create(url.replace("http://", "https://")))
                    .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofByteArray());
            if (img.statusCode() != 200) return null;
            return ImageIO.read(new ByteArrayInputStream(img.body()));
        }
    }

    /** Visage (8,8) + chapeau (40,8) de la texture de skin. */
    static BufferedImage crop(BufferedImage skin) {
        int s = skin.getWidth() / 64; // skins HD
        BufferedImage out = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        // Comme le jeu (« Notch transparency hack ») : un calque de chapeau sans aucun pixel transparent est
        // ignoré. Beaucoup de skins le remplissent de noir opaque, ce qui donnait des têtes toutes noires.
        boolean useHat = false;
        if (skin.getHeight() >= 16 * s) {
            outer:
            for (int y = 0; y < 16 * s; y++)
                for (int x = 32 * s; x < 64 * s; x++)
                    if ((skin.getRGB(x, y) >>> 24) < 128) { useHat = true; break outer; }
        }
        for (int y = 0; y < 8; y++)
            for (int x = 0; x < 8; x++) {
                int base = skin.getRGB((8 + x) * s, (8 + y) * s) | 0xFF000000;
                int hat = useHat ? skin.getRGB((40 + x) * s, (8 + y) * s) : 0;
                int a = hat >>> 24;
                if (a > 0) {
                    int r = (((hat >> 16) & 255) * a + ((base >> 16) & 255) * (255 - a)) / 255;
                    int g = (((hat >> 8) & 255) * a + ((base >> 8) & 255) * (255 - a)) / 255;
                    int b = ((hat & 255) * a + (base & 255) * (255 - a)) / 255;
                    base = 0xFF000000 | r << 16 | g << 8 | b;
                }
                out.setRGB(x, y, base);
            }
        return out;
    }

    /** Pour les tests : injecte une tête. */
    public static void put(String uuid, BufferedImage skin) { CACHE.put(uuid.toLowerCase(), crop(skin)); }
}
