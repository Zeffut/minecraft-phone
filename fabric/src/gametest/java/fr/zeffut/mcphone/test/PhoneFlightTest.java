package fr.zeffut.mcphone.test;

import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.PhoneMotion;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Téléphone en main pendant le vol créatif : il ne doit plus rebondir (montée, descente, arrêts, vol en avant),
 * mais garder le rebond d'atterrissage après une vraie chute. Lancer : MCPHONE_ONLY=flight tools/run-visual-test.sh
 */
public class PhoneFlightTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext ctx) {
        String only = System.getenv("MCPHONE_ONLY");
        if (only == null || !only.contains("flight")) return;
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            world.getServer().runCommand("gamemode creative @a");
            ctx.getInput().lookAt(180f, 10f);
            ctx.waitTicks(20);
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(40);
            // Le client coupe le vol dès qu'il touche le sol : on décolle d'abord.
            world.getServer().runCommand("tp @a ~ ~6 ~");
            setFlying(world, true);
            ctx.waitTicks(10);
            boolean flying = ctx.computeOnClient(mc -> mc.player.getAbilities().flying);
            if (!flying) throw new AssertionError("Le joueur ne vole pas");

            float[] up = segment(ctx, "montee", 40, () -> ctx.getInput().holdKey(o -> o.keyJump));
            ctx.getInput().releaseKey(o -> o.keyJump);
            PhoneUxTest.shot(ctx, "v01-vol");
            float[] hover = segment(ctx, "arret-en-l-air", 30, () -> {});
            float[] down = segment(ctx, "descente", 20, () -> ctx.getInput().holdKey(o -> o.keyShift));
            ctx.getInput().releaseKey(o -> o.keyShift);
            ctx.getInput().holdKey(o -> o.keyUp);
            float[] pulses = new float[]{0, 0};
            for (int i = 0; i < 4; i++) {
                float[] a = segment(ctx, "avant+montee", 6, () -> ctx.getInput().holdKey(o -> o.keyJump));
                ctx.getInput().releaseKey(o -> o.keyJump);
                float[] b = segment(ctx, "avant+descente", 6, () -> ctx.getInput().holdKey(o -> o.keyShift));
                ctx.getInput().releaseKey(o -> o.keyShift);
                pulses[0] = Math.max(pulses[0], Math.max(a[0], b[0]));
                pulses[1] += a[1] + b[1];
            }
            ctx.getInput().releaseKey(o -> o.keyUp);
            System.out.println("[mcphone-flight] va-et-vient : max|pitch|=" + pulses[0] + " variation=" + pulses[1]);

            // Fin du vol, vraie chute d'une dizaine de blocs : le rebond d'atterrissage doit rester.
            setFlying(world, false);
            float[] fall = segment(ctx, "chute+atterrissage", 60, () -> {});

            float worstFlight = Math.max(Math.max(up[0], hover[0]), Math.max(down[0], pulses[0]));
            System.out.println("[mcphone-flight] pire inclinaison en vol = " + worstFlight + "°, atterrissage = " + fall[0] + "°");
            if (worstFlight > 1.5f) throw new AssertionError("Le téléphone bouge encore en vol : " + worstFlight + "°");
            if (fall[0] < 3f) throw new AssertionError("Plus de rebond à l'atterrissage : " + fall[0] + "°");
        }
    }

    private static void setFlying(TestSingleplayerContext world, boolean on) {
        world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().forEach(p -> {
            p.getAbilities().flying = on;
            p.onUpdateAbilities();
        }));
    }

    /** Joue {@code ticks} ticks et renvoie {max |pitchOffset| en °, variation totale de yOffset}. */
    private static float[] segment(ClientGameTestContext ctx, String name, int ticks, Runnable start) {
        start.run();
        float max = 0, var = 0, last = Float.NaN;
        for (int i = 0; i < ticks; i++) {
            ctx.waitTick();
            float[] v = ctx.computeOnClient(mc -> new float[]{PhoneMotion.pitchOffset, PhoneMotion.yOffset, (float) mc.player.getY()});
            max = Math.max(max, Math.abs(v[0]));
            if (i % 5 == 0) System.out.println("[mcphone-flight]   " + name + " t" + i + " y=" + v[2] + " pitch=" + v[0] + " bounce=" + PhoneMotion.debugBounce + " sway=" + PhoneMotion.debugSwayPitch + " libre=" + PhoneMotion.debugFreeMove + " vy=" + PhoneMotion.debugVy);
            if (!Float.isNaN(last)) var += Math.abs(v[1] - last);
            last = v[1];
        }
        System.out.println("[mcphone-flight] " + name + " : max|pitch|=" + max + "° variation=" + var);
        return new float[]{max, var};
    }
}
