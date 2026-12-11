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
import java.util.function.Consumer;

/**
 * Appareil photo façon iPhone : viseur en direct (le monde, sans le téléphone), modes PHOTO / CARRÉ / PAYSAGE
 * (balayer le viseur pour changer), flash, retardateur, miniature de la dernière photo, selfie.
 */
public final class CameraApp extends App {
    private static final String[] MODES = {"PAYSAGE", "PHOTO", "CARRÉ"};
    private int mode = 1;
    private double modeAnim = 1, modeDrag;
    private boolean modeDragging;

    private boolean flashOn;
    private int timer; // 0, 3 ou 10 s
    private double countdownT0 = -10;
    private int lastBeep = -1;

    private double shotT0 = -10, pressT0 = -10;
    private BufferedImage lastThumb;
    private double thumbT0 = -10;
    private boolean saving;

    /** Prise de vue demandée par une autre app (Messages) : on propose « Utiliser la photo ». */
    private Consumer<BufferedImage> captureFor;
    private BufferedImage review;
    private double reviewT0 = -10;

    public CameraApp() { super("camera", "Caméra"); }

    @Override public Color background() { return Color.BLACK; }
    @Override public boolean lightStatusBar() { return true; }

    /** Ouvre l'appareil photo pour une autre app : la photo prise lui est rendue. */
    public void captureFor(Consumer<BufferedImage> callback) { captureFor = callback; review = null; }

    @Override
    public void onOpen() { countdownT0 = -10; modeAnim = mode; }

    @Override
    public void onClose() { countdownT0 = -10; }

    @Override
    public boolean back() {
        if (review != null) { review = null; return true; }
        if (captureFor != null) { captureFor = null; PhoneOS.get().open("messages"); return true; }
        return false;
    }

    @Override
    public boolean animating() {
        double t = PhoneOS.get().time();
        return modeDragging || Math.abs(modeAnim - mode) > 0.002 || t - shotT0 < 0.6 || t - pressT0 < 0.5
                || t - thumbT0 < 0.8 || countdownT0 > 0 || t - reviewT0 < 0.5;
    }

    /** Cadre du viseur pour le mode (x, y, w, h). */
    private double[] frame(double m) {
        double top = 92, bottom = Ui.H - 172, avail = bottom - top;
        double hPhoto = Math.min(avail, Ui.W * 4 / 3.0);
        double hSquare = Ui.W, hLand = Ui.W * 9 / 16.0;
        double h;
        if (m <= 1) h = hLand + (hPhoto - hLand) * Math.max(0, m);
        else h = hPhoto + (hSquare - hPhoto) * Math.min(1, m - 1);
        return new double[]{0, top + (avail - h) / 2, Ui.W, h};
    }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        double t = ctx.time;
        Ui.fill(g, Color.BLACK, 0, 0, Ui.W, Ui.H, 0);
        if (!modeDragging) modeAnim += (mode - modeAnim) * 0.22;
        double shown = modeDragging ? Math.max(0, Math.min(2, mode - modeDrag / 90)) : modeAnim;
        double[] f = frame(shown);
        double vx = f[0], vy = f[1], vw = f[2], vh = f[3];
        // Viseur au FPS du jeu (copie sur la carte graphique) ; sinon, aperçu par capture.
        boolean live = PhoneOS.get().live(g, vx, vy, vw, vh);
        if (!live) {
            FrameGrabber.wantPreview(460);
            BufferedImage p = FrameGrabber.preview();
            if (p != null) Ui.drawCover(g, p, vx, vy, vw, vh, 0);
            else Ui.text(g, "Ouverture de la caméra…", Ui.W / 2.0, vy + vh / 2, Ui.font(400, 13), Color.GRAY, Ui.Align.CENTER);
        }
        // Grille des tiers
        Color grid = new Color(255, 255, 255, 46);
        for (int i = 1; i < 3; i++) {
            Ui.fill(g, grid, vx + vw * i / 3, vy, 0.7, vh, 0);
            Ui.fill(g, grid, vx, vy + vh * i / 3, vw, 0.7, 0);
        }
        // Obturation : le viseur clignote noir (et blanc avec le flash)
        double since = t - shotT0;
        if (since < 0.18) Ui.fill(g, new Color(0, 0, 0, (int) (255 * (1 - since / 0.18))), vx, vy, vw, vh, 0);
        if (flashOn && since < 0.35) Ui.fill(g, new Color(255, 255, 255, (int) (240 * (1 - since / 0.35))), 0, 0, Ui.W, Ui.H, 0);

        // Retardateur : gros chiffres au centre
        if (countdownT0 > 0) {
            double left = timer - (t - countdownT0);
            int n = (int) Math.ceil(left);
            if (left <= 0) { countdownT0 = -10; capture(); }
            else {
                if (n != lastBeep) { lastBeep = n; PhoneOS.playSound(SoundEvents.NOTE_BLOCK_HAT.value(), 1.6f, 0.5f); }
                double frac = left - Math.floor(left);
                Font big = Ui.font(400, (float) (96 * (0.9 + 0.2 * frac)));
                Ui.text(g, String.valueOf(n), Ui.W / 2.0 + 2, vy + vh / 2 + 34 + 2, big, new Color(0, 0, 0, 90), Ui.Align.CENTER);
                Ui.text(g, String.valueOf(n), Ui.W / 2.0, vy + vh / 2 + 34, big, Ui.alpha(Color.WHITE, 0.3 + 0.7 * frac), Ui.Align.CENTER);
            }
        }

        // Barre du haut : flash, retardateur
        roundIcon(g, ctx, "bolt", 32, 66, flashOn ? Ui.YELLOW : Color.WHITE, flashOn ? new Color(0x3A3A1A) : new Color(0x262628), () -> {
            flashOn = !flashOn;
            PhoneOS.get().toast(flashOn ? "Flash activé" : "Flash désactivé");
        });
        Ui.circle(g, timer > 0 ? new Color(0x3A3A1A) : new Color(0x262628), Ui.W - 32, 66, 15);
        Ui.glyph(g, "clock", timer > 0 ? Ui.YELLOW : Color.WHITE, Ui.W - 41, 57, 18);
        if (timer > 0) Ui.text(g, timer + "s", Ui.W - 52, 71, Ui.font(700, 10), Ui.YELLOW, Ui.Align.RIGHT);
        ctx.button(Ui.W - 64, 46, 60, 40, () -> {
            timer = timer == 0 ? 3 : timer == 3 ? 10 : 0;
            PhoneOS.get().toast(timer == 0 ? "Retardateur désactivé" : "Retardateur : " + timer + " s");
        });
        Ui.glyph(g, "chevdown", new Color(255, 255, 255, 160), Ui.W / 2.0 - 8, 58, 16);

        // Bande des modes (balayer le viseur ou toucher un mode)
        double my = Ui.H - 150;
        for (int i = 0; i < MODES.length; i++) {
            double cx = Ui.W / 2.0 + (i - shown) * 78;
            double d = Math.abs(i - shown);
            Color c = d < 0.5 ? Ui.YELLOW : new Color(255, 255, 255, (int) (230 - Math.min(1, d) * 60));
            Ui.text(g, MODES[i], cx, my, Ui.font(600, 11.5f), c, Ui.Align.CENTER);
            int idx = i;
            ctx.button(cx - 36, my - 16, 72, 26, () -> setMode(idx));
        }

        // Déclencheur
        double cy = Ui.H - 82, cx = Ui.W / 2.0;
        double press = t - pressT0 < 0.45 ? 1 - 0.14 * Math.sin(Math.min(1, (t - pressT0) / 0.35) * Math.PI) : 1;
        Ui.circle(g, Color.WHITE, cx, cy, 34);
        Ui.circle(g, Color.BLACK, cx, cy, 30.5);
        Ui.circle(g, ctx.hover(cx - 34, cy - 34, 68, 68) ? new Color(0xE8E8E8) : Color.WHITE, cx, cy, 27.5 * press);
        if (countdownT0 > 0) {
            double k = (t - countdownT0) / timer;
            g.setColor(Ui.YELLOW);
            Stroke os = g.getStroke();
            g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new java.awt.geom.Arc2D.Double(cx - 34, cy - 34, 68, 68, 90, -360 * k, java.awt.geom.Arc2D.OPEN));
            g.setStroke(os);
        }
        ctx.button(cx - 36, cy - 36, 72, 72, this::shoot);

        // Dernière photo (avec petit saut quand on vient d'en prendre une)
        if (lastThumb == null) {
            List<File> l = Photos.list(false);
            if (!l.isEmpty()) lastThumb = Photos.thumb(l.get(0));
        }
        double tx = 50, s = t - thumbT0 < 0.8 ? Anim.spring(t - thumbT0, 2.6, 0.5) : 1;
        if (lastThumb != null) {
            java.awt.geom.AffineTransform o = g.getTransform();
            g.translate(tx, cy);
            g.scale(s, s);
            Ui.drawCover(g, lastThumb, -23, -23, 46, 46, 9);
            Ui.stroke(g, new Color(255, 255, 255, 90), -23, -23, 46, 46, 9, 1f);
            g.setTransform(o);
        } else Ui.fill(g, new Color(0x2C2C2E), tx - 23, cy - 23, 46, 46, 9);
        ctx.button(tx - 28, cy - 28, 56, 56, () -> PhoneOS.get().open("gallery"));
        // Selfie (caméra frontale)
        Ui.circle(g, new Color(0x2C2C2E), Ui.W - 50, cy, 23);
        Ui.glyph(g, "flip", Color.WHITE, Ui.W - 62, cy - 12, 24);
        ctx.button(Ui.W - 76, cy - 26, 52, 52, fr.zeffut.mcphone.client.Selfie::start);

        if (review != null) renderReview(g, ctx, t);
    }

    private void roundIcon(Graphics2D g, Ctx ctx, String glyph, double cx, double cy, Color fg, Color bg, Runnable a) {
        Ui.circle(g, bg, cx, cy, 15);
        Ui.glyph(g, glyph, fg, cx - 9, cy - 9, 18);
        ctx.button(cx - 22, cy - 20, 44, 40, a);
    }

    private void setMode(int m) {
        if (m == mode) return;
        mode = Math.max(0, Math.min(MODES.length - 1, m));
        PhoneOS.get().click();
    }

    @Override
    public boolean dragStart(double x, double y, boolean horizontal) {
        if (!horizontal || review != null) return false;
        modeDragging = true;
        modeDrag = 0;
        return true;
    }

    @Override
    public void drag(double dx, double dy) { modeDrag = dx; }

    @Override
    public void dragEnd(double vx, double vy) {
        modeDragging = false;
        double shown = Math.max(0, Math.min(2, mode - modeDrag / 90));
        modeAnim = shown;
        int target = (int) Math.round(shown - Math.signum(vx) * (Math.abs(vx) > 500 ? 0.4 : 0));
        setMode(target);
    }

    private void renderReview(Graphics2D g, Ctx ctx, double t) {
        double e = Anim.easeOut((t - reviewT0) / 0.3);
        Ui.fill(g, new Color(0, 0, 0, (int) (255 * e)), 0, 0, Ui.W, Ui.H, 0);
        double s = Math.min(Ui.W / (double) review.getWidth(), (Ui.H - 200) / (double) review.getHeight());
        double w = review.getWidth() * s * (0.9 + 0.1 * e), h = review.getHeight() * s * (0.9 + 0.1 * e);
        Ui.drawImage(g, review, (Ui.W - w) / 2, 90 + (Ui.H - 200 - h) / 2, w, h);
        Ui.text(g, "Reprendre", 22, Ui.H - 60, Ui.font(400, 15), Color.WHITE);
        ctx.button(0, Ui.H - 90, 120, 60, () -> review = null);
        Ui.text(g, "Utiliser la photo", Ui.W - 20, Ui.H - 60, Ui.font(600, 15), Color.WHITE, Ui.Align.RIGHT);
        ctx.button(Ui.W - 150, Ui.H - 90, 150, 60, () -> {
            Consumer<BufferedImage> cb = captureFor;
            BufferedImage img = review;
            captureFor = null;
            review = null;
            if (cb != null) cb.accept(img);
        });
    }

    private void shoot() {
        if (saving || review != null) return;
        pressT0 = PhoneOS.get().time();
        if (timer > 0) {
            if (countdownT0 > 0) { countdownT0 = -10; return; } // second appui : annule
            countdownT0 = PhoneOS.get().time();
            lastBeep = -1;
            return;
        }
        capture();
    }

    private void capture() {
        if (saving) return;
        saving = true;
        shotT0 = PhoneOS.get().time();
        PhoneOS.playSound(SoundEvents.SPYGLASS_USE, 1.8f, 0.9f);
        int m = mode;
        FrameGrabber.takePhoto(img -> {
            if (img == null) { saving = false; return; }
            BufferedImage out = img;
            if (m == 1) {
                int w = Math.min(img.getWidth(), (int) (img.getHeight() * 0.75));
                out = img.getSubimage((img.getWidth() - w) / 2, 0, w, img.getHeight());
            } else if (m == 2) {
                int side = Math.min(img.getWidth(), img.getHeight());
                out = img.getSubimage((img.getWidth() - side) / 2, (img.getHeight() - side) / 2, side, side);
            } else {
                int h = Math.min(img.getHeight(), (int) (img.getWidth() * 9 / 16.0));
                out = img.getSubimage(0, (img.getHeight() - h) / 2, img.getWidth(), h);
            }
            BufferedImage copy = Photos.scale(out, 4096);
            lastThumb = Photos.scale(copy, 200);
            thumbT0 = PhoneOS.get().time();
            if (captureFor != null) { review = copy; reviewT0 = PhoneOS.get().time(); }
            Photos.save(copy, f -> saving = false);
        });
    }

    @Override
    public boolean keyPressed(int key, int mods) {
        if (key == InputConstants.KEY_SPACE || key == InputConstants.KEY_RETURN) { shoot(); return true; }
        if (key == InputConstants.KEY_LEFT) { setMode(mode - 1); return true; }
        if (key == InputConstants.KEY_RIGHT) { setMode(mode + 1); return true; }
        return false;
    }
}
