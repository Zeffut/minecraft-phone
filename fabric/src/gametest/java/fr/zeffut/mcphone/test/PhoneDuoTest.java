package fr.zeffut.mcphone.test;

import fr.zeffut.mcphone.client.PhoneState;
import fr.zeffut.mcphone.client.Selfie;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.net.Calls;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Deux vrais clients Minecraft qui s'appellent (lancés par tools/run-duo-test.sh), à travers le relais local.
 * MCPHONE_DUO = caller | callee. Ils se synchronisent par des fichiers dans MCPHONE_DUO_DIR.
 * Chaque client : faux micro (fréquence différente), enregistrement de ce qu'il entend (WAV), captures, statistiques.
 */
public class PhoneDuoTest implements FabricClientGameTest {
    private static final int PHASE_TICKS = 20 * 20;
    private String role, other;
    private Path dir;
    private ClientGameTestContext ctx;

    private void log(String s) {
        String line = "[mcphone-duo " + role + "] " + s;
        System.out.println(line);
        try { Files.writeString(dir.resolve(role + ".log"), line + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND); }
        catch (Exception ignored) { }
    }

    private void shot(String name) {
        ctx.takeScreenshot("duo-" + role + "-" + name);
    }

    /** Point de rendez-vous entre les deux clients. */
    private void barrier(String name) {
        try { Files.writeString(dir.resolve(role + "." + name), "1"); } catch (Exception e) { throw new AssertionError(e); }
        Path o = dir.resolve(other + "." + name);
        for (int i = 0; i < 20 * 180 && !Files.exists(o); i++) ctx.waitTicks(1);
        if (!Files.exists(o)) throw new AssertionError("L'autre client n'est pas arrivé à « " + name + " »");
    }

    private String stats() {
        return ctx.computeOnClient(mc -> {
            Calls c = Calls.get();
            var v = c.voiceStats();
            return "état=" + c.state() + " direct=" + c.direct() + " h264=" + c.h264() + " décodées=" + Calls.H264_DECODED.get()
                    + " palier=" + c.videoLevel() + " audio(lues=" + v[0] + " trous=" + v[1] + " masquées=" + v[2] + " jetées=" + v[3] + ")";
        });
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        role = System.getenv("MCPHONE_DUO");
        if (role == null) return;
        ctx = context;
        other = role.equals("caller") ? "callee" : "caller";
        dir = Path.of(System.getenv().getOrDefault("MCPHONE_DUO_DIR", "/tmp/duo"));
        boolean caller = role.equals("caller");
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            // Décor reconnaissable de chaque côté : mur rouge et midi pour l'appelant, mur bleu et soir pour l'appelé.
            world.getServer().runCommand(caller ? "time set 6000" : "time set 12500");
            world.getServer().runCommand("weather clear");
            String wool = caller ? "red_wool" : "blue_wool";
            world.getServer().runCommand("execute as @p at @p run fill ^-3 ^ ^4 ^3 ^4 ^4 " + wool);
            world.getServer().runCommand("execute as @p at @p run fill ^-1 ^1 ^3 ^1 ^2 ^3 " + (caller ? "gold_block" : "diamond_block"));
            ctx.waitFor(mc -> PhoneNet.online() && Online.get().synced, 600);
            String me = ctx.computeOnClient(mc -> Online.get().me.number() + " " + Online.get().me.uuid());
            try { Files.writeString(dir.resolve(role + ".num"), me); } catch (Exception e) { throw new AssertionError(e); }
            barrier("ready");
            String[] o;
            try { o = Files.readString(dir.resolve(other + ".num")).trim().split(" "); } catch (Exception e) { throw new AssertionError(e); }
            String peer = o[0], peerUuid = o[1];
            log("connecté : moi " + me + ", l'autre " + peer);
            // Amis (les appels d'inconnus sont filtrés par défaut).
            if (caller) ctx.runOnClient(mc -> PhoneNet.send(Map.of("t", "friend_req", "uuid", peerUuid)));
            else {
                ctx.waitFor(mc -> Online.get().incomingFrom(peerUuid) != null || Online.get().isFriendUuid(peerUuid), 400);
                ctx.runOnClient(mc -> { if (!Online.get().isFriendUuid(peerUuid)) Online.friendAction("friend_accept", peerUuid); });
            }
            ctx.waitFor(mc -> Online.get().isFriendUuid(peerUuid), 400);
            barrier("contacts");

            String only = System.getenv().getOrDefault("MCPHONE_DUO_PHASES", "123456");
            if (only.contains("1")) phase("1-facetime-relais", peer, true, false);
            if (only.contains("2")) phase("2-audio-relais", peer, false, false);
            if (only.contains("3")) phase("3-audio-direct", peer, false, true);
            if (only.contains("4")) phase("4-facetime-direct", peer, true, true);
            if (only.contains("5")) coupure(peer);
            if (only.contains("6")) sonnerie(peer);
            log("FIN");
            barrier("end");
        }
    }

    /** Coupure du relais en plein appel (par l'appelant) : l'appel doit continuer des deux côtés. */
    private void coupure(String peer) {
        boolean caller = role.equals("caller");
        ctx.runOnClient(mc -> { PhoneData.get().settings.directCalls = false; Calls.get().resetVoiceStats(); });
        barrier("5-start");
        if (caller) ctx.runOnClient(mc -> Calls.get().call(peer, false));
        else {
            ctx.waitFor(mc -> Calls.get().state() == Calls.State.INCOMING, 400);
            ctx.runOnClient(mc -> Calls.get().answer());
        }
        ctx.waitFor(mc -> Calls.get().state() == Calls.State.ACTIVE, 400);
        ctx.waitTicks(100);
        barrier("5-drop");
        if (caller) {
            ctx.runOnClient(mc -> PhoneNet.testDrop());
            ctx.waitTicks(10);
            shot("5-reconnexion");
            log("coupure : en ligne=" + ctx.computeOnClient(mc -> PhoneNet.online()) + " reconnexion=" + ctx.computeOnClient(mc -> Calls.get().reconnecting()));
        }
        ctx.waitTicks(200);
        int before = ctx.computeOnClient(mc -> Calls.get().voiceStats()[0]);
        ctx.waitTicks(100);
        int after = ctx.computeOnClient(mc -> Calls.get().voiceStats()[0]);
        log("5-coupure : " + stats() + " ; voix après la coupure : " + (after - before) + " trames en 5 s");
        if (ctx.computeOnClient(mc -> Calls.get().state()) != Calls.State.ACTIVE) throw new AssertionError("L'appel n'a pas survécu à la coupure du relais");
        if (after - before < 60) throw new AssertionError("Plus de voix après la coupure");
        barrier("5-stop");
        if (caller) ctx.runOnClient(mc -> Calls.get().hangup());
        ctx.waitFor(mc -> Calls.get().state() == Calls.State.NONE, 200);
        ctx.waitTicks(40);
    }

    /**
     * Appels entrants discrets : en « Ne pas déranger » rien ne s'affiche jamais ; sinon le téléphone reste rangé et une
     * notification d'appel s'affiche, avec laquelle on ouvre le téléphone, on refuse ou on répond.
     */
    private void sonnerie(String peer) {
        boolean caller = role.equals("caller");
        ctx.runOnClient(mc -> { Calls.get().dismissEnd(); PhoneState.setOpen(false); });
        // Ne pas déranger : téléphone rangé, puis ouvert dans une app.
        for (boolean open : new boolean[]{false, true}) {
            String n = "6-npd-" + (open ? "ouvert" : "range");
            if (!caller) ctx.runOnClient(mc -> {
                PhoneData.get().settings.dnd = true;
                PhoneState.setOpen(open); PhoneState.setFocused(open);
                if (open) fr.zeffut.mcphone.client.ui.PhoneOS.get().open("notes");
            });
            ctx.waitTicks(30);
            barrier(n);
            if (caller) {
                ctx.runOnClient(mc -> Calls.get().call(peer, open));
                ctx.waitFor(mc -> Calls.get().endReason() != null, 200);
                log(n + " : l'appelant voit « " + ctx.computeOnClient(mc -> Calls.get().endReason()) + " »");
                ctx.runOnClient(mc -> Calls.get().dismissEnd());
            } else {
                int before = ctx.computeOnClient(mc -> PhoneData.get().calls.size());
                boolean logged = false;
                for (int i = 0; i < 100; i++) {
                    ctx.waitTicks(1);
                    if (ctx.computeOnClient(mc -> Calls.get().active() || Calls.get().endReason() != null || PhoneState.isOpen() != open))
                        throw new AssertionError(n + " : quelque chose s'est affiché en Ne pas déranger");
                    if (!logged && ctx.computeOnClient(mc -> PhoneData.get().calls.size()) > before) { logged = true; shot(n); }
                }
                if (!logged) throw new AssertionError(n + " : appel manqué non noté");
                log(n + " : rien affiché, appel noté manqué");
            }
            barrier(n + "-fin");
        }
        if (!caller) ctx.runOnClient(mc -> { PhoneData.get().settings.dnd = false; fr.zeffut.mcphone.client.ui.PhoneOS.get().home(); PhoneState.setOpen(false); });
        ctx.waitTicks(30);
        // Appel vidéo refusé depuis la notification (chat ouvert), appel audio répondu en sortant le téléphone.
        for (boolean video : new boolean[]{true, false}) {
            String n = "6-notif-" + (video ? "video" : "audio");
            barrier(n);
            if (caller) {
                ctx.runOnClient(mc -> Calls.get().call(peer, video));
                if (video) ctx.waitFor(mc -> Calls.get().endReason() != null, 400);
                else {
                    ctx.waitFor(mc -> Calls.get().state() == Calls.State.ACTIVE, 400);
                    barrier(n + "-decroche");
                    ctx.runOnClient(mc -> Calls.get().hangup());
                }
                ctx.waitFor(mc -> Calls.get().state() == Calls.State.NONE, 200);
                ctx.runOnClient(mc -> Calls.get().dismissEnd());
            } else {
                ctx.waitFor(mc -> Calls.get().state() == Calls.State.INCOMING, 400);
                ctx.waitTicks(3);
                shot(n + "-arrive");
                ctx.waitTicks(40);
                shot(n);
                if (ctx.computeOnClient(mc -> PhoneState.isOpen() || PhoneState.isVisible())) throw new AssertionError(n + " : le téléphone est sorti tout seul");
                if (video) {
                    ctx.runOnClient(mc -> mc.gui.setScreen(new net.minecraft.client.gui.screens.ChatScreen("", false)));
                    ctx.waitTicks(5);
                    shot(n + "-chat");
                    ctx.runOnClient(mc -> {
                        double x = mc.getWindow().getGuiScaledWidth() / 2.0 + 88 - 45, y = Math.max(2, Math.round(0.015f * mc.getWindow().getGuiScaledHeight())) + 23;
                        var s = mc.gui.screen();
                        if (!fr.zeffut.mcphone.client.PhoneOverlay.click(s, x, y)) throw new AssertionError("clic hors de la notification");
                        fr.zeffut.mcphone.client.PhoneOverlay.release(s, x, y);
                    });
                    ctx.waitFor(mc -> Calls.get().state() == Calls.State.NONE, 100);
                    ctx.runOnClient(mc -> mc.gui.setScreen(null));
                    if (ctx.computeOnClient(mc -> PhoneState.isOpen())) throw new AssertionError(n + " : refuser ne doit pas ouvrir le téléphone");
                } else {
                    ctx.getInput().pressKey(fr.zeffut.mcphone.client.PhoneKeys.TOGGLE_PHONE);
                    ctx.waitTicks(25);
                    if (!ctx.computeOnClient(mc -> PhoneState.isOpen())) throw new AssertionError(n + " : la touche n'a pas sorti le téléphone");
                    shot(n + "-ouvert");
                    ctx.runOnClient(mc -> Calls.get().answer());
                    ctx.waitFor(mc -> Calls.get().state() == Calls.State.ACTIVE, 100);
                    barrier(n + "-decroche");
                    ctx.waitFor(mc -> Calls.get().state() == Calls.State.NONE, 200);
                    ctx.runOnClient(mc -> PhoneState.setOpen(false));
                }
                log(n + " : OK");
            }
            ctx.waitTicks(40);
        }
    }

    private void phase(String name, String peer, boolean video, boolean direct) {
        boolean caller = role.equals("caller");
        ctx.runOnClient(mc -> { PhoneData.get().settings.directCalls = direct; Calls.get().resetVoiceStats(); });
        Calls.H264_DECODED.set(0);
        barrier(name + "-start");
        if (caller) ctx.runOnClient(mc -> Calls.get().call(peer, video));
        else {
            ctx.waitFor(mc -> Calls.get().state() == Calls.State.INCOMING, 400);
            ctx.runOnClient(mc -> Calls.get().answer());
        }
        ctx.waitFor(mc -> Calls.get().state() == Calls.State.ACTIVE, 400);
        ctx.runOnClient(mc -> { PhoneState.setOpen(true); PhoneState.setFocused(true); });
        if (direct) {
            ctx.waitFor(mc -> Calls.get().direct(), 400);
        }
        ctx.waitTicks(PHASE_TICKS / 2);
        shot(name + "-a");
        // Rafale : 4 captures rapprochées pour voir un éventuel clignotement.
        for (int i = 0; i < 4; i++) { ctx.waitTicks(2); shot(name + "-rafale" + i); }
        if (video) {
            ctx.runOnClient(mc -> Selfie.startCall());
            ctx.waitTicks(40);
            shot(name + "-selfie");
            ctx.runOnClient(mc -> { Selfie.stop(); PhoneState.setFocused(true); });
        }
        ctx.runOnClient(mc -> PhoneState.setOpen(false));
        ctx.waitTicks(40);
        shot(name + "-ile");
        ctx.runOnClient(mc -> { PhoneState.setOpen(true); PhoneState.setFocused(true); });
        // Téléphone utilisable pendant l'appel : écran d'appel réduit, autre app ouverte, île verte pour revenir.
        ctx.runOnClient(mc -> { fr.zeffut.mcphone.client.ui.PhoneOS.get().minimizeCall(); fr.zeffut.mcphone.client.ui.PhoneOS.get().open("notes"); });
        ctx.waitTicks(30);
        shot(name + "-reduit");
        if (!ctx.computeOnClient(mc -> fr.zeffut.mcphone.client.ui.PhoneOS.get().callInBackground() && Calls.get().state() == Calls.State.ACTIVE))
            throw new AssertionError(name + " : l'appel devrait continuer en arrière-plan");
        ctx.runOnClient(mc -> { fr.zeffut.mcphone.client.ui.PhoneOS.get().home(); fr.zeffut.mcphone.client.ui.PhoneOS.get().restoreCall(); });
        ctx.waitTicks(PHASE_TICKS / 2);
        log(name + " : " + stats());
        barrier(name + "-stop");
        if (caller) ctx.runOnClient(mc -> Calls.get().hangup());
        ctx.waitFor(mc -> Calls.get().state() == Calls.State.NONE, 200);
        ctx.waitTicks(40);
        ctx.runOnClient(mc -> Calls.get().dismissEnd());
    }
}
