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
    private static final Spring bounce = new Spring(170f, 16f);
    // Accroupi
    private static final Spring crouch = new Spring(90f, 18f);

    private static float lastYaw = Float.NaN, lastPitch = Float.NaN;
    private static boolean wasOnGround = true;
    private static float airVelocity, airTime, smoothVy;
    private static float time;

    /** Valeurs lues par le rendu. */
    public static float yawOffset, pitchOffset, rollOffset;
    public static float xOffset, yOffset, zOffset;
    /** Pour les tests : état du rebond et du vol libre à la dernière image. */
    public static float debugBounce, debugSwayPitch; public static boolean debugFreeMove; public static float debugVy;

    private PhoneMotion() {}

    public static void reset() {
        swayYaw.reset(); swayPitch.reset(); bounce.reset(); crouch.reset();
        lastYaw = Float.NaN; lastPitch = Float.NaN;
        smoothVy = 0f; airVelocity = 0f; airTime = 0f; wasOnGround = true;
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
        // Vitesse verticale prise sur le dernier tick (déplacement réel du joueur), pas sur la position
        // interpolée image par image : celle-ci oscillait d'une image à l'autre et faisait trembler le
        // téléphone dès qu'on était en l'air (vol, chute).
        float rawVy = (float) ((player.getY() - player.yo) * 20.0); // blocs / s
        if (Math.abs(rawVy) > 80f) rawVy = smoothVy; // téléportation
        smoothVy += (rawVy - smoothVy) * Math.min(1f, dt * 12f);
        float vy = smoothVy;

        // En vol (créatif, élytres), en nage, sur une monture ou en lévitation, il n'y a ni
        // saut ni atterrissage : le téléphone reste stable, sans rebond.
        boolean freeMove = player.getAbilities().flying || player.isFallFlying() || player.isPassenger()
                || player.isInWater() || player.isInLava() || player.isSwimming()
                || player.hasEffect(net.minecraft.world.effect.MobEffects.LEVITATION)
                || player.hasEffect(net.minecraft.world.effect.MobEffects.SLOW_FALLING);
        boolean onGround = player.onGround();
        if (freeMove) {
            airVelocity = 0f;
            airTime = 0f;
            bounce.update(0f, dt);
        } else if (!onGround) {
            airVelocity = Math.min(airVelocity, vy);
            airTime += dt;
            // En montée le téléphone traîne vers le bas, en chute il flotte vers le haut.
            // Douce montée en puissance pour qu'un simple décollage du sol ne secoue pas.
            float ramp = Math.clamp(airTime * 6f, 0f, 1f);
            bounce.update(Math.clamp(-vy * 0.005f, -0.035f, 0.045f) * ramp, dt);
        } else {
            if (!wasOnGround && airTime > 0.12f) {
                // Atterrissage d'un vrai saut ou d'une vraie chute : impulsion vers le bas
                // proportionnelle à la vitesse de chute.
                float impact = Math.clamp(-airVelocity, 0f, 30f);
                bounce.impulse(-0.10f - impact * 0.04f);
            }
            airVelocity = 0f;
            airTime = 0f;
            bounce.update(0f, dt);
        }
        wasOnGround = onGround || freeMove;
        debugBounce = bounce.value; debugSwayPitch = swayPitch.value; debugFreeMove = freeMove; debugVy = vy;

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
