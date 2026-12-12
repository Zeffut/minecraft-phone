package fr.zeffut.mcphone.client.ui;

/** Courbes d'animation (temps en secondes) : ressorts façon iOS et easings. */
public final class Anim {
    private Anim() {}

    /**
     * Réponse d'un ressort amorti de 0 à 1 (dépasse un peu puis se pose).
     * {@code freq} : oscillations / s, {@code damping} : 0..1 (1 = pas de rebond).
     */
    public static double spring(double t, double freq, double damping) {
        if (t <= 0) return 0;
        double w = 2 * Math.PI * freq;
        if (damping >= 1) return 1 - Math.exp(-w * t) * (1 + w * t);
        double wd = w * Math.sqrt(1 - damping * damping);
        double v = 1 - Math.exp(-damping * w * t) * (Math.cos(wd * t) + damping * w / wd * Math.sin(wd * t));
        return t > 3 ? 1 : v;
    }

    /** Ressort « vif » par défaut (léger rebond). */
    public static double spring(double t) { return spring(t, 2.4, 0.62); }

    public static double easeOut(double t) { t = clamp01(t); return 1 - Math.pow(1 - t, 3); }

    public static double easeInOut(double t) { t = clamp01(t); return t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2; }

    public static double clamp01(double v) { return Math.max(0, Math.min(1, v)); }

    public static double lerp(double a, double b, double t) { return a + (b - a) * t; }

    /** Une animation qui démarre à t0 est-elle encore en cours ? */
    public static boolean running(double now, double t0, double dur) { return now - t0 >= 0 && now - t0 < dur; }
}
