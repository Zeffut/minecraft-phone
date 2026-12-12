package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.CameraLens;
import fr.zeffut.mcphone.client.FrameGrabber;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.data.PhotoFx;
import fr.zeffut.mcphone.client.data.Photos;
import fr.zeffut.mcphone.client.ui.*;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundEvents;
import com.mojang.blaze3d.platform.InputConstants;

import java.awt.*;
import java.awt.geom.Arc2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Appareil photo façon iPhone : viseur en direct, objectifs 0,5x / 1x / 2x et zoom continu (molette ou cadran),
 * modes CARRÉ / PHOTO / PORTRAIT (arrière-plan flouté grâce à la profondeur du monde) / PANO (la caméra pivote
 * toute seule), réglages (chevron) : flash, format 4:3 / 16:9, retardateur, grille, distance et angle du selfie.
 */
public final class CameraApp extends App {
    private static final String[] MODES = {N_("CARRÉ"), N_("PHOTO"), N_("PORTRAIT"), N_("PANO")};
    private static final int SQUARE = 0, PHOTO = 1, PORTRAIT = 2, PANO = 3;
    private int mode = PHOTO;
    private double modeAnim = PHOTO, modeDrag;
    private boolean modeDragging;

    private boolean flashOn;
    private int timer; // 0, 3 ou 10 s
    private double countdownT0 = -10;
    private int lastBeep = -1;

    private double shotT0 = -10, pressT0 = -10;
    private BufferedImage lastThumb;
    private double thumbT0 = -10;
    private boolean saving;

    /** Zoom : cadran affiché pendant un glissement sur les pastilles ou à la molette. */
    private boolean zoomDragging;
    private double zoomDragStart = 1, zoomDialT = -10, lensT0 = -10;

    /** Réglages (chevron) dépliés. */
    private boolean panel;
    private double panelAnim;

    /** Panorama en cours. */
    private boolean pano;
    private double panoT0, panoYaw0, panoLastYaw, panoCarry;
    private int panoSeq, panoDone;
    private final java.util.TreeMap<Integer, BufferedImage> panoSlices = new java.util.TreeMap<>();
    private static final double PANO_SWEEP = 150, PANO_SPEED = 42;

    /** Prise de vue demandée par une autre app (Messages) : on propose « Utiliser la photo ». */
    private Consumer<BufferedImage> captureFor;
    private BufferedImage review;
    private double reviewT0 = -10;

    public CameraApp() { super("camera", N_("Caméra")); }

    @Override public Color background() { return Color.BLACK; }
    @Override public boolean lightStatusBar() { return true; }

    /** Ouvre l'appareil photo pour une autre app : la photo prise lui est rendue. */
    public void captureFor(Consumer<BufferedImage> callback) { captureFor = callback; review = null; }

    @Override
    public void onOpen() {
        countdownT0 = -10; modeAnim = mode; panel = false; panelAnim = 0;
        // Comme l'iPhone : on repart sur l'objectif 1x à chaque ouverture.
        CameraLens.setZoom(1);
    }

    @Override
    public void onClose() { countdownT0 = -10; if (pano) finishPano(); }

    @Override
    public boolean back() {
        if (pano) { finishPano(); return true; }
        if (panel) { panel = false; return true; }
        if (review != null) { review = null; return true; }
        if (captureFor != null) { captureFor = null; PhoneOS.get().open("messages"); return true; }
        return false;
    }

    @Override
    public boolean animating() {
        double t = PhoneOS.get().time();
        return modeDragging || zoomDragging || pano || Math.abs(modeAnim - mode) > 0.002 || t - shotT0 < 0.6 || t - pressT0 < 0.5
                || t - thumbT0 < 0.8 || countdownT0 > 0 || t - reviewT0 < 0.5 || t - zoomDialT < 1.2 || t - lensT0 < 0.5
                || Math.abs(panelAnim - (panel ? 1 : 0)) > 0.002 || Math.abs(CameraLens.shown() - CameraLens.zoom()) > 0.002;
    }

    /** Hauteur / largeur de la photo pour un mode (fractionnaire pendant l'animation). */
    private double ratioOf(int m) {
        boolean wide = PhoneData.get().settings.wide;
        return switch (m) {
            case SQUARE -> 1;
            case PANO -> 9 / 16.0;
            case PORTRAIT -> 4 / 3.0;
            default -> wide ? 16 / 9.0 : 4 / 3.0;
        };
    }

    /** Cadre du viseur pour le mode (x, y, w, h). */
    private double[] frame(double m) {
        double top = 92, bottom = Ui.H - 172, avail = bottom - top;
        int a = (int) Math.floor(Math.max(0, Math.min(MODES.length - 1, m))), b = Math.min(MODES.length - 1, a + 1);
        double k = m - a;
        double ratio = ratioOf(a) + (ratioOf(b) - ratioOf(a)) * k;
        double h = Math.min(avail, Ui.W * ratio);
        double y = ratio > 1.5 ? top : top + (avail - h) / 2; // 16:9 : collé en haut, comme l'iPhone
        return new double[]{0, y, Ui.W, h};
    }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        double t = ctx.time;
        PhoneData.Settings st = PhoneData.get().settings;
        Ui.fill(g, Color.BLACK, 0, 0, Ui.W, Ui.H, 0);
        if (!modeDragging) modeAnim += (mode - modeAnim) * 0.22;
        panelAnim += ((panel ? 1 : 0) - panelAnim) * 0.25;
        double shown = modeDragging ? Math.max(0, Math.min(MODES.length - 1, mode - modeDrag / 90)) : modeAnim;
        double[] f = frame(shown);
        double vx = f[0], vy = f[1], vw = f[2], vh = f[3];
        // Viseur au FPS du jeu (copie sur la carte graphique) ; sinon, aperçu par capture.
        boolean live = PhoneOS.get().live(g, vx, vy, vw, vh);
        if (!live) {
            FrameGrabber.wantPreview(460);
            BufferedImage p = FrameGrabber.preview();
            if (p != null) Ui.drawCover(g, p, vx, vy, vw, vh, 0);
            else Ui.text(g, tr("Ouverture de la caméra…"), Ui.W / 2.0, vy + vh / 2, Ui.font(400, 13), Color.GRAY, Ui.Align.CENTER);
        }
        // Changement d'objectif : léger flou noir, comme le passage d'une caméra à l'autre.
        if (t - lensT0 < 0.35) Ui.fill(g, new Color(0, 0, 0, (int) (110 * (1 - (t - lensT0) / 0.35))), vx, vy, vw, vh, 0);
        if (st.cameraGrid && mode != PANO) {
            Color grid = new Color(255, 255, 255, 46);
            for (int i = 1; i < 3; i++) {
                Ui.fill(g, grid, vx + vw * i / 3, vy, 0.7, vh, 0);
                Ui.fill(g, grid, vx, vy + vh * i / 3, vw, 0.7, 0);
            }
            drawLevel(g, vx, vy, vw, vh);
        }
        if (mode == PORTRAIT && !modeDragging) drawPortraitHints(g, vx, vy, vw, vh, t);
        if (mode == PANO && !modeDragging) drawPanoGuide(g, vx, vy, vw, vh, t);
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

        // Objectifs (0,5 · 1x · 2) ou cadran de zoom
        if (!pano) drawZoom(g, ctx, vy + vh, t);

        // Barre du haut : flash, chevron des réglages, retardateur / format
        roundIcon(g, ctx, "bolt", 32, 66, flashOn ? Ui.YELLOW : Color.WHITE, flashOn ? new Color(0x3A3A1A) : new Color(0x262628), () -> {
            flashOn = !flashOn;
            PhoneOS.get().toast(flashOn ? tr("Flash activé") : tr("Flash désactivé"));
        });
        double chevRot = panelAnim * Math.PI;
        java.awt.geom.AffineTransform ot = g.getTransform();
        g.rotate(chevRot, Ui.W / 2.0, 66);
        Ui.glyph(g, "chevdown", new Color(255, 255, 255, panel ? 255 : 170), Ui.W / 2.0 - 8, 58, 16);
        g.setTransform(ot);
        ctx.button(Ui.W / 2.0 - 30, 46, 60, 40, () -> { panel = !panel; PhoneOS.get().click(); });
        if (mode == PHOTO) {
            String fmt = st.wide ? "16:9" : "4:3";
            Ui.fill(g, new Color(0x262628), Ui.W - 62, 55, 44, 22, 11);
            Ui.text(g, fmt, Ui.W - 40, 70, Ui.font(600, 11), Color.WHITE, Ui.Align.CENTER);
            ctx.button(Ui.W - 70, 46, 64, 40, () -> { st.wide = !st.wide; PhoneData.save(); PhoneOS.get().click(); });
        } else {
            Ui.circle(g, timer > 0 ? new Color(0x3A3A1A) : new Color(0x262628), Ui.W - 32, 66, 15);
            Ui.glyph(g, "clock", timer > 0 ? Ui.YELLOW : Color.WHITE, Ui.W - 41, 57, 18);
            if (timer > 0) Ui.text(g, timer + "s", Ui.W - 52, 71, Ui.font(700, 10), Ui.YELLOW, Ui.Align.RIGHT);
            ctx.button(Ui.W - 64, 46, 60, 40, this::cycleTimer);
        }

        // Bande des modes (balayer le viseur ou toucher un mode)
        double my = Ui.H - 150;
        if (panelAnim < 0.98) {
            Composite oc = g.getComposite();
            g.setComposite(AlphaComposite.SrcOver.derive((float) (1 - panelAnim)));
            for (int i = 0; i < MODES.length; i++) {
                double cx = Ui.W / 2.0 + (i - shown) * 82;
                double d = Math.abs(i - shown);
                Color c = d < 0.5 ? Ui.YELLOW : new Color(255, 255, 255, (int) (230 - Math.min(1, d) * 60));
                Ui.text(g, tr(MODES[i]), cx, my, Ui.font(600, 11.5f), c, Ui.Align.CENTER);
                int idx = i;
                if (!panel && !pano) ctx.button(cx - 38, my - 16, 76, 26, () -> setMode(idx));
            }
            g.setComposite(oc);
        }
        if (panelAnim > 0.02) drawPanel(g, ctx, t);

        // Déclencheur (rouge pendant un panorama)
        double cy = Ui.H - 82, cx = Ui.W / 2.0;
        double press = t - pressT0 < 0.45 ? 1 - 0.14 * Math.sin(Math.min(1, (t - pressT0) / 0.35) * Math.PI) : 1;
        Ui.circle(g, Color.WHITE, cx, cy, 34);
        Ui.circle(g, Color.BLACK, cx, cy, 30.5);
        if (pano) Ui.fill(g, Ui.RED, cx - 13, cy - 13, 26, 26, 6);
        else Ui.circle(g, ctx.hover(cx - 34, cy - 34, 68, 68) ? new Color(0xE8E8E8) : Color.WHITE, cx, cy, 27.5 * press);
        if (countdownT0 > 0 || pano) {
            double k = pano ? Math.min(1, (t - panoT0) * PANO_SPEED / PANO_SWEEP) : (t - countdownT0) / timer;
            g.setColor(pano ? Ui.RED : Ui.YELLOW);
            Stroke os = g.getStroke();
            g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new Arc2D.Double(cx - 34, cy - 34, 68, 68, 90, -360 * k, Arc2D.OPEN));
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
        if (saving) spinner(g, tx, cy, t);
        if (!pano) ctx.button(tx - 28, cy - 28, 56, 56, () -> PhoneOS.get().open("gallery"));
        // Selfie (caméra frontale)
        Ui.circle(g, new Color(0x2C2C2E), Ui.W - 50, cy, 23);
        Ui.glyph(g, "flip", Color.WHITE, Ui.W - 62, cy - 12, 24);
        if (!pano) ctx.button(Ui.W - 76, cy - 26, 52, 52, fr.zeffut.mcphone.client.Selfie::start);

        if (pano) tickPano(t);
        if (review != null) renderReview(g, ctx, t);
    }

    // ---- Zoom ---------------------------------------------------------------------------------

    /** Objectifs proposés pour le mode. */
    private double[] lenses() {
        return switch (mode) {
            case PORTRAIT -> new double[]{1, 2};
            case PANO -> new double[]{0.5, 1};
            default -> new double[]{0.5, 1, 2};
        };
    }

    private static String zoomLabel(double z, boolean withX) {
        double r = Math.round(z * 10) / 10.0;
        String s = r == Math.floor(r) ? String.valueOf((int) r) : String.format(fr.zeffut.mcphone.client.ui.I18n.locale(), "%.1f", r);
        if (z < 0.95 && !withX) s = String.format(fr.zeffut.mcphone.client.ui.I18n.locale(), "%.1f", r).replace(",0", "");
        return withX ? s + "×" : s;
    }

    private void drawZoom(Graphics2D g, Ctx ctx, double frameBottom, double t) {
        double z = CameraLens.zoom();
        double dialA = zoomDragging ? 1 : Math.max(0, Math.min(1, 1.6 - (t - zoomDialT) * 2.2));
        double y = frameBottom - 30;
        if (dialA < 1 && panelAnim < 0.99) {
            Composite oc = g.getComposite();
            g.setComposite(AlphaComposite.SrcOver.derive((float) ((1 - dialA) * (1 - panelAnim))));
            double[] ls = lenses();
            double gap = 40, w = ls.length * gap;
            Ui.fill(g, new Color(0, 0, 0, 90), Ui.W / 2.0 - w / 2, y - 18, w, 36, 18);
            // Objectif actif : le plus grand dont le zoom est atteint.
            int active = 0;
            for (int i = 0; i < ls.length; i++) if (z >= ls[i] - 0.01) active = i;
            for (int i = 0; i < ls.length; i++) {
                double cx = Ui.W / 2.0 - w / 2 + gap / 2 + i * gap;
                boolean on = i == active;
                double r = on ? 15.5 : 12.5;
                Ui.circle(g, new Color(28, 28, 30, 220), cx, y, r);
                String label = on ? zoomLabel(z, true) : zoomLabel(ls[i], false);
                Ui.text(g, label, cx, y + 4, Ui.font(on ? 700 : 600, on ? 10.5f : 10f), on ? Ui.YELLOW : Color.WHITE, Ui.Align.CENTER);
                double lz = ls[i];
                if (!panel) ctx.button(cx - gap / 2, y - 20, gap, 40, () -> pickLens(lz));
            }
            g.setComposite(oc);
        }
        if (dialA > 0) {
            // Cadran : règle graduée en échelle logarithmique, la valeur courante au centre.
            Composite oc = g.getComposite();
            g.setComposite(AlphaComposite.SrcOver.derive((float) dialA));
            double cy = frameBottom + 6, R = 230;
            Paint op = g.getPaint();
            g.setPaint(new RadialGradientPaint((float) (Ui.W / 2.0), (float) (cy + R - 40), (float) R,
                    new float[]{0.6f, 1f}, new Color[]{new Color(0, 0, 0, 150), new Color(0, 0, 0, 0)}));
            g.fill(new java.awt.geom.Rectangle2D.Double(0, cy - 90, Ui.W, 96));
            g.setPaint(op);
            double lz = Math.log(z);
            double pxPerLog = 140;
            for (double v = 0.5; v <= 10.001; v += v < 1 ? 0.05 : v < 3 ? 0.1 : 0.5) {
                double dx = (Math.log(v) - lz) * pxPerLog;
                if (Math.abs(dx) > Ui.W / 2.0 + 10) continue;
                double ang = dx / R;
                double px = Ui.W / 2.0 + Math.sin(ang) * R, py = cy + R - Math.cos(ang) * R;
                boolean major = Math.abs(v - 0.5) < 0.01 || Math.abs(v - 1) < 0.01 || Math.abs(v - 2) < 0.01 || Math.abs(v - 5) < 0.01 || Math.abs(v - 10) < 0.01;
                double len = major ? 12 : 6;
                double fade = 1 - Math.min(1, Math.abs(dx) / (Ui.W / 2.0));
                Ui.line(g, new Color(255, 255, 255, (int) (60 + 160 * fade)), px, py - 30, px + Math.sin(ang) * len * 0, py - 30 - len, major ? 1.6f : 1f);
                if (major) Ui.text(g, zoomLabel(v, false), px, py - 48, Ui.font(600, 9.5f), new Color(255, 255, 255, (int) (90 + 160 * fade)), Ui.Align.CENTER);
            }
            Ui.line(g, Ui.YELLOW, Ui.W / 2.0, cy - 32, Ui.W / 2.0, cy - 50, 2f);
            Ui.fill(g, new Color(28, 28, 30, 230), Ui.W / 2.0 - 24, cy - 84, 48, 22, 11);
            Ui.text(g, zoomLabel(z, true), Ui.W / 2.0, cy - 68.5, Ui.font(700, 12), Ui.YELLOW, Ui.Align.CENTER);
            g.setComposite(oc);
        }
    }

    private void pickLens(double z) {
        if (Math.abs(CameraLens.zoom() - z) < 0.01) {
            // Second toucher sur l'objectif actif : on montre le cadran (zoom fin).
            zoomDialT = PhoneOS.get().time();
            return;
        }
        CameraLens.setZoom(z);
        lensT0 = PhoneOS.get().time();
        PhoneOS.get().click();
    }

    /** Molette (PhoneOS envoie -40 par cran vers le haut) : cran vers le haut = zoom avant. */
    @Override
    public void onScroll(double dy) { zoomStep(-dy / 40); }

    private void zoomStep(double steps) {
        if (review != null || pano || steps == 0) return;
        CameraLens.setZoom(CameraLens.zoom() * Math.exp(steps * 0.12));
        zoomDialT = PhoneOS.get().time();
    }

    // ---- Repères du viseur ----------------------------------------------------------------------

    /** Niveau : un trait qui devient jaune quand l'appareil est bien horizontal (inclinaison de la tête). */
    private void drawLevel(Graphics2D g, double vx, double vy, double vw, double vh) {
        var p = Minecraft.getInstance().player;
        if (p == null) return;
        double pitch = p.getXRot();
        if (Math.abs(pitch) > 8) return;
        double cx = vx + vw / 2, cy = vy + vh / 2;
        boolean ok = Math.abs(pitch) < 0.8;
        Color c = ok ? Ui.YELLOW : new Color(255, 255, 255, 200);
        double off = ok ? 0 : Math.max(-20, Math.min(20, pitch * 3));
        Ui.line(g, c, cx - 46, cy, cx - 16, cy, 1.4f);
        Ui.line(g, c, cx + 16, cy, cx + 46, cy, 1.4f);
        if (!ok) Ui.line(g, c, cx - 14, cy + off, cx + 14, cy + off, 1.4f);
    }

    private void drawPortraitHints(Graphics2D g, double vx, double vy, double vw, double vh, double t) {
        // Vignette douce : l'arrière-plan sera flouté sur la photo.
        Paint op = g.getPaint();
        g.setPaint(new RadialGradientPaint((float) (vx + vw / 2), (float) (vy + vh * 0.45), (float) (vh * 0.62),
                new float[]{0.55f, 1f}, new Color[]{new Color(0, 0, 0, 0), new Color(0, 0, 0, 120)}));
        g.fill(new java.awt.geom.Rectangle2D.Double(vx, vy, vw, vh));
        g.setPaint(op);
        String chip = tr("EFFET DE PROFONDEUR");
        Font f = Ui.font(700, 9.5f);
        double w = Ui.width(g, chip, f) + 16;
        Ui.fill(g, Ui.YELLOW, Ui.W / 2.0 - w / 2, vy + 10, w, 18, 4);
        Ui.text(g, chip, Ui.W / 2.0, vy + 22.5, f, Color.BLACK, Ui.Align.CENTER);
        // Cadre de mise au point sur le sujet (coins jaunes qui « respirent »).
        double s = 70 + 3 * Math.sin(t * 3), cx = vx + vw / 2, cy = vy + vh * 0.45;
        double x0 = cx - s / 2, y0 = cy - s * 0.6, x1 = cx + s / 2, y1 = cy + s * 0.6, k = 12;
        Color c = Ui.alpha(Ui.YELLOW, 0.9);
        Ui.line(g, c, x0, y0, x0 + k, y0, 1.5f); Ui.line(g, c, x0, y0, x0, y0 + k, 1.5f);
        Ui.line(g, c, x1, y0, x1 - k, y0, 1.5f); Ui.line(g, c, x1, y0, x1, y0 + k, 1.5f);
        Ui.line(g, c, x0, y1, x0 + k, y1, 1.5f); Ui.line(g, c, x0, y1, x0, y1 - k, 1.5f);
        Ui.line(g, c, x1, y1, x1 - k, y1, 1.5f); Ui.line(g, c, x1, y1, x1, y1 - k, 1.5f);
    }

    private void drawPanoGuide(Graphics2D g, double vx, double vy, double vw, double vh, double t) {
        double cy = vy + vh / 2;
        if (!pano) {
            Ui.text(g, tr("Touchez le déclencheur :"), Ui.W / 2.0, vy + vh + 22, Ui.font(500, 11), new Color(255, 255, 255, 220), Ui.Align.CENTER);
            Ui.text(g, tr("la caméra pivote toute seule."), Ui.W / 2.0, vy + vh + 37, Ui.font(500, 11), new Color(255, 255, 255, 220), Ui.Align.CENTER);
        }
        // Bande de progression avec la flèche, comme l'iPhone.
        double bh = 46, bw = vw - 40, bx = vx + 20, by = cy - bh / 2;
        Ui.stroke(g, new Color(255, 255, 255, 120), bx, by, bw, bh, 4, 1f);
        double k = pano ? Math.min(1, (t - panoT0) * PANO_SPEED / PANO_SWEEP) : 0;
        if (pano && !panoSlices.isEmpty()) {
            int total = 0;
            for (BufferedImage b : panoSlices.values()) total += b.getWidth();
            double sc = bh / (double) panoSlices.firstEntry().getValue().getHeight(), x = bx;
            // Pas plus large que la bande : on fait défiler vers la gauche.
            if (total * sc > bw) x -= total * sc - bw;
            Shape c0 = g.getClip();
            g.clip(new java.awt.geom.Rectangle2D.Double(bx, by, bw, bh));
            for (BufferedImage b : new ArrayList<>(panoSlices.values())) {
                double w = b.getWidth() * sc;
                Ui.drawImage(g, b, x, by, w + 0.5, bh);
                x += w;
            }
            g.setClip(c0);
        }
        double ax = bx + 6 + (bw - 30) * k;
        Ui.fill(g, Color.WHITE, ax, cy - 1, 18, 2, 1);
        java.awt.geom.Path2D.Double arrow = new java.awt.geom.Path2D.Double();
        arrow.moveTo(ax + 24, cy); arrow.lineTo(ax + 16, cy - 6); arrow.lineTo(ax + 16, cy + 6); arrow.closePath();
        g.setColor(Color.WHITE);
        g.fill(arrow);
    }

    // ---- Réglages (chevron) ---------------------------------------------------------------------

    private void drawPanel(Graphics2D g, Ctx ctx, double t) {
        PhoneData.Settings st = PhoneData.get().settings;
        double e = Anim.easeOut(panelAnim);
        double h = 168, y = Ui.H - 128 - h * e;
        Composite oc = g.getComposite();
        g.setComposite(AlphaComposite.SrcOver.derive((float) Math.min(1, panelAnim * 1.4)));
        Ui.fill(g, new Color(18, 18, 20, 235), 0, y, Ui.W, h + 10, 18);
        // Rangée de boutons ronds
        String[][] items = {
                {"bolt", tr("Flash"), flashOn ? tr("Oui") : tr("Non")},
                {"photos", tr("Format"), st.wide ? "16:9" : "4:3"},
                {"clock", tr("Retard."), timer == 0 ? tr("Non") : timer + " s"},
                {"grid", tr("Grille"), st.cameraGrid ? tr("Oui") : tr("Non")}};
        boolean[] on = {flashOn, st.wide, timer > 0, st.cameraGrid};
        Runnable[] acts = {
                () -> flashOn = !flashOn,
                () -> { st.wide = !st.wide; PhoneData.save(); },
                this::cycleTimer,
                () -> { st.cameraGrid = !st.cameraGrid; PhoneData.save(); }};
        double gap = Ui.W / 4.0;
        for (int i = 0; i < 4; i++) {
            double cx = gap / 2 + i * gap, cy = y + 30;
            Ui.circle(g, on[i] ? new Color(0x3A3A1A) : new Color(0x2C2C2E), cx, cy, 17);
            Ui.glyph(g, items[i][0], on[i] ? Ui.YELLOW : Color.WHITE, cx - 10, cy - 10, 20);
            Ui.text(g, items[i][1], cx, cy + 31, Ui.font(500, 10), new Color(255, 255, 255, 200), Ui.Align.CENTER);
            Ui.text(g, items[i][2], cx, cy + 44, Ui.font(700, 10), on[i] ? Ui.YELLOW : Color.WHITE, Ui.Align.CENTER);
            Runnable a = acts[i];
            if (panel) ctx.button(cx - gap / 2, cy - 22, gap, 72, () -> { a.run(); PhoneOS.get().click(); });
        }
        // Selfie : distance et angle (la molette règle aussi la distance pendant le selfie)
        double sy = y + 98;
        Ui.text(g, tr("SELFIE"), 16, sy + 4, Ui.font(700, 9.5f), new Color(255, 255, 255, 150));
        float d = CameraLens.selfieDistance(), a = CameraLens.selfieAngle();
        seg(g, ctx, 16, sy + 12, Ui.W / 2.0 - 22, new String[]{tr("Près"), tr("Bras"), tr("Loin")},
                d < 1.2 ? 0 : d < 2.0 ? 1 : 2, i -> st.selfieDistance = new float[]{1.0f, 1.45f, 2.6f}[i]);
        seg(g, ctx, Ui.W / 2.0 + 6, sy + 12, Ui.W / 2.0 - 22, new String[]{tr("Bas"), tr("Face"), tr("Haut")},
                a < -6 ? 0 : a > 6 ? 2 : 1, i -> st.selfieAngle = new float[]{-18f, 0f, 22f}[i]);
        Ui.text(g, tr("Distance"), 16 + (Ui.W / 2.0 - 22) / 2, sy + 56, Ui.font(400, 9.5f), new Color(255, 255, 255, 140), Ui.Align.CENTER);
        Ui.text(g, tr("Angle"), Ui.W / 2.0 + 6 + (Ui.W / 2.0 - 22) / 2, sy + 56, Ui.font(400, 9.5f), new Color(255, 255, 255, 140), Ui.Align.CENTER);
        g.setComposite(oc);
    }

    private void seg(Graphics2D g, Ctx ctx, double x, double y, double w, String[] labels, int sel, java.util.function.IntConsumer pick) {
        double h = 28, cw = w / labels.length;
        Ui.fill(g, new Color(0x2C2C2E), x, y, w, h, 14);
        Ui.fill(g, new Color(0x5A5A5E), x + sel * cw + 2, y + 2, cw - 4, h - 4, 12);
        for (int i = 0; i < labels.length; i++) {
            Ui.text(g, labels[i], x + i * cw + cw / 2, y + 18.5, Ui.font(i == sel ? 700 : 500, 10.5f), i == sel ? Ui.YELLOW : Color.WHITE, Ui.Align.CENTER);
            int idx = i;
            if (panel) ctx.button(x + i * cw, y - 4, cw, h + 8, () -> { pick.accept(idx); PhoneData.save(); PhoneOS.get().click(); });
        }
    }

    private void cycleTimer() {
        timer = timer == 0 ? 3 : timer == 3 ? 10 : 0;
        PhoneOS.get().toast(timer == 0 ? tr("Retardateur désactivé") : tr("Retardateur : %d s", timer));
    }

    private void roundIcon(Graphics2D g, Ctx ctx, String glyph, double cx, double cy, Color fg, Color bg, Runnable a) {
        Ui.circle(g, bg, cx, cy, 15);
        Ui.glyph(g, glyph, fg, cx - 9, cy - 9, 18);
        ctx.button(cx - 22, cy - 20, 44, 40, a);
    }

    private static void spinner(Graphics2D g, double cx, double cy, double t) {
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4;
            int k = (int) ((t * 10) % 8);
            double alpha = 0.25 + 0.75 * (((i - k) % 8 + 8) % 8) / 7.0;
            Ui.line(g, Ui.alpha(Color.WHITE, alpha), cx + Math.cos(a) * 5, cy + Math.sin(a) * 5, cx + Math.cos(a) * 9, cy + Math.sin(a) * 9, 2f);
        }
    }

    private void setMode(int m) {
        m = Math.max(0, Math.min(MODES.length - 1, m));
        if (m == mode) return;
        mode = m;
        // Chaque mode a ses objectifs : on reste dans la plage proposée.
        double[] ls = lenses();
        if (CameraLens.zoom() < ls[0]) CameraLens.setZoom(ls[0]);
        if (mode == PANO && CameraLens.zoom() > 1) CameraLens.setZoom(1);
        PhoneOS.get().click();
    }

    // ---- Gestes ---------------------------------------------------------------------------------

    @Override
    public boolean dragStart(double x, double y, boolean horizontal) {
        if (review != null || pano || panel) return false;
        double[] f = frame(modeAnim);
        double fb = f[1] + f[3];
        // Glisser sur les objectifs : cadran de zoom.
        if (horizontal && y > fb - 62 && y < fb + 6) {
            zoomDragging = true;
            zoomDragStart = CameraLens.zoom();
            return true;
        }
        if (!horizontal) return false;
        modeDragging = true;
        modeDrag = 0;
        return true;
    }

    @Override
    public void drag(double dx, double dy) {
        if (zoomDragging) {
            CameraLens.setZoom(zoomDragStart * Math.exp(-dx / 140));
            zoomDialT = PhoneOS.get().time();
            return;
        }
        modeDrag = dx;
    }

    @Override
    public void dragEnd(double vx, double vy) {
        if (zoomDragging) {
            zoomDragging = false;
            zoomDialT = PhoneOS.get().time();
            return;
        }
        modeDragging = false;
        double shown = Math.max(0, Math.min(MODES.length - 1, mode - modeDrag / 90));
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
        Ui.text(g, tr("Reprendre"), 22, Ui.H - 60, Ui.font(400, 15), Color.WHITE);
        ctx.button(0, Ui.H - 90, 120, 60, () -> review = null);
        Ui.text(g, tr("Utiliser la photo"), Ui.W - 20, Ui.H - 60, Ui.font(600, 15), Color.WHITE, Ui.Align.RIGHT);
        ctx.button(Ui.W - 150, Ui.H - 90, 150, 60, () -> {
            Consumer<BufferedImage> cb = captureFor;
            BufferedImage img = review;
            captureFor = null;
            review = null;
            if (cb != null) cb.accept(img);
        });
    }

    private void shoot() {
        if (review != null) return;
        if (pano) { finishPano(); return; }
        if (saving) return;
        pressT0 = PhoneOS.get().time();
        if (mode == PANO) { startPano(); return; }
        if (timer > 0) {
            if (countdownT0 > 0) { countdownT0 = -10; return; } // second appui : annule
            countdownT0 = PhoneOS.get().time();
            lastBeep = -1;
            return;
        }
        capture();
    }

    /** Recadre l'image entière au format du mode. */
    private BufferedImage crop(BufferedImage img, int m) {
        double ratio = ratioOf(m); // hauteur / largeur
        int iw = img.getWidth(), ih = img.getHeight();
        int w = Math.min(iw, (int) (ih / ratio)), h = Math.min(ih, (int) (w * ratio));
        return img.getSubimage((iw - w) / 2, (ih - h) / 2, w, h);
    }

    private void capture() {
        if (saving) return;
        saving = true;
        shotT0 = PhoneOS.get().time();
        PhoneOS.playSound(SoundEvents.SPYGLASS_USE, 1.8f, 0.9f);
        int m = mode;
        if (m == PORTRAIT) {
            FrameGrabber.takePhotoWithDepth((img, depth) -> {
                if (img == null) { saving = false; return; }
                // Le flou est calculé en tâche de fond (quelques centaines de ms), puis la photo est rangée.
                Photos.background(() -> {
                    BufferedImage fx = PhotoFx.portrait(img, depth);
                    Minecraft.getInstance().execute(() -> finish(crop(fx, m)));
                });
            });
            return;
        }
        FrameGrabber.takePhoto(img -> {
            if (img == null) { saving = false; return; }
            finish(crop(img, m));
        });
    }

    private void finish(BufferedImage out) {
        BufferedImage copy = Photos.scale(out, 4096);
        lastThumb = Photos.scale(copy, 200);
        thumbT0 = PhoneOS.get().time();
        if (captureFor != null) { review = copy; reviewT0 = PhoneOS.get().time(); }
        Photos.save(copy, f -> saving = false);
    }

    // ---- Panorama -------------------------------------------------------------------------------

    private void startPano() {
        var p = Minecraft.getInstance().player;
        if (p == null) return;
        pano = true;
        panel = false;
        panoT0 = PhoneOS.get().time();
        panoYaw0 = p.getYRot();
        panoLastYaw = panoYaw0;
        panoSeq = 0;
        panoDone = 0;
        panoCarry = 0;
        panoSlices.clear();
        PhoneOS.playSound(SoundEvents.NOTE_BLOCK_HAT.value(), 1.8f, 0.4f);
    }

    /** Une image du panorama : on fait pivoter le joueur et on garde la bande centrale correspondant au pas. */
    private void tickPano(double t) {
        var mc = Minecraft.getInstance();
        var p = mc.player;
        if (p == null) { pano = false; return; }
        double k = Math.min(1, (t - panoT0) * PANO_SPEED / PANO_SWEEP);
        float yaw = (float) (panoYaw0 + PANO_SWEEP * k);
        double delta = yaw - panoLastYaw;
        if (delta >= 1.0 || (k >= 1 && panoSeq == 0)) {
            // Largeur de la bande : angle parcouru rapporté au champ horizontal de la caméra.
            double vfov = Math.toRadians(mc.gameRenderer.mainCamera().getFov());
            double aspect = mc.getWindow().getWidth() / (double) Math.max(1, mc.getWindow().getHeight());
            double hfov = 2 * Math.atan(Math.tan(vfov / 2) * aspect);
            // En pixels entiers, en reportant les fractions (sinon le panorama « rétrécit »).
            int ww = Math.max(1, mc.getWindow().getWidth());
            double px = Math.tan(Math.toRadians(delta) / 2) / Math.tan(hfov / 2) * ww + panoCarry;
            int ipx = Math.max(1, (int) px);
            panoCarry = px - ipx;
            int seq = panoSeq++;
            FrameGrabber.grabSlice(ipx / (double) ww, 540, img -> {
                if (img != null && pano) panoSlices.put(seq, img);
                panoDone++;
            });
            panoLastYaw = yaw;
        }
        p.setYRot(yaw);
        p.yRotO = yaw;
        p.setYHeadRot(yaw);
        if (k >= 1) finishPano();
    }

    private void finishPano() {
        if (!pano) return;
        pano = false;
        List<BufferedImage> slices = new ArrayList<>(panoSlices.values());
        panoSlices.clear();
        if (slices.size() < 4) { PhoneOS.get().toast(tr("Panorama trop court")); return; }
        saving = true;
        shotT0 = PhoneOS.get().time();
        PhoneOS.playSound(SoundEvents.SPYGLASS_USE, 1.8f, 0.9f);
        Photos.background(() -> {
            int h = slices.get(0).getHeight(), w = 0;
            for (BufferedImage b : slices) w += b.getWidth();
            BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            int x = 0;
            for (BufferedImage b : slices) { g.drawImage(b, x, 0, b.getWidth(), h, null); x += b.getWidth(); }
            g.dispose();
            // On garde la bande centrale (comme le cadre guide de l'iPhone).
            int ch = (int) (h * 0.78);
            BufferedImage band = out.getSubimage(0, (h - ch) / 2, w, ch);
            Minecraft.getInstance().execute(() -> finish(band));
        });
    }

    @Override
    public boolean keyPressed(int key, int mods) {
        if (key == InputConstants.KEY_SPACE || key == InputConstants.KEY_RETURN) { shoot(); return true; }
        if (pano) return false;
        if (key == InputConstants.KEY_LEFT) { setMode(mode - 1); return true; }
        if (key == InputConstants.KEY_RIGHT) { setMode(mode + 1); return true; }
        if (key == InputConstants.KEY_UP) { zoomStep(1); return true; }
        if (key == InputConstants.KEY_DOWN) { zoomStep(-1); return true; }
        return false;
    }
}
