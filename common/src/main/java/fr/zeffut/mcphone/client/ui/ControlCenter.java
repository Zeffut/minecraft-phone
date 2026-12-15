package fr.zeffut.mcphone.client.ui;
import static fr.zeffut.mcphone.client.ui.I18n.tr;

import fr.zeffut.mcphone.client.apps.MusicApp;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.net.PhoneNet;
import net.minecraft.client.Minecraft;

import java.awt.*;
import java.awt.geom.Rectangle2D;

/** Centre de contrôle : glisser depuis le haut à droite. Réglages rapides, musique, luminosité, volume. */
final class ControlCenter {
    static final int BRIGHTNESS = 1, VOLUME = 2;
    private static final Rectangle2D brightRect = new Rectangle2D.Double(), volRect = new Rectangle2D.Double();

    private ControlCenter() {}

    /** Curseur sous le point (en points), ou 0. */
    static int sliderAt(double x, double y) {
        if (brightRect.contains(x, y)) return BRIGHTNESS;
        if (volRect.contains(x, y)) return VOLUME;
        return 0;
    }

    static void setSlider(int which, double y) {
        Rectangle2D r = which == BRIGHTNESS ? brightRect : volRect;
        double v = Math.max(0, Math.min(1, 1 - (y - r.getY()) / r.getHeight()));
        if (which == BRIGHTNESS) Minecraft.getInstance().options.gamma().set(v);
        else PhoneData.get().settings.musicVolume = (float) v;
    }

    static void sliderReleased(int which) {
        if (which == BRIGHTNESS) Minecraft.getInstance().options.save();
        else PhoneData.save();
    }

    static void render(Graphics2D g, Ctx c, PhoneOS os, double anim) {
        double e = 1 - Math.pow(1 - anim, 3);
        Composite old = g.getComposite();
        // Voile presque opaque : sans flou, le contenu dessous (page web, vidéo) restait lisible et gênait.
        Ui.fill(g, new Color(10, 10, 14, (int) (238 * e)), 0, 0, Ui.W, Ui.H, 0);
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) Math.min(1, e * 1.2)));
        double dy = -(1 - e) * 60;
        g.translate(0, dy);
        c.button(0, 0, Ui.W, Ui.H, os::closePanels); // clic dans le vide : fermer

        PhoneData.Settings st = PhoneData.get().settings;
        Color glass = new Color(78, 78, 86, 215);
        double x0 = 18, gap = 12, t = 52;
        double y0 = 66;

        // Bloc connectivité / réglages (2x2)
        Ui.fill(g, glass, x0, y0, t * 2 + gap, t * 2 + gap, 22);
        boolean online = PhoneNet.status() == PhoneNet.Status.ONLINE;
        toggle(g, c, x0 + 32, y0 + 32, "globe", online, Ui.GREEN, PhoneNet::retry);
        toggle(g, c, x0 + 32 + t + gap - 8, y0 + 32, "bell", st.notifications, Ui.RED, () -> { st.notifications = !st.notifications; PhoneData.save(); });
        toggle(g, c, x0 + 32, y0 + 32 + t + gap - 8, "moon", st.dark, Ui.PURPLE, () -> { st.dark = !st.dark; PhoneData.save(); });
        toggle(g, c, x0 + 32 + t + gap - 8, y0 + 32 + t + gap - 8, "speaker", st.clickSounds, Ui.ORANGE, () -> { st.clickSounds = !st.clickSounds; PhoneData.save(); });

        // Bloc musique (2x2)
        MusicApp music = os.app("music");
        double mx = x0 + (t + gap) * 2, mw = t * 2 + gap;
        Ui.fill(g, glass, mx, y0, mw, mw, 22);
        String title = music.nowPlaying();
        Ui.text(g, Ui.ellipsize(g, title == null ? tr("Musique") : title, Ui.font(600, 13), mw - 24), mx + 12, y0 + 26, Ui.font(600, 13), Color.WHITE);
        Ui.text(g, music.isPlaying() ? tr("En lecture") : tr("En pause"), mx + 12, y0 + 42, Ui.font(400, 11), new Color(255, 255, 255, 170));
        c.button(mx, y0, mw, 52, () -> { os.closePanels(); os.open("music"); });
        Ui.glyph(g, music.isPlaying() ? "pause" : "play", Color.WHITE, mx + mw / 2 - 30, y0 + 70, 24);
        c.button(mx + mw / 2 - 40, y0 + 60, 44, 44, music::toggle);
        Ui.glyph(g, "next", Color.WHITE, mx + mw / 2 + 10, y0 + 70, 24);
        c.button(mx + mw / 2 + 2, y0 + 60, 44, 44, () -> music.next(1));

        // Ligne 2 : heure réelle, caméra | curseurs luminosité / volume (hauteur 2 cases)
        double y1 = y0 + (t + gap) * 2;
        tile(g, c, x0, y1, t, st.realTime ? Ui.ACCENT : glass, "clock", () -> { st.realTime = !st.realTime; PhoneData.save(); });
        appTile(g, c, os, x0 + t + gap, y1, t, "camera");
        appTile(g, c, os, x0, y1 + t + gap, t, "calculator");
        appTile(g, c, os, x0 + t + gap, y1 + t + gap, t, "notes");

        double gamma = Minecraft.getInstance().options.gamma().get();
        slider(g, mx, y1, t, t * 2 + gap, gamma, "sun", brightRect);
        slider(g, mx + t + gap, y1, t, t * 2 + gap, st.musicVolume, "speaker", volRect);

        // Ligne 3 : « Ne pas déranger » (appels refusés sauf favoris, notifications silencieuses)
        double y2 = y1 + (t + gap) * 2;
        Ui.fill(g, st.dnd ? new Color(94, 92, 230, 230) : glass, x0, y2, Ui.W - x0 * 2, 44, 22);
        Ui.circle(g, st.dnd ? Color.WHITE : new Color(255, 255, 255, 50), x0 + 22, y2 + 22, 15);
        Ui.glyph(g, "moon", st.dnd ? new Color(94, 92, 230) : Color.WHITE, x0 + 13, y2 + 13, 18);
        Ui.text(g, tr("Ne pas déranger"), x0 + 48, y2 + 21, Ui.font(600, 14), Color.WHITE);
        Ui.text(g, st.dnd ? tr("Activé · favoris autorisés") : tr("Désactivé"), x0 + 48, y2 + 36, Ui.font(400, 11), new Color(255, 255, 255, 170));
        c.button(x0, y2, Ui.W - x0 * 2, 44, () -> { st.dnd = !st.dnd; PhoneData.save(); });
        y2 += 56;

        // Ligne 4 : lien vers les réglages
        Ui.fill(g, glass, x0, y2, Ui.W - x0 * 2, 44, 22);
        Ui.drawImage(g, Ui.icon("settings"), x0 + 8, y2 + 7, 30, 30);
        Ui.text(g, tr("Réglages"), x0 + 48, y2 + 27, Ui.font(600, 14), Color.WHITE);
        c.button(x0, y2, Ui.W - x0 * 2, 44, () -> { os.closePanels(); os.open("settings"); });

        g.translate(0, -dy);
        g.setComposite(old);
        // Rectangles des curseurs en points écran (sans le décalage d'animation : le panneau est ouvert quand on les touche).
    }

    private static void toggle(Graphics2D g, Ctx c, double cx, double cy, String glyph, boolean on, Color onColor, Runnable action) {
        Ui.circle(g, on ? onColor : new Color(120, 120, 128, 200), cx, cy, 20);
        Ui.glyph(g, glyph, Color.WHITE, cx - 11, cy - 11, 22);
        c.button(cx - 24, cy - 24, 48, 48, () -> { PhoneOS.get().click(); action.run(); });
    }

    private static void tile(Graphics2D g, Ctx c, double x, double y, double s, Color bg, String glyph, Runnable action) {
        Ui.fill(g, bg, x, y, s, s, 16);
        Ui.glyph(g, glyph, Color.WHITE, x + s / 2 - 12, y + s / 2 - 12, 24);
        c.button(x, y, s, s, () -> { PhoneOS.get().click(); action.run(); });
    }

    private static void appTile(Graphics2D g, Ctx c, PhoneOS os, double x, double y, double s, String app) {
        Ui.fill(g, new Color(78, 78, 86, 215), x, y, s, s, 16);
        Ui.drawImage(g, Ui.icon(app), x + 10, y + 10, s - 20, s - 20);
        c.button(x, y, s, s, () -> { os.closePanels(); os.open(app); });
    }

    private static void slider(Graphics2D g, double x, double y, double w, double h, double v, String glyph, Rectangle2D out) {
        Shape clip = g.getClip();
        Ui.fill(g, new Color(78, 78, 86, 215), x, y, w, h, 18);
        g.clip(new java.awt.geom.RoundRectangle2D.Double(x, y, w, h, 36, 36));
        double fh = h * Math.max(0, Math.min(1, v));
        Ui.fill(g, new Color(255, 255, 255, 235), x, y + h - fh, w, fh, 0);
        g.setClip(clip);
        Ui.glyph(g, glyph, v > 0.18 ? new Color(0x3A3A3F) : Color.WHITE, x + w / 2 - 11, y + h - 34, 22);
        out.setRect(x, y, w, h);
    }
}
