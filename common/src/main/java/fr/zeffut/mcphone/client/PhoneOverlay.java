package fr.zeffut.mcphone.client;
import static fr.zeffut.mcphone.client.ui.I18n.tr;

import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.net.Calls;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.ui.Ui;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * « Île » affichée sur l'écran de jeu quand le téléphone est rangé : appel en cours (durée, micro, raccrocher),
 * FaceTime (petite vidéo de l'autre), musique… Déplaçable : chat ouvert, on la fait glisser où on veut
 * (position gardée). Les boutons se cliquent aussi chat ouvert.
 *
 * Les autres fonctions du téléphone s'y branchent avec {@link #addSource(Supplier)} (ex. la musique).
 */
public final class PhoneOverlay {
    /** Un bouton de l'île : icône (glyphs/), action. */
    public record Action(String glyph, Color color, Runnable run) {}

    /**
     * Contenu proposé par une source. {@code priority} : la plus haute est affichée (appel = 100).
     * {@code progress} : barre de progression 0..1, ou négatif pour aucune.
     */
    public record Item(int priority, String app, String title, String subtitle, double progress, List<Action> actions) {}

    private static final List<Supplier<Item>> SOURCES = new CopyOnWriteArrayList<>();
    private static final Identifier ID = PhoneMod.id("overlay");
    private static fr.zeffut.mcphone.compat.GpuTex tex;
    private static BufferedImage canvas;
    private static long lastDraw;
    private static Kind lastKind = Kind.NONE;
    private static int texW, texH;
    // Position (en px GUI) et taille courantes
    private static int ox, oy, ow, oh;
    private static boolean shown;
    private static final List<double[]> buttons = new ArrayList<>(); // x, y, w, h (px GUI, relatifs à l'île)
    private static final List<Runnable> actions = new ArrayList<>();
    // Glisser
    private static boolean dragging, moved;
    private static double grabX, grabY, downX, downY;

    private PhoneOverlay() {}

    /** Ajoute une source de contenu (appelée à chaque image : doit être rapide ; null = rien à montrer). */
    public static void addSource(Supplier<Item> source) { SOURCES.add(source); }

    // ---- Contenu ------------------------------------------------------------------------------------

    private enum Kind { NONE, RING, CALL, VIDEO, ITEM }

    private static Kind kind() {
        // Ça sonne, téléphone rangé : notification d'appel, même si l'île est désactivée dans les réglages.
        if (!PhoneState.isOpen() && Calls.get().state() == Calls.State.INCOMING) return Kind.RING;
        // En selfie pendant un FaceTime, l'écran du téléphone n'est plus visible : l'île montre les autres.
        if (PhoneState.isOpen() && !Selfie.inCall() || !PhoneData.get().settings.overlay) return Kind.NONE;
        Calls c = Calls.get();
        if (c.state() != Calls.State.NONE) {
            if (c.state() == Calls.State.ACTIVE && c.video() && c.remoteFrame() != null && c.peerCameraOn()) return Kind.VIDEO;
            return Kind.CALL;
        }
        return best() != null ? Kind.ITEM : Kind.NONE;
    }

    private static Item best() {
        Item best = null;
        for (Supplier<Item> s : SOURCES) {
            try {
                Item i = s.get();
                if (i != null && (best == null || i.priority() > best.priority())) best = i;
            } catch (Exception ignored) { }
        }
        return best;
    }

    // ---- Rendu --------------------------------------------------------------------------------------

    public static void render(GuiGraphicsExtractor g) {
        Kind k = kind();
        shown = k != Kind.NONE;
        if (!shown) { dragging = false; return; }
        int w = k == Kind.VIDEO ? 72 : k == Kind.RING ? 176 : 150, h = k == Kind.VIDEO ? 120 : k == Kind.RING ? 48 : 34;
        int sw = g.guiWidth(), shh = g.guiHeight();
        var st = PhoneData.get().settings;
        if (!dragging) {
            ox = (int) Math.round(st.overlayX * sw - w / 2.0);
            oy = (int) Math.round(st.overlayY * shh);
        }
        ox = Math.max(2, Math.min(sw - w - 2, ox));
        oy = Math.max(2, Math.min(shh - h - 2, oy));
        ow = w;
        oh = h;
        int scale = Math.max(1, (int) Math.round(Minecraft.getInstance().getWindow().getGuiScale()));
        long now = System.currentTimeMillis();
        if (tex == null || texW != w * scale || texH != h * scale || k != lastKind || now - lastDraw > (k == Kind.VIDEO ? 66 : k == Kind.RING ? 40 : 120)) {
            lastDraw = now;
            lastKind = k;
            draw(k, w, h, scale);
        }
        // La notification d'appel glisse depuis le haut de l'écran.
        int slide = 0;
        if (k == Kind.RING) {
            Calls.Call in = Calls.get().incoming();
            float t = in == null ? 1f : PhoneState.clamp01((now - in.ringStart) / 350f);
            slide = Math.round((1f - PhoneState.easeOutBack(t)) * (oy + h));
        }
        g.blit(RenderPipelines.GUI_TEXTURED, ID, ox, oy - slide, 0, 0, w, h, texW, texH, texW, texH);
    }

    private static void draw(Kind k, int w, int h, int scale) {
        // Image réutilisée d'un dessin à l'autre (même taille), effacée avant chaque dessin.
        BufferedImage img = canvas;
        if (img == null || img.getWidth() != w * scale || img.getHeight() != h * scale)
            canvas = img = new BufferedImage(w * scale, h * scale, BufferedImage.TYPE_INT_ARGB);
        else java.util.Arrays.fill(((DataBufferInt) img.getRaster().getDataBuffer()).getData(), 0);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.scale(scale, scale);
        buttons.clear();
        actions.clear();
        try {
            switch (k) {
                case RING -> drawRing(g, w, h);
                case CALL -> drawCall(g, w, h);
                case VIDEO -> drawVideo(g, w, h);
                case ITEM -> drawItem(g, w, h, best());
                default -> { }
            }
        } catch (Exception e) {
            PhoneMod.LOG.debug("Île : {}", e.toString());
        } finally {
            g.dispose();
        }
        upload(img);
    }

    private static void pill(Graphics2D g, int w, int h) {
        Ui.fill(g, new Color(0, 0, 0, 60), 0.5, 1, w - 1, h - 1, h / 2.0);
        Ui.fill(g, new Color(12, 12, 14, 235), 0, 0, w, h - 1, h / 2.0);
    }

    private static void button(Graphics2D g, String glyph, Color bg, Color fg, double cx, double cy, double r, Runnable run) {
        Ui.circle(g, bg, cx, cy, r);
        Ui.glyph(g, glyph, fg, cx - r * 0.55, cy - r * 0.55, r * 1.1);
        buttons.add(new double[]{cx - r, cy - r, r * 2, r * 2});
        actions.add(run);
    }

    /** Notification d'appel entrant : qui appelle, la touche pour sortir le téléphone, refuser / répondre (chat ouvert). */
    private static void drawRing(Graphics2D g, int w, int h) {
        Calls c = Calls.get();
        Calls.Call call = c.incoming();
        if (call == null) return;
        Ui.fill(g, new Color(0, 0, 0, 60), 0.5, 1, w - 1, h - 1, 16);
        Ui.fill(g, new Color(12, 12, 14, 240), 0, 0, w, h - 1, 16);
        Online.Person p = call.main();
        String name = call.title().isEmpty() && p != null ? Online.get().displayName(p.number()) : call.title();
        double cy = h / 2.0 - 0.5, pulse = (Math.sin(System.currentTimeMillis() / 180.0) + 1) / 2;
        Ui.circle(g, Ui.alpha(Ui.GREEN, 0.55 - 0.4 * pulse), 23, cy, 15 + 3 * pulse);
        Ui.avatar(g, name, p == null ? null : p.uuid(), 23, cy, 14);
        double x = 45, max = w - x - 60;
        Ui.text(g, Ui.ellipsize(g, name, Ui.font(600, 9.5f), max), x, 14.5, Ui.font(600, 9.5f), Color.WHITE);
        Ui.text(g, Ui.ellipsize(g, call.video ? tr("Appel vidéo entrant") : tr("Appel entrant"), Ui.font(400, 7.5f), max), x, 25,
                Ui.font(400, 7.5f), new Color(255, 255, 255, 170));
        String key = Ui.ellipsize(g, PhoneKeys.TOGGLE_PHONE.getTranslatedKeyMessage().getString().toUpperCase(java.util.Locale.ROOT), Ui.font(600, 7), 40);
        double kw = Math.max(11, Ui.width(g, key, Ui.font(600, 7)) + 6);
        Ui.fill(g, new Color(255, 255, 255, 55), x, 30, kw, 11, 3);
        Ui.text(g, key, x + kw / 2, 38, Ui.font(600, 7), Color.WHITE, Ui.Align.CENTER);
        Ui.text(g, Ui.ellipsize(g, tr("Ouvrir"), Ui.font(500, 7.5f), max - kw - 4), x + kw + 4, 38.2, Ui.font(500, 7.5f), Color.WHITE);
        button(g, "hangup", Ui.RED, Color.WHITE, w - 45, cy, 11.5, c::decline);
        button(g, call.video ? "video" : "call", Ui.GREEN, Color.WHITE, w - 18, cy, 11.5, c::answer);
    }

    private static void drawCall(Graphics2D g, int w, int h) {
        Calls c = Calls.get();
        pill(g, w, h);
        Calls.Call call = c.shown();
        Online.Person p = c.peer();
        String name = call == null ? "" : call.title().isEmpty() && p != null ? Online.get().displayName(p.number()) : call.title();
        Ui.avatar(g, name, p == null ? null : p.uuid(), 17, h / 2.0 - 0.5, 11);
        Calls.State st = c.state();
        String sub = switch (st) {
            case OUTGOING -> tr("Appel…");
            default -> String.format("%d:%02d", c.seconds() / 60, c.seconds() % 60) + (c.voice().muted() ? " · " + tr("micro coupé") : "");
        };
        double right = st == Calls.State.ACTIVE ? 56 : 32;
        Ui.text(g, Ui.ellipsize(g, name, Ui.font(600, 9), w - 34 - right), 33, 15, Ui.font(600, 9), Color.WHITE);
        Ui.text(g, sub, 33, 25.5, Ui.font(400, 7.5f), st == Calls.State.ACTIVE ? Ui.GREEN : new Color(255, 255, 255, 170));
        double cy = h / 2.0 - 0.5;
        if (st == Calls.State.ACTIVE) {
            boolean m = c.voice().muted();
            button(g, m ? "micoff" : "mic", m ? Color.WHITE : new Color(255, 255, 255, 50), m ? Color.BLACK : Color.WHITE, w - 40, cy, 10.5,
                    () -> c.voice().setMuted(!c.voice().muted()));
        }
        button(g, "hangup", Ui.RED, Color.WHITE, w - 16, cy, 10.5, c::hangup);
    }

    private static void drawVideo(Graphics2D g, int w, int h) {
        Calls c = Calls.get();
        BufferedImage f = c.remoteFrame();
        Ui.fill(g, new Color(0, 0, 0, 70), 0.5, 1, w - 1, h - 1, 12);
        Ui.fill(g, Color.BLACK, 0, 0, w, h - 1, 12);
        if (f != null) Ui.drawCover(g, f, 0, 0, w, h - 1, 12);
        g.setPaint(new GradientPaint(0, h - 38, new Color(0, 0, 0, 0), 0, h, new Color(0, 0, 0, 170)));
        Shape old = g.getClip();
        g.clip(new java.awt.geom.RoundRectangle2D.Double(0, 0, w, h - 1, 24, 24));
        g.fillRect(0, h - 38, w, 38);
        g.setClip(old);
        Calls.Call call = c.shown();
        Online.Person p = c.peer();
        String name = call == null ? "" : call.title().isEmpty() && p != null ? Online.get().displayName(p.number()) : call.title();
        Ui.text(g, Ui.ellipsize(g, name, Ui.font(600, 8), w - 12), 6, 12, Ui.font(600, 8), Color.WHITE);
        boolean m = c.voice().muted();
        button(g, m ? "micoff" : "mic", m ? Color.WHITE : new Color(255, 255, 255, 60), m ? Color.BLACK : Color.WHITE, w / 2.0 - 13, h - 15, 9,
                () -> c.voice().setMuted(!c.voice().muted()));
        button(g, "hangup", Ui.RED, Color.WHITE, w / 2.0 + 13, h - 15, 9, c::hangup);
    }

    private static void drawItem(Graphics2D g, int w, int h, Item it) {
        if (it == null) return;
        pill(g, w, h);
        Ui.drawImage(g, Ui.icon(it.app()), 6, 6, h - 13, h - 13);
        int n = it.actions() == null ? 0 : it.actions().size();
        double right = n * 22 + 4;
        Ui.text(g, Ui.ellipsize(g, it.title(), Ui.font(600, 9), w - 36 - right), 33, 15, Ui.font(600, 9), Color.WHITE);
        if (it.subtitle() != null)
            Ui.text(g, Ui.ellipsize(g, it.subtitle(), Ui.font(400, 7.5f), w - 36 - right), 33, 25.5, Ui.font(400, 7.5f), new Color(255, 255, 255, 170));
        if (it.progress() >= 0) {
            Ui.fill(g, new Color(255, 255, 255, 40), 33, h - 5, w - 36 - right, 1.5, 0.75);
            Ui.fill(g, Color.WHITE, 33, h - 5, (w - 36 - right) * Math.min(1, it.progress()), 1.5, 0.75);
        }
        for (int i = 0; i < n; i++) {
            Action a = it.actions().get(n - 1 - i);
            button(g, a.glyph(), new Color(255, 255, 255, 30), a.color() == null ? Color.WHITE : a.color(), w - 16 - i * 22, h / 2.0 - 0.5, 9.5, a.run());
        }
    }

    private static void upload(BufferedImage img) {
        Minecraft mc = Minecraft.getInstance();
        if (tex == null || texW != img.getWidth() || texH != img.getHeight()) {
            if (tex != null) tex.close();
            texW = img.getWidth();
            texH = img.getHeight();
            tex = new fr.zeffut.mcphone.compat.GpuTex(ID, texW, texH);
        }
        tex.uploadArgbIfChanged(((DataBufferInt) img.getRaster().getDataBuffer()).getData(), false);
    }

    // ---- Souris (chat ouvert) -----------------------------------------------------------------------

    private static boolean usable(Screen screen) { return shown && screen instanceof ChatScreen; }

    private static boolean over(double x, double y) { return x >= ox && x <= ox + ow && y >= oy && y <= oy + oh; }

    /** @return true si le clic est pour l'île. Coordonnées en px GUI. */
    public static boolean click(Screen screen, double x, double y) {
        if (!usable(screen) || !over(x, y)) return false;
        dragging = true;
        moved = false;
        grabX = x - ox;
        grabY = y - oy;
        downX = x;
        downY = y;
        return true;
    }

    public static boolean drag(double x, double y) {
        if (!dragging) return false;
        if (Math.abs(x - downX) + Math.abs(y - downY) > 3) moved = true;
        if (moved) { ox = (int) Math.round(x - grabX); oy = (int) Math.round(y - grabY); }
        return true;
    }

    public static boolean release(Screen screen, double x, double y) {
        if (!dragging) return false;
        dragging = false;
        if (moved) {
            var st = PhoneData.get().settings;
            st.overlayX = (float) ((ox + ow / 2.0) / Math.max(1, screen.width));
            st.overlayY = (float) (oy / (double) Math.max(1, screen.height));
            PhoneData.save();
            return true;
        }
        // Simple clic : bouton touché ?
        double rx = x - ox, ry = y - oy;
        for (int i = 0; i < buttons.size(); i++) {
            double[] b = buttons.get(i);
            if (rx >= b[0] - 2 && rx <= b[0] + b[2] + 2 && ry >= b[1] - 2 && ry <= b[1] + b[3] + 2) {
                actions.get(i).run();
                lastDraw = 0;
                return true;
            }
        }
        // Clic ailleurs : ouvre le téléphone.
        Minecraft.getInstance().gui.setScreen(null);
        PhoneState.setOpen(true);
        return true;
    }
}
