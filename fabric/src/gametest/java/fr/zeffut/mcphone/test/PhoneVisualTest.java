package fr.zeffut.mcphone.test;

import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.PhoneProjection;
import fr.zeffut.mcphone.client.PhoneState;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import com.mojang.blaze3d.platform.InputConstants;

/**
 * Test visuel : sort le téléphone, passe en vue de près, clique vraiment sur l'écran 3D (souris), tape au
 * clavier, et fait une capture de chaque app. Lancer : tools/run-visual-test.sh
 */
public class PhoneVisualTest implements FabricClientGameTest {
    private static void shot(ClientGameTestContext ctx, String name) {
        ctx.takeScreenshot(name);
        System.out.println("[mcphone-test] " + name + " app=" + ctx.computeOnClient(mc ->
                PhoneOS.get().current() == null ? "accueil" : PhoneOS.get().current().id));
    }

    /** Clique avec la vraie souris à un point de l'écran du téléphone (en points). */
    private static void tap(ClientGameTestContext ctx, double px, double py) {
        double[] n = ctx.computeOnClient(mc -> PhoneProjection.toWindow(px, py));
        int[] size = ctx.computeOnClient(mc -> new int[]{mc.getWindow().getScreenWidth(), mc.getWindow().getScreenHeight()});
        ctx.getInput().setCursorPos(n[0] * size[0], n[1] * size[1]);
        ctx.waitTick();
        ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
        ctx.waitTicks(8);
    }

    private static void open(ClientGameTestContext ctx, String app) {
        ctx.runOnClient(mc -> PhoneOS.get().open(app));
        ctx.waitTicks(12);
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            world.getServer().runCommand("weather clear");
            ctx.getInput().lookAt(0f, 10f);
            ctx.waitTicks(20);

            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            shot(ctx, "01-en-main");

            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT); // clic droit -> regarder de près
            ctx.waitTicks(20);
            shot(ctx, "02-accueil");

            // Vrai clic souris sur l'icône Notes (grille : 2e ligne, 3e colonne).
            double cw = 252 / 4.0;
            tap(ctx, 14 + cw * 2 + cw / 2, 142 + 86 + 26);
            shot(ctx, "03-notes-vide");
            if (!"notes".equals(ctx.computeOnClient(mc -> PhoneOS.get().current() == null ? "" : PhoneOS.get().current().id)))
                throw new AssertionError("Le clic sur l'icône Notes n'a pas ouvert l'app");
            tap(ctx, 280 - 30, 597 - 32); // nouvelle note
            ctx.getInput().typeChars("Liste de courses");
            ctx.getInput().pressKey(InputConstants.KEY_RETURN);
            ctx.getInput().typeChars("- 3 lingots de fer");
            ctx.getInput().pressKey(InputConstants.KEY_RETURN);
            ctx.getInput().typeChars("- du pain");
            ctx.waitTicks(10);
            shot(ctx, "04-notes-edition");
            ctx.getInput().pressKey(InputConstants.KEY_ESCAPE);
            ctx.getInput().pressKey(InputConstants.KEY_ESCAPE);
            ctx.waitTicks(10);
            shot(ctx, "05-notes-liste");

            String[] apps = {"camera", "gps", "music", "weather", "calculator", "settings", "gallery", "messages"};
            int i = 6;
            for (String app : apps) {
                open(ctx, app);
                if (app.equals("camera")) ctx.waitTicks(20);
                if (app.equals("gps")) ctx.waitTicks(20);
                shot(ctx, String.format("%02d-%s", i++, app));
                if (app.equals("camera")) {
                    tap(ctx, 140, 597 - 70); // déclencheur
                    ctx.waitTicks(30);
                }
                if (app.equals("music")) {
                    tap(ctx, 140, 130); // premier titre
                    ctx.waitTicks(10);
                    shot(ctx, String.format("%02d-%s-lecture", i++, app));
                }
            }
            open(ctx, "gallery");
            ctx.waitTicks(20);
            shot(ctx, String.format("%02d-galerie-photo", i++));
            ctx.runOnClient(mc -> { fr.zeffut.mcphone.client.data.PhoneData.get().settings.dark = true; PhoneOS.get().home(); });
            ctx.waitTicks(10);
            ctx.runOnClient(mc -> PhoneOS.get().notify("messages", "Steve", "On se retrouve à la base ?"));
            ctx.waitTicks(6);
            shot(ctx, String.format("%02d-notification", i++));
            open(ctx, "settings");
            shot(ctx, String.format("%02d-reglages-sombre", i++));

            ctx.getInput().pressKey(InputConstants.KEY_ESCAPE);
            ctx.getInput().pressKey(InputConstants.KEY_ESCAPE);
            ctx.waitTicks(20);
            shot(ctx, String.format("%02d-retour-en-main", i++));
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            if (PhoneState.isVisible()) throw new AssertionError("Le téléphone devrait être rangé");
        }
    }
}
