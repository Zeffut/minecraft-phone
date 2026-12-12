package fr.zeffut.mcphone.test;

import com.mojang.blaze3d.platform.InputConstants;
import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.ui.App;
import fr.zeffut.mcphone.client.ui.I18n;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * Traductions : pour chaque langue, ouvre chaque app (et quelques pages de Réglages) dans un vrai client et
 * enregistre l'écran du téléphone (build/run/clientGameTest/screenshots/i18n/&lt;langue&gt;/…), plus quelques
 * captures plein écran du jeu. Lancer : MCPHONE_ONLY=i18n tools/run-visual-test.sh
 * MCPHONE_LANGS=ru_ru,zh_cn pour limiter les langues.
 */
public class PhoneI18nTest implements FabricClientGameTest {
    private static final String[] APPS = {"messages", "phone", "facetime", "contacts", "bank", "music", "weather",
            "gps", "gallery", "camera", "notes", "calculator", "settings"};
    private static final String[] SETTINGS_PAGES = {"PRIVACY", "STORAGE", "LANGUAGE", "ABOUT"};

    private static void save(ClientGameTestContext ctx, File dir, String name) {
        BufferedImage img = ctx.computeOnClient(mc -> PhoneOS.get().snapshot());
        if (img == null) return;
        try {
            dir.mkdirs();
            ImageIO.write(img, "png", new File(dir, name + ".png"));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void page(ClientGameTestContext ctx, String page) {
        ctx.runOnClient(mc -> {
            try {
                App s = PhoneOS.get().app("settings");
                var f = s.getClass().getDeclaredField("page");
                f.setAccessible(true);
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object v = Enum.valueOf((Class) f.getType(), page);
                f.set(s, v);
            } catch (ReflectiveOperationException e) {
                throw new RuntimeException(e);
            }
        });
        ctx.waitTicks(8);
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        String only = System.getenv("MCPHONE_ONLY");
        if (only == null || !only.contains("i18n")) return;
        String env = System.getenv("MCPHONE_LANGS");
        String[] langs;
        if (env != null && !env.isBlank()) langs = env.split(",");
        else {
            langs = new String[I18n.LANGUAGES.length];
            for (int i = 0; i < langs.length; i++) langs[i] = I18n.LANGUAGES[i][0];
        }
        File root = new File("screenshots/i18n");
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            world.getServer().runCommand("weather clear");
            ctx.getInput().lookAt(0f, 10f);
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(20);
            for (String lang : langs) {
                ctx.runOnClient(mc -> { PhoneData.get().settings.language = lang; PhoneOS.get().home(); });
                ctx.waitTicks(10);
                File dir = new File(root, lang);
                save(ctx, dir, "00-home");
                ctx.runOnClient(mc -> PhoneOS.get().notify("messages", "Steve", I18n.tr("%s : sors ton téléphone (%s)", "Alex", "W")));
                ctx.waitTicks(6);
                save(ctx, dir, "01-notification");
                for (int i = 0; i < APPS.length; i++) {
                    String app = APPS[i];
                    if (app.equals("contacts")) ctx.runOnClient(mc -> {
                        // Rendu seulement : demandes d'ami et fiche reçues, pour vérifier la place des textes à côté des boutons.
                        var on = fr.zeffut.mcphone.client.net.Online.get();
                        on.incoming.clear();
                        on.incoming.add(new fr.zeffut.mcphone.client.net.Online.Request(new fr.zeffut.mcphone.client.net.Online.Person("00000000-0000-0000-0000-00000000000a", "Alex", "0611111111", true), null, 0));
                        on.incoming.add(new fr.zeffut.mcphone.client.net.Online.Request(new fr.zeffut.mcphone.client.net.Online.Person("00000000-0000-0000-0000-00000000000b", "Kai_the_Builder", "0622222222", true), "On joue ensemble ?", 0));
                        on.shares.clear();
                        on.shares.add(new fr.zeffut.mcphone.client.net.Online.Person("00000000-0000-0000-0000-00000000000c", "Noor", "0633333333", true));
                    });
                    ctx.runOnClient(mc -> PhoneOS.get().open(app));
                    ctx.waitTicks(app.equals("camera") || app.equals("gps") ? 20 : 10);
                    save(ctx, dir, String.format("%02d-%s", i + 2, app));
                }
                int n = APPS.length + 2;
                for (String p : SETTINGS_PAGES) {
                    page(ctx, p);
                    save(ctx, dir, String.format("%02d-settings-%s", n++, p.toLowerCase()));
                }
                page(ctx, "MAIN");
                if (lang.equals("zh_cn") || lang.equals("ru_ru") || lang.equals("de_de")) {
                    ctx.runOnClient(mc -> PhoneOS.get().open("settings"));
                    ctx.waitTicks(10);
                    ctx.takeScreenshot("i18n-ingame-" + lang);
                }
                System.out.println("[mcphone-test] i18n " + lang + " ok");
            }
            ctx.runOnClient(mc -> PhoneData.get().settings.language = "auto");
        }
    }
}
