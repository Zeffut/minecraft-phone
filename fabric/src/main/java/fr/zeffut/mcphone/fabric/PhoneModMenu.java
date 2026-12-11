package fr.zeffut.mcphone.fabric;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import fr.zeffut.mcphone.client.PhoneConfigScreen;

/** Bouton « Configurer » dans Mod Menu (dépendance optionnelle : ignoré si Mod Menu est absent). */
public final class PhoneModMenu implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return PhoneConfigScreen::new;
    }
}
