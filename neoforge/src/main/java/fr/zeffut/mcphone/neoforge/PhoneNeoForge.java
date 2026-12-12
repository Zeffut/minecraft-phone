package fr.zeffut.mcphone.neoforge;

import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.client.PhoneKeys;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = PhoneMod.MOD_ID, dist = Dist.CLIENT)
public final class PhoneNeoForge {
    public PhoneNeoForge(IEventBus modBus, net.neoforged.fml.ModContainer container) {
        PhoneMod.setVersion(container.getModInfo().getVersion().toString());
        try {
            java.nio.file.Path jar = container.getModInfo().getOwningFile().getFile().getFilePath();
            if (jar != null && jar.toString().endsWith(".jar")) fr.zeffut.mcphone.update.UpdateManager.setOwnJar(jar);
            // Mise à jour avant que le jeu ne finisse de charger (téléchargement + relance), comme Essential.
            fr.zeffut.mcphone.update.EarlyUpdate.run(net.neoforged.fml.loading.FMLPaths.GAMEDIR.get(), jar,
                    container.getModInfo().getVersion().toString());
        } catch (Throwable ignored) { }
        modBus.addListener(PhoneNeoForge::registerKeys);
        NeoForge.EVENT_BUS.addListener(PhoneNeoForge::onClientTick);
        // Bouton « Configurer » dans la liste des mods.
        container.registerExtensionPoint(net.neoforged.neoforge.client.gui.IConfigScreenFactory.class,
                (mod, parent) -> new fr.zeffut.mcphone.client.PhoneConfigScreen(parent));
    }

    private static void registerKeys(RegisterKeyMappingsEvent event) {
        event.registerCategory(PhoneKeys.CATEGORY);
        event.register(PhoneKeys.TOGGLE_PHONE);
        event.register(PhoneKeys.FOCUS_PHONE);
    }

    private static void onClientTick(ClientTickEvent.Post event) {
        PhoneKeys.onClientTick(Minecraft.getInstance());
    }
}
