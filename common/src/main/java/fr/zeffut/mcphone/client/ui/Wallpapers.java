package fr.zeffut.mcphone.client.ui;

import fr.zeffut.mcphone.client.data.PhoneData;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;

/** Fonds d'écran : 6 fonds intégrés ou une photo de la galerie. */
public final class Wallpapers {
    public static final int COUNT = 6;
    public static final String[] NAMES = {I18n.N_("Plaines"), I18n.N_("Nuit"), I18n.N_("Désert"), I18n.N_("Océan"), I18n.N_("Ciel"), I18n.N_("Aurore")};
    private static final boolean[] DARK = {false, true, false, true, false, false};

    private static String photoPath = "";
    private static BufferedImage photo;
    private static boolean photoDark;

    private Wallpapers() {}

    public static BufferedImage builtin(int i) { return Ui.image("wallpapers/" + Math.floorMod(i, COUNT)); }

    /** Image du fond d'écran choisi (photo de la galerie ou fond intégré). */
    static BufferedImage current() {
        BufferedImage img = photo();
        return img != null ? img : builtin(PhoneData.get().settings.wallpaper);
    }

    public static void draw(Graphics2D g) {
        BufferedImage img = current();
        Ui.drawCover(g, img, 0, 0, Ui.W, Ui.H, 0);
        // Mode sombre : le fond d'écran est assombri, comme sur iPhone (« L'apparence sombre assombrit le fond d'écran »).
        if (Ui.dark()) Ui.fill(g, new java.awt.Color(0, 0, 0, 105), 0, 0, Ui.W, Ui.H, 0);
    }

    public static boolean isDark() {
        if (Ui.dark()) return true;
        return photo() != null ? photoDark : DARK[Math.floorMod(PhoneData.get().settings.wallpaper, COUNT)];
    }

    /** Synchronisé : aussi appelé par le fil de préchargement. */
    private static synchronized BufferedImage photo() {
        String p = PhoneData.get().settings.wallpaperPhoto;
        if (p == null || p.isEmpty()) return null;
        if (!p.equals(photoPath)) {
            photoPath = p;
            photo = null;
            try {
                BufferedImage src = ImageIO.read(new File(p));
                if (src != null) {
                    // Réduction pour l'écran (560 px de large suffit).
                    double s = Math.max(Ui.W * 2.0 / src.getWidth(), Ui.H * 2.0 / src.getHeight());
                    int w = Math.max(1, (int) (src.getWidth() * s)), h = Math.max(1, (int) (src.getHeight() * s));
                    photo = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                    Graphics2D g = photo.createGraphics();
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g.drawImage(src, 0, 0, w, h, null);
                    g.dispose();
                    long sum = 0; int n = 0;
                    for (int y = 0; y < h; y += 8) for (int x = 0; x < w; x += 8) {
                        int c = photo.getRGB(x, y);
                        sum += ((c >> 16 & 255) * 299 + (c >> 8 & 255) * 587 + (c & 255) * 114) / 1000; n++;
                    }
                    photoDark = n > 0 && sum / n < 140;
                }
            } catch (Exception ignored) {
            }
        }
        return photo;
    }
}
