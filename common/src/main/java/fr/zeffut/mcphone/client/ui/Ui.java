package fr.zeffut.mcphone.client.ui;

import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.client.data.PhoneData;
import net.minecraft.client.Minecraft;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Boîte à outils de dessin de l'écran du téléphone (Java2D, DA « Verre »).
 * Toutes les coordonnées sont en points logiques : l'écran fait {@link #W} x {@link #H}.
 */
public final class Ui {
    public static final int W = 280, H = 597;

    // Couleurs fixes de la DA.
    public static final Color ACCENT = new Color(0x0A84FF);
    public static final Color GREEN = new Color(0x34C759);
    public static final Color RED = new Color(0xFF3B30);
    public static final Color ORANGE = new Color(0xFF9F0A);
    public static final Color YELLOW = new Color(0xFFD60A);
    public static final Color PURPLE = new Color(0x5E5CE6);
    public static final Color PINK = new Color(0xFF375F);
    public static final Color WHITE = Color.WHITE;
    public static final Color BLACK = Color.BLACK;

    // Remplis aussi par le fil de préchargement (voir client.Preload).
    private static final Map<String, Font> FONTS = new ConcurrentHashMap<>();
    private static final Map<String, BufferedImage> IMAGES = new ConcurrentHashMap<>();
    private static final Map<String, BufferedImage> TINTED = new ConcurrentHashMap<>();
    private static Font base400, base600, base700;

    private Ui() {}

    // ---- Thème clair / sombre -------------------------------------------------------------------

    public static boolean dark() { return PhoneData.get().settings.dark; }
    /** Fond des apps. */
    public static Color bg() { return dark() ? new Color(0x000000) : new Color(0xF2F2F7); }
    /** Fond des cartes / cellules. */
    public static Color card() { return dark() ? new Color(0x1C1C1E) : Color.WHITE; }
    public static Color card2() { return dark() ? new Color(0x2C2C2E) : new Color(0xE5E5EA); }
    public static Color text() { return dark() ? Color.WHITE : new Color(0x1C1C1E); }
    public static Color text2() { return dark() ? new Color(0x98989F) : new Color(0x6C6C70); }
    public static Color separator() { return dark() ? new Color(0x38383A) : new Color(0xD8D8DC); }

    // ---- Polices --------------------------------------------------------------------------------

    /** Police Inter : poids 400, 600 ou 700. */
    public static Font font(int weight, float size) {
        // Tailles courantes (quarts de point < 100) : tableau direct, sans allouer de clé à chaque texte dessiné.
        int q = (int) (size * 4);
        if (q == size * 4 && q >= 0 && q < FAST_SIZES) {
            Font[] row = FAST[weight >= 700 ? 2 : weight >= 600 ? 1 : 0];
            Font f = row[q];
            if (f == null) row[q] = f = fontSlow(weight, size);
            return f;
        }
        return fontSlow(weight, size);
    }

    private static final int FAST_SIZES = 400;
    private static final Font[][] FAST = new Font[3][FAST_SIZES];

    private static Font fontSlow(int weight, float size) {
        String key = weight + ":" + size;
        Font f = FONTS.get(key);
        if (f == null) {
            loadFonts();
            Font b = weight >= 700 ? base700 : weight >= 600 ? base600 : base400;
            f = b.deriveFont(size);
            FONTS.put(key, f);
        }
        return f;
    }

    private static synchronized void loadFonts() {
        if (base400 != null) return;
        base400 = loadFont("inter_400.ttf");
        base600 = loadFont("inter_600.ttf");
        base700 = loadFont("inter_700.ttf");
    }

    private static Font loadFont(String name) {
        try (InputStream in = open("fonts/" + name)) {
            return Font.createFont(Font.TRUETYPE_FONT, in);
        } catch (Exception e) {
            PhoneMod.LOG.warn("Police {} introuvable, police système utilisée", name, e);
            return new Font(Font.SANS_SERIF, Font.PLAIN, 12);
        }
    }

    // ---- Images ---------------------------------------------------------------------------------

    static InputStream open(String path) throws Exception {
        return Minecraft.getInstance().getResourceManager().open(PhoneMod.id(path));
    }

    static {
        // Sans ça, ImageIO lit chaque flux en passant par un fichier temporaire (dossier temp de Windows) : s'il ne
        // peut pas le créer (antivirus, dossier plein ou verrouillé), la lecture échoue et le pictogramme disparaît.
        ImageIO.setUseCache(false);
    }

    /** Échecs de chargement : on réessaie plus tard au lieu de garder une image vide pour toujours. */
    private static final Map<String, Long> FAILED = new ConcurrentHashMap<>();
    private static final BufferedImage EMPTY = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);

    public static BufferedImage image(String path) {
        BufferedImage cached = IMAGES.get(path);
        if (cached != null) return cached;
        Long failedAt = FAILED.get(path);
        if (failedAt != null && System.currentTimeMillis() - failedAt < 2000) return EMPTY;
        BufferedImage img = load("textures/phone/ui/" + path + ".png", failedAt == null);
        if (img == null) {
            FAILED.put(path, System.currentTimeMillis());
            return EMPTY;
        }
        FAILED.remove(path);
        IMAGES.put(path, img);
        return img;
    }

    /** Image du mod : gestionnaire de ressources du jeu, sinon directement dans le jar du mod. */
    private static BufferedImage load(String path, boolean log) {
        Exception first = null;
        try (InputStream in = open(path)) {
            BufferedImage img = ImageIO.read(in);
            if (img != null) return toArgb(img);
        } catch (Exception e) {
            first = e;
        }
        try (InputStream in = Ui.class.getResourceAsStream("/assets/" + PhoneMod.MOD_ID + "/" + path)) {
            if (in != null) {
                BufferedImage img = ImageIO.read(in);
                if (img != null) return toArgb(img);
            }
        } catch (Exception e) {
            if (first == null) first = e;
        }
        if (log) PhoneMod.LOG.warn("Image {} introuvable", path, first);
        return null;
    }

    private static BufferedImage toArgb(BufferedImage img) {
        BufferedImage argb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics g = argb.getGraphics();
        g.drawImage(img, 0, 0, null);
        g.dispose();
        return argb;
    }

    private static final java.util.Map<String, Boolean> DARK_ICON = new java.util.concurrent.ConcurrentHashMap<>();

    /** Icône d'app ; variante sombre (fond graphite, pictogramme coloré) en thème sombre si elle existe. */
    public static BufferedImage icon(String app) {
        if (dark() && DARK_ICON.computeIfAbsent(app, a -> {
            try (InputStream in = open("textures/phone/ui/icons/dark/" + a + ".png")) { return in != null; }
            catch (Exception e) { return false; }
        })) return image("icons/dark/" + app);
        return image("icons/" + app);
    }

    /** Pictogramme blanc recoloré. */
    public static BufferedImage glyph(String name, Color color) {
        String key = name + ":" + color.getRGB();
        BufferedImage done = TINTED.get(key);
        if (done != null) return done;
        BufferedImage src = image("glyphs/" + name);
        if (src == EMPTY) return EMPTY; // pas encore chargé : réessayé plus tard, rien de gardé
        return TINTED.computeIfAbsent(key, k -> {
            BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
            int rgb = color.getRGB() & 0xFFFFFF;
            for (int y = 0; y < src.getHeight(); y++)
                for (int x = 0; x < src.getWidth(); x++) {
                    int a = (src.getRGB(x, y) >>> 24) * color.getAlpha() / 255;
                    out.setRGB(x, y, (a << 24) | rgb);
                }
            return out;
        });
    }

    // ---- Dessin ---------------------------------------------------------------------------------

    public static void fill(Graphics2D g, Color c, double x, double y, double w, double h, double r) {
        g.setColor(c);
        if (r <= 0) g.fill(new Rectangle.Double(x, y, w, h));
        else g.fill(new RoundRectangle2D.Double(x, y, w, h, r * 2, r * 2));
    }

    public static void stroke(Graphics2D g, Color c, double x, double y, double w, double h, double r, float width) {
        g.setColor(c);
        Stroke old = g.getStroke();
        g.setStroke(new BasicStroke(width));
        g.draw(new RoundRectangle2D.Double(x, y, w, h, r * 2, r * 2));
        g.setStroke(old);
    }

    public static void circle(Graphics2D g, Color c, double cx, double cy, double r) {
        g.setColor(c);
        g.fill(new java.awt.geom.Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2));
    }

    public static void line(Graphics2D g, Color c, double x0, double y0, double x1, double y1, float width) {
        g.setColor(c);
        Stroke old = g.getStroke();
        g.setStroke(new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new java.awt.geom.Line2D.Double(x0, y0, x1, y1));
        g.setStroke(old);
    }

    public static void glyph(Graphics2D g, String name, Color c, double x, double y, double size) {
        drawImageCached(g, glyph(name, c), x, y, size, size);
    }

    public static void drawImage(Graphics2D g, Image img, double x, double y, double w, double h) {
        java.awt.geom.AffineTransform old = g.getTransform();
        g.translate(x, y);
        g.scale(w / img.getWidth(null), h / img.getHeight(null));
        g.drawImage(img, 0, 0, null);
        g.setTransform(old);
    }

    /** Image réduite une fois pour toutes à la taille d'affichage (icônes), par image source et échelle. */
    private record Scaled(BufferedImage src, double sx, double sy, Object rendering, Object antialias) {}
    private static final Map<Scaled, BufferedImage> SCALED = new HashMap<>();
    private static final java.awt.geom.AffineTransform IDENTITY = new java.awt.geom.AffineTransform();

    /**
     * Comme {@link #drawImage}, pour une image dessinée souvent à la même taille (icônes) : quand elle tombe sur des
     * pixels entiers (ni rotation ni position fractionnaire), elle est réduite une seule fois (même calcul que
     * {@link #drawImage}, gardé en mémoire), puis simplement recopiée. Sinon, dessin normal.
     */
    public static void drawImageCached(Graphics2D g, BufferedImage img, double x, double y, double w, double h) {
        java.awt.geom.AffineTransform t = g.getTransform();
        if (t.getShearX() == 0 && t.getShearY() == 0 && t.getScaleX() > 0 && t.getScaleY() > 0
                && AlphaComposite.SrcOver.equals(g.getComposite())
                && RenderingHints.VALUE_INTERPOLATION_BILINEAR.equals(g.getRenderingHint(RenderingHints.KEY_INTERPOLATION))) {
            // Même composition que translate(x, y) puis scale(w / largeur, h / hauteur).
            double dx = x * t.getScaleX() + y * t.getShearX() + t.getTranslateX();
            double dy = x * t.getShearY() + y * t.getScaleY() + t.getTranslateY();
            double sx = t.getScaleX() * (w / img.getWidth(null)), sy = t.getScaleY() * (h / img.getHeight(null));
            if (dx == Math.rint(dx) && dy == Math.rint(dy) && Math.abs(dx) < 1e6 && Math.abs(dy) < 1e6) {
                Scaled key = new Scaled(img, sx, sy, g.getRenderingHint(RenderingHints.KEY_RENDERING), g.getRenderingHint(RenderingHints.KEY_ANTIALIASING));
                BufferedImage c = SCALED.get(key);
                if (c == null) {
                    if (SCALED.size() > 400) SCALED.clear();
                    int cw = (int) Math.ceil(img.getWidth() * sx), ch = (int) Math.ceil(img.getHeight() * sy);
                    c = new BufferedImage(Math.max(1, cw), Math.max(1, ch), BufferedImage.TYPE_INT_ARGB_PRE);
                    Graphics2D cg = c.createGraphics();
                    try {
                        cg.setRenderingHints(g.getRenderingHints());
                        cg.scale(sx, sy);
                        cg.drawImage(img, 0, 0, null);
                    } finally {
                        cg.dispose();
                    }
                    SCALED.put(key, c);
                }
                g.setTransform(IDENTITY);
                g.drawImage(c, (int) dx, (int) dy, null);
                g.setTransform(t);
                return;
            }
        }
        drawImage(g, img, x, y, w, h);
    }

    /** Dessine une image en remplissant le rectangle (recadrage centré), avec coins arrondis. */
    public static void drawCover(Graphics2D g, Image img, double x, double y, double w, double h, double r) {
        int iw = img.getWidth(null), ih = img.getHeight(null);
        if (iw <= 0 || ih <= 0) return;
        double s = Math.max(w / iw, h / ih);
        double dw = iw * s, dh = ih * s;
        Shape oldClip = g.getClip();
        if (r > 0) g.clip(new RoundRectangle2D.Double(x, y, w, h, r * 2, r * 2));
        else g.clip(new Rectangle.Double(x, y, w, h));
        drawImage(g, img, x + (w - dw) / 2, y + (h - dh) / 2, dw, dh);
        g.setClip(oldClip);
    }

    public enum Align { LEFT, CENTER, RIGHT }

    /** Texte sur une ligne ; y = ligne de base. Retourne la largeur. */
    public static float text(Graphics2D g, String s, double x, double y, Font f, Color c, Align align) {
        if (s == null) s = "";
        g.setFont(f);
        g.setColor(c);
        java.text.AttributedString as = fallback(f, s);
        float w = as == null ? (float) g.getFontMetrics().getStringBounds(s, g).getWidth() : advance(g, as);
        double dx = align == Align.CENTER ? -w / 2 : align == Align.RIGHT ? -w : 0;
        if (as == null) g.drawString(s, (float) (x + dx), (float) y);
        else g.drawString(as.getIterator(), (float) (x + dx), (float) y);
        return w;
    }

    public static float text(Graphics2D g, String s, double x, double y, Font f, Color c) {
        return text(g, s, x, y, f, c, Align.LEFT);
    }

    public static float width(Graphics2D g, String s, Font f) {
        if (s == null || s.isEmpty()) return 0;
        java.text.AttributedString as = fallback(f, s);
        return as == null ? (float) g.getFontMetrics(f).getStringBounds(s, g).getWidth() : advance(g, as);
    }

    private static float advance(Graphics2D g, java.text.AttributedString as) {
        return new java.awt.font.TextLayout(as.getIterator(), g.getFontRenderContext()).getAdvance();
    }

    // --- Police de secours (chinois, japonais, coréen, thaï… absents d'Inter) ---

    private static final Map<String, Font> FALLBACK_FONTS = new HashMap<>();
    private static java.util.Set<String> families;

    /** null si Inter affiche tout le texte, sinon le texte avec une police système pour les caractères manquants. */
    static java.text.AttributedString fallback(Font f, String s) {
        if (s.isEmpty() || f.canDisplayUpTo(s) < 0) return null;
        java.text.AttributedString as = new java.text.AttributedString(s);
        as.addAttribute(java.awt.font.TextAttribute.FONT, f);
        int i = 0, n = s.length();
        while (i < n) {
            int cp = s.codePointAt(i), len = Character.charCount(cp);
            if (f.canDisplay(cp) || Character.isWhitespace(cp)) { i += len; continue; }
            Font fb = fallbackFont(f, cp);
            int j = i + len;
            while (j < n) {
                int c2 = s.codePointAt(j);
                if (f.canDisplay(c2) && !Character.isWhitespace(c2) || !fb.canDisplay(c2)) break;
                j += Character.charCount(c2);
            }
            as.addAttribute(java.awt.font.TextAttribute.FONT, fb, i, j);
            i = j;
        }
        return as;
    }

    private static String[] fallbackFamilies() {
        String[] zhSc = {"Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC", "Noto Sans CJK SC", "Noto Sans SC", "Source Han Sans SC", "WenQuanYi Micro Hei"};
        String[] zhTc = {"Microsoft JhengHei UI", "Microsoft JhengHei", "PingFang TC", "Noto Sans CJK TC", "Noto Sans TC", "Source Han Sans TC"};
        String[] ja = {"Yu Gothic UI", "Meiryo UI", "Meiryo", "Hiragino Sans", "Hiragino Kaku Gothic ProN", "Noto Sans CJK JP", "Noto Sans JP"};
        String[] ko = {"Malgun Gothic", "Apple SD Gothic Neo", "Noto Sans CJK KR", "Noto Sans KR", "NanumGothic"};
        String[] other = {"Segoe UI", "Leelawadee UI", "Nirmala UI", "Arial Unicode MS", "Noto Sans", "DejaVu Sans"};
        String c = I18n.code();
        java.util.List<String> order = new java.util.ArrayList<>();
        if (c.startsWith("ja")) order.addAll(java.util.List.of(ja));
        else if (c.startsWith("ko")) order.addAll(java.util.List.of(ko));
        else if (c.equals("zh_tw") || c.equals("zh_hk")) order.addAll(java.util.List.of(zhTc));
        order.addAll(java.util.List.of(zhSc));
        order.addAll(java.util.List.of(ja));
        order.addAll(java.util.List.of(ko));
        order.addAll(java.util.List.of(zhTc));
        order.addAll(java.util.List.of(other));
        return order.toArray(new String[0]);
    }

    private static synchronized Font fallbackFont(Font f, int cp) {
        int style = f.getFontName().contains("SemiBold") || f.getFontName().contains("Bold") ? Font.BOLD : Font.PLAIN;
        String lang = I18n.code();
        if (families == null)
            families = new java.util.HashSet<>(java.util.List.of(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ROOT)));
        for (String fam : fallbackFamilies()) {
            if (!families.contains(fam)) continue;
            Font base = FALLBACK_FONTS.computeIfAbsent(fam + "|" + style, k -> new Font(fam, style, 12));
            if (base.canDisplay(cp)) return derive(base, f.getSize2D(), lang);
        }
        Font d = FALLBACK_FONTS.computeIfAbsent("Dialog|" + style, k -> new Font(Font.DIALOG, style, 12));
        return derive(d, f.getSize2D(), lang);
    }

    private static Font derive(Font base, float size, String lang) {
        return FALLBACK_FONTS.computeIfAbsent(base.getFamily() + "|" + base.getStyle() + "|" + size + "|" + lang, k -> base.deriveFont(size));
    }

    /** Police réduite (jusqu'à minSize) pour que le texte tienne dans maxW (titres longs dans certaines langues). */
    public static Font fit(Graphics2D g, String s, int weight, float size, float minSize, double maxW) {
        Font f = font(weight, size);
        while (size > minSize && width(g, s, f) > maxW) f = font(weight, size -= 1f);
        return f;
    }

    /** Coupe le texte avec « … » s'il dépasse maxW. */
    public static String ellipsize(Graphics2D g, String s, Font f, double maxW) {
        if (s == null) return "";
        if (width(g, s, f) <= maxW) return s;
        String e = "…";
        int n = s.length();
        while (n > 0 && width(g, s.substring(0, n) + e, f) > maxW) n--;
        if (n > 0 && Character.isHighSurrogate(s.charAt(n - 1))) n--;
        return s.substring(0, n) + e;
    }

    /** Découpe un texte en lignes de largeur maxW (respecte les retours à la ligne). */
    public static java.util.List<String> wrap(Graphics2D g, String s, Font f, double maxW) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String para : (s == null ? "" : s).split("\n", -1)) {
            if (para.isEmpty()) { out.add(""); continue; }
            StringBuilder line = new StringBuilder();
            for (String word : para.split("(?<= )")) {
                if (width(g, line + word, f) <= maxW) { line.append(word); continue; }
                if (!line.isEmpty()) { out.add(line.toString()); line.setLength(0); }
                // mot trop long : coupe caractère par caractère
                while (width(g, word, f) > maxW) {
                    int n = word.length();
                    while (n > 1 && width(g, word.substring(0, n), f) > maxW) n--;
                    out.add(word.substring(0, n));
                    word = word.substring(n);
                }
                line.append(word);
            }
            out.add(line.toString());
        }
        return out;
    }

    public static Color alpha(Color c, double a) {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) Math.max(0, Math.min(255, a * 255)));
    }

    public static Color mix(Color a, Color b, double t) {
        return new Color((int) (a.getRed() + (b.getRed() - a.getRed()) * t), (int) (a.getGreen() + (b.getGreen() - a.getGreen()) * t),
                (int) (a.getBlue() + (b.getBlue() - a.getBlue()) * t));
    }

    /** Couleur stable dérivée d'un texte (avatars). */
    public static Color colorFor(String s) {
        Color[] palette = {new Color(0x0A84FF), new Color(0x30D158), new Color(0xFF9F0A), new Color(0xFF375F),
                new Color(0x5E5CE6), new Color(0x64D2FF), new Color(0xBF5AF2), new Color(0xFF453A)};
        return palette[Math.floorMod(s == null ? 0 : s.hashCode(), palette.length)];
    }

    /** Pastille ronde avec initiale. */
    /** Avatar d'un numéro : tête du skin du joueur si on la connaît, sinon initiale. */
    public static void avatarOf(Graphics2D g, String number, double cx, double cy, double r) {
        fr.zeffut.mcphone.client.net.Online on = fr.zeffut.mcphone.client.net.Online.get();
        avatar(g, on.displayName(number), on.uuidOf(number), cx, cy, r);
    }

    public static void avatar(Graphics2D g, String name, String uuid, double cx, double cy, double r) {
        java.awt.image.BufferedImage face = fr.zeffut.mcphone.client.net.SkinHeads.face(uuid);
        if (face == null) { avatar(g, name, cx, cy, r); return; }
        Shape oldClip = g.getClip();
        Object oldInterp = g.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
        circle(g, new Color(0, 0, 0, 40), cx, cy, r);
        g.clip(new java.awt.geom.Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2));
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        // Le visage remplit le cercle (les coins du carré sont rognés).
        double s = r * 2 * 1.08;
        java.awt.geom.AffineTransform at = new java.awt.geom.AffineTransform();
        at.translate(cx - s / 2, cy - s / 2);
        at.scale(s / face.getWidth(), s / face.getHeight());
        g.drawImage(face, at, null);
        g.setClip(oldClip);
        if (oldInterp != null) g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, oldInterp);
    }

    public static void avatar(Graphics2D g, String name, double cx, double cy, double r) {
        circle(g, colorFor(name), cx, cy, r);
        String ini = name == null || name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase();
        Font f = font(600, (float) (r * 0.95));
        text(g, ini, cx, cy + r * 0.34, f, Color.WHITE, Align.CENTER);
    }
}
