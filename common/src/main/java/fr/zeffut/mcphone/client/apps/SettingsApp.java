package fr.zeffut.mcphone.client.apps;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.ui.*;

import java.awt.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Réglages : apparence, fond d'écran, heure, sons, à propos. */
public final class SettingsApp extends App {
    private enum Page { MAIN, WALLPAPER, ABOUT }
    private Page page = Page.MAIN;

    public SettingsApp() { super("settings", "Réglages"); }

    @Override public void onOpen() { page = Page.MAIN; }

    @Override
    public boolean back() {
        if (page != Page.MAIN) { page = Page.MAIN; scroll.reset(); return true; }
        return false;
    }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        switch (page) {
            case MAIN -> renderMain(g, ctx);
            case WALLPAPER -> renderWallpaper(g, ctx);
            case ABOUT -> renderAbout(g, ctx);
        }
    }

    // ---- Lignes -------------------------------------------------------------------------------

    private double rowY;

    private void section(Graphics2D g, String title, int rows) {
        rowY += 10;
        if (title != null) { Ui.text(g, title.toUpperCase(), 28, rowY + 12, Ui.font(400, 11), Ui.text2()); rowY += 20; }
        Ui.fill(g, Ui.card(), 12, rowY, Ui.W - 24, rows * 44, 12);
    }

    private void iconBox(Graphics2D g, String glyph, Color c, double y) {
        Ui.fill(g, c, 22, y + 9, 26, 26, 7);
        Ui.glyph(g, glyph, Color.WHITE, 26, y + 13, 18);
    }

    private void separator(Graphics2D g, boolean last) {
        if (!last) Ui.fill(g, Ui.separator(), 58, rowY + 43.5, Ui.W - 70, 0.7, 0);
    }

    private void toggleRow(Graphics2D g, Ctx ctx, String glyph, Color c, String label, Supplier<Boolean> get, Consumer<Boolean> set, boolean last) {
        iconBox(g, glyph, c, rowY);
        Ui.text(g, label, 58, rowY + 27, Ui.font(400, 14), Ui.text());
        boolean on = get.get();
        double sx = Ui.W - 70, sy = rowY + 10;
        Ui.fill(g, on ? Ui.GREEN : Ui.card2(), sx, sy, 46, 24, 12);
        Ui.circle(g, Color.WHITE, on ? sx + 34 : sx + 12, sy + 12, 10);
        ctx.button(12, rowY, Ui.W - 24, 44, () -> { set.accept(!on); PhoneData.save(); });
        separator(g, last);
        rowY += 44;
    }

    private void linkRow(Graphics2D g, Ctx ctx, String glyph, Color c, String label, String value, Runnable action, boolean last) {
        iconBox(g, glyph, c, rowY);
        Ui.text(g, label, 58, rowY + 27, Ui.font(400, 14), Ui.text());
        if (value != null) Ui.text(g, value, Ui.W - 42, rowY + 27, Ui.font(400, 14), Ui.text2(), Ui.Align.RIGHT);
        if (action != null) {
            Ui.glyph(g, "chevron", Ui.text2(), Ui.W - 38, rowY + 14, 16);
            ctx.button(12, rowY, Ui.W - 24, 44, action);
        }
        separator(g, last);
        rowY += 44;
    }

    // ---- Pages --------------------------------------------------------------------------------

    private void renderMain(Graphics2D g, Ctx ctx) {
        PhoneData.Settings s = PhoneData.get().settings;
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        rowY = header(g, ctx, "Réglages", null, null) - 10;

        section(g, null, 1);
        Ui.avatar(g, playerName(), 42, rowY + 22, 16);
        Ui.text(g, playerName(), 68, rowY + 20, Ui.font(600, 14), Ui.text());
        Ui.text(g, "Compte Minecraft", 68, rowY + 36, Ui.font(400, 11), Ui.text2());
        rowY += 44;

        section(g, "Apparence", 2);
        linkRow(g, ctx, "wallpaper", Ui.ACCENT, "Fond d'écran", wallpaperName(), () -> { page = Page.WALLPAPER; scroll.reset(); }, false);
        toggleRow(g, ctx, "moon", new Color(0x5E5CE6), "Mode sombre", () -> s.dark, v -> s.dark = v, true);

        section(g, "Général", 3);
        toggleRow(g, ctx, "clock", new Color(0x8E8E93), "Heure réelle", () -> s.realTime, v -> s.realTime = v, false);
        toggleRow(g, ctx, "bell", Ui.RED, "Notifications", () -> s.notifications, v -> s.notifications = v, false);
        toggleRow(g, ctx, "speaker", Ui.PINK, "Sons des touches", () -> s.clickSounds, v -> s.clickSounds = v, true);

        section(g, "Musique", 1);
        iconBox(g, "speaker", Ui.ORANGE, rowY);
        double bx = 58, bw = Ui.W - 92, by = rowY + 20;
        Ui.fill(g, Ui.card2(), bx, by, bw, 5, 2.5);
        Ui.fill(g, Ui.ACCENT, bx, by, bw * s.musicVolume, 5, 2.5);
        Ui.circle(g, Color.WHITE, bx + bw * s.musicVolume, by + 2.5, 9);
        Ui.stroke(g, Ui.separator(), bx + bw * s.musicVolume - 9, by - 6.5, 18, 18, 9, 0.8f);
        for (int i = 0; i <= 10; i++) {
            final float v = i / 10f;
            ctx.button(bx + bw * v - bw / 20, rowY, bw / 10, 44, () -> { s.musicVolume = v; PhoneData.save(); MusicApp.applyVolume(); });
        }
        rowY += 44;

        section(g, null, 1);
        linkRow(g, ctx, "info", new Color(0x8E8E93), "À propos", null, () -> { page = Page.ABOUT; scroll.reset(); }, true);
        double contentH = rowY + 40;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
    }

    private static String playerName() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        return mc.getUser() != null ? mc.getUser().getName() : "Joueur";
    }

    private static String wallpaperName() {
        PhoneData.Settings s = PhoneData.get().settings;
        return !s.wallpaperPhoto.isEmpty() ? "Photo" : Wallpapers.NAMES[Math.floorMod(s.wallpaper, Wallpapers.COUNT)];
    }

    private void renderWallpaper(Graphics2D g, Ctx ctx) {
        PhoneData.Settings s = PhoneData.get().settings;
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, "Fond d'écran", "Réglages", () -> { page = Page.MAIN; scroll.reset(); });
        double w = (Ui.W - 24 - 20) / 3.0, h = w * Ui.H / Ui.W;
        for (int i = 0; i < Wallpapers.COUNT; i++) {
            double x = 12 + (i % 3) * (w + 10), yy = y + (i / 3) * (h + 34);
            Ui.drawCover(g, Wallpapers.builtin(i), x, yy, w, h, 10);
            boolean sel = s.wallpaperPhoto.isEmpty() && s.wallpaper == i;
            if (sel) Ui.stroke(g, Ui.ACCENT, x - 1.5, yy - 1.5, w + 3, h + 3, 11, 3f);
            Ui.text(g, Wallpapers.NAMES[i], x + w / 2, yy + h + 18, Ui.font(sel ? 600 : 400, 12), sel ? Ui.ACCENT : Ui.text(), Ui.Align.CENTER);
            final int idx = i;
            ctx.button(x, yy, w, h + 24, () -> { s.wallpaper = idx; s.wallpaperPhoto = ""; PhoneData.save(); });
        }
        double yy = y + 2 * (h + 34) + 6;
        for (String l : Ui.wrap(g, "Astuce : dans la Galerie, ouvre une photo et touche « Fond d'écran » pour l'utiliser ici.", Ui.font(400, 12), Ui.W - 40)) {
            Ui.text(g, l, 20, yy, Ui.font(400, 12), Ui.text2());
            yy += 16;
        }
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(yy + 40, Ui.H);
    }

    private void renderAbout(Graphics2D g, Ctx ctx) {
        rowY = header(g, ctx, "À propos", "Réglages", () -> page = Page.MAIN) - 10;
        section(g, null, 4);
        linkRow(g, ctx, "info", new Color(0x8E8E93), "Modèle", "MinePhone", null, false);
        linkRow(g, ctx, "star", Ui.ORANGE, "Version", fr.zeffut.mcphone.PhoneMod.version(), null, false);
        linkRow(g, ctx, "user", Ui.ACCENT, "Joueur", playerName(), null, false);
        linkRow(g, ctx, "globe", Ui.GREEN, "Monde", worldLabel(), null, true);
        double y = rowY + 24;
        for (String l : Ui.wrap(g, "Minecraft Phone par Zeffut. Police Inter (SIL Open Font License).", Ui.font(400, 12), Ui.W - 40)) {
            Ui.text(g, l, 20, y, Ui.font(400, 12), Ui.text2());
            y += 16;
        }
    }

    private static String worldLabel() {
        String k = PhoneData.worldKey();
        int i = k.indexOf(':');
        return i < 0 ? k : k.substring(i + 1);
    }
}
