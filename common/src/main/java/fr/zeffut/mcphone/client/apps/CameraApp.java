package fr.zeffut.mcphone.client.apps;

import fr.zeffut.mcphone.client.FrameGrabber;
import fr.zeffut.mcphone.client.data.Photos;
import fr.zeffut.mcphone.client.ui.*;
import net.minecraft.sounds.SoundEvents;
import com.mojang.blaze3d.platform.InputConstants;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;

/** Appareil photo : viseur en direct (image du monde, sans le téléphone) et prise de photos. */
public final class CameraApp extends App {
    private boolean landscape;
    private double flash = -10;
    private BufferedImage lastThumb;
    private boolean saving;

    public CameraApp() { super("camera", "Caméra"); }

    @Override public Color background() { return Color.BLACK; }
    @Override public boolean lightStatusBar() { return true; }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Color.BLACK, 0, 0, Ui.W, Ui.H, 0);
        double vx = 0, vy = 70, vw = Ui.W, vh = Ui.H - 70 - 150;
        // Viseur au FPS du jeu (copie sur la carte graphique) ; sinon, aperçu par capture.
        boolean live = landscape
                ? PhoneOS.get().live(g, vx, vy + (vh - vw * 9 / 16.0) / 2, vw, vw * 9 / 16.0)
                : PhoneOS.get().live(g, vx, vy, vw, vh);
        BufferedImage p = null;
        if (!live) {
            FrameGrabber.wantPreview(landscape ? 260 : 460);
            p = FrameGrabber.preview();
        }
        if (live) {
            // rien : l'image du jeu est dessinée sous l'écran
        } else if (p != null) {
            if (landscape) {
                double h = vw * 9 / 16.0;
                // L'aperçu est le centre portrait ; en paysage on affiche la dernière photo du cadre entier.
                Ui.drawCover(g, p, vx, vy + (vh - h) / 2, vw, h, 0);
            } else {
                Ui.drawCover(g, p, vx, vy, vw, vh, 0);
            }
        } else {
            Ui.text(g, "Ouverture de la caméra…", Ui.W / 2.0, vy + vh / 2, Ui.font(400, 13), Color.GRAY, Ui.Align.CENTER);
        }
        // Grille des tiers
        Color grid = new Color(255, 255, 255, 50);
        for (int i = 1; i < 3; i++) {
            Ui.fill(g, grid, vx + vw * i / 3, vy, 0.8, vh, 0);
            Ui.fill(g, grid, vx, vy + vh * i / 3, vw, 0.8, 0);
        }
        // Flash
        double since = ctx.time - flash;
        if (since < 0.25) Ui.fill(g, new Color(255, 255, 255, (int) (230 * (1 - since / 0.25))), 0, 0, Ui.W, Ui.H, 0);

        // Modes
        double my = Ui.H - 136;
        modeLabel(g, ctx, "PORTRAIT", Ui.W / 2.0 - 46, my, !landscape, () -> landscape = false);
        modeLabel(g, ctx, "PAYSAGE", Ui.W / 2.0 + 46, my, landscape, () -> landscape = true);

        // Déclencheur
        double cy = Ui.H - 70;
        Ui.circle(g, Color.WHITE, Ui.W / 2.0, cy, 32);
        Ui.circle(g, Color.BLACK, Ui.W / 2.0, cy, 28);
        Ui.circle(g, ctx.hover(Ui.W / 2.0 - 32, cy - 32, 64, 64) ? new Color(0xDDDDDD) : Color.WHITE, Ui.W / 2.0, cy, 25);
        ctx.button(Ui.W / 2.0 - 34, cy - 34, 68, 68, this::shoot);

        // Dernière photo
        if (lastThumb == null) {
            List<File> l = Photos.list(false);
            if (!l.isEmpty()) lastThumb = Photos.thumb(l.get(0));
        }
        if (lastThumb != null) Ui.drawCover(g, lastThumb, 34, cy - 22, 44, 44, 8);
        else Ui.fill(g, new Color(0x2C2C2E), 34, cy - 22, 44, 44, 8);
        ctx.button(30, cy - 26, 52, 52, () -> PhoneOS.get().open("gallery"));
        Ui.circle(g, new Color(0x2C2C2E), Ui.W - 56, cy, 22);
        Ui.glyph(g, "flip", Color.WHITE, Ui.W - 68, cy - 12, 24);
        ctx.button(Ui.W - 80, cy - 24, 48, 48, fr.zeffut.mcphone.client.Selfie::start);
    }

    private void modeLabel(Graphics2D g, Ctx ctx, String label, double cx, double y, boolean sel, Runnable action) {
        Ui.text(g, label, cx, y, Ui.font(600, 12), sel ? Ui.YELLOW : Color.WHITE, Ui.Align.CENTER);
        ctx.button(cx - 40, y - 16, 80, 24, action);
    }

    private void shoot() {
        if (saving) return;
        saving = true;
        flash = PhoneOS.get().time();
        PhoneOS.playSound(SoundEvents.SPYGLASS_USE, 1.8f, 0.9f);
        boolean portrait = !landscape;
        FrameGrabber.takePhoto(img -> {
            if (img == null) { saving = false; return; }
            BufferedImage out = img;
            if (portrait) {
                int w = Math.min(img.getWidth(), (int) (img.getHeight() * FrameGrabber.PORTRAIT));
                out = img.getSubimage((img.getWidth() - w) / 2, 0, w, img.getHeight());
            }
            BufferedImage copy = Photos.scale(out, 4096);
            lastThumb = Photos.scale(copy, 200);
            Photos.save(copy, f -> saving = false);
        });
    }

    @Override
    public boolean keyPressed(int key, int mods) {
        if (key == InputConstants.KEY_SPACE || key == InputConstants.KEY_RETURN) { shoot(); return true; }
        return false;
    }
}
