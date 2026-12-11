package fr.zeffut.mcphone.client;

import com.mojang.blaze3d.platform.InputConstants;
import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/** Touches du téléphone. L'enregistrement est fait par chaque loader. */
public final class PhoneKeys {
    /** Catégorie « Téléphone » du menu Commandes. Enregistrée par chaque loader (API différente). */
    public static final KeyMapping.Category CATEGORY = new KeyMapping.Category(PhoneMod.id("phone"));

    /** Sortir / ranger le téléphone (par défaut : flèche du haut, comme dans GTA). */
    public static final KeyMapping TOGGLE_PHONE = new KeyMapping(
            "key.mcphone.toggle", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UP, CATEGORY);

    private PhoneKeys() {}

    /** Appelé à la fin de chaque tick client. */
    public static void onClientTick(Minecraft mc) {
        while (TOGGLE_PHONE.consumeClick()) {
            if (mc.player != null && mc.screen == null) {
                PhoneState.toggle();
            }
        }
        PhoneState.tick(mc);
    }
}
