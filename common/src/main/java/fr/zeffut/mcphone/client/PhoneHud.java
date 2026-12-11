package fr.zeffut.mcphone.client;

import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;

/**
 * Notification affichée en haut à droite de l'écran de jeu quand le téléphone est rangé
 * (« Nouveau message de … »). Disparaît après quelques secondes.
 */
public final class PhoneHud {
    private static String app, title, body;
    private static long shownAt;
    private static final long DURATION = 5000;

    private PhoneHud() {}

    public static void notify(String appId, String t, String b) {
        app = appId; title = t; body = b;
        shownAt = System.currentTimeMillis();
    }

    public static void render(GuiGraphicsExtractor g) {
        if (title == null || PhoneState.isFocused()) return;
        long age = System.currentTimeMillis() - shownAt;
        if (age > DURATION) { title = null; return; }
        Minecraft mc = Minecraft.getInstance();
        int w = 170, h = 34;
        float in = Math.min(1f, age / 250f), out = Math.min(1f, (DURATION - age) / 250f);
        float k = Math.min(in, out);
        int x = g.guiWidth() - (int) ((w + 6) * k);
        int y = 6;
        g.fill(x, y, x + w, y + h, 0xE6F2F2F7);
        g.fill(x, y + h, x + w, y + h + 1, 0x33000000);
        g.blit(RenderPipelines.GUI_TEXTURED, PhoneMod.id("textures/phone/ui/icons/" + app + ".png"), x + 5, y + 5, 0, 0, 24, 24, 128, 128, 128, 128);
        g.text(mc.font, mc.font.plainSubstrByWidth(title, w - 40), x + 35, y + 7, 0xFF1C1C1E, false);
        g.text(mc.font, mc.font.plainSubstrByWidth(body == null ? "" : body, w - 40), x + 35, y + 19, 0xFF6C6C70, false);
    }
}
