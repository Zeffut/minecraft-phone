package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.tr;

import com.mojang.blaze3d.platform.InputConstants;
import fr.zeffut.mcphone.client.PhoneState;
import fr.zeffut.mcphone.client.ui.*;
import fr.zeffut.mcphone.client.web.WebEngine;
import fr.zeffut.mcphone.client.web.WebView;
import net.minecraft.client.Minecraft;

import java.awt.*;

/**
 * Base des apps qui affichent de vraies pages web (Navigateur, YouTube) : écran d'installation du moteur,
 * vue Chromium dessinée par la carte graphique, tactile, molette et clavier transmis à la page.
 */
public abstract class WebApp extends App {
    protected WebView view;
    private boolean shown;
    private double vx, vy, vw, vh;
    private double mx = Double.NaN, my = Double.NaN;
    private boolean touching;
    private Boolean darkApplied;

    protected WebApp(String id, String name) { super(id, name); }

    /** Adresse chargée à la création de la vue. */
    protected abstract String startUrl();

    /** Couleur derrière la page (avant la première image, marges). */
    protected Color pageColor() { return Ui.dark() ? new Color(0x0F0F0F) : Color.WHITE; }

    @Override public Color background() { return pageColor(); }

    @Override
    public void onOpen() {
        if (WebEngine.installed() && WebEngine.state() == WebEngine.State.IDLE) WebEngine.start();
    }

    @Override
    public void onClose() { hide(); touching = false; }

    @Override
    public void tick() {
        if (view == null) return;
        if (shown && (!PhoneState.isOpen() || PhoneOS.peek() == null || PhoneOS.peek().current() != this)) hide();
        if (shown) view.tick();
    }

    private void hide() {
        if (view != null && shown) view.setVisible(false);
        shown = false;
    }

    @Override public boolean animating() {
        WebEngine.State s = WebEngine.state();
        return s == WebEngine.State.DOWNLOADING || s == WebEngine.State.EXTRACTING || s == WebEngine.State.STARTING
                || view != null && view.loading();
    }

    /** Le moteur est prêt et la vue existe. */
    protected boolean engineReady() { return WebEngine.ready(); }

    /** Dessine la page dans ce rectangle (repère de l'app), ou l'écran d'installation du moteur. */
    protected void drawPage(Graphics2D g, Ctx ctx, double x, double y, double w, double h) {
        Ui.fill(g, pageColor(), x, y, w, h, 0);
        if (!WebEngine.ready()) { drawEngine(g, ctx, x, y, w, h); return; }
        ensureView(w, h);
        if (!shown) { shown = true; view.setVisible(true); }
        boolean dark = Ui.dark();
        if (darkApplied == null || darkApplied != dark) { darkApplied = dark; view.colorScheme(dark); }
        view.resize((int) Math.round(w), (int) Math.round(h));
        vx = x; vy = y; vw = w; vh = h;
        mx = ctx.mouseX; my = ctx.mouseY;
        if (view.hasFrame())
            PhoneOS.get().texture(g, view.texture(), view.textureWidth() / (double) Math.max(1, view.textureHeight()), x, y, w, h);
        ctx.press(x, y, w, h, new Ctx.Press() {
            @Override public void down(double px, double py) { touching = true; view.touch("touchStart", px - vx, py - vy); }
            @Override public void move(double px, double py) { if (touching) view.touch("touchMove", clampX(px), clampY(py)); }
            @Override public void up(double px, double py, boolean cancel) {
                if (!touching) return;
                touching = false;
                view.touch(cancel ? "touchCancel" : "touchEnd", clampX(px), clampY(py));
            }
        });
    }

    /** Crée la vue si besoin (sans l'afficher). */
    protected void ensureView(double w, double h) {
        if (view != null || !WebEngine.ready()) return;
        view = new WebView(startUrl(), (int) Math.round(w), (int) Math.round(h));
        onViewCreated();
    }

    /** La page n'est plus affichée (ex. page d'accueil du navigateur par-dessus) : vidéos en pause. */
    protected void hidePage() { hide(); }

    private double clampX(double px) { return Math.max(0, Math.min(vw - 0.5, px - vx)); }
    private double clampY(double py) { return Math.max(0, Math.min(vh - 0.5, py - vy)); }

    /** Appelée une fois la vue créée. */
    protected void onViewCreated() {}

    /** Écran du moteur web : proposition de téléchargement, avancement, erreurs. */
    protected void drawEngine(Graphics2D g, Ctx ctx, double x, double y, double w, double h) {
        WebEngine.State st = WebEngine.state();
        boolean installed = WebEngine.installed();
        double cy = y + h * 0.30;
        Ui.drawImage(g, Ui.icon(id), Ui.W / 2.0 - 36, cy - 36, 72, 72);
        Color t1 = Ui.text(), t2 = Ui.text2();
        double ty = cy + 64;
        Ui.text(g, label(), Ui.W / 2.0, ty, Ui.font(700, 20), t1, Ui.Align.CENTER);
        ty += 26;
        String msg;
        switch (st) {
            case UNSUPPORTED -> msg = tr("Le navigateur n'est pas encore disponible sur ce système (Windows et Linux 64 bits seulement).");
            case ERROR -> msg = tr("Le moteur web n'a pas pu démarrer.") + (WebEngine.error() != null ? "\n" + WebEngine.error() : "");
            case DOWNLOADING -> msg = tr("Téléchargement du moteur web…");
            case EXTRACTING -> msg = tr("Installation du moteur web…");
            case STARTING -> msg = tr("Démarrage du moteur web…");
            default -> msg = installed ? tr("Démarrage du moteur web…")
                    : tr("Pour afficher de vrais sites, le téléphone utilise Chromium, le moteur de Google Chrome. Il est téléchargé une seule fois (environ 150 Mo) et sert à toutes tes instances du jeu.");
        }
        for (String para : msg.split("\n")) {
            for (String l : Ui.wrap(g, para, Ui.font(400, 13), 230)) {
                Ui.text(g, l, Ui.W / 2.0, ty, Ui.font(400, 13), t2, Ui.Align.CENTER);
                ty += 17;
            }
        }
        ty += 14;
        if (st == WebEngine.State.DOWNLOADING || st == WebEngine.State.EXTRACTING || st == WebEngine.State.STARTING) {
            double p = st == WebEngine.State.DOWNLOADING ? WebEngine.progress() : -1;
            double bw = 200, bx = Ui.W / 2.0 - bw / 2;
            Ui.fill(g, Ui.card2(), bx, ty, bw, 6, 3);
            if (p >= 0) Ui.fill(g, Ui.ACCENT, bx, ty, Math.max(6, bw * p), 6, 3);
            else {
                double t = (ctx.time * 0.8) % 1;
                double sx = bx + (bw - 60) * (0.5 - 0.5 * Math.cos(t * Math.PI * 2));
                Ui.fill(g, Ui.ACCENT, sx, ty, 60, 6, 3);
            }
            if (st == WebEngine.State.DOWNLOADING && WebEngine.total() > 0) {
                String s = tr("%d %% · %d / %d Mo", (int) Math.round(p * 100), WebEngine.downloaded() >> 20, WebEngine.total() >> 20);
                Ui.text(g, s, Ui.W / 2.0, ty + 26, Ui.font(500, 12), t2, Ui.Align.CENTER);
            }
        } else if (st == WebEngine.State.ERROR) {
            pill(g, ctx, tr("Réessayer"), Ui.W / 2.0 - 70, ty, 140, 36, Ui.ACCENT, Color.WHITE, WebEngine::start);
        } else if (st == WebEngine.State.IDLE && !installed) {
            pill(g, ctx, tr("Télécharger (150 Mo)"), Ui.W / 2.0 - 90, ty, 180, 38, Ui.ACCENT, Color.WHITE, WebEngine::start);
        } else if (st == WebEngine.State.IDLE) {
            WebEngine.start();
        }
    }

    // ---- Entrées ------------------------------------------------------------------------------------

    @Override
    public void onScroll(double dy) {
        if (view == null || !shown) { super.onScroll(dy); return; }
        double px = Double.isNaN(mx) ? vw / 2 : Math.max(0, Math.min(vw, mx - vx));
        double py = Double.isNaN(my) ? vh / 2 : Math.max(0, Math.min(vh, my - vy));
        view.wheel(px, py, dy * 2.5);
    }

    @Override
    public boolean typing() { return view != null && shown && view.editing(); }

    @Override
    public boolean back() {
        if (view != null && shown && view.fullscreen()) { view.run("document.exitFullscreen&&document.exitFullscreen()"); return true; }
        if (view != null && shown && view.canGoBack()) { view.back(); return true; }
        return false;
    }

    @Override
    public boolean keyPressed(int key, int mods) {
        if (view == null || !shown) return false;
        boolean ctrl = (mods & (InputConstants.MOD_CONTROL | InputConstants.MOD_SUPER)) != 0;
        boolean shift = (mods & InputConstants.MOD_SHIFT) != 0;
        int m = (ctrl ? 2 : 0) | (shift ? 8 : 0);
        if (view.editing()) {
            switch (key) {
                case InputConstants.KEY_ESCAPE -> { view.blur(); return true; }
                case InputConstants.KEY_BACKSPACE -> view.key(8, "Backspace", "Backspace", m, null);
                case InputConstants.KEY_DELETE -> view.key(46, "Delete", "Delete", m, null);
                case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> view.key(13, "Enter", "Enter", m, null);
                case InputConstants.KEY_TAB -> view.key(9, "Tab", "Tab", m, null);
                case InputConstants.KEY_LEFT -> view.key(37, "ArrowLeft", "ArrowLeft", m, null);
                case InputConstants.KEY_UP -> view.key(38, "ArrowUp", "ArrowUp", m, null);
                case InputConstants.KEY_RIGHT -> view.key(39, "ArrowRight", "ArrowRight", m, null);
                case InputConstants.KEY_DOWN -> view.key(40, "ArrowDown", "ArrowDown", m, null);
                case InputConstants.KEY_HOME -> view.key(36, "Home", "Home", m, null);
                case InputConstants.KEY_END -> view.key(35, "End", "End", m, null);
                default -> {
                    if (ctrl) {
                        switch (key) {
                            case InputConstants.KEY_V -> view.insertText(Minecraft.getInstance().keyboardHandler.getClipboard());
                            case InputConstants.KEY_A -> view.key(65, "a", "KeyA", 2, "selectAll");
                            case InputConstants.KEY_C -> view.key(67, "c", "KeyC", 2, "copy");
                            case InputConstants.KEY_X -> view.key(88, "x", "KeyX", 2, "cut");
                            case InputConstants.KEY_Z -> view.key(90, "z", "KeyZ", 2, shift ? "redo" : "undo");
                            default -> { }
                        }
                    }
                }
            }
            return true; // la touche va au champ de la page, pas au jeu (W ne range pas le téléphone)
        }
        switch (key) {
            case InputConstants.KEY_UP -> view.key(38, "ArrowUp", "ArrowUp", m, null);
            case InputConstants.KEY_DOWN -> view.key(40, "ArrowDown", "ArrowDown", m, null);
            case InputConstants.KEY_LEFT -> view.key(37, "ArrowLeft", "ArrowLeft", m, null);
            case InputConstants.KEY_RIGHT -> view.key(39, "ArrowRight", "ArrowRight", m, null);
            case InputConstants.KEY_PAGEUP -> view.key(33, "PageUp", "PageUp", m, null);
            case InputConstants.KEY_PAGEDOWN -> view.key(34, "PageDown", "PageDown", m, null);
            case InputConstants.KEY_SPACE -> view.key(32, " ", "Space", m, null);
            default -> { return false; }
        }
        return true;
    }

    @Override
    public boolean charTyped(char c) {
        if (view == null || !shown || !view.editing() || c < 32 || c == 127) return false;
        view.insertText(String.valueOf(c));
        return true;
    }
}
