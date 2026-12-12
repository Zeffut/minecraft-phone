package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.trn;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.data.Photos;
import fr.zeffut.mcphone.client.ui.*;
import com.mojang.blaze3d.platform.InputConstants;

import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;

/**
 * Galerie façon Photos d'iOS : grille, ouverture plein écran avec zoom depuis la vignette, balayage entre les
 * photos, glisser vers le bas pour fermer, favoris, partage (Messages, fond d'écran), suppression.
 */
public final class GalleryApp extends App {
    private static final String[] TABS = {N_("Bibliothèque"), N_("Favoris"), N_("Captures")};
    private int tab;
    private double tabAnim;

    private File viewing;
    private Rectangle2D viewFrom;
    private double viewT0 = -10, closeT0 = -10;
    private File closing;
    private Rectangle2D closeTo;
    private double dragX, dragY, settleT0 = -10, settleFrom;
    private boolean dragging, vertical;
    private boolean chrome = true;
    private double favT0 = -10;

    private boolean sheet;       // feuille de partage
    private boolean confirmDelete;
    private double sheetT0 = -10, sheetCloseT0 = -10;

    private final Map<File, Rectangle2D> cells = new HashMap<>();

    public GalleryApp() { super("gallery", N_("Galerie")); }

    @Override public void onOpen() { viewing = null; sheet = false; confirmDelete = false; Photos.invalidate(); }

    @Override
    public boolean back() {
        if (sheet || confirmDelete) { closeSheet(); return true; }
        if (viewing != null) { closeViewer(); return true; }
        return false;
    }

    @Override public boolean lightStatusBar() { return viewing != null || Ui.dark(); }

    @Override
    public boolean animating() {
        double t = PhoneOS.get().time();
        return dragging || t - viewT0 < 0.7 || t - closeT0 < 0.45 || t - settleT0 < 0.6 || t - favT0 < 0.7
                || t - sheetT0 < 0.5 || t - sheetCloseT0 < 0.3 || Math.abs(tabAnim - tab) > 0.002;
    }

    private List<File> files() {
        if (tab == 2) return Photos.list(true);
        List<File> l = Photos.list(false);
        if (tab == 1) {
            List<String> fav = PhoneData.get().favoritePhotos;
            List<File> out = new ArrayList<>();
            for (File f : Photos.list(true)) if (fav.contains(f.getName())) out.add(f);
            return out;
        }
        return l;
    }

    private static boolean isFav(File f) { return f != null && PhoneData.get().favoritePhotos.contains(f.getName()); }

    private void toggleFav(File f) {
        List<String> fav = PhoneData.get().favoritePhotos;
        if (!fav.remove(f.getName())) { fav.add(f.getName()); favT0 = PhoneOS.get().time(); }
        PhoneData.save();
    }

    // ---- Grille -------------------------------------------------------------------------------------

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        double t = ctx.time;
        tabAnim += (tab - tabAnim) * 0.25;
        renderGrid(g, ctx, t, viewing == null && !Anim.running(t, closeT0, 0.4));
        if (viewing != null) renderViewer(g, ctx, t);
        else if (closing != null && t - closeT0 < 0.4) renderClosing(g, t);
        if (sheet || confirmDelete || t - sheetCloseT0 < 0.3) renderSheet(g, ctx, t);
    }

    private void renderGrid(Graphics2D g, Ctx ctx, double t, boolean live) {
        Ui.fill(g, Ui.dark() ? Color.BLACK : Color.WHITE, 0, 0, Ui.W, Ui.H, 0);
        List<File> files = files();
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 0, Ui.W, Ui.H));
        g.translate(0, -scroll.offset());
        double y = 44;
        Ui.text(g, tr("Galerie"), 16, y + 34, Ui.fit(g, tr("Galerie"), 700, 28, 18, 170), Ui.text());
        Ui.text(g, trn(files.size(), "%d photo", "%d photos"), 16, y + 52, Ui.font(400, 12), Ui.text2());
        y += 64;
        cells.clear();
        if (files.isEmpty()) {
            Ui.glyph(g, tab == 1 ? "heartline" : "image", Ui.alpha(Ui.text2(), 0.6), Ui.W / 2.0 - 22, y + 70, 44);
            empty(g, tab == 1 ? tr("Aucun favori") : tr("Aucune photo"),
                    tab == 1 ? tr("Touche le cœur sous une photo pour l'ajouter ici.") : tab == 2 ? tr("Prends des photos avec l'app Caméra ou la touche F2.") : tr("Prends des photos avec l'app Caméra."), y + 150);
        }
        double gap = 1.5, s = (Ui.W - gap * 2) / 3.0;
        for (int i = 0; i < files.size(); i++) {
            double x = (i % 3) * (s + gap), yy = y + (i / 3) * (s + gap);
            double screenY = yy - scroll.offset();
            if (screenY > Ui.H || screenY + s < 0) continue; // hors écran : pas de chargement
            File f = files.get(i);
            cells.put(f, new Rectangle2D.Double(x, screenY, s, s));
            if (f.equals(viewing) && t - viewT0 < 0.6 || f.equals(closing) && t - closeT0 < 0.4) {
                Ui.fill(g, Ui.dark() ? Color.BLACK : Color.WHITE, x, yy, s, s, 0);
                continue;
            }
            BufferedImage th = Photos.thumb(f);
            if (th != null) Ui.drawCover(g, th, x, yy, s, s, 0);
            else Ui.fill(g, Ui.card2(), x, yy, s, s, 0);
            if (isFav(f)) {
                Ui.glyph(g, "heart", new Color(0, 0, 0, 70), x + 5, yy + s - 17, 13);
                Ui.glyph(g, "heart", Color.WHITE, x + 4.5, yy + s - 17.5, 13);
            }
            if (f.getName().startsWith("Messages_")) {
                Ui.circle(g, new Color(0, 0, 0, 90), x + s - 11, yy + s - 11, 7);
                Ui.glyph(g, "comment", Color.WHITE, x + s - 16, yy + s - 16, 10);
            }
            if (live) {
                Rectangle2D r = new Rectangle2D.Double(x, screenY, s, s);
                ctx.button(x, yy, s, s, () -> openViewer(f, r));
                ctx.longPress(x, yy, s, s, () -> { toggleFav(f); PhoneOS.get().toast(isFav(f) ? tr("Ajoutée aux favoris") : tr("Retirée des favoris")); });
            }
        }
        double contentH = y + Math.ceil(files.size() / 3.0) * (s + gap) + 90;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        if (live) scroll.setMax(contentH, Ui.H);

        // Titre compact en haut quand on défile
        double a = Anim.clamp01((scroll.offset() - 50) / 20);
        if (a > 0) {
            Ui.fill(g, Ui.alpha(Ui.dark() ? new Color(0x121214) : new Color(0xF8F8FA), 0.94 * a), 0, 0, Ui.W, 74, 0);
            Ui.text(g, tr("Galerie"), Ui.W / 2.0, 64, Ui.font(600, 15), Ui.alpha(Ui.text(), a), Ui.Align.CENTER);
        }
        // Sélecteur flottant en bas (pilule de verre)
        double pw = Ui.W - 40, ph = 34, px = 20, py = Ui.H - 62;
        Ui.fill(g, new Color(0, 0, 0, 30), px, py + 2, pw, ph, ph / 2);
        Ui.fill(g, Ui.dark() ? new Color(0xEE2C2C2E, true) : new Color(0xEEF2F2F5, true), px, py, pw, ph, ph / 2);
        double tw = (pw - 6) / TABS.length;
        Ui.fill(g, Ui.dark() ? new Color(0x5A5A5E) : Color.WHITE, px + 3 + tabAnim * tw, py + 3, tw, ph - 6, (ph - 6) / 2);
        for (int i = 0; i < TABS.length; i++) {
            Ui.text(g, tr(TABS[i]), px + 3 + tw * i + tw / 2, py + 22, Ui.font(600, 11.5f), Ui.text(), Ui.Align.CENTER);
            int idx = i;
            if (live) ctx.button(px + 3 + tw * i, py, tw, ph, () -> { tab = idx; scroll.reset(); });
        }
    }

    // ---- Visionneuse --------------------------------------------------------------------------------

    private void openViewer(File f, Rectangle2D from) {
        viewing = f;
        viewFrom = from;
        viewT0 = PhoneOS.get().time();
        dragX = dragY = 0;
        chrome = true;
    }

    private void closeViewer() {
        if (viewing == null) return;
        closing = viewing;
        closeTo = cells.get(viewing);
        closeT0 = PhoneOS.get().time();
        closeFromRect = currentRect(viewing, PhoneOS.get().time());
        viewing = null;
        dragX = dragY = 0;
    }

    private Rectangle2D closeFromRect;

    /** Rectangle plein écran d'une photo (ajusté à l'écran). */
    private static Rectangle2D fit(BufferedImage img) {
        double s = Math.min(Ui.W / (double) img.getWidth(), (Ui.H - 150) / (double) img.getHeight());
        double w = img.getWidth() * s, h = img.getHeight() * s;
        return new Rectangle2D.Double((Ui.W - w) / 2, (Ui.H - h) / 2, w, h);
    }

    private BufferedImage img(File f) {
        BufferedImage img = Photos.full(f);
        return img != null ? img : Photos.thumb(f);
    }

    private Rectangle2D currentRect(File f, double t) {
        BufferedImage img = img(f);
        if (img == null) return viewFrom;
        Rectangle2D to = fit(img);
        double e = viewFrom == null ? 1 : Anim.spring(t - viewT0, 1.9, 0.82);
        Rectangle2D from = viewFrom == null ? to : viewFrom;
        double k = 1 - Math.max(0, dragY) / 1000;
        double w = Anim.lerp(from.getWidth(), to.getWidth(), e) * k, h = Anim.lerp(from.getHeight(), to.getHeight(), e) * k;
        double cx = Anim.lerp(from.getCenterX(), to.getCenterX(), e) + (vertical ? dragX * 0.6 : 0);
        double cy = Anim.lerp(from.getCenterY(), to.getCenterY(), e) + Math.max(0, dragY);
        return new Rectangle2D.Double(cx - w / 2, cy - h / 2, w, h);
    }

    private void renderViewer(Graphics2D g, Ctx ctx, double t) {
        if (!viewing.exists()) { viewing = null; return; }
        List<File> files = files();
        int idx = files.indexOf(viewing);
        double open = Anim.clamp01((t - viewT0) / 0.25);
        double fade = vertical && dragging ? Anim.clamp01(1 - Math.max(0, dragY) / 320) : 1;
        Ui.fill(g, new Color(0, 0, 0, (int) (255 * open * fade)), 0, 0, Ui.W, Ui.H, 0);
        // Décalage horizontal (balayage entre photos)
        double hx = vertical ? 0 : dragging ? dragX : settleFrom * (1 - Anim.spring(t - settleT0, 2.2, 0.85));
        BufferedImage cur = img(viewing);
        if (cur != null) {
            Rectangle2D r = currentRect(viewing, t);
            double zoomR = Anim.lerp(0, 0, open);
            Ui.drawCover(g, cur, r.getX() + hx, r.getY(), r.getWidth(), r.getHeight(), zoomR);
        }
        // Voisines visibles pendant le balayage
        if (idx >= 0 && Math.abs(hx) > 0.5) {
            int ni = hx < 0 ? idx + 1 : idx - 1;
            if (ni >= 0 && ni < files.size()) {
                BufferedImage n = img(files.get(ni));
                if (n != null) {
                    Rectangle2D r = fit(n);
                    double off = hx < 0 ? Ui.W + 12 : -Ui.W - 12;
                    Ui.drawCover(g, n, r.getX() + hx + off, r.getY(), r.getWidth(), r.getHeight(), 0);
                }
            }
        }
        double ca = (chrome ? 1 : 0) * Anim.clamp01((t - viewT0 - 0.12) / 0.2) * fade;
        if (ca > 0.01) {
            Ui.fill(g, new Color(18, 18, 20, (int) (215 * ca)), 0, 0, Ui.W, 96, 0);
            Ui.glyph(g, "back", Ui.alpha(Ui.ACCENT, ca), 6, 54, 20);
            ctx.button(0, 44, 60, 46, this::closeViewer);
            SimpleDateFormat d = new SimpleDateFormat(tr("d MMMM yyyy"), fr.zeffut.mcphone.client.ui.I18n.locale()), h = new SimpleDateFormat("HH:mm");
            Date date = new Date(viewing.lastModified());
            Ui.text(g, d.format(date), Ui.W / 2.0, 66, Ui.font(600, 13.5f), Ui.alpha(Color.WHITE, ca), Ui.Align.CENTER);
            Ui.text(g, h.format(date) + (viewing.getName().startsWith("Messages_") ? " · " + tr("reçue par message") : ""), Ui.W / 2.0, 82,
                    Ui.font(400, 10.5f), Ui.alpha(new Color(0xAEAEB2), ca), Ui.Align.CENTER);
            if (idx >= 0) Ui.text(g, (idx + 1) + "/" + files.size(), Ui.W - 14, 66, Ui.font(400, 11), Ui.alpha(new Color(0xAEAEB2), ca), Ui.Align.RIGHT);
            // Barre d'actions
            double by = Ui.H - 74;
            Ui.fill(g, new Color(18, 18, 20, (int) (215 * ca)), 0, by, Ui.W, 74, 0);
            double step = Ui.W / 4.0;
            Color ac = Ui.alpha(Ui.ACCENT, ca);
            action(g, ctx, "share", step * 0.5, by + 14, ac, () -> openSheet(false));
            boolean fav = isFav(viewing);
            double fs = t - favT0 < 0.7 ? Anim.spring(t - favT0, 2.8, 0.42) : 1;
            java.awt.geom.AffineTransform o = g.getTransform();
            g.translate(step * 1.5, by + 25);
            g.scale(fs, fs);
            Ui.glyph(g, fav ? "heart" : "heartline", fav ? Ui.alpha(Ui.PINK, ca) : ac, -11, -11, 22);
            g.setTransform(o);
            ctx.button(step, by, step, 50, () -> toggleFav(viewing));
            action(g, ctx, "wallpaper", step * 2.5, by + 14, ac, () -> {
                PhoneData.get().settings.wallpaperPhoto = viewing.getAbsolutePath();
                PhoneData.save();
                PhoneOS.get().toast(tr("Fond d'écran modifié"));
            });
            action(g, ctx, "trash", step * 3.5, by + 14, ac, () -> openSheet(true));
        }
        // Toucher la photo : masque / affiche les barres
        ctx.button(0, 96, Ui.W, Ui.H - 170, () -> chrome = !chrome);
    }

    private void action(Graphics2D g, Ctx ctx, String glyph, double cx, double y, Color c, Runnable a) {
        Ui.glyph(g, glyph, c, cx - 11, y, 22);
        ctx.button(cx - Ui.W / 8.0, y - 14, Ui.W / 4.0, 50, a);
    }

    private void renderClosing(Graphics2D g, double t) {
        double e = Anim.easeOut((t - closeT0) / 0.35);
        BufferedImage img = img(closing);
        if (img == null || closeFromRect == null) return;
        Ui.fill(g, new Color(0, 0, 0, (int) (255 * (1 - e) * 0.9)), 0, 0, Ui.W, Ui.H, 0);
        Rectangle2D to = closeTo != null ? closeTo : new Rectangle2D.Double(Ui.W / 2.0 - 20, Ui.H / 2.0 - 20, 40, 40);
        double x = Anim.lerp(closeFromRect.getX(), to.getX(), e), y = Anim.lerp(closeFromRect.getY(), to.getY(), e);
        double w = Anim.lerp(closeFromRect.getWidth(), to.getWidth(), e), h = Anim.lerp(closeFromRect.getHeight(), to.getHeight(), e);
        if (closeTo == null) { Ui.drawCover(g, img, x, y, w, h, 0); return; }
        Ui.drawCover(g, img, x, y, w, h, 0);
    }

    @Override
    public boolean dragStart(double x, double y, boolean horizontal) {
        if (viewing == null || sheet || confirmDelete) return false;
        dragging = true;
        vertical = !horizontal;
        dragX = dragY = 0;
        return true;
    }

    @Override
    public void drag(double dx, double dy) {
        if (vertical) { dragX = dx; dragY = dy; return; }
        List<File> files = files();
        int idx = files.indexOf(viewing);
        // Résistance aux extrémités
        if (dx > 0 && idx <= 0 || dx < 0 && idx >= files.size() - 1) dx *= 0.3;
        dragX = dx;
    }

    @Override
    public void dragEnd(double vx, double vy) {
        dragging = false;
        if (vertical) {
            if (dragY > 100 || vy > 650) closeViewer();
            dragX = dragY = 0;
            vertical = false;
            return;
        }
        List<File> files = files();
        int idx = files.indexOf(viewing);
        int d = dragX < -80 || vx < -600 ? 1 : dragX > 80 || vx > 600 ? -1 : 0;
        int ni = idx + d;
        if (d != 0 && ni >= 0 && ni < files.size()) {
            viewing = files.get(ni);
            viewFrom = null;
            // La nouvelle photo part d'où elle était (à côté) et se recentre.
            settleFrom = dragX + (d > 0 ? Ui.W + 12 : -Ui.W - 12);
        } else settleFrom = dragX;
        settleT0 = PhoneOS.get().time();
        dragX = 0;
    }

    // ---- Feuille de partage / suppression -----------------------------------------------------------

    private void openSheet(boolean delete) {
        confirmDelete = delete;
        sheet = !delete;
        sheetT0 = PhoneOS.get().time();
    }

    private void closeSheet() {
        sheet = false;
        confirmDelete = false;
        sheetCloseT0 = PhoneOS.get().time();
    }

    private void renderSheet(Graphics2D g, Ctx ctx, double t) {
        boolean open = sheet || confirmDelete;
        double e = open ? Anim.spring(t - sheetT0, 2.3, 0.85) : 1 - Anim.easeOut((t - sheetCloseT0) / 0.28);
        Ui.fill(g, new Color(0, 0, 0, (int) (110 * Anim.clamp01(e))), 0, 0, Ui.W, Ui.H, 0);
        if (open) ctx.button(0, 0, Ui.W, Ui.H, this::closeSheet);
        if (confirmDelete || !open && lastSheetDelete) {
            lastSheetDelete = true;
            double h = 118, y = Ui.H - (h + 14) * e;
            Ui.fill(g, Ui.dark() ? new Color(0x2C2C2E) : new Color(0xF7F7F9), 10, y, Ui.W - 20, 56, 14);
            Ui.text(g, tr("Supprimer la photo"), Ui.W / 2.0, y + 34, Ui.font(400, 15), Ui.RED, Ui.Align.CENTER);
            if (open) ctx.button(10, y, Ui.W - 20, 56, () -> {
                File cur = viewing;
                List<File> files = files();
                int i = files.indexOf(cur);
                File next = i >= 0 && i + 1 < files.size() ? files.get(i + 1) : i > 0 ? files.get(i - 1) : null;
                Photos.delete(cur);
                PhoneData.get().favoritePhotos.remove(cur.getName());
                closeSheet();
                if (next != null) { viewing = next; viewFrom = null; settleFrom = 0; }
                else viewing = null;
                PhoneOS.get().toast(tr("Photo supprimée"));
            });
            Ui.fill(g, Ui.dark() ? new Color(0x2C2C2E) : Color.WHITE, 10, y + 62, Ui.W - 20, 50, 14);
            Ui.text(g, tr("Annuler"), Ui.W / 2.0, y + 93, Ui.font(600, 15), Ui.ACCENT, Ui.Align.CENTER);
            if (open) ctx.button(10, y + 62, Ui.W - 20, 50, this::closeSheet);
            return;
        }
        lastSheetDelete = false;
        double h = 236, y = Ui.H - h * e;
        Ui.fill(g, Ui.dark() ? new Color(0x1C1C1E) : new Color(0xF2F2F7), 0, y, Ui.W, h + 30, 16);
        if (open) ctx.button(0, y, Ui.W, h, () -> { });
        Ui.fill(g, Ui.alpha(Ui.text2(), 0.5), Ui.W / 2.0 - 18, y + 6, 36, 4.5, 2.25);
        BufferedImage th = viewing == null ? null : Photos.thumb(viewing);
        if (th != null) Ui.drawCover(g, th, 16, y + 18, 40, 40, 8);
        Ui.text(g, tr("1 photo sélectionnée"), 66, y + 36, Ui.font(600, 13.5f), Ui.text());
        Ui.text(g, tr("Partager"), 66, y + 52, Ui.font(400, 11), Ui.text2());
        Ui.fill(g, Ui.separator(), 0, y + 70, Ui.W, 0.6, 0);
        // Apps
        double ax = 22, ay = y + 82;
        appTarget(g, ctx, "messages", tr("Messages"), ax, ay, open, () -> {
            BufferedImage full = Photos.full(viewing);
            BufferedImage im = full != null ? full : Photos.thumb(viewing);
            closeSheet();
            if (im != null) PhoneOS.get().<MessagesApp>app("messages").sharePhoto(im);
        });
        // Actions
        double ry = y + 160;
        Ui.fill(g, Ui.card(), 12, ry, Ui.W - 24, 44, 12);
        Ui.text(g, tr("Utiliser comme fond d'écran"), 26, ry + 27, Ui.font(400, 13.5f), Ui.text());
        Ui.glyph(g, "wallpaper", Ui.text(), Ui.W - 44, ry + 12, 20);
        if (open) ctx.button(12, ry, Ui.W - 24, 44, () -> {
            PhoneData.get().settings.wallpaperPhoto = viewing.getAbsolutePath();
            PhoneData.save();
            closeSheet();
            PhoneOS.get().toast(tr("Fond d'écran modifié"));
        });
    }

    private boolean lastSheetDelete;

    private void appTarget(Graphics2D g, Ctx ctx, String app, String label, double x, double y, boolean live, Runnable a) {
        Ui.drawImage(g, Ui.icon(app), x, y, 50, 50);
        Ui.text(g, label, x + 25, y + 64, Ui.font(400, 10.5f), Ui.text(), Ui.Align.CENTER);
        if (live) ctx.button(x - 6, y - 4, 62, 76, a);
    }

    private void step(int d) {
        List<File> files = files();
        int i = files.indexOf(viewing);
        int ni = i + d;
        if (i < 0 || ni < 0 || ni >= files.size()) return;
        viewing = files.get(ni);
        viewFrom = null;
        settleFrom = d > 0 ? Ui.W * 0.5 : -Ui.W * 0.5;
        settleT0 = PhoneOS.get().time();
    }

    @Override
    public void onScroll(double dy) {
        if (viewing != null) step(dy > 0 ? 1 : -1);
        else super.onScroll(dy);
    }

    @Override
    public boolean keyPressed(int key, int mods) {
        if (viewing == null) return false;
        if (key == InputConstants.KEY_LEFT) { step(-1); return true; }
        if (key == InputConstants.KEY_RIGHT) { step(1); return true; }
        return false;
    }
}
