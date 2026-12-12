package fr.zeffut.mcphone.client.data;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.Arrays;

/** Effets des photos : arrière-plan flouté du mode Portrait (avec la profondeur du monde quand elle est connue). */
public final class PhotoFx {
    private PhotoFx() {}

    /**
     * Mode Portrait : le sujet au centre reste net, ce qui est plus loin (ou beaucoup plus près) est flouté
     * d'autant plus qu'il s'éloigne du plan de mise au point. Sans profondeur : flou progressif autour du centre.
     */
    public static BufferedImage portrait(BufferedImage src, float[] depth) {
        BufferedImage img = toRgb(src);
        int w = img.getWidth(), h = img.getHeight();
        int[] px = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
        float[] coc = new float[w * h];
        if (depth != null && depth.length == w * h) {
            float mn = Float.MAX_VALUE, mx = 0;
            for (float d : depth) { mn = Math.min(mn, d); mx = Math.max(mx, d); }
            fr.zeffut.mcphone.PhoneMod.LOG.info("Portrait : profondeur {} .. {} m", mn, mx);
            if (mx - mn < 0.5f) depth = null; // carte vide (pilote) : flou autour du centre
        }
        if (depth != null && depth.length == w * h) {
            // Mise au point : profondeur du sujet au centre (médiane d'une petite zone).
            int bw = Math.max(1, w / 3), bh = Math.max(1, (int) (h / 2.5));
            float[] sample = new float[bw * bh];
            int k = 0;
            for (int y = (h - bh) / 2; y < (h + bh) / 2 && k < sample.length; y++)
                for (int x = (w - bw) / 2; x < (w + bw) / 2 && k < sample.length; x++) sample[k++] = depth[y * w + x];
            Arrays.sort(sample, 0, k);
            float zf = k == 0 ? 3 : sample[k / 10]; // plutôt le plus proche : c'est souvent le sujet
            for (int i = 0; i < coc.length; i++) {
                double z = depth[i];
                double c = Math.abs(1 - zf / z); // cercle de confusion d'un vrai objectif
                coc[i] = (float) clamp((c - 0.10) / 0.45);
            }
        } else {
            double cx = w / 2.0, cy = h * 0.45, rx = w * 0.30, ry = h * 0.38;
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    double dx = (x - cx) / rx, dy = (y - cy) / ry;
                    coc[y * w + x] = (float) clamp((Math.sqrt(dx * dx + dy * dy) - 0.75) / 0.6);
                }
        }
        // Le masque est adouci pour éviter les halos durs autour du sujet.
        coc = blurMask(coc, w, h, Math.max(2, w / 180));
        BufferedImage blurred = blur(img, Math.max(6, Math.max(w, h) / 110));
        int[] bp = ((DataBufferInt) blurred.getRaster().getDataBuffer()).getData();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        int[] op = ((DataBufferInt) out.getRaster().getDataBuffer()).getData();
        for (int i = 0; i < op.length; i++) {
            float a = coc[i];
            int p = px[i], q = bp[i];
            int r = (int) (((p >> 16) & 255) * (1 - a) + ((q >> 16) & 255) * a);
            int g = (int) (((p >> 8) & 255) * (1 - a) + ((q >> 8) & 255) * a);
            int b = (int) ((p & 255) * (1 - a) + (q & 255) * a);
            op[i] = (r << 16) | (g << 8) | b;
        }
        return out;
    }

    private static double clamp(double v) { return Math.max(0, Math.min(1, v)); }

    private static BufferedImage toRgb(BufferedImage src) {
        return copy(src); // copie : l'image source peut être une sous-image recadrée
    }

    private static BufferedImage copy(BufferedImage src) {
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(src, 0, 0, null);
        g.dispose();
        return out;
    }

    /** Flou « bokeh » : réduction, trois flous boîte (≈ gaussien), puis agrandissement doux. */
    private static BufferedImage blur(BufferedImage img, int radius) {
        int f = 4;
        int sw = Math.max(1, img.getWidth() / f), sh = Math.max(1, img.getHeight() / f);
        BufferedImage small = Photos.scale(img, Math.max(sw, sh));
        sw = small.getWidth(); sh = small.getHeight();
        int[] p = ((DataBufferInt) small.getRaster().getDataBuffer()).getData();
        int r = Math.max(1, radius / f);
        for (int pass = 0; pass < 3; pass++) { boxH(p, sw, sh, r); boxV(p, sw, sh, r); }
        BufferedImage out = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(small, 0, 0, img.getWidth(), img.getHeight(), null);
        g.dispose();
        return out;
    }

    private static void boxH(int[] p, int w, int h, int r) {
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            int o = y * w;
            long sr = 0, sg = 0, sb = 0;
            for (int x = -r; x <= r; x++) { int c = p[o + Math.max(0, Math.min(w - 1, x))]; sr += (c >> 16) & 255; sg += (c >> 8) & 255; sb += c & 255; }
            int n = 2 * r + 1;
            for (int x = 0; x < w; x++) {
                row[x] = (int) (sr / n) << 16 | (int) (sg / n) << 8 | (int) (sb / n);
                int a = p[o + Math.min(w - 1, x + r + 1)], b = p[o + Math.max(0, x - r)];
                sr += ((a >> 16) & 255) - ((b >> 16) & 255); sg += ((a >> 8) & 255) - ((b >> 8) & 255); sb += (a & 255) - (b & 255);
            }
            System.arraycopy(row, 0, p, o, w);
        }
    }

    private static void boxV(int[] p, int w, int h, int r) {
        int[] col = new int[h];
        for (int x = 0; x < w; x++) {
            long sr = 0, sg = 0, sb = 0;
            for (int y = -r; y <= r; y++) { int c = p[Math.max(0, Math.min(h - 1, y)) * w + x]; sr += (c >> 16) & 255; sg += (c >> 8) & 255; sb += c & 255; }
            int n = 2 * r + 1;
            for (int y = 0; y < h; y++) {
                col[y] = (int) (sr / n) << 16 | (int) (sg / n) << 8 | (int) (sb / n);
                int a = p[Math.min(h - 1, y + r + 1) * w + x], b = p[Math.max(0, y - r) * w + x];
                sr += ((a >> 16) & 255) - ((b >> 16) & 255); sg += ((a >> 8) & 255) - ((b >> 8) & 255); sb += (a & 255) - (b & 255);
            }
            for (int y = 0; y < h; y++) p[y * w + x] = col[y];
        }
    }

    private static float[] blurMask(float[] m, int w, int h, int r) {
        float[] a = m.clone(), b = new float[m.length];
        for (int pass = 0; pass < 2; pass++) {
            for (int y = 0; y < h; y++) {
                float s = 0;
                for (int x = -r; x <= r; x++) s += a[y * w + Math.max(0, Math.min(w - 1, x))];
                for (int x = 0; x < w; x++) {
                    b[y * w + x] = s / (2 * r + 1);
                    s += a[y * w + Math.min(w - 1, x + r + 1)] - a[y * w + Math.max(0, x - r)];
                }
            }
            for (int x = 0; x < w; x++) {
                float s = 0;
                for (int y = -r; y <= r; y++) s += b[Math.max(0, Math.min(h - 1, y)) * w + x];
                for (int y = 0; y < h; y++) {
                    a[y * w + x] = s / (2 * r + 1);
                    s += b[Math.min(h - 1, y + r + 1) * w + x] - b[Math.max(0, y - r) * w + x];
                }
            }
        }
        // Le sujet reste net : on ne laisse pas le flou du masque « baver » sur lui.
        for (int i = 0; i < a.length; i++) a[i] = Math.min(a[i], m[i] + 0.25f);
        return a;
    }
}
