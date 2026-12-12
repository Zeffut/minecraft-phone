package fr.zeffut.mcphone.client.ui;

/** Défilement vertical : molette lissée, glisser au doigt et lancer avec inertie. */
public final class Scroller {
    private double offset, target, max, velocity;

    public double offset() { return offset; }

    public void setMax(double contentHeight, double viewHeight) {
        max = Math.max(0, contentHeight - viewHeight);
        target = clamp(target);
    }

    public void scrollBy(double dy) { velocity = 0; target = clamp(target + dy); }

    /** Suit le doigt (sans lissage). */
    public void dragBy(double dy) { velocity = 0; target = clamp(target + dy); offset = target; }

    /** Lâcher avec une vitesse (points / s, positive = vers le bas du contenu). */
    public void fling(double v) { velocity = Math.max(-4000, Math.min(4000, v)); }

    public void reset() { offset = target = 0; velocity = 0; }

    public void toEnd() { velocity = 0; target = max; }

    public boolean atEnd() { return target >= max - 2; }

    public double max() { return max; }

    /** Saute à une position sans animation. */
    public void jumpTo(double v) { velocity = 0; target = clamp(v); offset = target; }

    /** En mouvement (lissage ou élan) ? */
    public boolean moving() { return velocity != 0 || Math.abs(target - offset) > 0.2; }

    void update(double dt) {
        if (velocity != 0) {
            target = clamp(target + velocity * dt);
            offset = target;
            velocity *= Math.exp(-dt * 3.2);
            if (Math.abs(velocity) < 15 || target <= 0 || target >= max) velocity = 0;
            return;
        }
        offset += (target - offset) * Math.min(1, dt * 14);
        if (Math.abs(target - offset) < 0.1) offset = target;
    }

    private double clamp(double v) { return Math.max(0, Math.min(max, v)); }
}
