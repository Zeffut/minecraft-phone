package fr.zeffut.mcphone.test;
// Connexion à un serveur dédié de test : API Fabric absente en 26.1.
//#if MC>=26.2

import fr.zeffut.mcphone.client.music.Library;
import fr.zeffut.mcphone.client.music.Player;
import fr.zeffut.mcphone.client.music.Track;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;

import java.util.Properties;

/**
 * Changement de serveur (MCPHONE_ONLY=transfer) : un vrai serveur dédié renvoie le joueur vers lui-même avec /transfer
 * (comme un proxy ou un réseau de serveurs). Le monde disparaît puis revient : la musique du téléphone ne doit pas s'arrêter.
 */
public class PhoneTransferTest implements FabricClientGameTest {
    private static void log(String s) { System.out.println("[mcphone-transfer] " + s); }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        String only = System.getenv("MCPHONE_ONLY");
        if (only == null || !only.contains("transfer")) return;
        Properties props = new Properties();
        props.setProperty("accepts-transfers", "true");
        try (TestDedicatedServerContext server = ctx.worldBuilder().createServer(props)) {
            int port = server.computeOnServer(s -> s.getPort());
            try (TestDedicatedServerConnection con = server.connect()) {
                ctx.waitTicks(60);
                ctx.runOnClient(mc -> Library.get().loadDiscs());
                ctx.waitFor(mc -> !Library.get().discs().isEmpty(), 200);
                ctx.runOnClient(mc -> { Track d = Library.get().discs().get(0); Player.get().play(d, 0, true); });
                ctx.waitFor(mc -> Player.get().playing() && !Player.get().loading() && Player.get().position() > 1.0, 400);
                double before = ctx.computeOnClient(mc -> Player.get().position());
                log(String.format("musique en lecture à %.2f s, transfert vers 127.0.0.1:%d", before, port));
                String name = ctx.computeOnClient(mc -> mc.player.getGameProfile().name());
                server.runCommand("transfer 127.0.0.1 " + port + " " + name);
                ctx.waitFor(mc -> mc.level == null, 200);
                boolean during = ctx.computeOnClient(mc -> Player.get().playing());
                log("monde quitté pendant le transfert ; musique en lecture : " + during);
                ctx.waitFor(mc -> mc.level != null && mc.player != null, 1200);
                ctx.waitTicks(40);
                boolean after = ctx.computeOnClient(mc -> Player.get().playing());
                double pos = ctx.computeOnClient(mc -> Player.get().position());
                log(String.format("arrivé sur le serveur ; musique en lecture : %s à %.2f s", after, pos));
                if (!during || !after || pos <= before) throw new AssertionError("La musique s'est arrêtée pendant le changement de serveur");
                ctx.takeScreenshot("transfer-apres");
            }
            // Quitter vraiment (retour au menu) arrête la musique.
            ctx.waitFor(mc -> mc.level == null, 400);
            ctx.waitTicks(60);
            boolean stopped = ctx.computeOnClient(mc -> Player.get().track() == null);
            log("retour au menu ; musique arrêtée : " + stopped);
            if (!stopped) throw new AssertionError("La musique continue au menu principal");
        }
        log("TERMINÉ");
    }
}
//#else
//$$ import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
//$$ import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
//$$
//$$ /** 26.1 : pas de serveur dédié de test dans Fabric API, test ignoré. */
//$$ public class PhoneTransferTest implements FabricClientGameTest {
//$$     @Override
//$$     public void runTest(ClientGameTestContext ctx) {}
//$$ }
//#endif
