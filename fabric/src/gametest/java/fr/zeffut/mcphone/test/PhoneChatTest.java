package fr.zeffut.mcphone.test;

import com.mojang.blaze3d.platform.InputConstants;
import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.apps.MessagesApp;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.data.Photos;
import fr.zeffut.mcphone.client.net.Chat;
import fr.zeffut.mcphone.client.net.Media;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Trois vrais clients (Alice = A, Bruno = B, Chloé = C) sur le relais local, chacun dans son propre jeu, plus un ancien
 * client simulé (« Vieux », sans messagerie pair-à-pair). Vérifie la messagerie pair-à-pair 0.14 :
 * texte / « écrit… » / lu en direct, photo en direct, file locale (B hors ligne puis de retour), copie chiffrée du relais
 * (A parti avant le retour de B), groupe à trois (photo du groupe, photo, réaction, ajout / retrait), refus d'un non-ami
 * (bulle en échec + « Ajouter en ami »), ancien client qui reçoit toujours, mode sombre et écran d'accueil.
 * Les jeux se synchronisent par des fichiers dans MCPHONE_SYNC. Lancer : tools/run-two-clients-test.sh
 */
public class PhoneChatTest implements FabricClientGameTest {
    private static final int LONG = 2400;
    private String role, sync;

    private void shot(ClientGameTestContext ctx, String name) { PhoneUxTest.shot(ctx, role + "-" + name); }

    private void mark(String step) {
        try { Files.writeString(Path.of(sync, role + "-" + step), "ok"); } catch (Exception e) { throw new RuntimeException(e); }
        System.out.println("[mcphone-duo] " + role + " -> " + step);
    }

    private void await(ClientGameTestContext ctx, String who, String step) {
        Path p = Path.of(sync, who + "-" + step);
        ctx.waitFor(mc -> Files.exists(p), 9000);
    }

    private static String read(ClientGameTestContext ctx, Path p) {
        ctx.waitFor(mc -> Files.exists(p), LONG);
        try { return Files.readString(p).trim(); } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static void log(String s) { System.out.println("[mcphone-duo] " + s); }

    private static MessagesApp app() { return PhoneOS.get().app("messages"); }

    private static boolean has(String key, Predicate<Online.Msg> f) { return Online.get().thread(key).stream().anyMatch(f); }

    private static Online.Msg find(String key, Predicate<Online.Msg> f) {
        List<Online.Msg> t = Online.get().thread(key);
        for (int i = t.size() - 1; i >= 0; i--) if (f.test(t.get(i))) return t.get(i);
        return null;
    }

    private static boolean mine(Online.Msg m) { return Online.get().mine(m); }

    private static BufferedImage lastPhoto() {
        Photos.invalidate();
        List<File> l = Photos.list(false);
        try { if (!l.isEmpty()) return javax.imageio.ImageIO.read(l.get(0)); } catch (Exception ignored) { }
        return new BufferedImage(300, 400, BufferedImage.TYPE_INT_RGB);
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        log("ok - " + what);
    }

    private static String status(ClientGameTestContext ctx, String key, Predicate<Online.Msg> f) {
        return ctx.computeOnClient(mc -> { Online.Msg m = find(key, f); return m == null ? "?" : Online.get().statusText(key, m); });
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        role = System.getenv("MCPHONE_ROLE");
        sync = System.getenv("MCPHONE_SYNC");
        if (role == null || sync == null || System.getenv("MCPHONE_RELAY") == null) return;
        if ("voice".equals(System.getenv("MCPHONE_ONLY"))) return; // PhoneVoiceTest
        boolean a = role.equals("A"), b = role.equals("B"), c = role.equals("C");
        boolean trio = Files.exists(Path.of(sync, "trio"));
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(80);
            world.getServer().runCommand("time set " + (a ? 6000 : b ? 12500 : 1000));
            world.getServer().runCommand("weather clear");
            world.getServer().runCommand(a ? "fill 2 -60 -6 4 -55 -4 minecraft:bricks" : b ? "fill -3 -60 -5 -1 -57 -3 minecraft:oak_planks" : "fill -2 -60 -7 2 -58 -6 minecraft:cherry_leaves");
            world.getServer().runCommand("summon minecraft:" + (a ? "villager" : b ? "cow" : "fox") + " 0.5 -60 -3 {NoAI:1b}");
            ctx.getInput().lookAt(180f, 8f);
            ctx.waitFor(mc -> PhoneNet.online() && Online.get().synced, LONG);
            String mine = ctx.computeOnClient(mc -> Online.get().me.number());
            try { Files.writeString(Path.of(sync, role + ".number"), mine); } catch (Exception e) { throw new RuntimeException(e); }
            String A = read(ctx, Path.of(sync, "A.number")), B = read(ctx, Path.of(sync, "B.number"));
            String C = trio ? read(ctx, Path.of(sync, "C.number")) : null;
            String old = read(ctx, Path.of(sync, "old-number.txt"));
            log(role + " : moi " + mine + ", A " + A + ", B " + B + ", C " + C + ", ancien client " + old);
            // Amis réciproques : chacun ajoute les autres (Alice ajoute aussi l'ancien client, qui l'ajoute de son côté).
            for (String[] f : new String[][]{{A, "Alice"}, {B, "Bruno"}, {C, "Chloé"}}) {
                if (f[0] != null && !f[0].equals(mine)) PhoneNet.send(Map.of("t", "contact_set", "number", f[0], "name", f[1]));
            }
            if (a) PhoneNet.send(Map.of("t", "contact_set", "number", old, "name", "Vieux mod"));
            String[] peers = a ? new String[]{B, C} : b ? new String[]{A, C} : new String[]{A, B};
            ctx.waitFor(mc -> { Online o = Online.get(); for (String p : peers) if (p != null && (!o.isFriendNumber(p) || !o.pks.containsKey(p))) return false; return true; }, LONG);
            log(role + " : amis et clés publiques reçus");
            if (a) ctx.waitFor(mc -> Online.get().isFriendNumber(old), LONG);
            if (a) check(ctx.computeOnClient(mc -> !Online.get().pks.containsKey(old)), "l'ancien client n'annonce pas de clé : chemin du relais");

            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(15);
            mark("ready");
            await(ctx, "A", "ready"); await(ctx, "B", "ready");
            if (trio) await(ctx, "C", "ready");
            ctx.runOnClient(mc -> PhoneOS.get().clearNotices());

            // ---- 0. Écran d'accueil (icônes unifiées), clair puis sombre ----
            if (a) {
                ctx.runOnClient(mc -> PhoneOS.get().home());
                ctx.waitTicks(25);
                shot(ctx, "00-accueil-clair");
                ctx.runOnClient(mc -> PhoneData.get().settings.dark = true);
                ctx.waitTicks(25);
                shot(ctx, "00-accueil-sombre");
                ctx.runOnClient(mc -> PhoneData.get().settings.dark = false);
            }

            // ---- 1. A <-> B en ligne : « écrit… », texte et accusé de lecture en direct (P2P) ----
            if (a) {
                await(ctx, "B", "open1");
                ctx.runOnClient(mc -> app().openWith(B));
                ctx.waitFor(mc -> Chat.get().directUp(B), 600);
                check(true, "liaison directe A-B établie");
                ctx.getInput().typeChars("Salut Bruno ! En direct, sans le relais");
                mark("typing");
                await(ctx, "B", "sawTyping");
                shot(ctx, "01-saisie");
                ctx.getInput().pressKey(InputConstants.KEY_RETURN);
                ctx.waitFor(mc -> Chat.get().reads.containsKey(B), LONG);
                ctx.waitTicks(15);
                check(status(ctx, B, m -> mine(m)).startsWith("Lu"), "accusé de lecture reçu en direct : " + status(ctx, B, m -> mine(m)));
                shot(ctx, "02-lu");
                mark("read1");
            } else if (b) {
                ctx.runOnClient(mc -> app().openWith(A));
                ctx.waitTicks(10);
                mark("open1");
                await(ctx, "A", "typing");
                ctx.waitFor(mc -> !Online.get().typers(A).isEmpty(), LONG);
                ctx.waitTicks(12);
                shot(ctx, "01-ecrit");
                mark("sawTyping");
                ctx.waitFor(mc -> has(A, m -> m.body().startsWith("Salut Bruno")), LONG);
                ctx.waitTicks(25);
                check(ctx.computeOnClient(mc -> find(A, m -> m.body().startsWith("Salut Bruno")).mid() != 0 && Chat.get().rxDirect > 0),
                        "texte reçu en direct (pair-à-pair), pas par le relais");
                shot(ctx, "02-sms-recu");
            }

            // ---- 2. Photo en direct, réaction ----
            if (a) {
                ctx.runOnClient(mc -> PhoneOS.get().open("camera"));
                ctx.waitTicks(30);
                ctx.getInput().pressKey(InputConstants.KEY_SPACE);
                ctx.waitTicks(40);
                ctx.runOnClient(mc -> { app().openWith(B); Online.get().sendText(B, "Regarde ma base :"); });
                ctx.waitTicks(10);
                ctx.runOnClient(mc -> Online.get().sendPhoto(B, lastPhoto()));
                ctx.waitTicks(6);
                shot(ctx, "03-photo-envoi");
                ctx.waitFor(mc -> { Online.Msg m = find(B, x -> mine(x) && x.media() != 0); return m != null && Chat.get().status(m) == Chat.Status.DELIVERED; }, LONG);
                ctx.waitTicks(20);
                shot(ctx, "03-photo-envoyee");
                mark("photo");
                await(ctx, "B", "react");
                ctx.waitFor(mc -> has(B, m -> mine(m) && m.media() != 0 && Online.get().reactionsOf(m).containsKey(B)), LONG);
                ctx.waitTicks(25);
                shot(ctx, "04-reaction-recue");
                mark("react2seen");
            } else if (b) {
                await(ctx, "A", "photo");
                ctx.waitFor(mc -> has(A, m -> !mine(m) && m.media() != 0 && Media.image(m.media()) != null), LONG);
                ctx.waitTicks(25);
                check(ctx.computeOnClient(mc -> Chat.get().filesIn) >= 1, "photo reçue en direct (morceaux acquittés)");
                shot(ctx, "03-photo-recue");
                long id = ctx.computeOnClient(mc -> find(A, m -> m.media() != 0).media());
                ctx.waitFor(mc -> { Photos.invalidate(); return Photos.list(false).stream().anyMatch(f -> f.getName().equals("Messages_" + id + ".jpg")); }, 400);
                check(true, "photo rangée dans la galerie");
                ctx.runOnClient(mc -> Online.get().react(find(A, m -> m.media() != 0), "heart"));
                ctx.waitTicks(25);
                shot(ctx, "05-reaction");
                mark("react");
            }

            // ---- 3. File locale : B hors ligne, A envoie texte + photo, B revient ----
            if (b) {
                await(ctx, "A", "react2seen");
                ctx.runOnClient(mc -> PhoneNet.testOffline = true);
                ctx.waitFor(mc -> !PhoneNet.online(), 200);
                mark("offline3");
                await(ctx, "A", "queued3");
                ctx.runOnClient(mc -> PhoneNet.testOffline = false);
                ctx.waitFor(mc -> has(A, m -> m.body().startsWith("Tu es parti")), LONG);
                ctx.waitFor(mc -> Online.get().thread(A).stream().filter(x -> !mine(x) && x.media() != 0 && Media.image(x.media()) != null).count() >= 2, LONG);
                ctx.waitTicks(25);
                shot(ctx, "06-retour-file-locale");
                mark("back3");
            } else if (a) {
                await(ctx, "B", "offline3");
                ctx.waitTicks(120);
                ctx.runOnClient(mc -> { app().openWith(B); Online.get().sendText(B, "Tu es parti ? Je t'envoie quand même une photo"); });
                ctx.waitTicks(10);
                ctx.runOnClient(mc -> Online.get().sendPhoto(B, lastPhoto()));
                ctx.waitFor(mc -> { Online.Msg m = find(B, x -> mine(x) && x.media() != 0); return m != null && Chat.get().status(m) == Chat.Status.WAITING; }, 400);
                ctx.waitFor(mc -> { Online.Msg m = find(B, x -> mine(x) && x.body().startsWith("Tu es parti")); return m != null && Chat.get().status(m) == Chat.Status.SENT; }, 400);
                ctx.waitTicks(20);
                check(true, "B absent : texte « Envoyé » (copie chiffrée sur le relais), photo « En attente » (file locale)");
                shot(ctx, "05-en-attente");
                mark("queued3");
                await(ctx, "B", "back3");
                ctx.waitFor(mc -> { Online.Msg m = find(B, x -> mine(x) && x.media() != 0); return m != null && Chat.get().status(m) == Chat.Status.DELIVERED; }, LONG);
                ctx.waitTicks(10);
                check(true, "B de retour : photo de la file locale remise en direct");
                shot(ctx, "06-file-remise");
            }

            // ---- 4. Copie chiffrée : B hors ligne, A envoie puis part ; B revient pendant que A est absent ----
            if (b) {
                await(ctx, "A", "back3seen");
                int boxBefore = ctx.computeOnClient(mc -> Chat.get().rxBox);
                ctx.runOnClient(mc -> PhoneNet.testOffline = true);
                ctx.waitFor(mc -> !PhoneNet.online(), 200);
                mark("offline4");
                await(ctx, "A", "gone4");
                ctx.runOnClient(mc -> PhoneNet.testOffline = false);
                ctx.waitFor(mc -> has(A, m -> m.body().startsWith("Message pour plus tard")), LONG);
                check(ctx.computeOnClient(mc -> Chat.get().rxBox) > boxBefore, "texte reçu par la copie chiffrée du relais (A hors ligne)");
                ctx.runOnClient(mc -> app().openWith(A));
                ctx.waitTicks(25);
                shot(ctx, "07-copie-relais");
                mark("got4");
            } else if (a) {
                mark("back3seen");
                await(ctx, "B", "offline4");
                ctx.waitTicks(30);
                ctx.runOnClient(mc -> Online.get().sendText(B, "Message pour plus tard (chiffré, le relais ne peut pas le lire)"));
                ctx.waitFor(mc -> { Online.Msg m = find(B, x -> x.body().startsWith("Message pour plus tard")); return m != null && Chat.get().status(m) == Chat.Status.SENT; }, 600);
                check(true, "copie chiffrée confirmée par le relais (box_ok)");
                ctx.runOnClient(mc -> PhoneNet.testOffline = true);
                ctx.waitFor(mc -> !PhoneNet.online(), 200);
                mark("gone4");
                await(ctx, "B", "got4");
                ctx.runOnClient(mc -> PhoneNet.testOffline = false);
                ctx.waitFor(mc -> { Online.Msg m = find(B, x -> x.body().startsWith("Message pour plus tard")); return m != null && Chat.get().status(m) == Chat.Status.DELIVERED; }, LONG);
                ctx.waitTicks(20);
                check(true, "au retour d'Alice : « Distribué » (accusé gardé par le relais, sans le texte)");
                shot(ctx, "08-distribue-au-retour");
                mark("done4");
            }
            await(ctx, "A", "done4");

            // ---- 5. Groupe à trois : photo du groupe, textes, photo, réaction, retrait / ajout ----
            Path gfile = Path.of(sync, "group.txt");
            if (trio) {
                if (a) {
                    ctx.runOnClient(mc -> Online.get().createGroup(List.of(B, C), "Les copains", key -> {
                        Online.get().renameGroup(key, "Les copains");
                        app().openWith(key);
                    }));
                    ctx.waitFor(mc -> Online.get().lastMadeGroup != null, 400);
                    String gkey = "g:" + ctx.computeOnClient(mc -> Online.get().lastMadeGroup);
                    try { Files.writeString(gfile, gkey); } catch (Exception e) { throw new RuntimeException(e); }
                    ctx.waitFor(mc -> Chat.get().capable(gkey), 400);
                    ctx.runOnClient(mc -> Online.get().setGroupPhoto(gkey, lastPhoto()));
                    ctx.waitTicks(10);
                    ctx.runOnClient(mc -> Online.get().sendText(gkey, "Bienvenue dans le groupe !"));
                    await(ctx, "B", "gphoto");
                    await(ctx, "C", "greact");
                    ctx.waitFor(mc -> has(gkey, m -> m.body().startsWith("Merci Alice")) && has(gkey, m -> !mine(m) && m.media() != 0 && Media.image(m.media()) != null), LONG);
                    ctx.waitFor(mc -> has(gkey, m -> mine(m) && Online.get().reactionsOf(m).containsKey(C)), LONG);
                    ctx.waitTicks(25);
                    shot(ctx, "09-groupe");
                    // Retrait puis ajout de Chloé.
                    ctx.runOnClient(mc -> Online.get().removeFromGroup(gkey, C));
                    ctx.waitFor(mc -> !Online.get().group(gkey).members().contains(C), 400);
                    await(ctx, "C", "kicked");
                    ctx.runOnClient(mc -> Online.get().addToGroup(gkey, List.of(C)));
                    ctx.waitFor(mc -> Online.get().group(gkey).members().contains(C), 400);
                    ctx.runOnClient(mc -> { app().openWith(gkey); app().testInfo(); });
                    ctx.waitTicks(30);
                    shot(ctx, "10-groupe-infos");
                    mark("gdone");
                } else {
                    String gkey = read(ctx, gfile);
                    ctx.waitFor(mc -> has(gkey, m -> m.body().startsWith("Bienvenue")), LONG);
                    ctx.waitFor(mc -> Chat.GroupPhotos.get(gkey.substring(2)) != null, LONG);
                    check(true, "photo du groupe reçue en direct");
                    ctx.runOnClient(mc -> app().openWith(gkey));
                    ctx.waitTicks(10);
                    if (b) {
                        ctx.getInput().typeChars("Merci Alice ! Trop bien ce groupe");
                        ctx.getInput().pressKey(InputConstants.KEY_RETURN);
                        ctx.waitTicks(10);
                        ctx.runOnClient(mc -> Online.get().sendPhoto(gkey, lastPhoto()));
                        ctx.waitFor(mc -> { Online.Msg m = find(gkey, x -> mine(x) && x.media() != 0); return m != null && Chat.get().status(m) == Chat.Status.DELIVERED; }, LONG);
                        ctx.waitTicks(20);
                        shot(ctx, "09-groupe");
                        mark("gphoto");
                    } else {
                        ctx.waitFor(mc -> has(gkey, m -> m.media() != 0 && Media.image(m.media()) != null), LONG);
                        ctx.runOnClient(mc -> Online.get().react(find(gkey, m -> m.body().startsWith("Bienvenue")), "haha"));
                        ctx.waitTicks(25);
                        shot(ctx, "09-groupe");
                        mark("greact");
                        ctx.waitFor(mc -> Online.get().group(gkey) == null, LONG);
                        check(true, "retirée du groupe par Alice");
                        mark("kicked");
                        ctx.waitFor(mc -> Online.get().group(gkey) != null, LONG);
                        check(true, "ajoutée de nouveau au groupe");
                        ctx.waitTicks(10);
                        ctx.runOnClient(mc -> app().openWith(gkey));
                        ctx.waitTicks(25);
                        shot(ctx, "10-groupe-retour");
                    }
                }
                await(ctx, "A", "gdone");
            }

            // ---- 6. B écrit à un non-ami (l'ancien client) : refusé par le relais, bulle en échec + « Ajouter en ami » ----
            if (b) {
                ctx.runOnClient(mc -> { app().openWith(old); Online.get().sendText(old, "Salut, on joue ensemble ?"); });
                ctx.waitFor(mc -> has(old, m -> Online.get().isFailed(m)), 400);
                ctx.waitTicks(30);
                check(true, "message à un non-ami refusé par le relais : bulle en échec");
                shot(ctx, "11-non-ami");
            }

            // ---- 7. A et l'ancien client : chemin du relais, il reçoit toujours (texte et photo en « [Photo] ») ----
            if (a) {
                ctx.runOnClient(mc -> { app().openWith(old); Online.get().sendText(old, "Coucou le vieux mod !"); });
                ctx.waitFor(mc -> has(old, m -> !mine(m) && m.body().contains("Coucou le vieux mod")), LONG);
                ctx.runOnClient(mc -> Online.get().sendPhoto(old, lastPhoto()));
                ctx.waitFor(mc -> has(old, m -> !mine(m) && m.body().contains("[Photo]")), LONG);
                ctx.waitTicks(25);
                check(true, "l'ancien client reçoit texte et photo (« [Photo] ») et répond");
                shot(ctx, "11-ancien-client");
            }

            // ---- 8. B : mode sombre avec de vraies conversations ----
            if (b) {
                ctx.runOnClient(mc -> { PhoneOS.get().clearNotices(); PhoneData.get().settings.dark = true; PhoneOS.get().home(); PhoneOS.get().open("messages"); app().back(); });
                ctx.waitTicks(25);
                shot(ctx, "12-sombre-liste");
                ctx.runOnClient(mc -> app().openWith(A));
                ctx.waitTicks(25);
                shot(ctx, "13-sombre-conversation");
                ctx.runOnClient(mc -> PhoneOS.get().home());
                ctx.waitTicks(25);
                shot(ctx, "14-sombre-accueil");
                ctx.runOnClient(mc -> PhoneData.get().settings.dark = false);
            }
            log(role + " stats : direct " + Chat.get().rxDirect + ", copie relais " + Chat.get().rxBox + ", tunnel " + Chat.get().rxTunnel
                    + ", photos reçues " + Chat.get().filesIn + ", envoyées " + Chat.get().filesOut + ", en file " + Chat.get().queuedTotal());
            mark("done");
            await(ctx, "A", "done"); await(ctx, "B", "done");
            if (trio) await(ctx, "C", "done");
            ctx.waitTicks(20);
            System.out.println("[mcphone-duo] " + role + " OK");
        }
    }
}
