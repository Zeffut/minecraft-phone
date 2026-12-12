package fr.zeffut.mcphone.compat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.net.URI;
import java.nio.file.Path;

/** Ouverture de liens/dossiers et saisie de texte selon la version du jeu. */
public final class Sys {
    private Sys() {}

    public static void openUri(URI uri) {
        //#if MC>=26.3
        com.mojang.blaze3d.Blaze3D.openUri(uri);
        //#else
        //$$ net.minecraft.util.Util.getPlatform().openUri(uri);
        //#endif
    }

    public static void openPath(Path path) {
        //#if MC>=26.3
        com.mojang.blaze3d.Blaze3D.openPath(path);
        //#else
        //$$ net.minecraft.util.Util.getPlatform().openPath(path);
        //#endif
    }

    /** Active / désactive la saisie de texte (clavier virtuel, IME) pour cet écran. */
    public static void textInput(Screen screen, boolean on) {
        var tim = Minecraft.getInstance().textInputManager();
        //#if MC>=26.3
        if (on) tim.startTextInput(screen);
        else tim.stopTextInput(screen);
        //#else
        //$$ if (on) tim.startTextInput();
        //$$ else tim.stopTextInput();
        //#endif
    }
}
