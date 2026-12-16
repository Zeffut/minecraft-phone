package fr.zeffut.mcphone.client;

import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.update.UpdateManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;

import static fr.zeffut.mcphone.client.ui.I18n.tr;

/**
 * Petite fenêtre en haut de l'écran pendant la mise à jour automatique du mod : version, pourcentage et barre de
 * progression, puis « prête » quelques secondes avant de disparaître. Dessinée par-dessus tout (menus compris, via
 * ToastManagerMixin), pour qu'on voie que le mod se met à jour sans que rien ne s'interrompe.
 */
public final class UpdateToast {
    private static final long READY_SHOWN = 7000, SLIDE = 300;
    private static long appearedAt, readyAt;
    private static float shownProgress;

    private UpdateToast() {}

    public static void render(GuiGraphicsExtractor g) {
        UpdateManager.Status s = UpdateManager.status();
        long now = System.currentTimeMillis();
        boolean downloading = s == UpdateManager.Status.DOWNLOADING, ready = s == UpdateManager.Status.READY;
        if (!downloading && !ready) { appearedAt = 0; return; }
        if (appearedAt == 0) appearedAt = now;
        if (ready && readyAt == 0) readyAt = now;
        if (ready && now - readyAt > READY_SHOWN) return;

        // Glissement depuis le haut à l'apparition, vers le haut à la disparition.
        float in = Math.min(1f, (now - appearedAt) / (float) SLIDE);
        float out = ready ? Math.min(1f, (READY_SHOWN - (now - readyAt)) / (float) SLIDE) : 1f;
        float k = ease(Math.min(in, out));

        Minecraft mc = Minecraft.getInstance();
        int w = 190, h = 40;
        int x = (g.guiWidth() - w) / 2;
        int y = 4 - (int) ((h + 6) * (1f - k));

        // Carte claire façon notification du téléphone, coins adoucis.
        int bg = 0xF2F2F2F7;
        g.fill(x + 2, y, x + w - 2, y + h, bg);
        g.fill(x, y + 2, x + w, y + h - 2, bg);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, bg);
        g.fill(x + 3, y + h, x + w - 3, y + h + 1, 0x33000000);

        g.blit(RenderPipelines.GUI_TEXTURED, PhoneMod.id("textures/phone/ui/icons/settings.png"), x + 6, y + 6, 0, 0, 20, 20, 128, 128, 128, 128);
        String title = tr("Mise à jour de Minecraft Phone");
        g.text(mc.font, mc.font.plainSubstrByWidth(title, w - 38), x + 32, y + 7, 0xFF1C1C1E, false);

        float target = ready ? 1f : Math.max(0f, UpdateManager.progress());
        shownProgress += (target - shownProgress) * 0.25f; // barre qui avance en douceur
        if (target < shownProgress) shownProgress = target;
        String sub = ready ? tr("Prête : active au prochain lancement")
                : tr("Version %s", UpdateManager.latest()) + " · "
                + (UpdateManager.progress() < 0 ? tr("Téléchargement…") : Math.round(shownProgress * 100) + " %");
        g.text(mc.font, mc.font.plainSubstrByWidth(sub, w - 38), x + 32, y + 18, 0xFF6C6C70, false);

        // Barre de progression (bleu système, verte une fois prête).
        int bx = x + 32, by = y + 31, bw = w - 40;
        g.fill(bx, by, bx + bw, by + 3, 0xFFD1D1D6);
        int fw = UpdateManager.progress() < 0 && !ready
                ? 0 : Math.round(bw * shownProgress);
        if (UpdateManager.progress() < 0 && !ready) { // taille inconnue : segment qui va et vient
            int seg = bw / 4, pos = (int) ((now / 6) % (bw + seg)) - seg;
            g.fill(bx + Math.max(0, pos), by, bx + Math.min(bw, pos + seg), by + 3, 0xFF0A84FF);
        } else if (fw > 0) {
            g.fill(bx, by, bx + fw, by + 3, ready ? 0xFF34C759 : 0xFF0A84FF);
        }
    }

    private static float ease(float t) { t = Math.max(0f, Math.min(1f, t)); return 1f - (1f - t) * (1f - t) * (1f - t); }
}
