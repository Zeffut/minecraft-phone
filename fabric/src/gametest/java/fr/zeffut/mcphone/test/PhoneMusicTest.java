package fr.zeffut.mcphone.test;

import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.apps.MusicApp;
import fr.zeffut.mcphone.client.music.Library;
import fr.zeffut.mcphone.client.music.MusicSource;
import fr.zeffut.mcphone.client.music.Party;
import fr.zeffut.mcphone.client.music.PcMedia;
import fr.zeffut.mcphone.client.music.PcStream;
import fr.zeffut.mcphone.client.music.Player;
import fr.zeffut.mcphone.client.music.Track;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import com.mojang.blaze3d.platform.InputConstants;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Test de l'app Musique avec DEUX vrais clients lancés en parallèle (tools/run-music-test.sh) :
 * MCPHONE_MUSIC_ROLE=host joue un son perso et lance une écoute en groupe ; MCPHONE_MUSIC_ROLE=guest accepte
 * l'invitation, reçoit le fichier par le relais et doit rester calé sur l'hôte (lecture, pause, avance rapide).
 * Les deux clients se coordonnent par des fichiers dans /tmp/mcphone-music/.
 */
public class PhoneMusicTest implements FabricClientGameTest {
    private static final Path SYNC = Path.of("/tmp/mcphone-music");
    private String role;

    private void shot(ClientGameTestContext ctx, String name) {
        ctx.takeScreenshot("music-" + role + "-" + name);
        System.out.println("[mcphone-music " + role + "] " + name);
    }

    private static void log(String role, String s) { System.out.println("[mcphone-music " + role + "] " + s); }

    private static void signal(String name, String value) {
        try { Files.createDirectories(SYNC); Files.writeString(SYNC.resolve(name + ".tmp"), value); Files.move(SYNC.resolve(name + ".tmp"), SYNC.resolve(name), StandardCopyOption.ATOMIC_MOVE); }
        catch (Exception e) { throw new AssertionError(e); }
    }

    private static String await(ClientGameTestContext ctx, String name) {
        ctx.waitFor(mc -> Files.exists(SYNC.resolve(name)), 6000);
        try { return Files.readString(SYNC.resolve(name)).trim(); } catch (Exception e) { throw new AssertionError(e); }
    }

    private static void tab(MusicApp app, String name) {
        try {
            Field f = MusicApp.class.getDeclaredField("tab");
            f.setAccessible(true);
            Class<?> e = f.getType();
            for (Object c : e.getEnumConstants()) if (c.toString().equals(name)) f.set(app, c);
            Field s = fr.zeffut.mcphone.client.ui.App.class.getDeclaredField("scroll");
            s.setAccessible(true);
            ((fr.zeffut.mcphone.client.ui.Scroller) s.get(app)).reset();
        } catch (Exception ex) { throw new AssertionError(ex); }
    }

    private static void nowPlaying(MusicApp app, boolean on) {
        try {
            Field f = MusicApp.class.getDeclaredField("nowPlayingView");
            f.setAccessible(true);
            f.setBoolean(app, on);
        } catch (Exception ex) { throw new AssertionError(ex); }
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        role = System.getenv("MCPHONE_MUSIC_ROLE");
        if (role == null) return;
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            ctx.waitFor(mc -> PhoneNet.online() && Online.get().synced, 600);
            String me = ctx.computeOnClient(mc -> Online.get().me.number());
            log(role, "connecté au relais, numéro " + me);
            signal(role + "-number", me);
            signal(role + "-id", ctx.computeOnClient(mc -> Online.get().me.uuid()));
            // L'écoute en groupe n'est possible qu'entre amis réciproques.
            String other = role.equals("host") ? "guest" : "host";
            String otherNum = await(ctx, other + "-number"), otherId = await(ctx, other + "-id");
            if (!ctx.computeOnClient(mc -> Online.get().isFriendUuid(otherId))) {
                if (role.equals("host")) ctx.runOnClient(mc -> Online.requestFriend(new Online.Person(otherId, "Invite", otherNum, false)));
                else {
                    ctx.waitFor(mc -> Online.get().incomingFrom(otherId) != null, 1200);
                    ctx.runOnClient(mc -> Online.friendAction("friend_accept", otherId));
                }
                ctx.waitFor(mc -> Online.get().isFriendUuid(otherId), 1200);
            }
            log(role, "ami avec " + otherNum);

            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(15);
            ctx.runOnClient(mc -> PhoneOS.get().open("music"));
            ctx.waitTicks(20);
            if (role.equals("host")) host(ctx);
            else guest(ctx);
        }
    }

    private void host(ClientGameTestContext ctx) {
        MusicApp app = ctx.computeOnClient(mc -> PhoneOS.get().app("music"));
        // Glisser-déposer d'un son perso sur la fenêtre (même chemin que Minecraft : Screen.onFilesDrop).
        Path src = Path.of(System.getenv("MCPHONE_TEST_AUDIO"));
        ctx.runOnClient(mc -> mc.gui.screen().onFilesDrop(java.util.List.of(src)));
        ctx.waitFor(mc -> !Library.get().mine().isEmpty(), 400);
        ctx.waitTicks(20);
        shot(ctx, "01-bibliotheque");

        // Lecture d'un disque puis du son perso.
        ctx.runOnClient(mc -> { Track d = Library.get().discs().get(0); Player.get().play(d, 0, true); });
        ctx.waitFor(mc -> Player.get().playing() && !Player.get().loading() && Player.get().position() > 1.0, 400);
        log(role, "disque en lecture : " + ctx.computeOnClient(mc -> Player.get().track().title) + " à " + ctx.computeOnClient(mc -> Player.get().position()));
        ctx.runOnClient(mc -> nowPlaying(app, true));
        ctx.waitTicks(10);
        shot(ctx, "02-lecteur-disque");
        ctx.runOnClient(mc -> nowPlaying(app, false));

        ctx.runOnClient(mc -> tab(app, "PC"));
        ctx.waitTicks(60);
        shot(ctx, "03-musique-du-pc");

        ctx.runOnClient(mc -> Player.get().play(Library.get().mine().get(0), 0, true));
        ctx.waitFor(mc -> Player.get().playing() && Player.get().position() > 0.5, 400);

        // Écoute en groupe.
        ctx.runOnClient(mc -> tab(app, "PARTY"));
        ctx.waitTicks(10);
        shot(ctx, "04-ensemble-vide");
        ctx.runOnClient(mc -> Party.get().create());
        ctx.waitFor(mc -> Party.get().isHost(), 200);
        String guest = await(ctx, "guest-number");
        ctx.runOnClient(mc -> Party.get().invite(guest));
        ctx.waitFor(mc -> Party.get().listeners() == 1, 2400);
        log(role, "l'invité a rejoint l'écoute");
        ctx.waitTicks(20);
        shot(ctx, "05-hote-ensemble");

        // Attente : l'invité a reçu le fichier et joue.
        await(ctx, "guest-playing");
        // L'invité dit à l'hôte s'il entend vraiment (ici pas de carte son : « aucune sortie son » attendu).
        String gid = await(ctx, "guest-id");
        ctx.waitFor(mc -> { Party.ListenerStatus st = Party.get().statusOf(gid); return st != null && (st.code().equals("play") || st.code().equals("noout")); }, 400);
        log(role, "état de l'invité vu par l'hôte : " + ctx.computeOnClient(mc -> Party.get().statusOf(gid).code()));
        signal("host-pos", "" + ctx.<Double, RuntimeException>computeOnClient(mc -> Player.get().position()));
        ctx.runOnClient(mc -> nowPlaying(app, true));
        ctx.waitTicks(40);
        shot(ctx, "06-hote-lecteur");

        // Pause chez l'hôte → l'invité doit s'arrêter.
        ctx.runOnClient(mc -> Player.get().pause());
        signal("host-paused", "" + ctx.<Double, RuntimeException>computeOnClient(mc -> Player.get().position()));
        await(ctx, "guest-paused-ok");
        // Reprise et avance rapide à 20 s.
        ctx.runOnClient(mc -> { Player.get().seek(20); Player.get().resume(); });
        ctx.waitTicks(10);
        signal("host-seek", "20");
        await(ctx, "guest-seek-ok");
        ctx.waitTicks(40);

        // Son du PC (lecteur fictif MCPHONE_FAKE_PC + vrai son capturé sur la sortie PulseAudio) partagé en direct.
        System.setProperty("mcphone.fakePc", "1");
        ctx.runOnClient(mc -> PcMedia.get().touch());
        ctx.waitFor(mc -> PcMedia.get().state() != null, 400);
        ctx.runOnClient(mc -> { Player.get().pause(); MusicSource.chosen = MusicSource.PC; nowPlaying(app, false); });
        ctx.waitFor(mc -> PcStream.sending(), 400);
        log(role, "son du PC capturé et envoyé" + (PcStream.captureProblem() == null ? "" : " — problème : " + PcStream.captureProblem()));
        signal("host-pc", "1");
        ctx.waitTicks(40);
        shot(ctx, "07-hote-son-pc");
        await(ctx, "guest-pc-ok");
        await(ctx, "guest-done");
        ctx.runOnClient(mc -> Party.get().leave());
        ctx.waitTicks(20);
        log(role, "TERMINÉ");
    }

    private void guest(ClientGameTestContext ctx) {
        MusicApp app = ctx.computeOnClient(mc -> PhoneOS.get().app("music"));
        ctx.runOnClient(mc -> tab(app, "PARTY"));
        ctx.waitFor(mc -> !Party.get().invites().isEmpty(), 4800);
        ctx.waitTicks(30);
        shot(ctx, "01-invitation");
        ctx.runOnClient(mc -> Party.get().join(Party.get().invites().get(0)));
        ctx.waitFor(mc -> Party.get().isListener() && Party.get().remote() != null, 400);
        ctx.waitTicks(4);
        shot(ctx, "02-reception");
        ctx.waitFor(mc -> Player.get().track() != null && Player.get().track().kind == Track.Kind.SHARED && Player.get().playing() && !Player.get().loading(), 1200);
        log(role, "son reçu et en lecture : " + ctx.computeOnClient(mc -> Player.get().track().title));
        ctx.waitTicks(60);
        double diff = ctx.computeOnClient(mc -> Player.get().position() - Party.get().remotePosition());
        log(role, String.format("écart avec l'hôte : %.0f ms", diff * 1000));
        if (Math.abs(diff) > 0.5) throw new AssertionError("Invité désynchronisé de " + diff + " s");
        signal("guest-playing", "" + ctx.<Double, RuntimeException>computeOnClient(mc -> Player.get().position()));
        double hostPos = Double.parseDouble(await(ctx, "host-pos"));
        log(role, String.format("position hôte annoncée %.2f s, moi %.2f s", hostPos, ctx.computeOnClient(mc -> Player.get().position())));
        ctx.runOnClient(mc -> nowPlaying(app, true));
        ctx.waitTicks(10);
        ctx.runOnClient(mc -> Party.get().react("heart"));
        ctx.waitTicks(15);
        shot(ctx, "03-invite-lecteur");

        double pausedAt = Double.parseDouble(await(ctx, "host-paused"));
        ctx.waitFor(mc -> Player.get().paused(), 200);
        double myPaused = ctx.computeOnClient(mc -> Player.get().position());
        log(role, String.format("pause : hôte %.2f s, moi %.2f s", pausedAt, myPaused));
        if (Math.abs(myPaused - pausedAt) > 0.6) throw new AssertionError("Pause décalée");
        signal("guest-paused-ok", "1");
        await(ctx, "host-seek");
        ctx.waitFor(mc -> Player.get().playing() && Player.get().position() >= 19.5, 300);
        ctx.waitTicks(40);
        double pos = ctx.computeOnClient(mc -> Player.get().position());
        double d2 = ctx.computeOnClient(mc -> Player.get().position() - Party.get().remotePosition());
        log(role, String.format("après avance rapide : moi %.2f s, écart %.0f ms", pos, d2 * 1000));
        if (Math.abs(d2) > 0.5) throw new AssertionError("Désynchronisé après avance rapide");
        signal("guest-seek-ok", "1");
        ctx.runOnClient(mc -> nowPlaying(app, false));
        ctx.waitTicks(10);
        shot(ctx, "04-invite-ensemble");

        // L'hôte passe sur la musique de son PC : on doit l'entendre (flux Opus en direct par le relais).
        await(ctx, "host-pc");
        ctx.waitFor(mc -> Party.get().remoteKind().equals("pc") && PcStream.receiving() && PcStream.framesPlayed() > 150, 600);
        ctx.waitTicks(40);
        double freq = ctx.computeOnClient(mc -> PcStream.frequency());
        double level = ctx.computeOnClient(mc -> PcStream.level());
        long played = ctx.computeOnClient(mc -> PcStream.framesPlayed());
        long under = ctx.computeOnClient(mc -> PcStream.underruns());
        boolean localStopped = ctx.computeOnClient(mc -> !Player.get().playing());
        log(role, String.format("son du PC reçu : %d blocs de 20 ms joués, fréquence %.0f Hz, niveau %.2f, %d coupures, lecteur local arrêté : %s",
                played, freq, level, under, localStopped));
        if (freq < 400 || freq > 480) throw new AssertionError("Le son du PC reçu n'est pas la tonalité 440 Hz : " + freq);
        if (level < 0.05) throw new AssertionError("Son du PC reçu trop faible : " + level);
        if (!localStopped) throw new AssertionError("Le son partagé précédent joue encore");
        shot(ctx, "05-invite-son-pc");
        ctx.runOnClient(mc -> nowPlaying(app, true));
        ctx.waitTicks(10);
        shot(ctx, "06-invite-son-pc-lecteur");
        ctx.runOnClient(mc -> nowPlaying(app, false));
        signal("guest-pc-ok", "1");
        signal("guest-done", "1");
        ctx.waitFor(mc -> !Party.get().active(), 600);
        ctx.waitTicks(10);
        shot(ctx, "07-fin");
        log(role, "TERMINÉ");
    }
}
