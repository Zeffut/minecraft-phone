package fr.zeffut.mcphone.test;

import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.PhoneProjection;
import fr.zeffut.mcphone.client.apps.MessagesApp;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.data.Photos;
import fr.zeffut.mcphone.client.net.Media;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import fr.zeffut.mcphone.client.ui.Ui;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import com.mojang.blaze3d.platform.InputConstants;

import java.awt.geom.Rectangle2D;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Messages façon iMessage, appareil photo et galerie, contre le relais local et les faux joueurs (Steve, Alex) :
 * photo envoyée / reçue, réactions, accusés de lecture, « en train d'écrire », groupe. Captures « m… ».
 * Lancer : MCPHONE_ONLY=messages tools/run-online-test.sh
 */
public class PhoneMessagesTest implements FabricClientGameTest {
    private static void shot(ClientGameTestContext ctx, String name) {
        ctx.takeScreenshot(name);
        // Écran du téléphone en pleine résolution (560 x 1194), sur fond noir.
        ctx.runOnClient(mc -> {
            java.awt.image.BufferedImage img = PhoneOS.get().snapshot();
            if (img == null) return;
            java.awt.image.BufferedImage out = new java.awt.image.BufferedImage(img.getWidth(), img.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = out.createGraphics();
            g.setColor(java.awt.Color.BLACK);
            g.fillRect(0, 0, out.getWidth(), out.getHeight());
            g.drawImage(img, 0, 0, null);
            g.dispose();
            try {
                Path dir = mc.gameDirectory.toPath().resolve("screenshots").resolve("ecran");
                Files.createDirectories(dir);
                javax.imageio.ImageIO.write(out, "png", dir.resolve(name + ".png").toFile());
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        System.out.println("[mcphone-msg] " + name);
    }

    private static void cursor(ClientGameTestContext ctx, double px, double py) {
        double[] n = ctx.computeOnClient(mc -> PhoneProjection.toWindow(px, py));
        int[] size = ctx.computeOnClient(mc -> new int[]{mc.getWindow().getScreenWidth(), mc.getWindow().getScreenHeight()});
        ctx.getInput().setCursorPos(n[0] * size[0], n[1] * size[1]);
    }

    private static void tap(ClientGameTestContext ctx, double px, double py) {
        cursor(ctx, px, py);
        ctx.waitTick();
        ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
    }

    private static void drag(ClientGameTestContext ctx, double x0, double y0, double x1, double y1, int steps, int holdTicks, boolean release) {
        cursor(ctx, x0, y0);
        ctx.waitTick();
        ctx.getInput().holdMouse(InputConstants.MOUSE_BUTTON_LEFT);
        ctx.waitTick();
        for (int i = 1; i <= steps; i++) {
            cursor(ctx, x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps);
            ctx.waitTick();
        }
        if (holdTicks > 0) ctx.waitTicks(holdTicks);
        if (release) ctx.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
    }

    private static String readNumber(String f) {
        try { return Files.readString(Path.of(f)).trim(); } catch (Exception e) { throw new AssertionError(f + " absent", e); }
    }

    private static MessagesApp app() { return PhoneOS.get().app("messages"); }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (System.getenv("MCPHONE_RELAY") == null) return;
        String only = System.getenv("MCPHONE_ONLY");
        if (only != null && !only.contains("messages")) return;
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            world.getServer().runCommand("weather clear");
            ctx.getInput().lookAt(0f, 10f);
            ctx.waitFor(mc -> PhoneNet.online() && Online.get().synced, 400);
            String steve = readNumber("/tmp/bot-number.txt"), alex = readNumber("/tmp/bot2-number.txt");
            if (!ctx.computeOnClient(mc -> Online.get().has("media"))) throw new AssertionError("Le relais n'annonce pas les photos");
            ctx.runOnClient(mc -> {
                for (String[] b : new String[][]{{"5", "0x3B7DD8"}, {"6", "0xD8843B"}}) {
                    java.awt.image.BufferedImage skin = new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    int base = Integer.decode(b[1]);
                    for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) skin.setRGB(x, y, 0xFF000000 | (y < 12 ? 0x4A2F1B : 0xC89878));
                    for (int x = 9; x < 15; x++) { skin.setRGB(x, 12, 0xFFFFFFFF); skin.setRGB(x, 13, 0xFF000000 | base); }
                    skin.setRGB(10, 12, 0xFF000000 | base); skin.setRGB(13, 12, 0xFF000000 | base);
                    for (int x = 10; x < 14; x++) skin.setRGB(x, 14, 0xFF7A4A3A);
                    fr.zeffut.mcphone.client.net.SkinHeads.put(b[0].repeat(32), skin);
                }
            });
            PhoneNet.send(Map.of("t", "contact_set", "number", steve, "name", "Steve"));
            PhoneNet.send(Map.of("t", "contact_set", "number", alex, "name", "Alex"));
            ctx.waitFor(mc -> Online.get().isContact(steve) && Online.get().isContact(alex), 100);

            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(15);

            // ---- Appareil photo ----
            ctx.runOnClient(mc -> PhoneOS.get().open("camera"));
            ctx.waitTicks(30);
            shot(ctx, "m01-camera");
            ctx.getInput().pressKey(InputConstants.KEY_SPACE);
            ctx.waitTicks(2);
            shot(ctx, "m02-camera-declencheur");
            ctx.waitTicks(30);
            ctx.getInput().pressKey(InputConstants.KEY_RIGHT);
            ctx.waitTicks(20);
            ctx.getInput().pressKey(InputConstants.KEY_SPACE);
            ctx.waitTicks(30);
            shot(ctx, "m03-camera-carre");
            ctx.getInput().pressKey(InputConstants.KEY_LEFT);
            ctx.getInput().pressKey(InputConstants.KEY_LEFT);
            ctx.waitTicks(20);
            ctx.getInput().pressKey(InputConstants.KEY_SPACE);
            ctx.waitTicks(30);
            ctx.getInput().pressKey(InputConstants.KEY_RIGHT);
            ctx.waitTicks(10);

            // ---- Galerie ----
            ctx.runOnClient(mc -> { PhoneOS.get().open("gallery"); Photos.invalidate(); });
            ctx.waitTicks(30);
            ctx.runOnClient(mc -> { List<java.io.File> l = Photos.list(false); if (!l.isEmpty()) PhoneData.get().favoritePhotos.add(l.get(l.size() - 1).getName()); });
            ctx.waitTicks(5);
            shot(ctx, "m04-galerie");
            tap(ctx, 46, 160);
            ctx.waitTicks(3);
            shot(ctx, "m05-galerie-zoom");
            ctx.waitTicks(25);
            shot(ctx, "m06-galerie-plein-ecran");
            drag(ctx, 200, 300, 120, 300, 4, 0, false);
            shot(ctx, "m06b-galerie-balayage");
            ctx.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
            ctx.waitTicks(20);
            tap(ctx, Ui.W / 8.0, Ui.H - 50);
            ctx.waitTicks(20);
            shot(ctx, "m07-galerie-partage");
            ctx.runOnClient(mc -> { PhoneOS.get().back(); PhoneOS.get().back(); });
            ctx.waitTicks(15);

            // ---- Conversation : photo reçue, « écrit… », accusés, réactions ----
            ctx.runOnClient(mc -> app().openWith(steve));
            ctx.waitTicks(10);
            ctx.getInput().typeChars("Salut Steve ! Tu m'envoies une photo de ta base ?");
            ctx.getInput().pressKey(InputConstants.KEY_RETURN);
            ctx.waitTicks(30);
            shot(ctx, "m08-ecrit");
            ctx.waitFor(mc -> Online.get().thread(steve).stream().anyMatch(m -> m.media() > 0 && Media.image(m.media()) != null), 300);
            ctx.waitTicks(25);
            shot(ctx, "m09-photo-recue");
            ctx.runOnClient(mc -> {
                List<java.io.File> l = Photos.list(false);
                java.awt.image.BufferedImage img = null;
                try { img = l.isEmpty() ? null : javax.imageio.ImageIO.read(l.get(l.size() - 1)); } catch (Exception ignored) { }
                if (img == null) img = new java.awt.image.BufferedImage(300, 400, java.awt.image.BufferedImage.TYPE_INT_RGB);
                Online.get().sendPhoto(steve, img);
            });
            ctx.waitTicks(4);
            shot(ctx, "m09b-photo-envoi");
            ctx.waitFor(mc -> Online.get().thread(steve).stream().anyMatch(m -> Online.get().mine(m) && m.media() > 0
                    && Online.get().reactionsOf(m).containsKey(steve)), 300);
            ctx.waitTicks(30);
            shot(ctx, "m10-conversation");
            if (ctx.computeOnClient(mc -> !Online.get().reads.containsKey(steve))) throw new AssertionError("Pas d'accusé de lecture");

            // Appui long sur le texte de Steve : réactions
            Rectangle2D r = ctx.computeOnClient(mc -> app().bubbleRect(2));
            if (r != null) {
                drag(ctx, r.getCenterX(), r.getCenterY(), r.getCenterX(), r.getCenterY(), 1, 16, true);
                ctx.waitTicks(10);
                shot(ctx, "m11-tapback");
                ctx.runOnClient(mc -> {
                    Online on = Online.get();
                    List<Online.Msg> t = on.thread(steve);
                    for (int i = t.size() - 1; i >= 0; i--) if (!on.mine(t.get(i)) && t.get(i).media() == 0) { on.react(t.get(i), "haha"); break; }
                    PhoneOS.get().back();
                });
                ctx.waitTicks(20);
                shot(ctx, "m12-reaction");
            }
            // Photo en plein écran
            Rectangle2D p = ctx.computeOnClient(mc -> app().bubbleRect(1));
            if (p != null) {
                tap(ctx, p.getCenterX(), p.getCenterY());
                ctx.waitTicks(2);
                shot(ctx, "m13-photo-zoom");
                ctx.waitTicks(25);
                shot(ctx, "m14-photo-plein-ecran");
                ctx.runOnClient(mc -> PhoneOS.get().back());
                ctx.waitTicks(15);
            }

            // ---- Groupe ----
            ctx.runOnClient(mc -> Online.get().createGroup(List.of(steve, alex), "", key -> {
                app().openWith(key);
                Online.get().sendText(key, "Salut la bande ! Qui a une photo du village ?");
            }));
            ctx.waitFor(mc -> Online.get().lastMadeGroup != null, 100);
            String gkey = "g:" + ctx.computeOnClient(mc -> Online.get().lastMadeGroup);
            ctx.waitTicks(30);
            shot(ctx, "m15-groupe-ecrit");
            ctx.waitFor(mc -> Online.get().thread(gkey).size() >= 4, 400);
            ctx.waitTicks(30);
            shot(ctx, "m16-groupe");
            tap(ctx, Ui.W / 2.0, 70);
            ctx.waitTicks(20);
            shot(ctx, "m17-groupe-infos");
            ctx.runOnClient(mc -> { PhoneOS.get().back(); PhoneOS.get().back(); });
            ctx.waitTicks(20);

            // ---- Liste des conversations ----
            ctx.runOnClient(mc -> PhoneNet.send(Map.of("t", "sms", "to", alex, "body", "Tu viens ce soir ?")));
            ctx.waitTicks(30);
            shot(ctx, "m18-liste");
            drag(ctx, 220, 200, 130, 200, 5, 3, true);
            ctx.waitTicks(15);
            shot(ctx, "m19-liste-balayage");
            ctx.runOnClient(mc -> PhoneOS.get().back());
            ctx.waitTicks(10);

            // ---- Nouveau message (groupe) + choix de photo ----
            ctx.runOnClient(mc -> app().newMessage());
            ctx.waitTicks(10);
            ctx.getInput().typeChars("Ste");
            ctx.getInput().pressKey(InputConstants.KEY_RETURN);
            ctx.waitTicks(3);
            ctx.getInput().typeChars("Al");
            ctx.waitTicks(15);
            shot(ctx, "m20-nouveau-message");
            ctx.runOnClient(mc -> app().testOpenPicker());
            ctx.waitTicks(20);
            shot(ctx, "m21-choix-photo");
            ctx.runOnClient(mc -> { PhoneOS.get().back(); PhoneOS.get().back(); });
            ctx.waitTicks(10);

            // ---- « + » → Appareil photo → « Utiliser la photo » → pièce jointe → envoi ----
            ctx.runOnClient(mc -> app().openWith(steve));
            ctx.waitTicks(15);
            ctx.runOnClient(mc -> app().testOpenPicker());
            ctx.waitTicks(20);
            tap(ctx, 70, Ui.H - 300 + 45);
            ctx.waitTicks(30);
            ctx.getInput().pressKey(InputConstants.KEY_SPACE);
            ctx.waitTicks(30);
            shot(ctx, "m23-camera-revue");
            tap(ctx, Ui.W - 70, Ui.H - 62);
            ctx.waitTicks(20);
            shot(ctx, "m24-piece-jointe");
            if (ctx.computeOnClient(mc -> PhoneOS.get().current() != app())) throw new AssertionError("Retour à Messages attendu après la photo");
            ctx.getInput().typeChars("Et voilà la mienne !");
            ctx.getInput().pressKey(InputConstants.KEY_RETURN);
            ctx.waitTicks(40);
            shot(ctx, "m25-photo-et-texte");

            // ---- Mode sombre ----
            ctx.runOnClient(mc -> { PhoneData.get().settings.dark = true; app().openWith(steve); });
            ctx.waitTicks(25);
            shot(ctx, "m22-sombre");
            ctx.runOnClient(mc -> PhoneData.get().settings.dark = false);
            System.out.println("[mcphone-msg] OK");
        }
    }
}
