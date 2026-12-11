package fr.zeffut.mcphone.test;

import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.PhoneMotion;
import fr.zeffut.mcphone.client.PhoneState;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/** Captures d'écran du téléphone en main, pour régler le cadrage (lancer : ./gradlew :fabric:runClientGameTest). */
public class PhoneVisualTest implements FabricClientGameTest {
    private static void shot(ClientGameTestContext ctx, String name) {
        ctx.takeScreenshot(name);
        System.out.printf("[mcphone-test] %s progress=%.2f x=%.3f y=%.3f z=%.3f yaw=%.2f pitch=%.2f roll=%.2f%n", name,
                PhoneState.progress(), PhoneMotion.xOffset, PhoneMotion.yOffset, PhoneMotion.zOffset,
                PhoneMotion.yawOffset, PhoneMotion.pitchOffset, PhoneMotion.rollOffset);
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            world.getClientLevel().waitForChunksRender();
            world.getServer().runCommand("time set noon");
            world.getServer().runCommand("weather clear");
            world.getServer().runCommand("give @a minecraft:diamond_sword");
            ctx.getInput().lookAt(0f, 10f);
            ctx.waitTicks(20);
            shot(ctx, "00-sans-telephone");

            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(3);
            shot(ctx, "01-sortie-debut");
            ctx.waitTicks(4);
            shot(ctx, "02-sortie-milieu");
            ctx.waitTicks(20);
            shot(ctx, "03-en-main");

            ctx.getInput().pressMouse(1); // clic droit -> regarder de près
            ctx.waitTicks(3);
            shot(ctx, "03b-zoom-transition");
            ctx.waitTicks(15);
            shot(ctx, "03c-zoom");
            ctx.getInput().holdKeyFor(o -> o.keyJump, 4);
            shot(ctx, "03d-zoom-saut");
            ctx.waitTicks(25);
            ctx.getInput().pressKey(PhoneKeys.FOCUS_PHONE);
            ctx.waitTicks(20);
            shot(ctx, "03e-dezoom");

            ctx.getInput().holdKeyFor(o -> o.keyJump, 4);
            shot(ctx, "04-saut");
            ctx.waitFor(mc -> mc.player.onGround());
            ctx.waitTick();
            shot(ctx, "05-atterrissage");
            ctx.waitTicks(20);

            ctx.getInput().holdKey(o -> o.keyUp);
            ctx.waitTicks(10);
            shot(ctx, "06-marche");
            ctx.getInput().releaseKey(o -> o.keyUp);
            ctx.waitTicks(20);

            ctx.getInput().lookAt(60f, 10f);
            ctx.waitTick();
            shot(ctx, "07a-rotation");
            ctx.waitTicks(20);

            ctx.getInput().holdKey(o -> o.keyShift);
            ctx.waitTicks(10);
            shot(ctx, "07-sneak");
            ctx.getInput().releaseKey(o -> o.keyShift);
            ctx.waitTicks(10);

            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(4);
            shot(ctx, "08-rangement");
            ctx.waitTicks(20);
            shot(ctx, "09-range");
            if (PhoneState.isVisible()) throw new AssertionError("Le téléphone devrait être rangé");
        }
    }
}
