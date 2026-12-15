package fr.zeffut.mcphone.test;

import com.mojang.blaze3d.platform.InputConstants;
import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.apps.BrowserApp;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import fr.zeffut.mcphone.client.web.WebEngine;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import static fr.zeffut.mcphone.test.PhoneUxTest.drag;
import static fr.zeffut.mcphone.test.PhoneUxTest.shot;
import static fr.zeffut.mcphone.test.PhoneUxTest.tap;

/**
 * Navigateur et YouTube dans un vrai client : téléchargement et démarrage de Chromium, pages réelles, tactile
 * (défilement au doigt, liens), clavier, page d'accueil, vidéo. Captures « w… ».
 * Lancer : MCPHONE_ONLY=web MCPHONE_WEB_PROXY=http://… tools/run-visual-test.sh
 * MCPHONE_WEB_VIDEO=http://127.0.0.1:8765/ : page locale avec une vidéo (VP9/Opus) à lire.
 */
public class PhoneWebTest implements FabricClientGameTest {
    private static void log(String s) { System.out.println("[mcphone-web] " + s); }

    private static void waitLoaded(ClientGameTestContext ctx, String app, int maxTicks) {
        ctx.waitTicks(20);
        for (int i = 0; i < maxTicks; i += 10) {
            boolean loading = ctx.computeOnClient(mc -> {
                var v = ((fr.zeffut.mcphone.client.apps.WebApp) PhoneOS.get().app(app));
                try {
                    var f = fr.zeffut.mcphone.client.apps.WebApp.class.getDeclaredField("view");
                    f.setAccessible(true);
                    var view = (fr.zeffut.mcphone.client.web.WebView) f.get(v);
                    return view == null || view.loading() || !view.hasFrame();
                } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
            });
            if (!loading) break;
            ctx.waitTicks(10);
        }
        ctx.waitTicks(40);
    }

    private static String url(ClientGameTestContext ctx, String app) {
        return ctx.computeOnClient(mc -> {
            try {
                var f = fr.zeffut.mcphone.client.apps.WebApp.class.getDeclaredField("view");
                f.setAccessible(true);
                var view = (fr.zeffut.mcphone.client.web.WebView) f.get(PhoneOS.get().app(app));
                return view == null ? "" : view.url() + " | " + view.title();
            } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
        });
    }

    private static String evalIn(ClientGameTestContext ctx, String app, String js) {
        return ctx.computeOnClient(mc -> {
            try {
                var f = fr.zeffut.mcphone.client.apps.WebApp.class.getDeclaredField("view");
                f.setAccessible(true);
                var view = (fr.zeffut.mcphone.client.web.WebView) f.get(PhoneOS.get().app(app));
                return view.eval(js).get(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception e) { return e.toString(); }
        });
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        String only = System.getenv("MCPHONE_ONLY");
        if (only == null || !only.contains("web")) return;
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            world.getServer().runCommand("weather clear");
            ctx.getInput().lookAt(0f, 10f);
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(20);
            shot(ctx, "w00-accueil-icones");

            // 1. Premier lancement : proposition de téléchargement, puis téléchargement réel.
            ctx.runOnClient(mc -> PhoneOS.get().open("browser"));
            ctx.waitTicks(30);
            shot(ctx, "w01-telechargement-propose");
            tap(ctx, 140, 44 + (597 - 44) * 0.30 + 64 + 26 + 17 * 6 + 14 + 19); // bouton « Télécharger »
            ctx.waitTicks(10);
            ctx.runOnClient(mc -> { if (WebEngine.state() == WebEngine.State.IDLE) WebEngine.start(); });
            boolean progressShot = false;
            for (int i = 0; i < 20 * 600; i += 20) {
                WebEngine.State st = ctx.computeOnClient(mc -> WebEngine.state());
                if (!progressShot && st == WebEngine.State.DOWNLOADING && WebEngine.progress() > 0.2) { shot(ctx, "w02-telechargement"); progressShot = true; }
                if (st == WebEngine.State.READY || st == WebEngine.State.ERROR) break;
                ctx.waitTicks(20);
            }
            log("moteur : " + WebEngine.state() + " " + WebEngine.error());
            if (!WebEngine.ready()) { shot(ctx, "w02-erreur"); throw new AssertionError("Moteur web non prêt : " + WebEngine.error()); }
            ctx.waitTicks(20);
            shot(ctx, "w03-accueil-navigateur");

            // 2. Une vraie page, défilement au doigt.
            ctx.runOnClient(mc -> PhoneOS.get().<BrowserApp>app("browser").open("https://en.m.wikipedia.org/wiki/Minecraft"));
            waitLoaded(ctx, "browser", 400);
            log("page : " + url(ctx, "browser"));
            shot(ctx, "w04-wikipedia");
            drag(ctx, 140, 420, 140, 160, 8, 0, true);
            ctx.waitTicks(40);
            shot(ctx, "w05-wikipedia-defile");

            // 3. Barre d'adresse : recherche au clavier.
            tap(ctx, 140, 597 - 96 + 8 + 18);
            ctx.waitTicks(5);
            ctx.getInput().typeChars("minecraft redstone");
            ctx.waitTicks(5);
            shot(ctx, "w06-saisie-adresse");
            ctx.getInput().pressKey(InputConstants.KEY_RETURN);
            waitLoaded(ctx, "browser", 400);
            log("recherche : " + url(ctx, "browser"));
            shot(ctx, "w07-recherche");

            // 4. Vidéo locale (VP9/Opus) dans le navigateur.
            String video = System.getenv("MCPHONE_WEB_VIDEO");
            if (video != null && !video.isEmpty()) {
                ctx.runOnClient(mc -> PhoneOS.get().<BrowserApp>app("browser").open(video));
                waitLoaded(ctx, "browser", 200);
                ctx.waitTicks(60);
                shot(ctx, "w08-video");
            }

            // 5. Page d'accueil (favoris, récents).
            tap(ctx, 280 / 5.0 * 4.5, 597 - 96 + 52 + 12);
            ctx.waitTicks(15);
            shot(ctx, "w09-favoris-recents");

            // 6. YouTube.
            ctx.runOnClient(mc -> PhoneOS.get().open("youtube"));
            waitLoaded(ctx, "youtube", 400);
            log("youtube : " + url(ctx, "youtube"));
            shot(ctx, "w10-youtube");
            tap(ctx, 266, 44 + 12); // loupe de YouTube (zoom 80 %)
            ctx.waitTicks(30);
            boolean typing = ctx.computeOnClient(mc -> PhoneOS.get().typing());
            log("youtube saisie : " + typing);
            ctx.getInput().typeChars("minecraft");
            ctx.waitTicks(30);
            shot(ctx, "w11-youtube-recherche");
            ctx.getInput().pressKey(InputConstants.KEY_RETURN);
            waitLoaded(ctx, "youtube", 400);
            ctx.waitTicks(60);
            log("youtube résultats : " + url(ctx, "youtube"));
            shot(ctx, "w12-youtube-resultats");

            // 6b. Micro : une page qui écoute (getUserMedia) reçoit le micro du téléphone (MCPHONE_FAKE_MIC en test).
            String micPage = System.getenv("MCPHONE_WEB_MIC");
            if (micPage != null && !micPage.isEmpty()) {
                ctx.runOnClient(mc -> PhoneOS.get().open("browser"));
                ctx.waitTicks(10);
                ctx.runOnClient(mc -> PhoneOS.get().<BrowserApp>app("browser").open(micPage));
                waitLoaded(ctx, "browser", 200);
                ctx.waitTicks(60);
                String t = url(ctx, "browser");
                log("micro injecté : " + ctx.computeOnClient(mc -> {
                    try {
                        var f = fr.zeffut.mcphone.client.apps.WebApp.class.getDeclaredField("view");
                        f.setAccessible(true);
                        var view = (fr.zeffut.mcphone.client.web.WebView) f.get(PhoneOS.get().app("browser"));
                        return view.eval("typeof window.__mcpMic").get(5, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (Exception e) { return e.toString(); }
                }));
                boolean dot = ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.web.WebView.anyMic());
                log("micro : " + t + " | pastille " + dot);
                shot(ctx, "w14-micro");
                if (!dot || !t.contains("max 0.") || t.contains("max 0.000")) throw new AssertionError("Micro non reçu par la page : " + t);
                ctx.runOnClient(mc -> PhoneOS.get().home());
                ctx.waitTicks(20);
                boolean after = ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.web.WebView.anyMic());
                log("micro après retour à l'accueil : " + after);
                if (after) throw new AssertionError("Micro resté ouvert en arrière-plan");
            }

            // 6c. ChatGPT.
            ctx.runOnClient(mc -> PhoneOS.get().open("chatgpt"));
            waitLoaded(ctx, "chatgpt", 400);
            ctx.waitTicks(60);
            log("chatgpt : " + url(ctx, "chatgpt"));
            shot(ctx, "w15-chatgpt");
            log("largeur CSS à 80 % : " + evalIn(ctx, "chatgpt", "innerWidth"));
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.data.PhoneData.get().settings.webZoom = 67);
            ctx.waitTicks(40);
            log("largeur CSS à 67 % : " + evalIn(ctx, "chatgpt", "innerWidth"));
            shot(ctx, "w16-chatgpt-zoom67");
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.data.PhoneData.get().settings.webZoom = 80);
            ctx.runOnClient(mc -> PhoneOS.get().open("settings"));
            ctx.waitTicks(20);

            // 7. Mode sombre.
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.data.PhoneData.get().settings.dark = true);
            ctx.runOnClient(mc -> PhoneOS.get().open("browser"));
            ctx.waitTicks(30);
            shot(ctx, "w13-sombre-accueil-navigateur");
            ctx.runOnClient(mc -> fr.zeffut.mcphone.client.data.PhoneData.get().settings.dark = false);
            ctx.runOnClient(mc -> PhoneOS.get().home());
            ctx.waitTicks(20);
        }
    }
}
