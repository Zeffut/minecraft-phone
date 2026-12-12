package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.tr;

import fr.zeffut.mcphone.client.ui.App;
import fr.zeffut.mcphone.client.ui.Ctx;
import fr.zeffut.mcphone.client.ui.Ui;

import java.awt.*;

/** App en ligne pas encore disponible dans cette version. */
public final class PlaceholderApp extends App {
    public PlaceholderApp(String id, String name) { super(id, name); }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        Ui.drawImage(g, Ui.icon(id), Ui.W / 2.0 - 40, 170, 80, 80);
        empty(g, label(), tr("Cette app arrive avec la mise à jour en ligne du téléphone (SMS, appels, appels vidéo…)."), 290);
    }
}
