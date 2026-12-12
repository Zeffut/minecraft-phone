package fr.zeffut.mcphone.test;

import fr.zeffut.mcphone.client.CameraLens;
import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.PhoneProjection;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.data.Photos;
import fr.zeffut.mcphone.client.ui.App;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import fr.zeffut.mcphone.client.ui.Ui;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import com.mojang.blaze3d.platform.InputConstants;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Appareil photo (objectifs, cadran de zoom, réglages, Portrait, Pano), Réglages > Stockage, et tour de toutes
 * les apps en mode sombre (bannière, centre de contrôle…). Captures « u… ». Lancer : MCPHONE_ONLY=ux tools/run-visual-test.sh
 */
public class PhoneUxTest implements FabricClientGameTest {
    static void shot(ClientGameTestContext ctx, String name) {
        ctx.takeScreenshot(name);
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
        System.out.println("[mcphone-ux] " + name);
    }

    static void cursor(ClientGameTestContext ctx, double px, double py) {
        double[] n = ctx.computeOnClient(mc -> PhoneProjection.toWindow(px, py));
        int[] size = ctx.computeOnClient(mc -> new int[]{mc.getWindow().getScreenWidth(), mc.getWindow().getScreenHeight()});
        ctx.getInput().setCursorPos(n[0] * size[0], n[1] * size[1]);
    }

    static void tap(ClientGameTestContext ctx, double px, double py) {
        cursor(ctx, px, py);
        ctx.waitTick();
        ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
    }

    static void drag(ClientGameTestContext ctx, double x0, double y0, double x1, double y1, int steps, int holdTicks, boolean release) {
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

    @Override
    public void runTest(ClientGameTestContext ctx) {
        String only = System.getenv("MCPHONE_ONLY");
        if (only == null || !only.contains("ux")) return;
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            world.getServer().runCommand("weather clear");
            // Un décor pour juger du zoom et du flou : une tour et un arbre devant le joueur.
            world.getServer().runCommand("fill 3 -60 -6 5 -52 -4 minecraft:bricks");
            world.getServer().runCommand("fill -4 -60 -3 -4 -56 -3 minecraft:oak_log");
            world.getServer().runCommand("fill -6 -56 -5 -2 -54 -1 minecraft:oak_leaves");
            world.getServer().runCommand("setblock 2 -60 -2 minecraft:pumpkin");
            world.getServer().runCommand("summon minecraft:villager 0.5 -60 -2.5 {NoAI:1b,Rotation:[0f,0f]}");
            ctx.getInput().lookAt(180f, 8f);
            ctx.waitTicks(20);
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(15);

            // ---- Appareil photo ----
            ctx.runOnClient(mc -> PhoneOS.get().open("camera"));
            ctx.waitTicks(30);
            shot(ctx, "u01-camera-1x");
            float fov1 = ctx.computeOnClient(mc -> mc.gameRenderer.mainCamera().getFov());
            // Objectif 0,5x (pastille de gauche)
            double pillsY = Ui.H - 172 - 30;
            tap(ctx, Ui.W / 2.0 - 40, pillsY);
            ctx.waitTicks(25);
            float fov05 = ctx.computeOnClient(mc -> mc.gameRenderer.mainCamera().getFov());
            shot(ctx, "u02-camera-0_5x");
            tap(ctx, Ui.W / 2.0 + 40, pillsY);
            ctx.waitTicks(25);
            float fov2 = ctx.computeOnClient(mc -> mc.gameRenderer.mainCamera().getFov());
            shot(ctx, "u03-camera-2x");
            System.out.println("[mcphone-ux] fov 1x=" + fov1 + " 0.5x=" + fov05 + " 2x=" + fov2);
            if (!(fov05 > fov1 + 10 && fov2 < fov1 - 10)) throw new AssertionError("Le zoom ne change pas le champ de vision");
            // Cadran : glisser sur les pastilles
            drag(ctx, Ui.W / 2.0, pillsY, Ui.W / 2.0 - 90, pillsY, 6, 3, false);
            shot(ctx, "u04-camera-cadran");
            ctx.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
            ctx.waitTicks(10);
            ctx.getInput().pressKey(InputConstants.KEY_SPACE);
            ctx.waitTicks(30);
            // Réglages (chevron)
            ctx.runOnClient(mc -> CameraLens.setZoom(1));
            tap(ctx, Ui.W / 2.0, 66);
            ctx.waitTicks(15);
            shot(ctx, "u05-camera-reglages");
            tap(ctx, Ui.W / 2.0, 66);
            ctx.waitTicks(10);
            // Portrait
            ctx.getInput().pressKey(InputConstants.KEY_RIGHT);
            ctx.waitTicks(20);
            shot(ctx, "u06-camera-portrait");
            ctx.getInput().pressKey(InputConstants.KEY_SPACE);
            ctx.waitTicks(80);
            // Pano
            ctx.getInput().pressKey(InputConstants.KEY_RIGHT);
            ctx.waitTicks(20);
            shot(ctx, "u07-camera-pano");
            ctx.getInput().pressKey(InputConstants.KEY_SPACE);
            ctx.waitTicks(45);
            shot(ctx, "u08-camera-pano-en-cours");
            ctx.waitTicks(100);
            // Selfie : loin et en plongée, puis près et de face.
            ctx.runOnClient(mc -> { PhoneData.get().settings.selfieDistance = 2.6f; PhoneData.get().settings.selfieAngle = 22f; fr.zeffut.mcphone.client.Selfie.start(); });
            ctx.waitTicks(25);
            ctx.takeScreenshot("u15-selfie-loin-haut");
            ctx.runOnClient(mc -> { PhoneData.get().settings.selfieDistance = 1.0f; PhoneData.get().settings.selfieAngle = 0f; });
            ctx.waitTicks(10);
            ctx.takeScreenshot("u16-selfie-pres-face");
            ctx.runOnClient(mc -> { fr.zeffut.mcphone.client.Selfie.stop(); PhoneData.get().settings.selfieDistance = 1.45f; });
            ctx.waitTicks(20);
            // Retour au mode Photo ; en quittant, le champ de vision revient à la normale.
            ctx.getInput().pressKey(InputConstants.KEY_LEFT);
            ctx.getInput().pressKey(InputConstants.KEY_LEFT);
            ctx.runOnClient(mc -> CameraLens.setZoom(2));
            ctx.waitTicks(20);
            ctx.runOnClient(mc -> PhoneOS.get().home());
            ctx.waitTicks(25);
            float fovBack = ctx.computeOnClient(mc -> mc.gameRenderer.mainCamera().getFov());
            System.out.println("[mcphone-ux] fov après sortie=" + fovBack);
            if (Math.abs(fovBack - fov1) > 0.5) throw new AssertionError("Le champ de vision n'est pas revenu à la normale : " + fovBack);
            // Galerie : portrait et panorama
            ctx.runOnClient(mc -> { Photos.invalidate(); PhoneOS.get().open("gallery"); });
            ctx.waitTicks(30);
            shot(ctx, "u09-galerie");
            tap(ctx, 46, 160);
            ctx.waitTicks(30);
            shot(ctx, "u10-galerie-pano");
            ctx.runOnClient(mc -> PhoneOS.get().back());
            ctx.waitTicks(20);
            tap(ctx, 46 + 93, 160);
            ctx.waitTicks(30);
            shot(ctx, "u11-galerie-portrait");
            ctx.runOnClient(mc -> { PhoneOS.get().back(); PhoneOS.get().home(); });
            ctx.waitTicks(15);

            // ---- Réglages > Stockage ----
            ctx.runOnClient(mc -> { PhoneOS.get().open("settings"); fr.zeffut.mcphone.client.data.Storage.scan(); });
            ctx.waitTicks(25);
            shot(ctx, "u12-reglages");
            ctx.runOnClient(mc -> PhoneOS.get().<fr.zeffut.mcphone.client.apps.SettingsApp>app("settings").openStorage());
            ctx.waitTicks(30);
            shot(ctx, "u13-stockage");
            ctx.runOnClient(mc -> PhoneOS.get().scroll(-20));
            ctx.waitTicks(20);
            shot(ctx, "u14-stockage-bas");

            // ---- Mode sombre : toutes les apps ----
            ctx.runOnClient(mc -> { PhoneData.get().settings.dark = true; PhoneOS.get().home(); });
            ctx.waitTicks(20);
            shot(ctx, "u20-sombre-accueil");
            String[] ids = ctx.computeOnClient(mc -> PhoneOS.get().apps.stream().map(a -> a.id).toArray(String[]::new));
            int i = 21;
            for (String id : ids) {
                if (id.equals("camera")) continue;
                ctx.runOnClient(mc -> PhoneOS.get().open(id));
                ctx.waitTicks(20);
                shot(ctx, "u" + (i++) + "-sombre-" + id);
                ctx.runOnClient(mc -> { App a = PhoneOS.get().current(); while (a != null && a.back()) { } PhoneOS.get().home(); });
                ctx.waitTicks(10);
            }
            ctx.runOnClient(mc -> {
                PhoneOS.get().open("notes");
                PhoneOS.get().notify("messages", "Steve", "Tu as vu le coucher de soleil ?");
                PhoneOS.get().toast("Photo enregistrée");
            });
            ctx.waitTicks(12);
            shot(ctx, "u40-sombre-banniere");
            ctx.runOnClient(mc -> PhoneOS.get().home());
            ctx.waitTicks(10);
            drag(ctx, 60, 4, 60, 420, 8, 2, true);
            ctx.waitTicks(20);
            shot(ctx, "u41-sombre-notifications");
            ctx.runOnClient(mc -> PhoneOS.get().back());
            ctx.waitTicks(15);
            drag(ctx, 240, 4, 240, 420, 8, 2, true);
            ctx.waitTicks(20);
            shot(ctx, "u42-sombre-centre-controle");
            ctx.runOnClient(mc -> { PhoneOS.get().back(); PhoneData.get().settings.dark = false; });
            ctx.waitTicks(10);
            System.out.println("[mcphone-ux] OK");
        }
    }
}
