package fr.zeffut.mcphone.test;

import com.mojang.blaze3d.platform.InputConstants;
import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.apps.BrowserApp;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import fr.zeffut.mcphone.client.web.WebEngine;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import static fr.zeffut.mcphone.test.PhoneUxTest.drag;
import static fr.zeffut.mcphone.test.PhoneUxTest.shot;

/**
 * Centre de contrôle (clair, sombre, par-dessus une page web, en main). Captures « c… ».
 * Lancer : MCPHONE_ONLY=control tools/run-visual-test.sh ; avec MCPHONE_WEB_PAGE=http://… (et les variables
 * MCPHONE_WEB_* du test web), il est aussi ouvert par-dessus une vraie page du navigateur.
 */
public class PhoneControlTest implements FabricClientGameTest {
    private static void openControl(ClientGameTestContext ctx) {
        drag(ctx, 240, 4, 240, 420, 8, 2, true);
        ctx.waitTicks(30);
        String st = ctx.computeOnClient(mc -> PhoneOS.get().overlayState());
        if (!"control".equals(st)) throw new AssertionError("Centre de contrôle non ouvert : " + st);
    }

    private static void closeControl(ClientGameTestContext ctx) {
        ctx.runOnClient(mc -> PhoneOS.get().back());
        ctx.waitTicks(15);
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        String only = System.getenv("MCPHONE_ONLY");
        if (only == null || !only.contains("control")) return;
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            world.getServer().runCommand("weather clear");
            ctx.getInput().lookAt(0f, 10f);
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(20);

            openControl(ctx);
            shot(ctx, "c01-clair");
            closeControl(ctx);

            ctx.runOnClient(mc -> { PhoneData.get().settings.dark = true; PhoneData.get().settings.realTime = true; });
            ctx.waitTicks(10);
            openControl(ctx);
            shot(ctx, "c02-sombre");
            ctx.waitTicks(400);
            System.out.println("[mcphone-control] ctrlAnim=" + ctx.computeOnClient(mc -> {
                try { var f = PhoneOS.class.getDeclaredField("ctrlAnim"); f.setAccessible(true); return f.getDouble(PhoneOS.get()); }
                catch (ReflectiveOperationException e) { return -1.0; } }));
            shot(ctx, "c02b-sombre-20s");
            for (String gl : new String[]{"globe", "bell", "moon", "speaker", "clock", "sun", "pause", "next"}) {
                int w = ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.ui.Ui.image("glyphs/" + gl).getWidth());
                if (w <= 1) throw new AssertionError("Pictogramme " + gl + " non chargé");
            }
            closeControl(ctx);

            String page = System.getenv("MCPHONE_WEB_PAGE");
            if (page != null && !page.isEmpty()) {
                ctx.runOnClient(mc -> { if (WebEngine.state() == WebEngine.State.IDLE) WebEngine.start(); });
                for (int i = 0; i < 20 * 600 && !WebEngine.ready() && WebEngine.state() != WebEngine.State.ERROR; i += 20) ctx.waitTicks(20);
                if (!WebEngine.ready()) throw new AssertionError("Moteur web non prêt : " + WebEngine.error());
                ctx.runOnClient(mc -> PhoneOS.get().open("browser"));
                ctx.waitTicks(80);
                ctx.runOnClient(mc -> PhoneOS.get().<BrowserApp>app("browser").open(page));
                ctx.waitTicks(200);
                System.out.println("[mcphone-control] vue de près=" + ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.PhoneState.isFocused()));
                ctx.runOnClient(mc -> { if (!fr.zeffut.mcphone.client.PhoneState.isFocused()) fr.zeffut.mcphone.client.PhoneState.toggleFocus(); });
                ctx.waitTicks(20);
                shot(ctx, "c03-page");
                openControl(ctx);
                shot(ctx, "c04-sur-page");
                ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT); // retour en main
                ctx.waitTicks(25);
                shot(ctx, "c05-sur-page-en-main");
            } else {
                openControl(ctx);
                ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
                ctx.waitTicks(25);
                shot(ctx, "c05-en-main");
            }
            ctx.runOnClient(mc -> { PhoneData.get().settings.dark = false; PhoneData.get().settings.realTime = false; });
            System.out.println("[mcphone-control] OK");
        }
    }
}
