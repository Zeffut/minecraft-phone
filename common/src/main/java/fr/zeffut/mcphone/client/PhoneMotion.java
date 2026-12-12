package fr.zeffut.mcphone.client;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;

/**
 * Mouvements « physiques » du téléphone, calculés à chaque image :
 * <ul>
 *   <li>inertie quand on tourne la caméra (le téléphone traîne puis revient avec un léger rebond),</li>
 *   <li>rebond vertical quand on saute et quand on atterrit (plus fort selon la hauteur de chute),</li>
 *   <li>balancement en marchant / courant, en plus du bobbing vanilla,</li>
 *   <li>légère respiration à l'arrêt et position plus basse en sneak.</li>
 * </ul>
 */
public final class PhoneMotion {
    // Inertie de caméra (degrés)
    private static final Spring swayYaw = new Spring(140f, 15f);
    private static final Spring swayPitch = new Spring(140f, 15f);
    // Rebond vertical (unités de vue) et petite rotation associée
    private static final Spring bounce = new Spring(170f, 11f);
    // Accroupi
    private static final Spring crouch = new Spring(90f, 18f);

    private static float lastYaw = Float.NaN, lastPitch = Float.NaN;
    private static double lastY = Double.NaN;
    private static boolean wasOnGround = true;
    private static float airVelocity;
    private static float time;

    /** Valeurs lues par le rendu. */
    public static float yawOffset, pitchOffset, rollOffset;
    public static float xOffset, yOffset, zOffset;

    private PhoneMotion() {}

    public static void reset() {
        swayYaw.reset(); swayPitch.reset(); bounce.reset(); crouch.reset();
        lastYaw = Float.NaN; lastPitch = Float.NaN; lastY = Double.NaN;
    }

    public static void update(LocalPlayer player, float partialTick, float dt) {
        if (dt <= 0f) dt = 1f / 60f;
        time += dt;

        // --- Inertie de caméra -----------------------------------------------------------
        float yaw = player.getViewYRot(partialTick);
        float pitch = player.getViewXRot(partialTick);
        if (Float.isNaN(lastYaw)) { lastYaw = yaw; lastPitch = pitch; }
        float dYaw = Mth.wrapDegrees(yaw - lastYaw);
        float dPitch = pitch - lastPitch;
        lastYaw = yaw; lastPitch = pitch;
        // vitesse angulaire (°/s) -> décalage cible, borné
        float yawSpeed = dYaw / dt;
        float pitchSpeed = dPitch / dt;
        swayYaw.update(Math.clamp(yawSpeed * 0.035f, -14f, 14f), dt);
        swayPitch.update(Math.clamp(pitchSpeed * 0.03f, -10f, 10f), dt);

        // --- Saut / chute / atterrissage -------------------------------------------------
        double y = player.getY(partialTick);
        if (Double.isNaN(lastY)) lastY = y;
        float vy = (float) ((y - lastY) / dt); // blocs / s
        lastY = y;
        if (Math.abs(vy) > 40f) vy = 0f; // téléportation
        boolean onGround = player.onGround();
        if (!onGround) {
            airVelocity = vy;
            // En montée le téléphone traîne vers le bas, en chute il flotte vers le haut.
            bounce.update(Math.clamp(-vy * 0.006f, -0.045f, 0.06f), dt);
        } else {
            if (!wasOnGround) {
                // Atterrissage : impulsion vers le bas proportionnelle à la vitesse de chute.
                float impact = Math.clamp(-airVelocity, 0f, 30f);
                bounce.impulse(-0.12f - impact * 0.045f);
            }
            bounce.update(0f, dt);
        }
        wasOnGround = onGround;

        // --- Accroupi ---------------------------------------------------------------------
        crouch.update(player.isCrouching() ? 1f : 0f, dt);

        // --- Balancement de marche (en plus du bobbing vanilla) --------------------------
        float walk = player.avatarState().getBackwardsInterpolatedWalkDistance(partialTick);
        float bob = player.avatarState().getInterpolatedBob(partialTick);
        float phase = walk * (float) Math.PI;
        float walkX = Mth.sin(phase) * bob * 0.18f;
        float walkY = -Math.abs(Mth.cos(phase)) * bob * 0.22f;
        float walkRoll = Mth.sin(phase) * bob * 9f;
        float walkYaw = Mth.cos(phase) * bob * 4f;

        // --- Respiration à l'arrêt ------------------------------------------------------
        float idle = 1f - Math.clamp(bob * 12f, 0f, 1f);
        float breathY = Mth.sin(time * 1.6f) * 0.0035f * idle;
        float breathRoll = Mth.sin(time * 0.8f) * 0.6f * idle;

        // --- Composition ------------------------------------------------------------------
        yawOffset = -swayYaw.value + walkYaw;
        pitchOffset = -swayPitch.value + bounce.value * 110f;
        rollOffset = swayYaw.value * 0.5f + walkRoll + breathRoll;
        xOffset = -swayYaw.value * 0.0035f + walkX;
        yOffset = swayPitch.value * 0.003f + bounce.value + walkY + breathY - crouch.value * 0.03f;
        zOffset = crouch.value * 0.02f;
    }
}
