package fr.zeffut.mcphone.test;

import com.mojang.blaze3d.platform.InputConstants;
import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.apps.BankApp;
import fr.zeffut.mcphone.client.net.Calls;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Amis, anti-spam, virement et blocage entre DEUX vrais clients Minecraft lancés en parallèle
 * (tools/run-friends-test.sh) contre un relais local. Chaque client joue un rôle (MCPHONE_ROLE = A ou B) ;
 * ils se synchronisent par des fichiers dans MCPHONE_SYNC.
 */
public class PhoneFriendsTest implements FabricClientGameTest {
    private static Path sync(String name) { return Path.of(System.getenv().getOrDefault("MCPHONE_SYNC", "/tmp/mp"), name); }

    private static void mark(String name, String content) {
        try { Files.writeString(sync(name), content); } catch (Exception e) { throw new AssertionError(e); }
    }

    private static String read(String name) {
        try { return Files.readString(sync(name)).trim(); } catch (Exception e) { throw new AssertionError(name, e); }
    }

    private static void await(ClientGameTestContext ctx, String name) {
        ctx.waitFor(mc -> Files.exists(sync(name)), 2400);
    }

    private static void log(String role, String s) { System.out.println("[mcphone-friends " + role + "] " + s); }

    private static void shot(ClientGameTestContext ctx, String role, String name) {
        ctx.takeScreenshot("friends-" + role + "-" + name);
        log(role, "capture " + name);
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        String role = System.getenv("MCPHONE_ROLE");
        String only = System.getenv("MCPHONE_ONLY");
        if (role == null || System.getenv("MCPHONE_RELAY") == null || (only != null && !only.contains("friends"))) return;
        boolean a = role.equals("A");
        String other = a ? "B" : "A";
        try (TestSingleplayerContext world = ctx.worldBuilder().create()) {
            ctx.waitTicks(100);
            world.getServer().runCommand("time set 6000");
            world.getServer().runCommand("weather clear");
            ctx.waitFor(mc -> PhoneNet.online() && Online.get().synced && Online.get().privacyLoaded && Online.get().socialSeen, 600);
            // Réglages anti-spam appliqués à la première connexion.
            ctx.waitFor(mc -> "friends".equals(Online.get().priv("calls", "")), 200);
            String me = ctx.computeOnClient(mc -> Online.get().me.number() + " " + Online.get().me.uuid());
            log(role, "connecté : " + me);
            mark(role + ".id", me);
            await(ctx, other + ".id");
            String[] o = read(other + ".id").split(" ");
            String otherNum = o[0], otherUuid = o[1];

            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(25);
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            ctx.waitTicks(15);

            if (a) {
                // 1) Ann écrit à Ben, qui n'est pas son ami : refusé (règle « amis seulement »).
                ctx.runOnClient(mc -> PhoneNet.send(Map.of("t", "sms", "to", otherNum, "body", "Salut Ben, c'est Ann !")));
                ctx.waitFor(mc -> Online.get().recentError() != null, 100);
                String err = ctx.computeOnClient(mc -> Online.get().recentError());
                log(role, "SMS refusé : " + err);
                if (!err.contains("qu'à tes amis")) throw new AssertionError("SMS à un non-ami : " + err);
                // Puis demande d'ami, comme dans Contacts.
                ctx.runOnClient(mc -> Online.requestFriend(new Online.Person(otherUuid, "Ben", otherNum, false)));
                ctx.waitFor(mc -> Online.get().outgoingTo(otherUuid), 200);
                ctx.runOnClient(mc -> PhoneOS.get().open("contacts"));
                ctx.waitTicks(20);
                shot(ctx, role, "01-demande-envoyee");
                // Appel refusé tant qu'ils ne sont pas amis.
                ctx.runOnClient(mc -> Calls.get().call(otherNum, false));
                ctx.waitFor(mc -> Calls.get().endReason() != null, 200);
                String why = ctx.computeOnClient(mc -> Calls.get().endReason());
                log(role, "appel avant amitié : " + why);
                if (!why.contains("que tes amis")) throw new AssertionError("Appel d'un inconnu aurait dû être refusé : " + why);
                ctx.waitTicks(5);
                shot(ctx, role, "02-appel-refuse");
                ctx.runOnClient(mc -> Calls.get().dismissEnd());
                mark("A.sent", "1");
            } else {
                // 2) Ben reçoit la demande (avec le message) et l'accepte.
                ctx.waitFor(mc -> Online.get().incomingFrom(otherUuid) != null, 600);
                if (ctx.computeOnClient(mc -> Online.get().messages.stream().anyMatch(m -> m.body().contains("Salut Ben")))) throw new AssertionError("Le SMS d'un non-ami est arrivé");
                ctx.runOnClient(mc -> PhoneOS.get().open("contacts"));
                ctx.waitTicks(20);
                shot(ctx, role, "01-demande-recue");
                await(ctx, "A.sent");
                ctx.runOnClient(mc -> Online.friendAction("friend_accept", otherUuid));
                ctx.waitFor(mc -> Online.get().isFriendUuid(otherUuid), 200);
                log(role, "ami accepté");
                ctx.waitTicks(20);
                shot(ctx, role, "02-amis");
                mark("B.accepted", "1");
            }

            if (a) {
                await(ctx, "B.accepted");
                ctx.waitFor(mc -> Online.get().isFriendUuid(otherUuid), 200);
                // Amis : le SMS passe maintenant.
                ctx.runOnClient(mc -> PhoneNet.send(Map.of("t", "sms", "to", otherNum, "body", "On fait équipe ?")));
                ctx.runOnClient(mc -> PhoneOS.get().open("contacts"));
                ctx.waitTicks(30);
                shot(ctx, role, "03-liste-amis");
                // 3) Virement de 25 ém à Ben, comme un joueur : fiche -> montant -> motif -> Entrée.
                long before = ctx.computeOnClient(mc -> Online.get().balance);
                ctx.runOnClient(mc -> PhoneOS.get().<BankApp>app("bank").payTo(otherNum));
                ctx.waitTicks(10);
                ctx.getInput().typeChars("25");
                ctx.getInput().pressKey(InputConstants.KEY_RETURN);
                ctx.getInput().typeChars("Pizza");
                ctx.waitTicks(10);
                shot(ctx, role, "04-montant");
                ctx.getInput().pressKey(InputConstants.KEY_RETURN);
                ctx.waitFor(mc -> Online.get().balance == before - 25, 200);
                ctx.waitTicks(8);
                shot(ctx, role, "05-envoye");
                // Rejeu du même virement (même clé) : aucun second débit.
                String ref = "ptest" + System.nanoTime();
                ctx.runOnClient(mc -> { for (int i = 0; i < 3; i++) PhoneNet.send(Map.of("t", "pay", "to", otherNum, "amount", 5, "memo", "Rejeu", "ref", ref)); });
                ctx.waitTicks(60);
                long after = ctx.computeOnClient(mc -> Online.get().balance);
                log(role, "solde " + before + " -> " + after);
                if (after != before - 30) throw new AssertionError("Rejeu idempotent : solde attendu " + (before - 30) + ", obtenu " + after);
                ctx.waitTicks(60);
                shot(ctx, role, "06-banque");
                mark("A.paid", String.valueOf(before));
            } else {
                await(ctx, "A.paid");
                ctx.waitFor(mc -> Online.get().messages.stream().anyMatch(m -> m.body().contains("On fait équipe")), 200);
                log(role, "SMS d'un ami reçu");
                ctx.waitFor(mc -> Online.get().txs.stream().filter(t -> t.incoming() && !t.srcNumber().isEmpty()).count() >= 2, 200);
                ctx.runOnClient(mc -> PhoneOS.get().open("bank"));
                ctx.waitTicks(20);
                shot(ctx, role, "03-argent-recu");
                ctx.runOnClient(mc -> PhoneOS.get().open("settings"));
                ctx.waitTicks(10);
                // Page Confidentialité (accès direct pour la capture).
                ctx.runOnClient(mc -> {
                    try {
                        var app = PhoneOS.get().app("settings");
                        var f = app.getClass().getDeclaredField("page");
                        f.setAccessible(true);
                        Class<?> pc = Class.forName("fr.zeffut.mcphone.client.apps.SettingsApp$Page");
                        f.set(app, Enum.valueOf((Class) pc, "PRIVACY"));
                    } catch (Exception e) { throw new RuntimeException(e); }
                });
                ctx.waitTicks(20);
                shot(ctx, role, "04-confidentialite");
                // 4) Ben bloque Ann.
                ctx.runOnClient(mc -> PhoneNet.send(Map.of("t", "block", "uuid", otherUuid)));
                ctx.waitFor(mc -> Online.get().isBlocked(otherUuid) && !Online.get().isFriendUuid(otherUuid), 200);
                mark("B.blocked", "1");
            }

            if (a) {
                await(ctx, "B.blocked");
                ctx.waitFor(mc -> !Online.get().isFriendUuid(otherUuid), 200);
                ctx.runOnClient(mc -> Calls.get().call(otherNum, false));
                ctx.waitFor(mc -> Calls.get().endReason() != null, 200);
                String why = ctx.computeOnClient(mc -> Calls.get().endReason());
                log(role, "appel après blocage : " + why);
                if (!why.contains("pas disponible")) throw new AssertionError("Appel d'un joueur bloqué : " + why);
                ctx.runOnClient(mc -> PhoneNet.send(Map.of("t", "bank_audit")));
                ctx.waitTicks(20);
                mark("A.done", "1");
            } else {
                await(ctx, "A.done");
            }
            log(role, "TERMINÉ OK");
        }
    }
}
