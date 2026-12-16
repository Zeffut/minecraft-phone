package fr.zeffut.mcphone.test;

import com.mojang.blaze3d.platform.InputConstants;
import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import static fr.zeffut.mcphone.test.PhoneUxTest.shot;

/**
 * Icônes des apps (DA « Pixel net ») sur l'écran d'accueil, en main et de près, clair et sombre. Captures « i… ».
 * Lancer : MCPHONE_ONLY=icons tools/run-visual-test.sh
 */
public class PhoneIconsTest implements FabricClientGameTest {
    private static void page(ClientGameTestContext ctx, int p) {
        ctx.runOnClient(mc -> {
            try { var f = PhoneOS.class.getDeclaredField("page"); f.setAccessible(true); f.setInt(PhoneOS.get(), p); }
            catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
        });
        ctx.waitTicks(20);
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        String only = System.getenv("MCPHONE_ONLY");
        if (only == null || !only.contains("icons")) return;
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            world.getServer().runCommand("weather clear");
            ctx.getInput().lookAt(0f, 10f);
            ctx.runOnClient(mc -> PhoneData.get().settings.dark = false);
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(40);
            shot(ctx, "i01-main-clair");
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(25);
            shot(ctx, "i02-zoom-clair");
            page(ctx, 2);
            shot(ctx, "i03-zoom-clair-page2");
            page(ctx, 1);
            ctx.runOnClient(mc -> PhoneData.get().settings.dark = true);
            ctx.waitTicks(15);
            shot(ctx, "i04-zoom-sombre");
            page(ctx, 2);
            shot(ctx, "i05-zoom-sombre-page2");
            page(ctx, 1);
            ctx.runOnClient(mc -> PhoneData.get().settings.dark = false);
        }
    }
}
