package fr.zeffut.mcphone.client;

import com.mojang.blaze3d.platform.InputConstants;
import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

/** Touches du téléphone. L'enregistrement est fait par chaque loader. */
public final class PhoneKeys {
    /** Catégorie « Téléphone » du menu Commandes. Enregistrée par chaque loader (API différente). */
    public static final KeyMapping.Category CATEGORY = new KeyMapping.Category(PhoneMod.id("phone"));

    /**
     * Sortir / ranger le téléphone. Par défaut : la touche en bas à gauche du clavier, marquée W en AZERTY et Z en
     * QWERTY. Les touches de 26.3 sont des positions physiques (codes SDL de la disposition QWERTY) : KEY_Z désigne
     * donc bien le W d'un clavier AZERTY, sans prendre « avancer » (le W d'un QWERTY).
     */
    public static final KeyMapping TOGGLE_PHONE = new KeyMapping(
            "key.mcphone.toggle", InputConstants.Type.KEYBOARD, InputConstants.KEY_Z, CATEGORY);

    /** « Regarder de près » (flèche du bas). Le clic droit fait la même chose, via la touche Utiliser. */
    public static final KeyMapping FOCUS_PHONE = new KeyMapping(
            "key.mcphone.focus", InputConstants.Type.KEYBOARD, InputConstants.KEY_DOWN, CATEGORY);

    private static boolean useWasDown;

    private PhoneKeys() {}

    private static boolean migrated;

    /** Ancien réglage par défaut (flèche du haut) jamais modifié par le joueur → nouvelle touche par défaut. */
    private static void migrateKeys(Minecraft mc) {
        if (migrated || mc.options == null) return;
        migrated = true;
        fr.zeffut.mcphone.client.data.PhoneData.Settings s = fr.zeffut.mcphone.client.data.PhoneData.get().settings;
        if (s.keysVersion >= 1) return;
        s.keysVersion = 1;
        //#if MC>=26.2
        if (TOGGLE_PHONE.matches(InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_UP))) {
        //#else
        //$$ if (TOGGLE_PHONE.saveString().equals(InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_UP).getName())) {
        //#endif
            TOGGLE_PHONE.setKey(TOGGLE_PHONE.getDefaultKey());
            KeyMapping.resetMapping();
            mc.options.save();
        }
        fr.zeffut.mcphone.client.data.PhoneData.save();
    }

    /**
     * Appelé quand le joueur fait clic droit (touche Utiliser) téléphone en main : bascule le mode
     * « regarder de près ». On ne réagit qu'à l'appui, pas à la répétition quand on maintient.
     */
    public static void onUsePressedWithPhone() {
        if (!useWasDown) PhoneState.toggleFocus();
        useWasDown = true;
    }

    /** Appelé à la fin de chaque tick client. */
    public static void onClientTick(Minecraft mc) {
        fr.zeffut.mcphone.update.UpdateManager.tick();
        migrateKeys(mc);
        while (TOGGLE_PHONE.consumeClick()) {
            if (mc.player != null && mc.gui.screen() == null) {
                PhoneState.toggle();
            }
        }
        while (FOCUS_PHONE.consumeClick()) {
            if (mc.player != null && mc.gui.screen() == null) {
                PhoneState.toggleFocus();
            }
        }
        useWasDown = mc.options.keyUse.isDown();
        Preload.tick(mc);
        PhoneState.tick(mc);
        Selfie.tick(mc);
        // Mode « de près » <-> écran qui libère la souris.
        if (PhoneState.isFocused() && mc.gui.screen() == null && mc.player != null) {
            mc.gui.setScreen(new PhoneScreen());
        } else if (!PhoneState.isFocused() && mc.gui.screen() instanceof PhoneScreen) {
            mc.gui.setScreen(null);
        }
        fr.zeffut.mcphone.client.ui.Battery.tick(PhoneState.isOpen());
        fr.zeffut.mcphone.client.net.PhoneNet.tick(mc);
        fr.zeffut.mcphone.client.net.Presence.tick(mc);
        fr.zeffut.mcphone.client.net.Chat.get().tick();
        fr.zeffut.mcphone.client.ui.PhoneOS.get().tick();
    }
}
