package fr.zeffut.mcphone.client.ui;

import net.minecraft.client.Minecraft;
import com.mojang.blaze3d.platform.InputConstants;

import java.awt.*;
import java.util.List;
import java.util.function.Consumer;

/**
 * Champ de saisie (une ou plusieurs lignes) piloté par le clavier physique.
 * Un seul champ a le focus à la fois ({@link PhoneOS#focus}).
 */
public final class TextField {
    public String text = "";
    public int cursor;
    public final boolean multiline;
    public int maxLength = 2000;
    public String placeholder = "";
    /** Appelé sur Entrée (une ligne) ou Ctrl+Entrée (plusieurs lignes). */
    public Consumer<String> onSubmit;
    public Runnable onChange;
    /** Tout le texte est sélectionné (ex. adresse du navigateur) : la prochaine saisie le remplace. */
    public boolean selected;

    public TextField(boolean multiline) { this.multiline = multiline; }

    public void set(String s) { text = s == null ? "" : s; cursor = text.length(); }

    public boolean focused() { return PhoneOS.get().focus == this; }

    public void focus() { PhoneOS.get().focus = this; cursor = text.length(); selected = false; }

    public boolean keyPressed(int key, int mods) {
        boolean ctrl = (mods & (InputConstants.MOD_CONTROL | InputConstants.MOD_SUPER)) != 0;
        if (selected) {
            switch (key) {
                case InputConstants.KEY_BACKSPACE, InputConstants.KEY_DELETE -> { selected = false; text = ""; cursor = 0; changed(); return true; }
                case InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT, InputConstants.KEY_HOME, InputConstants.KEY_END -> selected = false;
                default -> { }
            }
        }
        switch (key) {
            case InputConstants.KEY_BACKSPACE -> {
                if (cursor > 0) {
                    int from = cursor - 1;
                    if (ctrl) { from = cursor; while (from > 0 && text.charAt(from - 1) == ' ') from--; while (from > 0 && text.charAt(from - 1) != ' ') from--; }
                    text = text.substring(0, from) + text.substring(cursor);
                    cursor = from;
                    changed();
                }
                return true;
            }
            case InputConstants.KEY_DELETE -> {
                if (cursor < text.length()) { text = text.substring(0, cursor) + text.substring(cursor + 1); changed(); }
                return true;
            }
            case InputConstants.KEY_LEFT -> { cursor = Math.max(0, cursor - 1); return true; }
            case InputConstants.KEY_RIGHT -> { cursor = Math.min(text.length(), cursor + 1); return true; }
            case InputConstants.KEY_HOME -> { cursor = multiline ? text.lastIndexOf('\n', cursor - 1) + 1 : 0; return true; }
            case InputConstants.KEY_END -> {
                int nl = multiline ? text.indexOf('\n', cursor) : -1;
                cursor = nl < 0 ? text.length() : nl;
                return true;
            }
            case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
                if (multiline && !ctrl) { insert("\n"); return true; }
                if (onSubmit != null) onSubmit.accept(text);
                return true;
            }
            case InputConstants.KEY_V -> {
                if (ctrl) { insert(Minecraft.getInstance().keyboardHandler.getClipboard()); return true; }
                return false;
            }
            case InputConstants.KEY_C -> {
                if (ctrl) { Minecraft.getInstance().keyboardHandler.setClipboard(text); return true; }
                return false;
            }
            default -> { return false; }
        }
    }

    public boolean charTyped(char c) {
        if (c < 32 || c == 127) return false;
        insert(String.valueOf(c));
        return true;
    }

    public void insert(String s) {
        if (s == null || s.isEmpty()) return;
        if (selected) { selected = false; text = ""; cursor = 0; }
        if (!multiline) s = s.replace('\n', ' ');
        s = s.replace("\r", "").replace("\t", "  ");
        int room = maxLength - text.length();
        if (room <= 0) return;
        if (s.length() > room) s = s.substring(0, room);
        text = text.substring(0, cursor) + s + text.substring(cursor);
        cursor += s.length();
        changed();
    }

    private void changed() { if (onChange != null) onChange.run(); }

    /**
     * Dessine le champ (texte + curseur clignotant) dans la zone, et le rend cliquable pour prendre le focus.
     * Pour un champ multi-lignes, retourne la hauteur du texte.
     */
    public double draw(Graphics2D g, Ctx ctx, double x, double y, double w, double h, Font f, Color color) {
        ctx.button(x, y, w, h, this::focus);
        FontMetrics fm = g.getFontMetrics(f);
        double lh = fm.getHeight() * 1.05;
        boolean blink = focused() && ((long) (ctx.time * 2) % 2 == 0);
        if (text.isEmpty()) {
            Ui.text(g, I18n.tr(placeholder), x, y + fm.getAscent(), f, Ui.text2());
            if (blink) Ui.fill(g, Ui.ACCENT, x, y + 1, 1.5, fm.getAscent() + 2, 0);
            return lh;
        }
        if (!multiline) {
            // Défile horizontalement pour garder le curseur visible.
            double cw = fm.stringWidth(text.substring(0, cursor));
            double shift = Math.max(0, cw - (w - 6));
            Shape old = g.getClip();
            g.clip(new Rectangle.Double(x, y - 2, w, h + 4));
            if (selected && focused()) Ui.fill(g, Ui.alpha(Ui.ACCENT, 0.3), x - shift - 1, y - 1, fm.stringWidth(text) + 2, fm.getAscent() + 5, 2);
            Ui.text(g, text, x - shift, y + fm.getAscent(), f, color);
            if (blink) Ui.fill(g, Ui.ACCENT, x + cw - shift, y + 1, 1.5, fm.getAscent() + 2, 0);
            g.setClip(old);
            return lh;
        }
        // Plusieurs lignes : on découpe en conservant la position du curseur.
        List<String> lines = Ui.wrap(g, text, f, w);
        int consumed = 0;
        double yy = y;
        boolean drawn = false;
        for (String line : lines) {
            Ui.text(g, line, x, yy + fm.getAscent(), f, color);
            int end = consumed + line.length();
            if (!drawn && blink && cursor >= consumed && cursor <= end) {
                double cx = x + fm.stringWidth(text.substring(consumed, Math.min(cursor, text.length())).replace("\n", ""));
                Ui.fill(g, Ui.ACCENT, cx, yy + 1, 1.5, fm.getAscent() + 2, 0);
                drawn = true;
            }
            consumed = end;
            if (consumed < text.length() && (text.charAt(consumed) == '\n')) consumed++;
            yy += lh;
        }
        return yy - y;
    }
}
