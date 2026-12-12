package fr.zeffut.mcphone.client;
import static fr.zeffut.mcphone.client.ui.I18n.tr;

import fr.zeffut.mcphone.client.data.Photos;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.sounds.SoundEvents;

import java.awt.image.BufferedImage;

/**
 * Mode selfie (caméra frontale), façon GTA : la caméra passe devant le joueur, bras tendu,
 * le décor derrière lui. Clic gauche = photo, clic droit / Échap / flèche du bas = retour.
 */
public final class Selfie {
    private static boolean active;
    private static CameraType previous;
    private static long flashAt;
    private static boolean saving;
    private static float anim;
    /** Selfie pendant un FaceTime : pas de photo, on filme son visage. */
    private static boolean call;

    private Selfie() {}

    public static boolean active() { return active; }

    /** 0..1 : progression de l'entrée en mode selfie (bras tendu, caméra qui s'approche). */
    public static float amount() { return anim; }

    public static boolean inCall() { return active && call; }

    /** Caméra avant pendant un FaceTime. */
    public static void startCall() {
        start();
        if (active) call = true;
    }

    public static void start() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || active) return;
        active = true;
        call = false;
        anim = 0f;
        previous = mc.options.getCameraType();
        mc.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        PhoneState.setFocused(false);
        // Le bouton est touché depuis la vue de près (ou le chat) : on ferme cet écran tout de suite,
        // sinon il resterait ouvert pendant son animation et le mode selfie s'arrêterait aussitôt.
        if (mc.gui.screen() != null) mc.gui.setScreen(null);
        PhoneOS.playSound(SoundEvents.SPYGLASS_USE, 1.4f, 0.6f);
    }

    public static void stop() {
        if (!active) return;
        active = false;
        call = false;
        Minecraft mc = Minecraft.getInstance();
        mc.options.setCameraType(previous == null || previous == CameraType.THIRD_PERSON_FRONT ? CameraType.FIRST_PERSON : previous);
        // On revient sur l'appareil photo, en grand.
        if (PhoneState.isOpen()) PhoneState.setFocused(true);
    }

    /** Tick client : on sort du mode si le téléphone est rangé ou si la vue a été changée (F5). */
    public static void tick(Minecraft mc) {
        if (!active) return;
        anim = Math.min(1f, anim + 0.2f);
        if (mc.player == null || !PhoneState.isOpen() || mc.options.getCameraType() != CameraType.THIRD_PERSON_FRONT
                || mc.gui.screen() != null && !(mc.gui.screen() instanceof PhoneScreen)) {
            active = false;
            call = false;
            if (mc.options.getCameraType() == CameraType.THIRD_PERSON_FRONT) mc.options.setCameraType(CameraType.FIRST_PERSON);
        }
    }

    public static void shoot() {
        if (saving || call) return;
        saving = true;
        flashAt = System.currentTimeMillis();
        PhoneOS.playSound(SoundEvents.SPYGLASS_USE, 1.8f, 0.9f);
        FrameGrabber.takePhoto(img -> {
            if (img == null) { saving = false; return; }
            int w = Math.min(img.getWidth(), (int) (img.getHeight() * FrameGrabber.PORTRAIT));
            BufferedImage out = img.getSubimage((img.getWidth() - w) / 2, 0, w, img.getHeight());
            Photos.save(Photos.scale(out, 4096), f -> saving = false);
        });
    }

    /** Interface du mode selfie : cadre portrait, déclencheur et aide. */
    public static void renderHud(GuiGraphicsExtractor g) {
        if (!active) return;
        Minecraft mc = Minecraft.getInstance();
        int sw = g.guiWidth(), sh = g.guiHeight();
        int fw = Math.min(sw, (int) (sh * FrameGrabber.PORTRAIT));
        int fx = (sw - fw) / 2;
        // Assombrit ce qui sort du cadre de la photo.
        g.fill(0, 0, fx, sh, 0x88000000);
        g.fill(fx + fw, 0, sw, sh, 0x88000000);
        // Déclencheur.
        int cx = sw / 2, cy = sh - 34;
        if (call) {
            String h = tr("Appel vidéo · caméra avant   ·   Clic droit : retour à l'appel");
            g.text(mc.font, h, cx - mc.font.width(h) / 2, 22, 0xFFFFFFFF, true);
            g.text(mc.font, tr("● EN DIRECT"), fx + 8, 8, 0xFF30D158, true);
            return;
        }
        g.fill(cx - 15, cy - 15, cx + 15, cy + 15, 0xCCFFFFFF);
        g.fill(cx - 12, cy - 12, cx + 12, cy + 12, 0xFF1C1C1E);
        g.fill(cx - 10, cy - 10, cx + 10, cy + 10, 0xFFFFFFFF);
        String help = tr("Clic gauche : photo   ·   Molette : distance   ·   Clic droit : retour");
        g.text(mc.font, help, cx - mc.font.width(help) / 2, 22, 0xFFFFFFFF, true);
        g.text(mc.font, tr("SELFIE"), fx + 8, 8, 0xFFFFD60A, true);
        String dist = String.format(fr.zeffut.mcphone.client.ui.I18n.locale(), "%.1f m", CameraLens.selfieDistance());
        g.text(mc.font, dist, fx + fw - 8 - mc.font.width(dist), 8, 0xFFFFFFFF, true);
        long since = System.currentTimeMillis() - flashAt;
        if (since < 250) {
            int a = (int) (230 * (1 - since / 250.0));
            g.fill(0, 0, sw, sh, (a << 24) | 0xFFFFFF);
        }
    }
}
