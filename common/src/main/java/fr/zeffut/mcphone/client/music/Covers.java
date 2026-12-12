package fr.zeffut.mcphone.client.music;

import fr.zeffut.mcphone.client.ui.Ui;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/** Pochettes : vraies images, disques pixelisés du jeu, ou pochette générée. */
public final class Covers {
    private static final Map<String, BufferedImage> DISC = new HashMap<>();

    private Covers() {}

    /** Pochette d'un disque : fond dégradé + texture du disque agrandie (pixels nets). */
    public static BufferedImage discCover(Track t, int size) {
        String k = t.id + "@" + size;
        synchronized (DISC) {
            BufferedImage c = DISC.get(k);
            if (c != null) return c;
        }
        BufferedImage art = Library.get().discArt(t);
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        Color base = art != null ? dominant(art) : Ui.colorFor(t.title);
        g.setPaint(new GradientPaint(0, 0, Ui.mix(base, Color.WHITE, 0.25), size, size, Ui.mix(base, Color.BLACK, 0.55)));
        g.fillRect(0, 0, size, size);
        if (art != null) {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            int s = size * 3 / 4, o = (size - s) / 2;
            g.setColor(new Color(0, 0, 0, 60));
            g.drawImage(shadow(art), o + size / 40, o + size / 30, s, s, null);
            g.drawImage(art, o, o, s, s, null);
        } else {
            g.setColor(new Color(0x1C1C1E));
            g.fillOval(size / 5, size / 5, size * 3 / 5, size * 3 / 5);
            g.setColor(Ui.mix(base, Color.WHITE, 0.3));
            g.fillOval(size * 2 / 5, size * 2 / 5, size / 5, size / 5);
        }
        g.dispose();
        synchronized (DISC) { DISC.put(k, out); }
        return out;
    }

    private static BufferedImage shadow(BufferedImage src) {
        BufferedImage s = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < src.getHeight(); y++)
            for (int x = 0; x < src.getWidth(); x++) s.setRGB(x, y, ((src.getRGB(x, y) >>> 24) * 70 / 255) << 24);
        return s;
    }

    /** Couleur dominante (moyenne des pixels saturés). */
    static Color dominant(BufferedImage img) {
        long r = 0, g = 0, b = 0, n = 0;
        int step = Math.max(1, img.getWidth() / 24);
        for (int y = 0; y < img.getHeight(); y += step)
            for (int x = 0; x < img.getWidth(); x += step) {
                int p = img.getRGB(x, y);
                if ((p >>> 24) < 128) continue;
                int R = p >> 16 & 255, G = p >> 8 & 255, B = p & 255;
                int max = Math.max(R, Math.max(G, B)), min = Math.min(R, Math.min(G, B));
                int w = 1 + (max - min) / 16; // les couleurs vives comptent plus
                r += (long) R * w; g += (long) G * w; b += (long) B * w; n += w;
            }
        if (n == 0) return new Color(0x5E5CE6);
        return new Color((int) (r / n), (int) (g / n), (int) (b / n));
    }

    /** Couleur d'ambiance d'un morceau (pour le fond du lecteur). */
    public static Color tint(Track t, BufferedImage cover) {
        if (cover != null) return dominant(cover);
        if (t != null && t.kind == Track.Kind.DISC) {
            BufferedImage art = Library.get().discArt(t);
            if (art != null) return dominant(art);
        }
        return Ui.colorFor(t == null ? "?" : t.title);
    }

    /** Pochette à afficher pour un morceau (null = dessiner la pochette générée). */
    public static BufferedImage of(Track t, int size) {
        if (t == null) return null;
        if (t.kind == Track.Kind.DISC) return discCover(t, size);
        Library.get().cover(t);
        return t.cover;
    }

    /** Pochette générée (dégradé + disque vinyle) pour les morceaux sans image. */
    public static void generated(Graphics2D g, String seed, double x, double y, double s) {
        Color c = Ui.colorFor(seed == null ? "?" : seed);
        g.setPaint(new GradientPaint((float) x, (float) y, Ui.mix(c, Color.WHITE, 0.25), (float) (x + s), (float) (y + s), Ui.mix(c, Color.BLACK, 0.35)));
        g.fill(new RoundRectangle2D.Double(x, y, s, s, s * 0.2, s * 0.2));
        Ui.circle(g, new Color(0x1C1C1E), x + s / 2, y + s / 2, s * 0.32);
        Ui.circle(g, Ui.mix(c, Color.WHITE, 0.3), x + s / 2, y + s / 2, s * 0.1);
        Ui.circle(g, new Color(0x1C1C1E), x + s / 2, y + s / 2, s * 0.03);
    }

    /** Pochette compressée en JPEG (≤ 240 px) et encodée en base64 pour l'écoute en groupe. */
    static String encodeForShare(byte[] bytes, BufferedImage img) {
        try {
            BufferedImage src = img != null ? img : Tags.image(bytes);
            if (src == null) return null;
            int s = 240;
            double k = Math.min(1, s / (double) Math.max(src.getWidth(), src.getHeight()));
            int w = Math.max(1, (int) (src.getWidth() * k)), h = Math.max(1, (int) (src.getHeight() * k));
            BufferedImage rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, img != null ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, w, h, null);
            g.dispose();
            for (float q = 0.85f; q >= 0.3f; q -= 0.15f) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageWriter wr = ImageIO.getImageWritersByFormatName("jpg").next();
                ImageWriteParam p = wr.getDefaultWriteParam();
                p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                p.setCompressionQuality(q);
                try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(out)) {
                    wr.setOutput(ios);
                    wr.write(null, new IIOImage(rgb, null, null), p);
                }
                wr.dispose();
                String b64 = Base64.getEncoder().encodeToString(out.toByteArray());
                if (b64.length() < 150_000) return b64;
            }
        } catch (Exception ignored) { }
        return null;
    }
}
