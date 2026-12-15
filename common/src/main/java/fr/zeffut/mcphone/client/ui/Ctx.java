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
        java.awt.geom.AffineTransform at = g.getTransform();
        double[] b = bounds(at, x, y, w, h);
        // Le Graphics2D est mis à l'échelle (2x) : on revient en points.
        double s = PhoneOS.SCALE;
        Rectangle2D pr = new Rectangle2D.Double(b[0] / s, b[1] / s, b[2] / s, b[3] / s);
        java.awt.Rectangle clip = g.getClipBounds();
        if (clip != null) {
            double[] c = bounds(at, clip.getX(), clip.getY(), clip.getWidth(), clip.getHeight());
            Rectangle2D pc = new Rectangle2D.Double(c[0] / s, c[1] / s, c[2] / s, c[3] / s);
            pr = pr.createIntersection(pc);
            if (pr.isEmpty()) return null;
        }
        return pr;
    }

    private final double[] corners = new double[8], box = new double[4];

    /**
     * Rectangle englobant (x, y, largeur, hauteur) du rectangle transformé par {@code at} : même calcul que
     * {@code at.createTransformedShape(rect).getBounds2D()}, sans créer de forme intermédiaire.
     */
    private double[] bounds(java.awt.geom.AffineTransform at, double x, double y, double w, double h) {
        double[] p = corners;
        double x1 = x + w, y1 = y + h;
        p[0] = x; p[1] = y; p[2] = x1; p[3] = y; p[4] = x1; p[5] = y1; p[6] = x; p[7] = y1;
        for (int i = 0; i < 8; i += 2) at.transform(p, i, p, i, 1);
        double minX = p[0], maxX = p[0], minY = p[1], maxY = p[1];
        for (int i = 2; i < 8; i += 2) {
            minX = Math.min(minX, p[i]); maxX = Math.max(maxX, p[i]);
            minY = Math.min(minY, p[i + 1]); maxY = Math.max(maxY, p[i + 1]);
        }
        box[0] = minX; box[1] = minY; box[2] = maxX - minX; box[3] = maxY - minY;
        return box;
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
