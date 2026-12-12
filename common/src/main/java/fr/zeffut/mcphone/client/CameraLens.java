package fr.zeffut.mcphone.client;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.ui.PhoneOS;

/**
 * Objectifs de l'appareil photo façon iPhone : 0,5x (ultra grand-angle), 1x, 2x… et zoom continu.
 * Le zoom agit sur le champ de vision du jeu (le viseur et les photos copient l'image du monde) ;
 * il revient tout seul à la normale dès qu'on quitte l'appareil photo ou qu'on range le téléphone.
 */
public final class CameraLens {
    public static final double MIN = 0.5, MAX = 10;
    /** Zoom choisi dans l'appareil photo. */
    private static double zoom = 1;
    /** Zoom réellement appliqué (lissé), 1 hors de l'appareil photo. */
    private static double shown = 1;
    private static long lastNanos = -1;
    /** Zoom neutralisé temporairement. */
    private static boolean override;

    private CameraLens() {}

    public static double zoom() { return zoom; }

    public static void setZoom(double z) { zoom = Math.max(MIN, Math.min(MAX, z)); }

    /** Zoom affiché à l'instant (pour l'étiquette « 1,4× »). */
    public static double shown() { return shown; }

    /** L'appareil photo est-il à l'écran (le zoom s'applique, téléphone en main ou vu de près) ? */
    public static boolean active() {
        if (!PhoneState.isOpen() || Selfie.active()) return false;
        PhoneOS os = PhoneOS.peek();
        return os != null && os.current() != null && "camera".equals(os.current().id);
    }

    /** Force le zoom à 1 (panorama) sans perdre le réglage. */
    public static void neutral(boolean on) { override = on; }

    /**
     * Champ de vision corrigé : un vrai objectif x fois plus long divise par x la tangente du demi-angle.
     * Appelé à chaque image par le calcul du champ de vision du jeu.
     */
    public static float applyFov(float fov) {
        long now = System.nanoTime();
        double dt = lastNanos < 0 ? 0.016 : Math.min(0.1, (now - lastNanos) / 1e9);
        lastNanos = now;
        double target = active() && !override ? zoom : 1;
        // Lissage exponentiel en log : le passage de 1x à 2x est aussi doux que de 0,5x à 1x.
        double l = Math.log(shown), lt = Math.log(target);
        l += (lt - l) * Math.min(1, dt * 14);
        if (Math.abs(l - lt) < 0.002) l = lt;
        shown = Math.exp(l);
        if (Math.abs(shown - 1) < 1e-4) return fov;
        double half = Math.toRadians(Math.min(fov, 170) / 2);
        double out = Math.toDegrees(2 * Math.atan(Math.tan(half) / shown));
        return (float) Math.max(1, Math.min(125, out));
    }

    // ---- Selfie -------------------------------------------------------------------------------

    /** Distance du selfie (blocs), réglée dans l'appareil photo ou à la molette pendant le selfie. */
    public static float selfieDistance() {
        return Math.max(0.8f, Math.min(4f, PhoneData.get().settings.selfieDistance));
    }

    /** Angle du selfie (degrés) : positif = vue plongeante (caméra au-dessus), négatif = contre-plongée. */
    public static float selfieAngle() {
        return Math.max(-30f, Math.min(35f, PhoneData.get().settings.selfieAngle));
    }

    public static void nudgeSelfieDistance(double steps) {
        PhoneData.Settings s = PhoneData.get().settings;
        s.selfieDistance = (float) Math.max(0.8, Math.min(4, s.selfieDistance - steps * 0.15));
        PhoneData.save();
    }
}
