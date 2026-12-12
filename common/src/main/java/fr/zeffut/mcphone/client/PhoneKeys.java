package fr.zeffut.mcphone.client;

import com.mojang.blaze3d.platform.InputConstants;
import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

/** Touches du téléphone. L'enregistrement est fait par chaque loader. */
public final class PhoneKeys {
    /** Catégorie « Téléphone » du menu Commandes. Enregistrée par chaque loader (API différente). */
    public static final KeyMapping.Category CATEGORY = new KeyMapping.Category(PhoneMod.id("phone"));

    /** Sortir / ranger le téléphone (par défaut : flèche du haut, comme dans GTA). */
    public static final KeyMapping TOGGLE_PHONE = new KeyMapping(
            "key.mcphone.toggle", InputConstants.Type.KEYBOARD, InputConstants.KEY_UP, CATEGORY);

    /** « Regarder de près » (flèche du bas). Le clic droit fait la même chose, via la touche Utiliser. */
    public static final KeyMapping FOCUS_PHONE = new KeyMapping(
            "key.mcphone.focus", InputConstants.Type.KEYBOARD, InputConstants.KEY_DOWN, CATEGORY);

    private static boolean useWasDown;

    private PhoneKeys() {}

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
