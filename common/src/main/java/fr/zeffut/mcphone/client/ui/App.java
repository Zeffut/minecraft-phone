package fr.zeffut.mcphone.client.ui;
import static fr.zeffut.mcphone.client.ui.I18n.tr;

import java.awt.*;

/**
 * Une application du téléphone. Le dessin est « immédiat » : à chaque image, {@link #render} dessine
 * l'app et déclare ses zones cliquables via {@link Ctx#button}.
 */
public abstract class App {
    public final String id;
    /** Nom de l'app en français (clé de traduction) ; afficher {@link #label()}. */
    public final String frName;
    protected final Scroller scroll = new Scroller();

    protected App(String id, String name) {
        this.id = id;
        this.frName = name;
    }

    /** Nom de l'app dans la langue du téléphone. */
    public String label() { return I18n.tr(frName); }

    /** Dessine l'app sur tout l'écran (0..W, 0..H). La barre d'état est dessinée par-dessus. */
    public abstract void render(Graphics2D g, Ctx ctx);

    /** Appelée à l'ouverture de l'app (depuis l'écran d'accueil). */
    public void onOpen() {}

    /** Appelée quand l'app est quittée. */
    public void onClose() {}

    /** Tick client (20 / s), même quand l'app n'est pas affichée. */
    public void tick() {}

    /** Retour : true si l'app a géré (ex. revenir à la liste), false pour revenir à l'accueil. */
    public boolean back() { return false; }

    public void onScroll(double dy) { scroll.scrollBy(dy); }

    /**
     * Glisser au doigt dans l'app (balayage d'une ligne, photo suivante…). Appelé au premier mouvement franc :
     * retourner true pour prendre le geste ({@code horizontal} = mouvement surtout horizontal). Sinon défilement normal.
     */
    public boolean dragStart(double x, double y, boolean horizontal) { return false; }

    /** Déplacement depuis le point d'appui (points). */
    public void drag(double dx, double dy) {}

    /** Doigt levé, avec sa vitesse (points / s). */
    public void dragEnd(double vx, double vy) {}

    /** true pendant une animation de l'app : l'écran est redessiné à pleine cadence. */
    public boolean animating() { return false; }

    /** Touche clavier (codes GLFW). true si consommée. */
    public boolean keyPressed(int key, int mods) { return false; }

    public boolean charTyped(char c) { return false; }

    /** Un champ de saisie propre à l'app (ex. page web) attend du texte : le clavier va à l'app. */
    public boolean typing() { return false; }

    /** La barre d'état doit-elle être claire (texte blanc) ? */
    public boolean lightStatusBar() { return Ui.dark(); }

    /** Raccourci du menu d'appui long sur l'icône. */
    public record Shortcut(String label, String glyph, Runnable action) {}

    /** Raccourcis proposés par appui long sur l'icône (en plus de « Ouvrir »). */
    public java.util.List<Shortcut> shortcuts() { return java.util.List.of(); }

    /** Couleur de fond de l'app (utilisée pendant l'animation d'ouverture). */
    public Color background() { return Ui.bg(); }

    // ---- Éléments d'interface communs -----------------------------------------------------------

    /** En-tête « grand titre » façon iOS avec bouton retour optionnel. Retourne le y du contenu. */
    protected double header(Graphics2D g, Ctx ctx, String title, String backLabel, Runnable onBack) {
        double y = 44;
        if (backLabel != null) {
            Ui.glyph(g, "back", Ui.ACCENT, 8, y + 2, 18);
            Ui.text(g, backLabel, 26, y + 16, Ui.font(400, 14), Ui.ACCENT);
            ctx.button(0, y - 4, 110, 30, onBack);
            y += 26;
        }
        Font tf = Ui.fit(g, title, 700, 26, 18, Ui.W - 32);
        Ui.text(g, Ui.ellipsize(g, title, tf, Ui.W - 32), 16, y + 30, tf, Ui.text());
        return y + 44;
    }

    /** Barre de titre compacte (centrée) avec retour. */
    protected double navBar(Graphics2D g, Ctx ctx, String title, String backLabel, Runnable onBack) {
        double y = 44;
        Ui.text(g, Ui.ellipsize(g, title, Ui.font(600, 15), 150), Ui.W / 2.0, y + 18, Ui.font(600, 15), Ui.text(), Ui.Align.CENTER);
        if (backLabel != null) {
            Ui.glyph(g, "back", Ui.ACCENT, 6, y + 4, 18);
            Ui.text(g, backLabel, 24, y + 18, Ui.font(400, 14), Ui.ACCENT);
            ctx.button(0, y - 4, 90, 32, onBack);
        }
        return y + 34;
    }

    /** Bouton rond avec pictogramme. */
    protected void roundButton(Graphics2D g, Ctx ctx, String glyph, double cx, double cy, double r, Color bg, Color fg, Runnable action) {
        Ui.circle(g, bg, cx, cy, r);
        Ui.glyph(g, glyph, fg, cx - r * 0.55, cy - r * 0.55, r * 1.1);
        ctx.button(cx - r, cy - r, r * 2, r * 2, action);
    }

    /** Bouton « pilule » avec texte. */
    protected void pill(Graphics2D g, Ctx ctx, String label, double x, double y, double w, double h, Color bg, Color fg, Runnable action) {
        // Traductions plus longues : la pastille s'élargit autour de son centre, puis le texte rétrécit.
        double need = Ui.width(g, label, Ui.font(600, 14)) + 24;
        if (need > w) { double nw = Math.min(need, Ui.W - 20); x = Math.max(10, Math.min(Ui.W - 10 - nw, x - (nw - w) / 2)); w = nw; }
        Font pf = Ui.fit(g, label, 600, 14, 10, w - 16);
        Ui.fill(g, bg, x, y, w, h, h / 2);
        Ui.text(g, Ui.ellipsize(g, label, pf, w - 16), x + w / 2, y + h / 2 + 5, pf, fg, Ui.Align.CENTER);
        ctx.button(x, y, w, h, action);
    }

    /**
     * Pour les apps en ligne : si le relais n'est pas joignable, dessine un écran d'attente et retourne false.
     */
    protected boolean requireOnline(Graphics2D g, Ctx ctx, double y) {
        fr.zeffut.mcphone.client.net.PhoneNet.Status st = fr.zeffut.mcphone.client.net.PhoneNet.status();
        if (st == fr.zeffut.mcphone.client.net.PhoneNet.Status.ONLINE && fr.zeffut.mcphone.client.net.Online.get().me != null) return true;
        if (st == fr.zeffut.mcphone.client.net.PhoneNet.Status.CONNECTING) {
            empty(g, tr("Connexion…"), tr("Connexion au réseau du téléphone."), y + 140);
            return false;
        }
        String why = fr.zeffut.mcphone.client.net.PhoneNet.error();
        empty(g, tr("Pas de réseau"), (why == null || why.isEmpty() ? tr("Le relais en ligne est injoignable.") : I18n.trMsg(why))
                + (st == fr.zeffut.mcphone.client.net.PhoneNet.Status.ERROR ? "" : " " + tr("Nouvelle tentative automatique.")), y + 140);
        pill(g, ctx, tr("Réessayer"), Ui.W / 2.0 - 60, y + 210, 120, 34, Ui.ACCENT, Color.WHITE, fr.zeffut.mcphone.client.net.PhoneNet::retry);
        return false;
    }

    /** Petit bandeau d'erreur en bas de l'écran (erreur récente du relais). */
    protected void errorToast(Graphics2D g) {
        String e = fr.zeffut.mcphone.client.net.Online.get().recentError();
        if (e == null) return;
        // Sur plusieurs lignes si besoin (les messages du relais peuvent être longs).
        java.util.List<String> lines = Ui.wrap(g, e, Ui.font(600, 12), Ui.W - 60);
        if (lines.size() > 3) lines = lines.subList(0, 3);
        double w = 0;
        for (String l : lines) w = Math.max(w, Ui.width(g, l, Ui.font(600, 12)));
        w = Math.min(Ui.W - 30, w + 30);
        double h = 16 + lines.size() * 16, top = Ui.H - 104 - h;
        Ui.fill(g, new Color(0xE6FF3B30, true), (Ui.W - w) / 2, top, w, h, Math.min(16, h / 2));
        for (int i = 0; i < lines.size(); i++) Ui.text(g, lines.get(i), Ui.W / 2.0, top + 20 + i * 16, Ui.font(600, 12), Color.WHITE, Ui.Align.CENTER);
    }

    /** Message centré pour les écrans vides. */
    protected void empty(Graphics2D g, String title, String sub, double y) {
        Ui.text(g, title, Ui.W / 2.0, y, Ui.font(600, 16), Ui.text(), Ui.Align.CENTER);
        double yy = y + 20;
        for (String l : Ui.wrap(g, sub, Ui.font(400, 13), 220)) {
            Ui.text(g, l, Ui.W / 2.0, yy, Ui.font(400, 13), Ui.text2(), Ui.Align.CENTER);
            yy += 17;
        }
    }
}
