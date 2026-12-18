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
 * Le téléphone doit passer devant tout l'affichage du jeu (titre, sous-titre, barre d'action, tchat) :
 * en main comme en vue de près. Lancer : MCPHONE_ONLY=ontop tools/run-visual-test.sh
 */
public class PhoneOnTopTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext ctx) {
        String only = System.getenv("MCPHONE_ONLY");
        if (only == null || !only.contains("ontop")) return;
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            world.getServer().runCommand("gamerule sendCommandFeedback false");
            ctx.getInput().lookAt(180f, 10f);
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(40);
            if (!ctx.computeOnClient(mc -> PhoneState.isOpen() && PhoneState.isVisible())) throw new AssertionError("Téléphone non sorti");

            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(30);
            if (!ctx.computeOnClient(mc -> mc.gui.screen() instanceof fr.zeffut.mcphone.client.PhoneScreen))
                throw new AssertionError("Vue de près non ouverte");
            Path clean = ctx.takeScreenshot("t01-vue-de-pres-sans-titre");

            showTitles(world, ctx);
            Path titled = ctx.takeScreenshot("t02-vue-de-pres-avec-titre");
            int zoom = hudPixels(titled) - hudPixels(clean);
            System.out.println("[mcphone-ontop] vue de près : pixels de titre/tchat sur le téléphone = " + zoom);

            ctx.runOnClient(mc -> { PhoneState.setFocused(false); mc.gui.setScreen(null); });
            ctx.waitTicks(30);
            world.getServer().runCommand("title @a clear");
            ctx.waitTicks(10);
            Path handClean = ctx.takeScreenshot("t03-en-main-sans-titre");
            showTitles(world, ctx);
            Path handTitled = ctx.takeScreenshot("t04-en-main-avec-titre");
            System.out.println("[mcphone-ontop] en main (info) : " + (hudPixels(handTitled) - hudPixels(handClean)));

            if (zoom > 20) throw new AssertionError("Le titre ou le tchat passe devant le téléphone en vue de près (" + zoom + " pixels)");
            System.out.println("[mcphone-ontop] OK");
        }
    }

    private static void showTitles(TestSingleplayerContext world, ClientGameTestContext ctx) {
        world.getServer().runCommand("title @a times 0 600 0");
        world.getServer().runCommand("title @a subtitle {\"text\":\"Position: #111\",\"color\":\"white\"}");
        world.getServer().runCommand("title @a title {\"text\":\"QUEUED\",\"color\":\"red\",\"bold\":true}");
        world.getServer().runCommand("title @a actionbar {\"text\":\"Queue for Purple Aces: position 111\",\"color\":\"yellow\"}");
        for (int i = 0; i < 8; i++) world.getServer().runCommand("tellraw @a {\"text\":\"Message de tchat numéro " + i + " assez long pour passer derrière\",\"color\":\"aqua\"}");
        ctx.waitTicks(15);
    }

    /**
     * Pixels aux couleurs exactes du titre (rouge §c) et du tchat (aqua §b) dans le rectangle
     * du téléphone en vue de près (centre de l'écran).
     */
    private static int hudPixels(Path a) {
        try {
            BufferedImage x = ImageIO.read(a.toFile());
            int w = x.getWidth(), h = x.getHeight(), n = 0;
            for (int j = h * 10 / 100; j < h * 92 / 100; j++) for (int i = w * 42 / 100; i < w * 58 / 100; i++) {
                int p = x.getRGB(i, j) & 0xFFFFFF;
                int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
                boolean red = r > 240 && Math.abs(g - 85) < 12 && Math.abs(b - 85) < 12;
                boolean aqua = r < 100 && r > 70 && g > 240 && b > 240;
                if (red || aqua) n++;
            }
            return n;
        } catch (Exception e) { throw new RuntimeException(e); }
    }
}
