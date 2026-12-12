package fr.zeffut.mcphone.client.ui;
import static fr.zeffut.mcphone.client.ui.I18n.tr;

import java.awt.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Centre de notifications : glisser depuis le haut (moitié gauche). Historique des notifications reçues. */
final class NotificationCenter {
    record Item(String app, String title, String body, long at) {}

    static final List<Item> history = new ArrayList<>();

    private NotificationCenter() {}

    static void add(String app, String title, String body) {
        history.add(0, new Item(app, title, body, System.currentTimeMillis()));
        while (history.size() > 30) history.remove(history.size() - 1);
    }

    static void render(Graphics2D g, Ctx c, PhoneOS os, double anim) {
        double e = 1 - Math.pow(1 - anim, 3);
        double top = -(1 - e) * Ui.H;
        // Fond « écran verrouillé » : fond d'écran assombri.
        Shape oldClip = g.getClip();
        g.clip(new Rectangle.Double(0, 0, Ui.W, top + Ui.H));
        g.translate(0, top);
        Wallpapers.draw(g);
        Ui.fill(g, new Color(8, 10, 18, 170), 0, 0, Ui.W, Ui.H, 0);
        c.button(0, 0, Ui.W, Ui.H, () -> {}); // absorbe les clics

        String date = LocalDate.now().format(DateTimeFormatter.ofPattern(I18n.tr("EEEE d MMMM"), I18n.locale()));
        date = Character.toUpperCase(date.charAt(0)) + date.substring(1);
        Ui.text(g, date, Ui.W / 2.0, 78, Ui.font(600, 15), new Color(255, 255, 255, 220), Ui.Align.CENTER);
        Ui.text(g, os.clock(), Ui.W / 2.0, 150, Ui.font(700, 72), Color.WHITE, Ui.Align.CENTER);

        double y = 188;
        if (history.isEmpty()) {
            Ui.text(g, tr("Aucune notification"), Ui.W / 2.0, y + 40, Ui.font(600, 14), new Color(255, 255, 255, 200), Ui.Align.CENTER);
        } else {
            Ui.text(g, tr("Notifications"), 18, y + 10, Ui.font(700, 17), Color.WHITE);
            Ui.fill(g, new Color(255, 255, 255, 60), Ui.W - 74, y - 6, 58, 24, 12);
            Ui.text(g, tr("Effacer"), Ui.W - 45, y + 10, Ui.font(600, 11), Color.WHITE, Ui.Align.CENTER);
            c.button(Ui.W - 78, y - 10, 66, 32, () -> { history.clear(); PhoneOS.get().click(); });
            y += 26;
            int shown = 0;
            for (Item it : new ArrayList<>(history)) {
                if (y + 68 > Ui.H - 70) break;
                // Carte en verre : claire, ou sombre avec le mode sombre.
                boolean dk = Ui.dark();
                Ui.fill(g, dk ? new Color(38, 38, 42, 230) : new Color(250, 250, 252, 225), 10, y, Ui.W - 20, 62, 18);
                Ui.drawImage(g, Ui.icon(it.app), 20, y + 12, 38, 38);
                Ui.text(g, Ui.ellipsize(g, it.title, Ui.font(600, 13), 150), 68, y + 26, Ui.font(600, 13), dk ? Color.WHITE : new Color(0x1C1C1E));
                Ui.text(g, ago(it.at), Ui.W - 22, y + 26, Ui.font(400, 10), dk ? new Color(0x98989F) : new Color(0x6C6C70), Ui.Align.RIGHT);
                Ui.text(g, Ui.ellipsize(g, it.body, Ui.font(400, 12), 186), 68, y + 44, Ui.font(400, 12), dk ? new Color(0xD1D1D6) : new Color(0x3A3A3F));
                Item item = it;
                c.button(10, y, Ui.W - 20, 62, () -> { history.remove(item); os.closePanels(); os.open(item.app); });
                y += 70;
                shown++;
            }
            if (shown < history.size()) {
                Ui.text(g, tr("+ %d autres", history.size() - shown), Ui.W / 2.0, y + 14, Ui.font(600, 12), new Color(255, 255, 255, 200), Ui.Align.CENTER);
            }
        }
        Ui.fill(g, Color.WHITE, Ui.W / 2.0 - 50, Ui.H - 9, 100, 4.5, 2.25);
        g.translate(0, -top);
        g.setClip(oldClip);
    }

    private static String ago(long at) {
        long s = (System.currentTimeMillis() - at) / 1000;
        if (s < 60) return "maintenant";
        if (s < 3600) return tr("il y a %d min", s / 60);
        return tr("il y a %d h", s / 3600);
    }
}
