package fr.zeffut.mcphone.test;

import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.PhoneState;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import com.mojang.blaze3d.platform.InputConstants;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Path;

/**
 * Téléphone en mode spectateur : il doit s'afficher en main, s'ouvrir en vue de près et se ranger.
 * Lancer : MCPHONE_ONLY=spectator tools/run-visual-test.sh
 */
public class PhoneSpectatorTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext ctx) {
        String only = System.getenv("MCPHONE_ONLY");
        if (only == null || !only.contains("spectator")) return;
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            world.getServer().runCommand("gamemode spectator @a");
            ctx.getInput().lookAt(180f, 10f);
            ctx.waitTicks(30);
            if (!ctx.computeOnClient(mc -> mc.player.isSpectator())) throw new AssertionError("Pas en spectateur");
            Path before = ctx.takeScreenshot("s01-spectateur-sans-telephone");

            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(40);
            if (!ctx.computeOnClient(mc -> PhoneState.isOpen() && PhoneState.isVisible()))
                throw new AssertionError("Téléphone non sorti en spectateur");
            Path with = ctx.takeScreenshot("s02-spectateur-telephone");
            double diff = diffLowerRight(before, with);
            System.out.println("[mcphone-spectator] différence zone du téléphone = " + diff);
            if (diff < 20) throw new AssertionError("Le téléphone n'est pas dessiné en spectateur (diff " + diff + ")");

            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(25);
            if (!ctx.computeOnClient(mc -> mc.gui.screen() instanceof fr.zeffut.mcphone.client.PhoneScreen))
                throw new AssertionError("Vue de près non ouverte en spectateur");
            ctx.takeScreenshot("s03-spectateur-vue-de-pres");
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(20);
            ctx.runOnClient(mc -> { PhoneState.setFocused(false); mc.gui.setScreen(null); });
            ctx.waitTicks(10);

            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(40);
            if (ctx.computeOnClient(mc -> PhoneState.isOpen() || PhoneState.isVisible()))
                throw new AssertionError("Téléphone non rangé en spectateur");
            Path after = ctx.takeScreenshot("s04-spectateur-range");
            double back = diffLowerRight(before, after);
            System.out.println("[mcphone-spectator] différence après rangement = " + back);
            if (back > 8) throw new AssertionError("Il reste quelque chose en main après rangement (diff " + back + ")");
            System.out.println("[mcphone-spectator] OK");
        }
    }

    /** Écart moyen (0-255) entre deux captures, dans le quart bas-droit où se tient le téléphone. */
    private static double diffLowerRight(Path a, Path b) {
        try {
            BufferedImage x = ImageIO.read(a.toFile()), y = ImageIO.read(b.toFile());
            int w = x.getWidth(), h = x.getHeight();
            long sum = 0, n = 0;
            for (int j = h / 2; j < h; j += 2) for (int i = w / 2; i < w; i += 2) {
                int p = x.getRGB(i, j), q = y.getRGB(i, j);
                sum += Math.abs(((p >> 16) & 255) - ((q >> 16) & 255)) + Math.abs(((p >> 8) & 255) - ((q >> 8) & 255)) + Math.abs((p & 255) - (q & 255));
                n += 3;
            }
            return (double) sum / n;
        } catch (Exception e) { throw new RuntimeException(e); }
    }
}
