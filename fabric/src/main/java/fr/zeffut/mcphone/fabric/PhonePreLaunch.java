package fr.zeffut.mcphone.fabric;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

/** Avant le démarrage de Minecraft : mise à jour du mod (téléchargement + relance), comme Essential. */
public final class PhonePreLaunch implements PreLaunchEntrypoint {
    @Override
    public void onPreLaunch() {
        FabricLoader.getInstance().getModContainer("mcphone").ifPresent(c -> fr.zeffut.mcphone.update.EarlyUpdate.run(
                FabricLoader.getInstance().getGameDir(),
                c.getOrigin().getPaths().stream().filter(p -> p.toString().endsWith(".jar")).findFirst().orElse(null),
                c.getMetadata().getVersion().getFriendlyString()));
    }
}
