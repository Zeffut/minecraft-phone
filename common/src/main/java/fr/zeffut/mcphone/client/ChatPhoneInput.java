package fr.zeffut.mcphone.client;

import fr.zeffut.mcphone.client.ui.PhoneOS;
import fr.zeffut.mcphone.client.ui.Ui;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;

/**
 * Chat ouvert (souris libre) : le téléphone tenu en main, même en petit, se manipule à la souris.
 * Clics, glissés et molette qui tombent sur l'écran du téléphone lui sont transmis ; le reste va au chat.
 */
public final class ChatPhoneInput {
    private static boolean capturing;

    private ChatPhoneInput() {}

    /** Le téléphone est-il manipulable depuis cet écran ? */
    public static boolean active(Screen screen) {
        return screen instanceof ChatScreen && fr.zeffut.mcphone.client.data.PhoneData.get().settings.chatTouch && PhoneState.isOpen() && !PhoneState.isFocused() && PhoneState.progress() > 0.9f;
    }

    private static double[] map(Screen screen, double x, double y) {
        if (screen.width <= 0 || screen.height <= 0) return null;
        return PhoneProjection.toScreen(x / screen.width, y / screen.height);
    }

    private static boolean inside(double[] p) {
        return p != null && p[0] >= 0 && p[0] <= Ui.W && p[1] >= 0 && p[1] <= Ui.H;
    }

    /** @return true si le clic est pour le téléphone (le chat ne le reçoit pas). */
    public static boolean click(Screen screen, double x, double y, int button) {
        if (button == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT && PhoneOverlay.click(screen, x, y)) return true;
        if (!active(screen) || button != com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT) return false;
        double[] p = map(screen, x, y);
        if (!inside(p)) return false;
        PhoneOS.get().pointerDown(p[0], p[1]);
        capturing = true;
        return true;
    }

    public static boolean release(Screen screen, double x, double y) {
        if (PhoneOverlay.release(screen, x, y)) return true;
        if (!capturing) return false;
        capturing = false;
        double[] p = map(screen, x, y);
        if (p != null) PhoneOS.get().pointerUp(p[0], p[1]);
        else PhoneOS.get().pointerLeave();
        return true;
    }

    public static boolean drag(Screen screen, double x, double y) {
        if (PhoneOverlay.drag(x, y)) return true;
        if (!capturing) return false;
        double[] p = map(screen, x, y);
        if (p != null) PhoneOS.get().pointerMove(p[0], p[1]);
        return true;
    }

    /** Survol (curseur au-dessus du téléphone) ; le chat reçoit toujours le mouvement. */
    public static void move(Screen screen, double x, double y) {
        if (capturing || !active(screen)) return;
        double[] p = map(screen, x, y);
        if (inside(p)) PhoneOS.get().pointerMove(p[0], p[1]);
        else PhoneOS.get().pointerLeave();
    }

    public static boolean scroll(Screen screen, double x, double y, double amount) {
        if (!active(screen) || !inside(map(screen, x, y))) return false;
        PhoneOS.get().scroll(amount);
        return true;
    }
}
