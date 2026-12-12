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

    private static void cursor(ClientGameTestContext ctx, double px, double py) {
        double[] n = ctx.computeOnClient(mc -> PhoneProjection.toWindow(px, py));
        int[] size = ctx.computeOnClient(mc -> new int[]{mc.getWindow().getScreenWidth(), mc.getWindow().getScreenHeight()});
        ctx.getInput().setCursorPos(n[0] * size[0], n[1] * size[1]);
    }

    /** Glisser au doigt : appui, déplacement en plusieurs étapes, pause éventuelle, relâchement. */
    private static void drag(ClientGameTestContext ctx, double x0, double y0, double x1, double y1, int steps, int holdTicks) {
        cursor(ctx, x0, y0);
        ctx.waitTick();
        ctx.getInput().holdMouse(InputConstants.MOUSE_BUTTON_LEFT);
        ctx.waitTick();
        for (int i = 1; i <= steps; i++) {
            cursor(ctx, x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps);
            ctx.waitTick();
        }
        if (holdTicks > 0) ctx.waitTicks(holdTicks);
        ctx.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
        ctx.waitTicks(12);
    }

    private static String state(ClientGameTestContext ctx) {
        return ctx.computeOnClient(mc -> PhoneOS.get().overlayState() + "/" + (PhoneOS.get().current() == null ? "home" : PhoneOS.get().current().id));
    }

    private static void expect(ClientGameTestContext ctx, String expected, String what) {
        String st = state(ctx);
        if (!st.equals(expected)) throw new AssertionError(what + " : état " + st + " au lieu de " + expected);
    }

    private static void open(ClientGameTestContext ctx, String app) {
        ctx.runOnClient(mc -> PhoneOS.get().open(app));
        ctx.waitTicks(12);
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (System.getenv("MCPHONE_DUO") != null) return;
        if (System.getenv("MCPHONE_ONLY") != null && !System.getenv("MCPHONE_ONLY").contains("visual")) return;
        if (System.getenv("MCPHONE_MUSIC_ROLE") != null) return; // test Musique à plusieurs clients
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

            // Vrai clic souris sur l'icône Notes (grille : 2e ligne, 2e colonne depuis le retrait de Blocstagram).
            double cw = 252 / 4.0;
            tap(ctx, 14 + cw * 1 + cw / 2, 142 + 86 + 26);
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
            // ---- Gestes tactiles ----
            drag(ctx, 140, 590, 140, 380, 3, 0);                 // glisser vite depuis la barre : accueil
            expect(ctx, "page1/home", "Glisser depuis la barre d'accueil");
            shot(ctx, String.format("%02d-geste-accueil", i++));
            open(ctx, "notes");
            drag(ctx, 140, 590, 140, 420, 5, 14);                // glisser + maintenir : multitâche
            ctx.waitTicks(10);
            expect(ctx, "switcher/home", "Glisser et maintenir");
            shot(ctx, String.format("%02d-multitache", i++));
            drag(ctx, 60, 300, 230, 300, 5, 0);                  // faire défiler les cartes
            shot(ctx, String.format("%02d-multitache-defile", i++));
            tap(ctx, 140, 60);                                     // clic dans le vide : fermer
            ctx.waitTicks(10);
            expect(ctx, "page1/home", "Fermer le multitâche");
            drag(ctx, 240, 300, 40, 300, 5, 0);                  // page suivante : bibliothèque
            ctx.waitTicks(10);
            expect(ctx, "page2/home", "Balayer vers la gauche");
            shot(ctx, String.format("%02d-bibliotheque", i++));
            drag(ctx, 40, 300, 240, 300, 5, 0);
            drag(ctx, 40, 300, 240, 300, 5, 0);                  // page des widgets
            ctx.waitTicks(10);
            expect(ctx, "page0/home", "Balayer vers la droite");
            shot(ctx, String.format("%02d-widgets", i++));
            drag(ctx, 240, 300, 40, 300, 5, 0);
            drag(ctx, 60, 20, 60, 380, 6, 0);                    // centre de notifications
            ctx.waitTicks(10);
            expect(ctx, "notif/home", "Tirer depuis le haut à gauche");
            shot(ctx, String.format("%02d-centre-notifications", i++));
            drag(ctx, 140, 500, 140, 100, 5, 0);                 // remonter : fermer
            expect(ctx, "page1/home", "Fermer le centre de notifications");
            drag(ctx, 230, 20, 230, 360, 6, 0);                  // centre de contrôle
            ctx.waitTicks(10);
            expect(ctx, "control/home", "Tirer depuis le haut à droite");
            shot(ctx, String.format("%02d-centre-controle", i++));
            tap(ctx, 140, 560);                                    // clic dans le vide : fermer
            ctx.waitTicks(10);
            open(ctx, "settings");
            drag(ctx, 4, 300, 220, 300, 6, 0);                   // bord gauche : retour
            ctx.waitTicks(10);
            expect(ctx, "page1/home", "Glisser depuis le bord gauche");
            double ncw = 252 / 4.0;
            cursor(ctx, 14 + ncw * 1 + ncw / 2, 142 + 86 + 26);   // appui long sur Notes
            ctx.waitTick();
            ctx.getInput().holdMouse(InputConstants.MOUSE_BUTTON_LEFT);
            ctx.waitTicks(20);
            ctx.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
            ctx.waitTicks(8);
            expect(ctx, "menu/home", "Appui long sur une icône");
            shot(ctx, String.format("%02d-appui-long", i++));
            ctx.getInput().pressKey(InputConstants.KEY_ESCAPE);
            ctx.waitTicks(6);
            open(ctx, "music");
            drag(ctx, 140, 500, 140, 300, 3, 0);                 // lancer : défilement avec inertie
            ctx.waitTicks(4);
            shot(ctx, String.format("%02d-inertie", i++));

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
            // Main gauche (objet en main secondaire) toujours affichée, et chat ouvert : le téléphone en petit se manipule à la souris.
            ctx.runOnClient(mc -> {
                mc.player.setItemInHand(net.minecraft.world.InteractionHand.OFF_HAND, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.TORCH));
                PhoneOS.get().open("notes");
            });
            ctx.waitTicks(15);
            ctx.runOnClient(mc -> mc.gui.setScreen(new net.minecraft.client.gui.screens.ChatScreen("", false)));
            ctx.waitTicks(10);
            drag(ctx, 140, 590, 140, 330, 8, 0);
            shot(ctx, String.format("%02d-chat-geste-accueil", i++));
            String chatState = state(ctx);
            if (!chatState.endsWith("/home")) throw new AssertionError("Geste depuis le chat : état " + chatState);
            ctx.runOnClient(mc -> mc.gui.setScreen(null));
            ctx.waitTicks(5);
            // Viseur au FPS du jeu, téléphone en petit, puis selfie.
            ctx.runOnClient(mc -> PhoneOS.get().open("camera"));
            ctx.waitTicks(20);
            shot(ctx, String.format("%02d-camera-en-petit", i++));
            if (!ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.LiveView.ready() && !PhoneOS.get().holes.isEmpty()))
                throw new AssertionError("Viseur GPU inactif");
            // Comme un vrai clic sur le bouton : depuis la vue de près (écran du téléphone ouvert).
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(15);
            if (!ctx.computeOnClient(mc -> mc.gui.screen() instanceof fr.zeffut.mcphone.client.PhoneScreen)) throw new AssertionError("Vue de près non ouverte");
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.Selfie.start());
            ctx.waitTicks(20);
            if (!ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.Selfie.active())) throw new AssertionError("Le selfie s'est arrêté tout seul");
            shot(ctx, String.format("%02d-selfie", i++));
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
            ctx.waitTicks(20);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(20);
            if (ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.Selfie.active())) throw new AssertionError("Selfie pas quitté");
            ctx.runOnClient(mc -> PhoneState.setFocused(false));
            ctx.waitTicks(15);
            // Vu en troisième personne (ce que voient les autres joueurs qui ont le mod).
            ctx.runOnClient(mc -> {
                mc.player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_SWORD));
                mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_FRONT);
            });
            ctx.waitTicks(20);
            shot(ctx, String.format("%02d-troisieme-personne-face", i++));
            ctx.runOnClient(mc -> { mc.player.setYRot(mc.player.getYRot() + 70); mc.player.setXRot(20); });
            ctx.waitTicks(10);
            shot(ctx, String.format("%02d-troisieme-personne-profil", i++));
            ctx.runOnClient(mc -> mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK));
            ctx.waitTicks(10);
            shot(ctx, String.format("%02d-troisieme-personne-dos", i++));
            ctx.runOnClient(mc -> mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON));
            ctx.waitTicks(5);
            ctx.runOnClient(mc -> mc.gui.setScreen(new fr.zeffut.mcphone.client.PhoneConfigScreen(null)));
            ctx.waitTicks(10);
            shot(ctx, String.format("%02d-reglages-modmenu", i++));
            ctx.runOnClient(mc -> mc.gui.setScreen(null));
            ctx.waitTicks(5);
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            if (PhoneState.isVisible()) throw new AssertionError("Le téléphone devrait être rangé");
        }
    }
}
