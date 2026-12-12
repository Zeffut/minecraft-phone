package fr.zeffut.mcphone.test;

import fr.zeffut.mcphone.update.UpdateManager;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/**
 * Mise à jour automatique (MCPHONE_UPDATE_URL = fausse liste de releases, MCPHONE_UPDATE_SELF = faux jar installé) :
 * le mod doit trouver la version plus récente, télécharger le bon jar et préparer l'installation à la fermeture.
 * Le remplacement lui-même est vérifié par tools/run-update-test.sh après la fermeture du jeu.
 */
public final class PhoneUpdateTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (System.getenv("MCPHONE_DUO") != null) return;
        if (System.getenv("MCPHONE_UPDATE_URL") == null) return;
        ctx.waitFor(mc -> UpdateManager.status() == UpdateManager.Status.READY || UpdateManager.status() == UpdateManager.Status.ERROR
                || UpdateManager.status() == UpdateManager.Status.UP_TO_DATE, 1200);
        System.out.println("[mcphone-update] " + UpdateManager.status() + " : " + UpdateManager.describe());
        String expect = System.getenv().getOrDefault("MCPHONE_UPDATE_EXPECT", "READY");
        if (!UpdateManager.status().name().equals(expect)) throw new AssertionError("Mise à jour : " + UpdateManager.describe());
    }
}
