package fr.zeffut.mcphone.client;

import fr.zeffut.mcphone.client.ui.PhoneOS;
import fr.zeffut.mcphone.client.ui.Ui;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import com.mojang.blaze3d.platform.InputConstants;

/**
 * Écran (invisible) ouvert pendant le mode « regarder de près » : libère la souris et transmet
 * clics, molette et clavier au téléphone. Le téléphone 3D reste dessiné par le rendu de la main.
 */
public final class PhoneScreen extends Screen {
    public PhoneScreen() {
        super(Component.translatable("mcphone.screen"));
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        // Pas de fond : on voit le jeu et le téléphone.
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        super.extractRenderState(graphics, mouseX, mouseY, a);
    }

    private double[] map(double x, double y) {
        if (width <= 0 || height <= 0) return null;
        return PhoneProjection.toScreen(x / width, y / height);
    }

    private static boolean inside(double[] p) {
        return p != null && p[0] >= 0 && p[0] <= Ui.W && p[1] >= 0 && p[1] <= Ui.H;
    }

    @Override
    public void mouseMoved(double x, double y) {
        double[] p = map(x, y);
        if (inside(p)) PhoneOS.get().pointerMove(p[0], p[1]);
        else PhoneOS.get().pointerLeave();
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double[] p = map(event.x(), event.y());
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            if (inside(p)) PhoneOS.get().pointerDown(p[0], p[1]);
            else PhoneState.setFocused(false); // clic à côté : on baisse le téléphone
            return true;
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
            PhoneState.setFocused(false);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        double[] p = map(event.x(), event.y());
        if (p != null) PhoneOS.get().pointerMove(p[0], p[1]);
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            double[] p = map(event.x(), event.y());
            if (p != null) PhoneOS.get().pointerUp(p[0], p[1]);
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        PhoneOS.get().scroll(scrollY);
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        PhoneOS os = PhoneOS.get();
        boolean typing = os.focus != null;
        if (os.keyPressed(event.key(), event.modifiers())) return true;
        if (event.key() == InputConstants.KEY_ESCAPE) { PhoneState.setFocused(false); return true; }
        if (!typing) {
            if (PhoneKeys.TOGGLE_PHONE.matches(event)) { PhoneState.setOpen(false); return true; }
            if (PhoneKeys.FOCUS_PHONE.matches(event)) { PhoneState.setFocused(false); return true; }
        }
        return true;
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        int cp = event.codepoint();
        if (Character.isBmpCodePoint(cp)) PhoneOS.get().charTyped((char) cp);
        return true;
    }

    /**
     * 26.3 (SDL) : les caractères tapés n'arrivent que si la saisie de texte est activée.
     * On l'active tant qu'un champ du téléphone a le focus (comme le fait EditBox).
     */
    @Override
    public void tick() {
        super.tick();
        var tim = net.minecraft.client.Minecraft.getInstance().textInputManager();
        if (PhoneOS.get().focus != null) tim.startTextInput(this);
        else tim.stopTextInput(this);
    }

    /** Fichiers audio glissés sur la fenêtre du jeu : ajoutés à l'app Musique. */
    @Override
    public void onFilesDrop(java.util.List<java.nio.file.Path> paths) {
        if (paths.stream().noneMatch(p -> fr.zeffut.mcphone.client.music.Decoder.supported(p.getFileName().toString()))) return;
        PhoneOS os = PhoneOS.get();
        fr.zeffut.mcphone.client.apps.MusicApp music = os.app("music");
        if (os.current() != music) os.open("music");
        music.filesDropped(paths);
    }

    @Override
    public void removed() {
        net.minecraft.client.Minecraft.getInstance().textInputManager().stopTextInput(this);
        PhoneOS.get().pointerLeave();
        if (PhoneState.isFocused()) PhoneState.setFocused(false);
    }
}
