package fr.zeffut.mcphone.test;

import com.google.gson.JsonObject;
import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.apps.MessagesApp;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.data.Photos;
import fr.zeffut.mcphone.client.net.Media;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import com.mojang.blaze3d.platform.InputConstants;

import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Deux vrais clients (Alice = A, Bruno = B) sur le relais local, chacun dans son propre jeu : SMS, « écrit… »,
 * accusé de lecture, photo (reçue, dans la galerie), réaction, groupe, téléchargement manuel, ancien client
 * (photo reçue en texte), message en attente d'acceptation, mode sombre avec de vraies données.
 * Les deux jeux se synchronisent par des fichiers dans MCPHONE_SYNC. Lancer : tools/run-two-clients-test.sh
 */
public class PhoneDuoTest implements FabricClientGameTest {
    private static final int LONG = 2400;
    private String role, sync;

    private void shot(ClientGameTestContext ctx, String name) { PhoneUxTest.shot(ctx, role + "-" + name); }

    private void mark(String step) {
        try { Files.writeString(Path.of(sync, role + "-" + step), "ok"); } catch (Exception e) { throw new RuntimeException(e); }
        System.out.println("[mcphone-duo] " + role + " -> " + step);
    }

    private void await(ClientGameTestContext ctx, String step) {
        String other = role.equals("A") ? "B" : "A";
        Path p = Path.of(sync, other + "-" + step);
        ctx.waitFor(mc -> Files.exists(p), LONG);
    }

    private static String read(ClientGameTestContext ctx, Path p) {
        ctx.waitFor(mc -> Files.exists(p), LONG);
        try { return Files.readString(p).trim(); } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static MessagesApp app() { return PhoneOS.get().app("messages"); }

    private static boolean has(String key, java.util.function.Predicate<Online.Msg> f) {
        return Online.get().thread(key).stream().anyMatch(f);
    }

    private static Online.Msg find(String key, java.util.function.Predicate<Online.Msg> f) {
        List<Online.Msg> t = Online.get().thread(key);
        for (int i = t.size() - 1; i >= 0; i--) if (f.test(t.get(i))) return t.get(i);
        return null;
    }

    private static BufferedImage lastPhoto() {
        Photos.invalidate();
        List<File> l = Photos.list(false);
        try { if (!l.isEmpty()) return javax.imageio.ImageIO.read(l.get(0)); } catch (Exception ignored) { }
        return new BufferedImage(300, 400, BufferedImage.TYPE_INT_RGB);
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        role = System.getenv("MCPHONE_ROLE");
        sync = System.getenv("MCPHONE_SYNC");
        if (role == null || sync == null || System.getenv("MCPHONE_RELAY") == null) return;
        boolean a = role.equals("A");
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(80);
            world.getServer().runCommand("time set " + (a ? 6000 : 12500));
            world.getServer().runCommand("weather clear");
            world.getServer().runCommand(a ? "fill 2 -60 -6 4 -55 -4 minecraft:bricks" : "fill -3 -60 -5 -1 -57 -3 minecraft:oak_planks");
            world.getServer().runCommand("summon minecraft:" + (a ? "villager" : "cow") + " 0.5 -60 -3 {NoAI:1b}");
            ctx.getInput().lookAt(180f, 8f);
            ctx.waitFor(mc -> PhoneNet.online() && Online.get().synced, LONG);
            String mine = ctx.computeOnClient(mc -> Online.get().me.number());
            try { Files.writeString(Path.of(sync, role + ".number"), mine); } catch (Exception e) { throw new RuntimeException(e); }
            String peer = read(ctx, Path.of(sync, (a ? "B" : "A") + ".number"));
            String old = read(ctx, Path.of(sync, "old-number.txt"));
            System.out.println("[mcphone-duo] " + role + " : moi " + mine + ", l'autre " + peer + ", ancien client " + old);
            PhoneNet.send(Map.of("t", "contact_set", "number", peer, "name", a ? "Bruno" : "Alice"));
            if (a) PhoneNet.send(Map.of("t", "contact_set", "number", old, "name", "Vieux mod"));
            ctx.waitFor(mc -> Online.get().isContact(peer), 200);

            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(15);
            mark("ready");
            await(ctx, "ready");

            // ---- 1. « écrit… », SMS, accusé de lecture ----
            if (a) {
                await(ctx, "open1");
                ctx.runOnClient(mc -> app().openWith(peer));
                ctx.waitTicks(10);
                ctx.getInput().typeChars("Salut Bruno ! Tu es là ?");
                mark("typing");
                await(ctx, "sawTyping");
                shot(ctx, "01-saisie");
                ctx.getInput().pressKey(InputConstants.KEY_RETURN);
                ctx.waitFor(mc -> Online.get().reads.containsKey(peer), LONG);
                ctx.waitTicks(15);
                shot(ctx, "02-lu");
                mark("read1");
            } else {
                ctx.runOnClient(mc -> app().openWith(peer));
                ctx.waitTicks(10);
                mark("open1");
                await(ctx, "typing");
                ctx.waitFor(mc -> !Online.get().typers(peer).isEmpty(), LONG);
                ctx.waitTicks(12);
                shot(ctx, "01-ecrit");
                mark("sawTyping");
                ctx.waitFor(mc -> has(peer, m -> m.body().startsWith("Salut Bruno")), LONG);
                ctx.waitTicks(25);
                shot(ctx, "02-sms-recu");
            }

            // ---- 2. Photo : prise avec l'appareil photo, envoyée, reçue, rangée dans la galerie ; réaction ----
            if (a) {
                ctx.runOnClient(mc -> PhoneOS.get().open("camera"));
                ctx.waitTicks(30);
                ctx.getInput().pressKey(InputConstants.KEY_SPACE);
                ctx.waitTicks(40);
                ctx.runOnClient(mc -> { app().openWith(peer); Online.get().sendText(peer, "Regarde ma base :"); });
                ctx.waitTicks(10);
                ctx.runOnClient(mc -> Online.get().sendPhoto(peer, lastPhoto()));
                ctx.waitFor(mc -> has(peer, m -> Online.get().mine(m) && m.media() > 0 && !m.pending()), LONG);
                ctx.waitTicks(20);
                shot(ctx, "03-photo-envoyee");
                mark("photo");
                await(ctx, "react");
                ctx.waitFor(mc -> has(peer, m -> Online.get().mine(m) && m.media() > 0 && Online.get().reactionsOf(m).containsKey(peer)), LONG);
                ctx.waitTicks(25);
                shot(ctx, "04-reaction-recue");
            } else {
                await(ctx, "photo");
                ctx.waitFor(mc -> has(peer, m -> !Online.get().mine(m) && m.media() > 0 && Media.image(m.media()) != null), LONG);
                ctx.waitTicks(25);
                shot(ctx, "03-photo-recue");
                long id = ctx.computeOnClient(mc -> find(peer, m -> m.media() > 0).media());
                ctx.waitFor(mc -> { Photos.invalidate(); return Photos.list(false).stream().anyMatch(f -> f.getName().equals("Messages_" + id + ".jpg")); }, 400);
                ctx.runOnClient(mc -> { Photos.invalidate(); PhoneOS.get().open("gallery"); });
                ctx.waitTicks(30);
                shot(ctx, "04-galerie");
                ctx.runOnClient(mc -> app().openWith(peer));
                ctx.waitTicks(15);
                ctx.runOnClient(mc -> Online.get().react(find(peer, m -> m.media() > 0), "heart"));
                ctx.waitTicks(25);
                shot(ctx, "05-reaction");
                mark("react");
            }

            // ---- 3. Téléchargement manuel (Réglages > Stockage) ----
            if (a) {
                await(ctx, "manual");
                ctx.runOnClient(mc -> Online.get().sendPhoto(peer, lastPhoto()));
                ctx.waitFor(mc -> Online.get().thread(peer).stream().filter(m -> Online.get().mine(m) && m.media() > 0 && !m.pending()).count() >= 2, LONG);
                mark("photo2");
            } else {
                ctx.runOnClient(mc -> PhoneData.get().settings.autoDownload = false);
                mark("manual");
                await(ctx, "photo2");
                ctx.waitFor(mc -> Online.get().thread(peer).stream().filter(m -> !Online.get().mine(m) && m.media() > 0).count() >= 2, LONG);
                long id2 = ctx.computeOnClient(mc -> find(peer, m -> m.media() > 0).media());
                ctx.waitFor(mc -> Media.needsTap(id2), 200);
                ctx.waitTicks(20);
                shot(ctx, "06-toucher-pour-telecharger");
                Rectangle2D r = ctx.computeOnClient(mc -> app().bubbleRect(0));
                if (r != null) PhoneUxTest.tap(ctx, r.getCenterX(), r.getCenterY());
                ctx.waitFor(mc -> Media.image(id2) != null, 400);
                ctx.waitTicks(25);
                shot(ctx, "07-telechargee");
                ctx.runOnClient(mc -> PhoneData.get().settings.autoDownload = true);
            }

            // ---- 4. Groupe (avec l'ancien client) ----
            Path gfile = Path.of(sync, "group.txt");
            if (a) {
                ctx.runOnClient(mc -> Online.get().createGroup(List.of(peer, old), "Les copains", key -> {
                    app().openWith(key);
                    Online.get().sendText(key, "Bienvenue dans le groupe !");
                }));
                ctx.waitFor(mc -> Online.get().lastMadeGroup != null, 400);
                String gkey = "g:" + ctx.computeOnClient(mc -> Online.get().lastMadeGroup);
                try { Files.writeString(gfile, gkey); } catch (Exception e) { throw new RuntimeException(e); }
                await(ctx, "gsent");
                ctx.waitFor(mc -> has(gkey, m -> m.body().startsWith("Merci Alice")), LONG);
                ctx.waitTicks(25);
                shot(ctx, "05-groupe");
            } else {
                String gkey = read(ctx, gfile);
                ctx.waitFor(mc -> has(gkey, m -> m.body().startsWith("Bienvenue")), LONG);
                ctx.runOnClient(mc -> app().openWith(gkey));
                ctx.waitTicks(10);
                ctx.getInput().typeChars("Merci Alice ! Trop bien ce groupe");
                ctx.getInput().pressKey(InputConstants.KEY_RETURN);
                ctx.waitFor(mc -> has(gkey, m -> Online.get().mine(m) && !m.pending()), LONG);
                ctx.waitTicks(20);
                shot(ctx, "08-groupe");
                mark("gsent");
            }

            // ---- 5. A : ancien client (photo reçue en texte) et message en attente d'acceptation ----
            if (a) {
                ctx.runOnClient(mc -> { app().openWith(old); Online.get().sendPhoto(old, lastPhoto()); });
                ctx.waitFor(mc -> has(old, m -> !Online.get().mine(m) && m.body().contains("[Photo]")), LONG);
                ctx.waitTicks(25);
                shot(ctx, "06-ancien-client");
                // Relais « amis » : réponse held:true à un SMS vers quelqu'un qui n'est pas (encore) ami.
                String stranger = "0612345678";
                ctx.runOnClient(mc -> {
                    app().openWith(stranger);
                    Online.get().sendText(stranger, "Salut ! On joue ensemble ce soir ?");
                    Online on = Online.get();
                    long local = on.pending.get(on.pending.size() - 1).local();
                    JsonObject e = new JsonObject();
                    e.addProperty("t", "error");
                    e.addProperty("ref", "sms");
                    e.addProperty("held", true);
                    e.addProperty("msg", "En attente d'acceptation");
                    e.addProperty("local", local);
                    try {
                        var h = Online.class.getDeclaredMethod("handle", String.class, JsonObject.class);
                        h.setAccessible(true);
                        h.invoke(on, "error", e);
                    } catch (Exception ex) { throw new RuntimeException(ex); }
                });
                ctx.waitTicks(100);
                shot(ctx, "07-attente-acceptation");
                if (!ctx.computeOnClient(mc -> Online.get().thread(stranger).stream().anyMatch(m -> Online.get().isHeld(m))))
                    throw new AssertionError("Le message retenu a disparu");
                mark("done5");
            }

            // ---- 6. B : mode sombre avec de vraies conversations, bannière ----
            if (!a) {
                ctx.runOnClient(mc -> { PhoneData.get().settings.dark = true; PhoneOS.get().home(); PhoneOS.get().open("messages"); app().back(); });
                ctx.waitTicks(25);
                shot(ctx, "09-sombre-liste");
                ctx.runOnClient(mc -> app().openWith(peer));
                ctx.waitTicks(25);
                shot(ctx, "10-sombre-conversation");
                ctx.runOnClient(mc -> PhoneOS.get().open("contacts"));
                ctx.waitTicks(20);
                shot(ctx, "11-sombre-contacts");
                mark("dark");
                ctx.waitFor(mc -> has(peer, m -> m.body().startsWith("Tu viens")), LONG);
                ctx.waitTicks(10);
                shot(ctx, "12-sombre-banniere");
                ctx.runOnClient(mc -> PhoneOS.get().open("bank"));
                ctx.waitTicks(20);
                shot(ctx, "13-sombre-banque");
                ctx.runOnClient(mc -> PhoneOS.get().open("social"));
                ctx.waitTicks(20);
                shot(ctx, "14-sombre-social");
                ctx.runOnClient(mc -> PhoneData.get().settings.dark = false);
            } else {
                await(ctx, "dark");
                ctx.runOnClient(mc -> Online.get().sendText(peer, "Tu viens au village ce soir ?"));
                ctx.waitTicks(20);
            }
            mark("done");
            await(ctx, "done");
            ctx.waitTicks(20);
            System.out.println("[mcphone-duo] " + role + " OK");
        }
    }
}
