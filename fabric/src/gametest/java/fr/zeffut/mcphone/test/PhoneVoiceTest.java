package fr.zeffut.mcphone.test;

import com.mojang.blaze3d.platform.InputConstants;
import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.apps.MessagesApp;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.net.Chat;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.net.VoiceNotes;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import fr.zeffut.mcphone.client.ui.Ui;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Messages vocaux avec de VRAIS clients (Alice = A, Bruno = B, Chloé = C), chacun dans son jeu, sur le relais local.
 * Chaque client a un faux micro à une fréquence différente (A 440 Hz, B 660 Hz, C 550 Hz) : le destinataire décode le
 * fichier reçu et vérifie que c'est bien la voix de l'expéditeur.
 * <ol>
 *   <li>A maintient le micro à la souris (vrai geste) et lâche : B reçoit en direct, écoute, A voit « Écouté ».</li>
 *   <li>A glisse à gauche : annulé, rien n'est envoyé. A glisse vers le haut : verrouillé, puis « Envoyer ».</li>
 *   <li>B hors ligne : le vocal de A attend dans la file locale, part au retour de B.</li>
 *   <li>Groupe à trois : C envoie un vocal, A et B le reçoivent.</li>
 * </ol>
 * Lancer : tools/run-voice-test.sh
 */
public class PhoneVoiceTest implements FabricClientGameTest {
    private static final int LONG = 2400;
    /** Bouton micro de la barre de saisie (points du téléphone). */
    private static final double MIC_X = Ui.W - 27, MIC_Y = Ui.H - 34;
    private String role, sync;

    private void shot(ClientGameTestContext ctx, String name) { PhoneUxTest.shot(ctx, "v-" + role + "-" + name); }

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

    private static Online.Msg find(String key, Predicate<Online.Msg> f) {
        List<Online.Msg> t = Online.get().thread(key);
        for (int i = t.size() - 1; i >= 0; i--) if (f.test(t.get(i))) return t.get(i);
        return null;
    }

    private static long count(String key, Predicate<Online.Msg> f) { return Online.get().thread(key).stream().filter(f).count(); }

    private static boolean mine(Online.Msg m) { return Online.get().mine(m); }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        log("ok - " + what);
    }

    /** Énergie à une fréquence (Goertzel), normalisée. */
    private static double tone(short[] pcm, double freq) {
        double w = 2 * Math.PI * freq / 48000, c = 2 * Math.cos(w), s1 = 0, s2 = 0;
        for (short x : pcm) { double s = x + c * s1 - s2; s2 = s1; s1 = s; }
        return Math.sqrt(s1 * s1 + s2 * s2 - c * s1 * s2) / Math.max(1, pcm.length);
    }

    /** Vérifie la voix d'un message vocal reçu : durée, et fréquence du faux micro de l'expéditeur. */
    private static void verifyVoice(ClientGameTestContext ctx, String key, Predicate<Online.Msg> f, double freq, double minSec, String what) {
        ctx.waitFor(mc -> { Online.Msg m = find(key, f); return m != null && VoiceNotes.available(m.mid()); }, LONG);
        ctx.waitTicks(10);
        double[] r = ctx.computeOnClient(mc -> {
            Online.Msg m = find(key, f);
            try {
                short[] pcm = VoiceNotes.decodeAll(m.mid());
                double want = tone(pcm, freq), best = 0;
                for (double other : new double[]{440, 550, 660}) if (other != freq) best = Math.max(best, tone(pcm, other));
                return new double[]{pcm.length / 48000.0, want, best, VoiceNotes.duration(m) / 1000.0};
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        log(String.format("%s : %.2f s décodées (annoncé %.2f s), %d Hz = %.1f, autres = %.1f", what, r[0], r[3], (int) freq, r[1], r[2]));
        check(r[0] >= minSec && Math.abs(r[0] - r[3]) < 0.5, what + " : durée " + String.format("%.2f", r[0]) + " s");
        check(r[1] > r[2] * 4 && r[1] > 20, what + " : c'est bien la voix de l'expéditeur (" + (int) freq + " Hz)");
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        role = System.getenv("MCPHONE_ROLE");
        sync = System.getenv("MCPHONE_SYNC");
        if (!"voice".equals(System.getenv("MCPHONE_ONLY")) || role == null || sync == null) return;
        boolean a = role.equals("A"), b = role.equals("B"), c = role.equals("C");
        boolean trio = Files.exists(Path.of(sync, "trio"));
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(80);
            world.getServer().runCommand("time set " + (a ? 6000 : b ? 12500 : 1000));
            world.getServer().runCommand("weather clear");
            world.getServer().runCommand(a ? "fill 2 -60 -6 4 -55 -4 minecraft:bricks" : b ? "fill -3 -60 -5 -1 -57 -3 minecraft:oak_planks" : "fill -2 -60 -7 2 -58 -6 minecraft:cherry_leaves");
            ctx.getInput().lookAt(180f, 8f);
            ctx.waitFor(mc -> PhoneNet.online() && Online.get().synced, LONG);
            String me = ctx.computeOnClient(mc -> Online.get().me.number());
            try { Files.writeString(Path.of(sync, role + ".number"), me); } catch (Exception e) { throw new RuntimeException(e); }
            String A = read(ctx, Path.of(sync, "A.number")), B = read(ctx, Path.of(sync, "B.number"));
            String C = trio ? read(ctx, Path.of(sync, "C.number")) : null;
            for (String[] f : new String[][]{{A, "Alice"}, {B, "Bruno"}, {C, "Chloé"}}) {
                if (f[0] != null && !f[0].equals(me)) PhoneNet.send(Map.of("t", "contact_set", "number", f[0], "name", f[1]));
            }
            String[] peers = a ? new String[]{B, C} : b ? new String[]{A, C} : new String[]{A, B};
            ctx.waitFor(mc -> { Online o = Online.get(); for (String p : peers) if (p != null && (!o.isFriendNumber(p) || !o.pks.containsKey(p))) return false; return true; }, LONG);
            log(role + " : amis et clés publiques reçus");

            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(15);
            ctx.runOnClient(mc -> { PhoneOS.get().clearNotices(); PhoneOS.get().open("messages"); });
            ctx.waitTicks(10);
            mark("ready");
            await(ctx, "A", "ready"); await(ctx, "B", "ready");
            if (trio) await(ctx, "C", "ready");

            // ---- 1. A maintient le micro (vraie souris), B reçoit en direct et écoute ; A voit « Écouté » ----
            if (a) {
                await(ctx, "B", "open1");
                ctx.runOnClient(mc -> app().openWith(B));
                ctx.waitFor(mc -> Chat.get().directUp(B), 600);
                ctx.waitTicks(10);
                PhoneUxTest.drag(ctx, MIC_X, MIC_Y, MIC_X - 4, MIC_Y - 2, 2, 50, false);
                shot(ctx, "01-enregistrement");
                ctx.waitTicks(20);
                PhoneUxTest.cursor(ctx, MIC_X - 50, MIC_Y - 4); // glisse un peu vers « annuler », sans aller au bout
                ctx.waitTicks(6);
                shot(ctx, "02-glisser-pour-annuler");
                PhoneUxTest.cursor(ctx, MIC_X - 6, MIC_Y);
                ctx.waitTicks(6);
                ctx.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
                ctx.waitTicks(3);
                shot(ctx, "03-envoi");
                ctx.waitFor(mc -> { Online.Msg m = find(B, x -> mine(x) && VoiceNotes.is(x)); return m != null && Chat.get().status(m) == Chat.Status.DELIVERED; }, LONG);
                ctx.waitTicks(15);
                check(true, "message vocal enregistré au micro (geste réel) et remis en direct");
                shot(ctx, "04-distribue");
                mark("sent1");
                await(ctx, "B", "heard1");
                ctx.waitFor(mc -> Chat.get().heardBy(find(B, x -> mine(x) && VoiceNotes.is(x)).mid()), LONG);
                ctx.waitTicks(10);
                String st = ctx.computeOnClient(mc -> Online.get().statusText(B, find(B, x -> mine(x) && VoiceNotes.is(x))));
                check(st.equals("Écouté") || st.equals("Played"), "accusé « Écouté » reçu : " + st);
                shot(ctx, "05-ecoute");
            } else if (b) {
                ctx.runOnClient(mc -> app().openWith(A));
                ctx.waitTicks(10);
                mark("open1");
                await(ctx, "A", "sent1");
                verifyVoice(ctx, A, x -> !mine(x) && VoiceNotes.is(x), 440, 2.5, "vocal de A reçu en direct");
                check(ctx.computeOnClient(mc -> Chat.get().unheard(find(A, x -> !mine(x) && VoiceNotes.is(x)))), "pastille « pas encore écouté »");
                shot(ctx, "01-recu");
                // Toucher le bouton lecture de la bulle (vraie souris).
                java.awt.geom.Rectangle2D r = ctx.computeOnClient(mc -> app().bubbleRect(0));
                PhoneUxTest.tap(ctx, r.getX() + 20, r.getCenterY());
                ctx.waitFor(mc -> VoiceNotes.player().any(), 200);
                ctx.waitTicks(30);
                shot(ctx, "02-lecture");
                double pos = ctx.computeOnClient(mc -> VoiceNotes.player().position(find(A, x -> !mine(x) && VoiceNotes.is(x)).mid()));
                check(pos > 0.5, "lecture en cours (" + String.format("%.2f", pos) + " s)");
                ctx.waitFor(mc -> !VoiceNotes.player().any(), 400);
                check(ctx.computeOnClient(mc -> !Chat.get().unheard(find(A, x -> !mine(x) && VoiceNotes.is(x)))), "marqué écouté après la lecture");
                ctx.waitTicks(10);
                shot(ctx, "03-ecoute");
                mark("heard1");
            }

            // ---- 2. A : glisser pour annuler, puis verrouiller et envoyer ----
            if (a) {
                long before = ctx.computeOnClient(mc -> count(B, x -> mine(x) && VoiceNotes.is(x)));
                PhoneUxTest.drag(ctx, MIC_X, MIC_Y, MIC_X - 130, MIC_Y, 10, 4, false);
                ctx.waitTicks(4);
                shot(ctx, "06-annule");
                ctx.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
                ctx.waitTicks(40);
                check(ctx.computeOnClient(mc -> count(B, x -> mine(x) && VoiceNotes.is(x))) == before, "glisser à gauche annule : rien n'est envoyé");
                PhoneUxTest.drag(ctx, MIC_X, MIC_Y, MIC_X, MIC_Y - 100, 10, 2, true);
                ctx.waitTicks(50);
                shot(ctx, "07-verrouille");
                check(ctx.computeOnClient(mc -> count(B, x -> mine(x) && VoiceNotes.is(x))) == before, "verrouillé : lâcher n'envoie pas, l'enregistrement continue");
                PhoneUxTest.tap(ctx, Ui.W - 26, Ui.H - 34);
                ctx.waitFor(mc -> count(B, x -> mine(x) && VoiceNotes.is(x)) == before + 1, 100);
                ctx.waitFor(mc -> { Online.Msg m = find(B, x -> mine(x) && VoiceNotes.is(x)); return Chat.get().status(m) == Chat.Status.DELIVERED; }, LONG);
                check(true, "verrouillé puis « Envoyer » : message vocal remis");
                mark("locked2");
            } else if (b) {
                await(ctx, "A", "locked2");
                ctx.waitFor(mc -> count(A, x -> !mine(x) && VoiceNotes.is(x)) == 2, LONG);
                verifyVoice(ctx, A, x -> !mine(x) && VoiceNotes.is(x), 440, 2.0, "vocal verrouillé de A reçu");
                ctx.waitTicks(10);
                shot(ctx, "04-deux-vocaux");
            }

            // ---- 3. File locale : B hors ligne, A envoie un vocal, B revient ----
            if (b) {
                ctx.runOnClient(mc -> PhoneNet.testOffline = true);
                ctx.waitFor(mc -> !PhoneNet.online(), 200);
                mark("offline3");
                await(ctx, "A", "queued3");
                ctx.runOnClient(mc -> PhoneNet.testOffline = false);
                ctx.waitFor(mc -> count(A, x -> !mine(x) && VoiceNotes.is(x)) == 3, LONG);
                verifyVoice(ctx, A, x -> !mine(x) && VoiceNotes.is(x), 440, 1.5, "vocal de la file locale reçu au retour");
                ctx.waitTicks(15);
                shot(ctx, "05-retour-file-locale");
                mark("back3");
            } else if (a) {
                await(ctx, "B", "offline3");
                ctx.waitTicks(80);
                ctx.runOnClient(mc -> app().openWith(B));
                PhoneUxTest.drag(ctx, MIC_X, MIC_Y, MIC_X - 3, MIC_Y, 2, 45, true);
                ctx.waitFor(mc -> { Online.Msg m = find(B, x -> mine(x) && VoiceNotes.is(x)); return m != null && Chat.get().status(m) == Chat.Status.WAITING; }, 400);
                ctx.waitTicks(15);
                check(true, "B absent : vocal « En attente » dans la file locale (pas sur le relais)");
                shot(ctx, "08-en-attente");
                mark("queued3");
                await(ctx, "B", "back3");
                ctx.waitFor(mc -> { Online.Msg m = find(B, x -> mine(x) && VoiceNotes.is(x)); return Chat.get().status(m) == Chat.Status.DELIVERED; }, LONG);
                check(true, "B de retour : vocal remis en direct");
                ctx.waitTicks(10);
                shot(ctx, "09-file-remise");
            }

            // ---- 4. Groupe à trois : C envoie un vocal, A et B le reçoivent ----
            if (trio) {
                Path gfile = Path.of(sync, "group.txt");
                if (a) {
                    await(ctx, "B", "back3");
                    ctx.runOnClient(mc -> Online.get().createGroup(List.of(B, C), "Les copains", key -> Online.get().renameGroup(key, "Les copains")));
                    ctx.waitFor(mc -> Online.get().lastMadeGroup != null, 400);
                    String gkey = "g:" + ctx.computeOnClient(mc -> Online.get().lastMadeGroup);
                    try { Files.writeString(gfile, gkey); } catch (Exception e) { throw new RuntimeException(e); }
                    ctx.waitFor(mc -> Chat.get().capable(gkey), 400);
                    ctx.runOnClient(mc -> { Online.get().sendText(gkey, "Envoyez-moi un vocal !"); app().openWith(gkey); });
                }
                String gkey = read(ctx, gfile);
                if (c) {
                    ctx.waitFor(mc -> Online.get().group(gkey) != null && Chat.get().capable(gkey), LONG);
                    ctx.runOnClient(mc -> app().openWith(gkey));
                    ctx.waitTicks(20);
                    PhoneUxTest.drag(ctx, MIC_X, MIC_Y, MIC_X - 3, MIC_Y - 3, 2, 60, true);
                    ctx.waitFor(mc -> { Online.Msg m = find(gkey, x -> mine(x) && VoiceNotes.is(x)); return m != null && Chat.get().status(m) == Chat.Status.DELIVERED; }, LONG);
                    check(true, "vocal de groupe remis à A et B");
                    ctx.waitTicks(10);
                    shot(ctx, "10-groupe-envoye");
                } else {
                    ctx.runOnClient(mc -> app().openWith(gkey));
                    verifyVoice(ctx, gkey, x -> !mine(x) && VoiceNotes.is(x), 550, 2.5, "vocal de C reçu dans le groupe");
                    ctx.waitTicks(15);
                    shot(ctx, "10-groupe-recu");
                }
            }

            // ---- 5. B : mode sombre ----
            if (b) {
                ctx.runOnClient(mc -> { PhoneData.get().settings.dark = true; app().openWith(A); });
                ctx.waitTicks(25);
                shot(ctx, "11-sombre-conversation");
                ctx.runOnClient(mc -> app().back());
                ctx.waitTicks(25);
                shot(ctx, "12-sombre-liste");
                ctx.runOnClient(mc -> PhoneData.get().settings.dark = false);
            }
            log(role + " stats : direct " + Chat.get().rxDirect + ", fichiers reçus " + Chat.get().filesIn + ", envoyés " + Chat.get().filesOut + ", en file " + Chat.get().queuedTotal());
            mark("done");
            await(ctx, "A", "done"); await(ctx, "B", "done");
            if (trio) await(ctx, "C", "done");
            ctx.waitTicks(20);
            System.out.println("[mcphone-duo] " + role + " OK");
        }
    }
}
