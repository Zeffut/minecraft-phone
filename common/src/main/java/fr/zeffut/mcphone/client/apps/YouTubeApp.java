package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.ui.*;

import java.awt.*;

/** YouTube en version mobile, plein écran dans le téléphone (vraie page m.youtube.com dans Chromium). */
public final class YouTubeApp extends WebApp {
    public static final String HOME = "https://m.youtube.com/";

    public YouTubeApp() { super("youtube", N_("YouTube")); }

    @Override protected String startUrl() { return HOME; }

    @Override public boolean lightStatusBar() { return Ui.dark() || view != null && view.fullscreen(); }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, pageColor(), 0, 0, Ui.W, Ui.H, 0);
        if (view != null && view.fullscreen()) {
            Ui.fill(g, Color.BLACK, 0, 0, Ui.W, Ui.H, 0);
            drawPage(g, ctx, 0, 0, Ui.W, Ui.H);
            return;
        }
        // Sous la barre d'état ; en bas, la place de la barre d'accueil (geste pour revenir à l'écran d'accueil).
        drawPage(g, ctx, 0, 44, Ui.W, Ui.H - 44 - 22);
    }

    @Override
    public boolean back() {
        if (super.back()) return true;
        return false;
    }
}
