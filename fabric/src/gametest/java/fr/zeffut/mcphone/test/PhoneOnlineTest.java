package fr.zeffut.mcphone.test;

import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.PhoneState;
import fr.zeffut.mcphone.client.apps.MessagesApp;
import fr.zeffut.mcphone.client.net.Calls;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import com.mojang.blaze3d.platform.InputConstants;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Test en ligne contre un relais local (MCPHONE_RELAY) et le faux joueur backend/test/bot.mjs :
 * SMS, banque, réseau social, FaceTime sortant, appel entrant. Ignoré si MCPHONE_RELAY n'est pas défini.
 */
public class PhoneOnlineTest implements FabricClientGameTest {
    private static void shot(ClientGameTestContext ctx, String name) {
        ctx.takeScreenshot("online-" + name);
        System.out.println("[mcphone-online] " + name);
    }

    private static void open(ClientGameTestContext ctx, String app) {
        ctx.runOnClient(mc -> PhoneOS.get().open(app));
        ctx.waitTicks(15);
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (System.getenv("MCPHONE_RELAY") == null) return;
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            ctx.waitFor(mc -> PhoneNet.online() && Online.get().synced, 400);
            String bot;
            try { bot = Files.readString(Path.of("/tmp/bot-number.txt")).trim(); } catch (Exception e) { throw new AssertionError("bot absent", e); }
            System.out.println("[mcphone-online] connecté, mon numéro " + ctx.computeOnClient(mc -> Online.get().me.number()) + ", bot " + bot);

            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(15);

            open(ctx, "contacts");
            shot(ctx, "01-contacts");

            ctx.runOnClient(mc -> PhoneOS.get().<MessagesApp>app("messages").openWith(bot));
            ctx.waitTicks(10);
            ctx.getInput().typeChars("Salut Steve ! Tu peux me passer de l'argent ?");
            ctx.getInput().pressKey(InputConstants.KEY_RETURN);
            ctx.waitTicks(40);
            shot(ctx, "02-sms");
            if (ctx.computeOnClient(mc -> Online.get().thread(bot).size()) < 2) throw new AssertionError("Pas de réponse SMS du bot");

            open(ctx, "bank");
            ctx.waitTicks(10);
            shot(ctx, "03-banque");

            open(ctx, "social");
            ctx.waitTicks(30);
            shot(ctx, "04-social");

            open(ctx, "messages");
            shot(ctx, "05-liste-messages");

            // FaceTime sortant : le bot décroche et envoie son image + sa voix.
            // Le bot est un contact : l'appel doit passer en direct (pair-à-pair).
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.net.PhoneNet.send(java.util.Map.of("t", "contact_set", "number", bot, "name", "Steve")));
            ctx.waitFor(mc -> Online.get().contacts.stream().anyMatch(c -> c.number().equals(bot)), 100);
            ctx.runOnClient(mc -> Calls.get().call(bot, true));
            ctx.waitTicks(10);
            shot(ctx, "06-facetime-appel");
            ctx.waitFor(mc -> Calls.get().state() == Calls.State.ACTIVE, 200);
            ctx.waitTicks(40);
            shot(ctx, "07-facetime-actif");
            if (ctx.computeOnClient(mc -> Calls.get().remoteFrame() == null)) throw new AssertionError("Pas d'image FaceTime reçue");
            ctx.waitFor(mc -> Calls.get().direct(), 100);
            System.out.println("[mcphone-online] appel en direct (pair-à-pair) : OK");
            ctx.waitTicks(20);
            shot(ctx, "07b-facetime-direct");
            ctx.runOnClient(mc -> Calls.get().hangup());
            ctx.waitTicks(20);

            // Appel entrant : on demande au bot de nous rappeler (le téléphone sort tout seul).
            ctx.runOnClient(mc -> { PhoneOS.get().home(); PhoneState.setOpen(false); });
            ctx.waitTicks(20);
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.net.PhoneNet.send(java.util.Map.of("t", "sms", "to", bot, "body", "appelle-moi")));
            ctx.waitFor(mc -> Calls.get().state() == Calls.State.INCOMING, 200);
            ctx.waitTicks(25);
            shot(ctx, "08-appel-entrant");
            if (!PhoneState.isOpen()) throw new AssertionError("Le téléphone aurait dû sortir tout seul");
            ctx.runOnClient(mc -> Calls.get().answer());
            ctx.waitFor(mc -> Calls.get().state() == Calls.State.ACTIVE, 100);
            ctx.waitTicks(30);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(15);
            shot(ctx, "09-appel-en-cours");
            ctx.runOnClient(mc -> Calls.get().hangup());
            ctx.waitTicks(80);
            open(ctx, "phone");
            shot(ctx, "10-recents");
        }
    }
}
