package fr.zeffut.mcphone.fabric;

import fr.zeffut.mcphone.client.PhoneKeys;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.KeyMapping;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;

public final class PhoneFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        net.fabricmc.loader.api.FabricLoader.getInstance().getModContainer(fr.zeffut.mcphone.PhoneMod.MOD_ID)
                .ifPresent(c -> {
                    fr.zeffut.mcphone.PhoneMod.setVersion(c.getMetadata().getVersion().getFriendlyString());
                    c.getOrigin().getPaths().stream().filter(p -> p.toString().endsWith(".jar")).findFirst()
                            .ifPresent(fr.zeffut.mcphone.update.UpdateManager::setOwnJar);
                });
        KeyMapping.Category.register(PhoneKeys.CATEGORY.id());
        KeyMappingHelper.registerKeyMapping(PhoneKeys.TOGGLE_PHONE);
        KeyMappingHelper.registerKeyMapping(PhoneKeys.FOCUS_PHONE);
        ClientTickEvents.END_CLIENT_TICK.register(PhoneKeys::onClientTick);
    }
}
