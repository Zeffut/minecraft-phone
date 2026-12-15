package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.ui.*;

import java.awt.*;

/** ChatGPT (vraie page chatgpt.com dans Chromium), plein écran dans le téléphone ; dictée au micro du téléphone. */
public final class ChatGptApp extends WebApp {
    public static final String HOME = "https://chatgpt.com/";

    public ChatGptApp() { super("chatgpt", N_("ChatGPT")); }

    @Override protected String startUrl() { return HOME; }

    @Override public boolean lightStatusBar() { return Ui.dark(); }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, pageColor(), 0, 0, Ui.W, Ui.H, 0);
        // Sous la barre d'état ; en bas, la place de la barre d'accueil.
        drawPage(g, ctx, 0, 44, Ui.W, Ui.H - 44 - 22);
    }
}
