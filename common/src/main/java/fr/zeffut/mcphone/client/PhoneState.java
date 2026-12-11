package fr.zeffut.mcphone.client;

import net.minecraft.client.Minecraft;

/**
 * État du téléphone tenu en main : ouvert / fermé et progression de l'animation
 * de sortie / rangement (0 = rangé, 1 = en main).
 *
 * L'animation est calculée en temps réel (pas en ticks) pour rester fluide
 * quel que soit le nombre d'images par seconde.
 */
public final class PhoneState {
    /** Durée d'une sortie ou d'un rangement complet, en secondes. */
    public static final float OPEN_SECONDS = 0.55f;
    public static final float CLOSE_SECONDS = 0.45f;

    /** Durée de la transition « regarder de près », en secondes. */
    public static final float FOCUS_SECONDS = 0.38f;

    private static boolean open;
    private static boolean focused;
    private static float progress;
    private static float focusProgress;
    private static long lastNanos = -1;

    private PhoneState() {}

    public static boolean isOpen() { return open; }

    public static void setOpen(boolean value) { open = value; if (!value) focused = false; }

    public static void toggle() { setOpen(!open); }

    /** Mode « regarder de près » : le téléphone vient au centre de l'écran, en grand. */
    public static boolean isFocused() { return focused; }

    public static void toggleFocus() { if (open) focused = !focused; }

    public static void setFocused(boolean value) { focused = open && value; }

    /** 0 = tenu en bas à droite, 1 = au centre en grand (avec easing). */
    public static float focus() { return easeInOutCubic(focusProgress); }

    /** Le téléphone est-il visible (en main ou en cours d'animation) ? */
    public static boolean isVisible() { return progress > 0f; }

    public static float progress() { return progress; }

    /** Le viseur et la barre d'objets sont masqués pendant que le téléphone est en main. */
    public static boolean hidesHud() { return open ? progress > 0.35f : progress > 0.6f; }

    /** Tick client : range le téléphone si le joueur n'est plus là ou est mort. */
    public static void tick(Minecraft mc) {
        if (mc.player == null || !mc.player.isAlive()) {
            setOpen(false);
            if (mc.player == null) { progress = 0f; focusProgress = 0f; }
        }
    }

    /** Avance l'animation ; appelé à chaque image de rendu. Retourne dt en secondes. */
    public static float advanceFrame() {
        long now = System.nanoTime();
        float dt = lastNanos < 0 ? 0f : (now - lastNanos) / 1.0e9f;
        lastNanos = now;
        dt = Math.min(dt, 0.1f);
        if (open) progress = Math.min(1f, progress + dt / OPEN_SECONDS);
        else progress = Math.max(0f, progress - dt / CLOSE_SECONDS);
        if (focused) focusProgress = Math.min(1f, focusProgress + dt / FOCUS_SECONDS);
        else focusProgress = Math.max(0f, focusProgress - dt / FOCUS_SECONDS);
        return dt;
    }

    // ---- Phases de l'animation (style GTA) -------------------------------------------------

    /** Descente de la main vanilla (objet tenu) : 0 = normale, 1 = complètement sortie de l'écran. */
    public static float handsDown() {
        return smoothstep(0f, 0.38f, progress);
    }

    /** Montée du téléphone : 0 = sous l'écran, 1 = en position. Retard pour laisser la main descendre. */
    public static float phoneUp() {
        float t = clamp01((progress - 0.28f) / 0.72f);
        return open ? easeOutBack(t) : easeInOutCubic(t);
    }

    // ---- Utilitaires d'interpolation --------------------------------------------------------

    public static float clamp01(float v) { return v < 0f ? 0f : (v > 1f ? 1f : v); }

    public static float smoothstep(float a, float b, float x) {
        float t = clamp01((x - a) / (b - a));
        return t * t * (3f - 2f * t);
    }

    public static float easeOutBack(float t) {
        float c1 = 1.25f, c3 = c1 + 1f;
        float u = t - 1f;
        return 1f + c3 * u * u * u + c1 * u * u;
    }

    public static float easeInOutCubic(float t) {
        return t < 0.5f ? 4f * t * t * t : 1f - (float) Math.pow(-2f * t + 2f, 3) / 2f;
    }
}
