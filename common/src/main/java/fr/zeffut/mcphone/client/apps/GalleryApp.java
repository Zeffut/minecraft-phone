package fr.zeffut.mcphone.client.apps;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.data.Photos;
import fr.zeffut.mcphone.client.ui.*;
import com.mojang.blaze3d.platform.InputConstants;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/** Galerie : photos du téléphone (et captures F2), vue plein écran, fond d'écran, suppression. */
public final class GalleryApp extends App {
    private boolean all;
    private File viewing;
    private boolean confirmDelete;

    public GalleryApp() { super("gallery", "Galerie"); }

    @Override public void onOpen() { viewing = null; Photos.invalidate(); }

    @Override
    public boolean back() {
        if (viewing != null) { viewing = null; confirmDelete = false; return true; }
        return false;
    }

    @Override public boolean lightStatusBar() { return viewing != null || Ui.dark(); }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        if (viewing != null) { renderViewer(g, ctx); return; }
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        List<File> files = Photos.list(all);
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, "Galerie", null, null);
        // Onglets
        double tw = (Ui.W - 24) / 2.0;
        Ui.fill(g, Ui.card2(), 12, y - 6, Ui.W - 24, 30, 9);
        Ui.fill(g, Ui.card(), 14 + (all ? tw : 0), y - 4, tw - 4, 26, 7);
        Ui.text(g, "Téléphone", 12 + tw / 2, y + 14, Ui.font(600, 12), Ui.text(), Ui.Align.CENTER);
        Ui.text(g, "Toutes les captures", 12 + tw * 1.5, y + 14, Ui.font(600, 12), Ui.text(), Ui.Align.CENTER);
        ctx.button(12, y - 6, tw, 30, () -> { all = false; scroll.reset(); });
        ctx.button(12 + tw, y - 6, tw, 30, () -> { all = true; scroll.reset(); });
        y += 34;
        if (files.isEmpty()) {
            empty(g, "Aucune photo", all ? "Prends des photos avec l'app Caméra ou la touche F2." : "Prends des photos avec l'app Caméra.", y + 120);
        }
        double s = (Ui.W - 4) / 3.0;
        for (int i = 0; i < files.size(); i++) {
            double x = (i % 3) * (s + 2), yy = y + (i / 3) * (s + 2);
            double screenY = yy - scroll.offset();
            if (screenY > Ui.H || screenY + s < 0) continue; // hors écran : pas de chargement
            File f = files.get(i);
            BufferedImage t = Photos.thumb(f);
            if (t != null) Ui.drawCover(g, t, x, yy, s, s, 0);
            else Ui.fill(g, Ui.card2(), x, yy, s, s, 0);
            ctx.button(x, yy, s, s, () -> { viewing = f; confirmDelete = false; });
        }
        double contentH = y + Math.ceil(files.size() / 3.0) * (s + 2) + 40;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
    }

    private void renderViewer(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Color.BLACK, 0, 0, Ui.W, Ui.H, 0);
        if (!viewing.exists()) { viewing = null; return; }
        BufferedImage img = Photos.full(viewing);
        if (img == null) img = Photos.thumb(viewing);
        if (img != null) {
            double s = Math.min(Ui.W / (double) img.getWidth(), (Ui.H - 180) / (double) img.getHeight());
            double w = img.getWidth() * s, h = img.getHeight() * s;
            Ui.drawImage(g, img, (Ui.W - w) / 2, 90 + (Ui.H - 180 - h) / 2, w, h);
        }
        Ui.glyph(g, "back", Ui.ACCENT, 6, 48, 18);
        Ui.text(g, "Galerie", 24, 62, Ui.font(400, 14), Ui.ACCENT);
        ctx.button(0, 40, 90, 32, () -> viewing = null);
        Ui.text(g, new SimpleDateFormat("dd/MM/yyyy HH:mm").format(new Date(viewing.lastModified())), Ui.W / 2.0, 62, Ui.font(600, 13), Color.WHITE, Ui.Align.CENTER);

        // Barre d'actions
        double by = Ui.H - 70;
        Ui.fill(g, new Color(0x1C1C1E), 0, by - 10, Ui.W, 80, 0);
        if (confirmDelete) {
            pill(g, ctx, "Supprimer la photo", 20, by, Ui.W - 130, 36, Ui.RED, Color.WHITE, () -> {
                File next = neighbour(1);
                Photos.delete(viewing);
                viewing = next;
                confirmDelete = false;
            });
            pill(g, ctx, "Annuler", Ui.W - 102, by, 82, 36, new Color(0x3A3A3C), Color.WHITE, () -> confirmDelete = false);
            return;
        }
        action(g, ctx, "prev", "", 24, by, () -> step(-1));
        action(g, ctx, "heart", "Partager", 84, by, () -> PhoneOS.get().<SocialApp>app("social").share(viewing));
        action(g, ctx, "wallpaper", "Fond d'écran", 140, by, () -> {
            PhoneData.get().settings.wallpaperPhoto = viewing.getAbsolutePath();
            PhoneData.save();
            PhoneOS.get().notify("settings", "Fond d'écran", "Photo définie comme fond d'écran");
        });
        action(g, ctx, "trash", "Supprimer", 196, by, () -> confirmDelete = true);
        action(g, ctx, "next", "", Ui.W - 24, by, () -> step(1));
    }

    private void action(Graphics2D g, Ctx ctx, String glyph, String label, double cx, double y, Runnable a) {
        Ui.glyph(g, glyph, Ui.ACCENT, cx - 11, y, 22);
        if (!label.isEmpty()) Ui.text(g, label, cx, y + 38, Ui.font(400, 10), Ui.ACCENT, Ui.Align.CENTER);
        ctx.button(cx - 28, y - 8, 56, 52, a);
    }

    private File neighbour(int d) {
        List<File> files = Photos.list(all);
        int i = files.indexOf(viewing);
        if (i < 0 || files.size() <= 1) return null;
        return files.get(Math.floorMod(i + d, files.size()));
    }

    private void step(int d) {
        File n = neighbour(d);
        if (n != null) viewing = n;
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
