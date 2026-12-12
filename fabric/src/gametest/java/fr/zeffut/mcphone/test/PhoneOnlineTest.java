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

    private static String readNumber(String f) {
        try { return Files.readString(Path.of(f)).trim(); } catch (Exception e) { throw new AssertionError(f + " absent", e); }
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (System.getenv("MCPHONE_DUO") != null) return;
        if (System.getenv("MCPHONE_ONLY") != null && !System.getenv("MCPHONE_ONLY").contains("online")) return;
        if (System.getenv("MCPHONE_MUSIC_ROLE") != null) return; // test Musique à plusieurs clients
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

            // Têtes de skin (injectée pour le bot : pas d'accès aux serveurs de Mojang en test).
            ctx.runOnClient(mc -> {
                java.awt.image.BufferedImage skin = new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) skin.setRGB(x, y, 0xFF000000 | ((x * 4) << 16) | ((y * 4) << 8) | 0x60);
                for (int x = 8; x < 16; x++) skin.setRGB(x, 12, 0xFFFFFFFF);
                fr.zeffut.mcphone.client.net.SkinHeads.put("5".repeat(32), skin);
            });
            // Ajout rapide : recherche par pseudo.
            ctx.runOnClient(mc -> PhoneOS.get().<fr.zeffut.mcphone.client.apps.ContactsApp>app("contacts").add(""));
            ctx.waitTicks(10);
            ctx.runOnClient(mc -> PhoneOS.get().<fr.zeffut.mcphone.client.apps.ContactsApp>app("contacts").focusSearch());
            ctx.getInput().typeChars("Ste");
            ctx.waitFor(mc -> Online.get().searchResults.stream().anyMatch(p -> p.number().equals(bot)), 100);
            ctx.waitTicks(10);
            shot(ctx, "05b-recherche-pseudo");
            // « AirDrop » : le bot nous envoie sa fiche.
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.net.PhoneNet.send(java.util.Map.of("t", "contact_del", "number", bot)));
            ctx.waitFor(mc -> !Online.get().isContact(bot), 100);
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.net.PhoneNet.send(java.util.Map.of("t", "sms", "to", bot, "body", "envoie ta fiche")));
            ctx.waitFor(mc -> !Online.get().shares.isEmpty(), 100);
            ctx.runOnClient(mc -> PhoneOS.get().<fr.zeffut.mcphone.client.apps.ContactsApp>app("contacts").back());
            ctx.waitTicks(10);
            shot(ctx, "05c-fiche-recue");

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
            ctx.waitFor(mc -> Calls.get().remoteFrame() != null, 200);
            // Vidéo H.264 : le bot sait la lire et nous renvoie nos images (écho).
            ctx.waitFor(mc -> Calls.get().h264() && Calls.H264_DECODED.get() > 10, 200);
            System.out.println("[mcphone-online] vidéo H.264 : OK (" + Calls.H264_DECODED.get() + " images, palier " + ctx.computeOnClient(mc -> Calls.get().videoLevel()) + ")");
            ctx.waitFor(mc -> Calls.get().direct(), 100);
            int h264Before = Calls.H264_DECODED.get();
            ctx.waitTicks(60);
            if (Calls.H264_DECODED.get() - h264Before < 10) throw new AssertionError("Vidéo H.264 en direct : trop peu d'images (" + (Calls.H264_DECODED.get() - h264Before) + ")");
            System.out.println("[mcphone-online] vidéo H.264 en direct : " + (Calls.H264_DECODED.get() - h264Before) + " images en 3 s, palier " + ctx.computeOnClient(mc -> Calls.get().videoLevel()));
            // Caméra avant (selfie) pendant l'appel.
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.Selfie.startCall());
            ctx.waitTicks(30);
            if (!ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.Selfie.inCall())) throw new AssertionError("Caméra avant pendant l'appel");
            shot(ctx, "07a-facetime-selfie");
            ctx.runOnClient(mc -> { fr.zeffut.mcphone.client.Selfie.stop(); fr.zeffut.mcphone.client.PhoneState.setFocused(true); });
            ctx.waitTicks(30);
            System.out.println("[mcphone-online] appel en direct (pair-à-pair) : OK");
            ctx.waitTicks(20);
            shot(ctx, "07b-facetime-direct");
            // Téléphone rangé : l'île FaceTime (petite vidéo) reste à l'écran.
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.PhoneState.setOpen(false));
            ctx.waitTicks(30);
            shot(ctx, "07d-ile-facetime");
            ctx.runOnClient(mc -> { fr.zeffut.mcphone.client.PhoneState.setOpen(true); fr.zeffut.mcphone.client.PhoneState.setFocused(true); });
            ctx.waitTicks(30);

            // Appel de groupe : on ajoute Alex (2e faux joueur). La liaison directe s'arrête, tout passe par le relais.
            String bot2 = readNumber("/tmp/bot2-number.txt");
            ctx.runOnClient(mc -> Calls.get().add(bot2));
            ctx.waitFor(mc -> { Calls.Call c = Calls.get().current(); return c != null && c.others().size() == 2
                    && c.others().stream().allMatch(m -> m.state().equals("active")); }, 200);
            ctx.waitFor(mc -> Calls.get().remoteFrames().size() == 2, 300);
            if (ctx.computeOnClient(mc -> Calls.get().direct())) throw new AssertionError("Un appel de groupe ne doit pas rester en direct");
            ctx.waitTicks(20);
            shot(ctx, "07c-facetime-groupe");
            System.out.println("[mcphone-online] appel de groupe à 3 : OK");
            ctx.runOnClient(mc -> Calls.get().hangup());
            ctx.waitFor(mc -> Calls.get().state() == Calls.State.NONE, 100);
            ctx.waitTicks(20);

            // Double appel : en ligne avec Steve, Alex appelle → attente + répondre → fusionner.
            ctx.runOnClient(mc -> Calls.get().call(bot, false));
            ctx.waitFor(mc -> Calls.get().state() == Calls.State.ACTIVE, 200);
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.net.PhoneNet.send(java.util.Map.of("t", "sms", "to", bot2, "body", "appelle-moi")));
            ctx.waitFor(mc -> Calls.get().waiting() != null, 200);
            ctx.waitTicks(10);
            shot(ctx, "08a-double-appel");
            ctx.runOnClient(mc -> Calls.get().answer());
            ctx.waitFor(mc -> Calls.get().held() != null && Calls.get().current() != null && Calls.get().current().connected(), 200);
            ctx.waitTicks(15);
            shot(ctx, "08b-un-en-attente");
            ctx.runOnClient(mc -> Calls.get().merge());
            ctx.waitFor(mc -> Calls.get().held() == null && Calls.get().current() != null && Calls.get().current().others().size() == 2, 200);
            ctx.waitTicks(15);
            shot(ctx, "08c-fusionne");
            System.out.println("[mcphone-online] double appel + fusion : OK");
            ctx.runOnClient(mc -> Calls.get().hangup());
            ctx.waitFor(mc -> Calls.get().state() == Calls.State.NONE, 100);
            ctx.waitTicks(80);

            // Appel refusé : on propose de laisser un message vocal.
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.net.PhoneNet.send(java.util.Map.of("t", "sms", "to", bot, "body", "refuse le prochain appel")));
            ctx.waitTicks(30);
            ctx.runOnClient(mc -> Calls.get().call(bot, false));
            ctx.waitFor(mc -> bot.equals(Calls.get().voicemailTarget()), 200);
            ctx.waitTicks(5);
            shot(ctx, "08d-refuse-message-vocal");
            System.out.println("[mcphone-online] refus → message vocal proposé : " + ctx.computeOnClient(mc -> Calls.get().endReason()));
            ctx.runOnClient(mc -> Calls.get().dismissEnd());

            // Message vocal reçu (laissé par Alex).
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.net.PhoneNet.send(java.util.Map.of("t", "sms", "to", bot2, "body", "laisse moi un message")));
            ctx.waitFor(mc -> !Calls.get().voicemails.isEmpty(), 200);
            ctx.runOnClient(mc -> { PhoneOS.get().open("phone"); PhoneOS.get().<fr.zeffut.mcphone.client.apps.PhoneApp>app("phone").showVoicemail(); });
            ctx.waitTicks(20);
            shot(ctx, "08e-messagerie");

            // Ne pas déranger : l'appel de Steve est refusé tout seul (et noté manqué).
            int before = ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.data.PhoneData.get().calls.size());
            ctx.runOnClient(mc -> { fr.zeffut.mcphone.client.data.PhoneData.get().settings.dnd = true;
                fr.zeffut.mcphone.client.data.PhoneData.get().favorites.remove(bot); });
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.net.PhoneNet.send(java.util.Map.of("t", "sms", "to", bot, "body", "appelle-moi")));
            ctx.waitFor(mc -> fr.zeffut.mcphone.client.data.PhoneData.get().calls.size() > before, 200);
            if (!ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.data.PhoneData.get().calls.get(0).missed)) throw new AssertionError("Appel non noté manqué");
            if (ctx.computeOnClient(mc -> Calls.get().state() != Calls.State.NONE)) throw new AssertionError("Ne pas déranger : l'appel aurait dû être refusé");
            System.out.println("[mcphone-online] ne pas déranger : OK");
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.data.PhoneData.get().settings.dnd = false);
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
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.PhoneState.setOpen(false));
            ctx.waitTicks(30);
            shot(ctx, "09b-ile-appel");
            ctx.runOnClient(mc -> { fr.zeffut.mcphone.client.PhoneState.setOpen(true); fr.zeffut.mcphone.client.PhoneState.setFocused(true); });
            ctx.waitTicks(20);
            ctx.runOnClient(mc -> Calls.get().hangup());
            ctx.waitTicks(80);
            open(ctx, "phone");
            shot(ctx, "10-recents");

            ctx.runOnClient(mc -> { fr.zeffut.mcphone.client.data.PhoneData.get().favorites.add(bot); });
            open(ctx, "contacts");
            shot(ctx, "11-contacts-favoris");
        }
    }
}
