package fr.zeffut.mcphone.test;

import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.apps.VoiceMemosApp;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.net.VoiceNotes;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import fr.zeffut.mcphone.client.ui.Ui;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import com.mojang.blaze3d.platform.InputConstants;

import java.nio.file.Files;

/**
 * Dictaphone et Boussole sur un vrai client : enregistrement au micro (faux micro à 440 Hz), pause, sauvegarde,
 * décodage du fichier, lecture ; cap de la boussole selon le regard, repère GPS sur le cadran, verrouillage du cap,
 * aiguille affolée dans le Nether. Captures « t… ». Lancer : MCPHONE_ONLY=tools MCPHONE_FAKE_MIC=440 tools/run-visual-test.sh
 */
public class PhoneToolsTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext ctx) {
        String only = System.getenv("MCPHONE_ONLY");
        if (only == null || !only.contains("tools")) return;
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            world.getServer().runCommand("weather clear");
            ctx.getInput().lookAt(180f, 0f);
            ctx.waitTicks(20);
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(15);
            ctx.runOnClient(mc -> { PhoneData.get().memos.clear(); PhoneOS.get().home(); });
            ctx.waitTicks(15);
            PhoneUxTest.shot(ctx, "t01-accueil");

            // ---- Boussole ----
            ctx.runOnClient(mc -> {
                var p = mc.player;
                String dim = mc.level.dimension().identifier().toString();
                PhoneData.get().currentWaypoints().clear();
                // « Base » plein nord (-Z), « Mine » à l'est (+X).
                PhoneData.get().currentWaypoints().add(new PhoneData.Waypoint("Base", p.getBlockX(), p.getBlockY(), p.getBlockZ() - 120, dim));
                PhoneData.get().currentWaypoints().add(new PhoneData.Waypoint("Mine", p.getBlockX() + 60, p.getBlockY(), p.getBlockZ(), dim));
                PhoneOS.get().open("compass");
            });
            ctx.waitTicks(40);
            PhoneUxTest.shot(ctx, "t02-boussole-nord");
            double h = ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.apps.CompassApp.bearing(mc.player.getYRot()));
            System.out.println("[mcphone-tools] cap regard nord = " + h);
            if (!(h < 1 || h > 359)) throw new AssertionError("Regard vers -Z : la boussole devrait indiquer 0°, pas " + h);
            ctx.getInput().lookAt(-90f, 0f);  // yaw -90 = vers +X = est
            ctx.waitTicks(40);
            h = ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.apps.CompassApp.bearing(mc.player.getYRot()));
            System.out.println("[mcphone-tools] cap regard est = " + h);
            if (Math.abs(h - 90) > 1) throw new AssertionError("Regard vers +X : la boussole devrait indiquer 90°, pas " + h);
            PhoneUxTest.shot(ctx, "t03-boussole-est-repere");
            ctx.getInput().lookAt(-135f, -25f);
            ctx.waitTicks(30);
            PhoneUxTest.tap(ctx, Ui.W / 2.0, 268);  // verrouille le cap (45°)
            ctx.waitTicks(5);
            ctx.getInput().lookAt(-160f, 20f);
            ctx.waitTicks(40);
            PhoneUxTest.shot(ctx, "t04-boussole-verrouillee");
            ctx.runOnClient(mc -> { PhoneData.get().settings.dark = false; });

            // ---- Dictaphone ----
            ctx.runOnClient(mc -> PhoneOS.get().open("voicememos"));
            ctx.waitTicks(20);
            PhoneUxTest.shot(ctx, "t10-dictaphone-vide");
            PhoneUxTest.tap(ctx, Ui.W / 2.0, Ui.H - 68);  // bouton rouge
            ctx.waitTicks(70);
            PhoneUxTest.shot(ctx, "t11-dictaphone-enregistre");
            PhoneUxTest.tap(ctx, 62, Ui.H - 68);  // pause
            ctx.waitTicks(30);
            long pausedMs = ctx.computeOnClient(mc -> recMs());
            ctx.waitTicks(30);
            long stillMs = ctx.computeOnClient(mc -> recMs());
            PhoneUxTest.shot(ctx, "t12-dictaphone-pause");
            System.out.println("[mcphone-tools] pause : " + pausedMs + " ms puis " + stillMs + " ms");
            if (stillMs != pausedMs) throw new AssertionError("L'enregistrement continue pendant la pause");
            PhoneUxTest.tap(ctx, 62, Ui.H - 68);  // reprise
            ctx.waitTicks(40);
            PhoneUxTest.tap(ctx, Ui.W / 2.0, Ui.H - 68);  // stop
            ctx.waitTicks(40);
            PhoneUxTest.shot(ctx, "t13-dictaphone-enregistrement");
            long[] memo = ctx.computeOnClient(mc -> {
                var l = PhoneData.get().memos;
                return l.isEmpty() ? new long[]{0, 0} : new long[]{l.get(0).id, l.get(0).ms};
            });
            String name = ctx.computeOnClient(mc -> PhoneData.get().memos.isEmpty() ? "" : PhoneData.get().memos.get(0).name);
            System.out.println("[mcphone-tools] enregistrement " + memo[0] + " « " + name + " » " + memo[1] + " ms");
            if (memo[0] == 0 || memo[1] < 3000) throw new AssertionError("Enregistrement absent ou trop court : " + memo[1] + " ms");
            ctx.waitTicks(20);
            // Le fichier : décodé, on y retrouve la fréquence du faux micro (et pas une autre).
            String fake = System.getenv("MCPHONE_FAKE_MIC");
            double want = fake == null ? 440 : Double.parseDouble(fake);
            double[] tones = ctx.computeOnClient(mc -> {
                try {
                    if (!Files.exists(VoiceNotes.file(-memo[0]))) return new double[]{-1, 0, 0};
                    short[] pcm = VoiceNotes.decodeAll(-memo[0]);
                    return new double[]{pcm.length / 48000.0, tone(pcm, want), Math.max(tone(pcm, want * 1.25), tone(pcm, want * 0.8))};
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            System.out.printf("[mcphone-tools] fichier : %.2f s, %d Hz = %.1f, autres = %.1f%n", tones[0], (int) want, tones[1], tones[2]);
            if (tones[0] < 3) throw new AssertionError("Fichier de l'enregistrement absent ou trop court");
            if (fake != null && !(tones[1] > tones[2] * 4 && tones[1] > 20)) throw new AssertionError("Le son enregistré n'est pas celui du micro");
            // Lecture
            PhoneUxTest.tap(ctx, Ui.W / 2.0, 88 + 138);
            ctx.waitTicks(30);
            boolean playing = ctx.computeOnClient(mc -> VoiceNotes.player().playing(-memo[0]));
            PhoneUxTest.shot(ctx, "t14-dictaphone-lecture");
            System.out.println("[mcphone-tools] lecture : " + playing);
            if (!playing) throw new AssertionError("La lecture n'a pas démarré");
            // Second enregistrement + liste, puis mode sombre
            ctx.runOnClient(mc -> PhoneOS.get().<VoiceMemosApp>app("voicememos").startRecording());
            ctx.waitTicks(50);
            PhoneUxTest.tap(ctx, Ui.W / 2.0, Ui.H - 68);
            ctx.waitTicks(30);
            ctx.runOnClient(mc -> { PhoneData.get().settings.dark = true; });
            ctx.waitTicks(10);
            PhoneUxTest.shot(ctx, "t15-dictaphone-sombre");
            ctx.runOnClient(mc -> { PhoneData.get().settings.dark = false; PhoneOS.get().home(); });
            ctx.waitTicks(10);

            // ---- Nether : aiguille affolée ----
            world.getServer().runCommand("execute in minecraft:the_nether run tp @a 0 70 0");
            ctx.waitTicks(80);
            ctx.runOnClient(mc -> PhoneOS.get().open("compass"));
            ctx.waitTicks(30);
            PhoneUxTest.shot(ctx, "t20-boussole-nether");
            ctx.runOnClient(mc -> PhoneOS.get().home());
            ctx.waitTicks(5);
        }
        System.out.println("[mcphone-tools] OK");
    }

    /** Énergie à une fréquence (Goertzel), normalisée. */
    private static double tone(short[] pcm, double freq) {
        double w = 2 * Math.PI * freq / 48000, c = 2 * Math.cos(w), s1 = 0, s2 = 0;
        for (short v : pcm) { double s0 = v + c * s1 - s2; s2 = s1; s1 = s0; }
        return Math.sqrt(Math.max(0, s1 * s1 + s2 * s2 - c * s1 * s2)) / Math.max(1, pcm.length);
    }

    private static long recMs() {
        try {
            var f = VoiceMemosApp.class.getDeclaredField("rec");
            f.setAccessible(true);
            Object r = f.get(PhoneOS.get().app("voicememos"));
            return r == null ? -1 : ((VoiceNotes.Recording) r).ms();
        } catch (Exception e) { throw new RuntimeException(e); }
    }
}
