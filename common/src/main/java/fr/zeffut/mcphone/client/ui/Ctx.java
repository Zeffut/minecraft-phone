package fr.zeffut.mcphone.client.ui;

import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.List;

/**
 * Contexte d'une image : collecte les zones cliquables déclarées pendant le dessin.
 * Les zones tiennent compte de la transformation courante du Graphics2D (défilement, animations).
 */
public final class Ctx {
    record Hit(Rectangle2D rect, Runnable action) {}

    /** Zone « maintenir » : reçoit l'appui, les mouvements et le lâcher (ex. enregistrer un message vocal). */
    public interface Press {
        void down(double x, double y);
        void move(double x, double y);
        /** Doigt levé (cancel = geste interrompu : app quittée, téléphone rangé…). */
        void up(double x, double y, boolean cancel);
    }

    private record PressHit(Rectangle2D rect, Press press) {}
    private final List<PressHit> pressHits = new ArrayList<>();

    private final List<Hit> hits = new ArrayList<>();
    private final List<Hit> longHits = new ArrayList<>();
    private Graphics2D g;
    /** Position du pointeur (points), ou NaN s'il n'est pas sur l'écran. */
    public double mouseX = Double.NaN, mouseY = Double.NaN;
    public boolean interactive;
    /** Zones ignorées (ex. écran qui sort pendant une transition). */
    public boolean muted;
    /** Temps écoulé depuis le démarrage, en secondes (pour les animations). */
    public double time;

    void begin(Graphics2D g) {
        this.g = g;
        hits.clear();
        longHits.clear();
        pressHits.clear();
    }

    /** Déclare une zone « maintenir » : prend le geste dès l'appui, sans attendre de clic. */
    public void press(double x, double y, double w, double h, Press press) {
        if (press == null) return;
        Rectangle2D r = rect(x, y, w, h);
        if (r != null) pressHits.add(new PressHit(r, press));
    }

    Press findPress(double x, double y) {
        for (int i = pressHits.size() - 1; i >= 0; i--) if (pressHits.get(i).rect.contains(x, y)) return pressHits.get(i).press;
        return null;
    }

    /** Déclare une zone cliquable (coordonnées dans le repère courant). */
    public void button(double x, double y, double w, double h, Runnable action) {
        add(hits, x, y, w, h, action);
    }

    /** Déclare une action d'appui long (maintenir ~0,5 s sans bouger). */
    public void longPress(double x, double y, double w, double h, Runnable action) {
        add(longHits, x, y, w, h, action);
    }

    private void add(List<Hit> hits, double x, double y, double w, double h, Runnable action) {
        if (action == null) return;
        Rectangle2D r = rect(x, y, w, h);
        if (r != null) hits.add(new Hit(r, action));
    }

    /** Rectangle en points écran (transformation et découpe appliquées), ou null s'il n'est pas cliquable. */
    private Rectangle2D rect(double x, double y, double w, double h) {
        if (g == null || muted) return null;
        Rectangle2D r = g.getTransform().createTransformedShape(new Rectangle2D.Double(x, y, w, h)).getBounds2D();
        // Le Graphics2D est mis à l'échelle (2x) : on revient en points.
        double s = PhoneOS.SCALE;
        Rectangle2D pr = new Rectangle2D.Double(r.getX() / s, r.getY() / s, r.getWidth() / s, r.getHeight() / s);
        Rectangle2D clip = g.getClipBounds();
        if (clip != null) {
            Rectangle2D c = g.getTransform().createTransformedShape(clip).getBounds2D();
            Rectangle2D pc = new Rectangle2D.Double(c.getX() / s, c.getY() / s, c.getWidth() / s, c.getHeight() / s);
            pr = pr.createIntersection(pc);
            if (pr.isEmpty()) return null;
        }
        return pr;
    }

    /** La souris survole-t-elle ce rectangle (repère courant) ? */
    public boolean hover(double x, double y, double w, double h) {
        if (Double.isNaN(mouseX)) return false;
        try {
            Point2D p = g.getTransform().inverseTransform(new Point2D.Double(mouseX * PhoneOS.SCALE, mouseY * PhoneOS.SCALE), null);
            return p.getX() >= x && p.getX() <= x + w && p.getY() >= y && p.getY() <= y + h;
        } catch (Exception e) {
            return false;
        }
    }

    Runnable find(double x, double y) { return find(hits, x, y); }

    Runnable findLong(double x, double y) { return find(longHits, x, y); }

    private static Runnable find(List<Hit> hits, double x, double y) {
        for (int i = hits.size() - 1; i >= 0; i--) {
            if (hits.get(i).rect.contains(x, y)) return hits.get(i).action;
        }
        return null;
    }
}
