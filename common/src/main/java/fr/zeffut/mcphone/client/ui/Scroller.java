package fr.zeffut.mcphone.client.ui;

/** Défilement vertical avec inertie (molette ou glisser). */
public final class Scroller {
    private double offset, target, max;

    public double offset() { return offset; }

    public void setMax(double contentHeight, double viewHeight) {
        max = Math.max(0, contentHeight - viewHeight);
        target = clamp(target);
    }

    public void scrollBy(double dy) { target = clamp(target + dy); }

    public void dragBy(double dy) { target = clamp(target + dy); offset = target; }

    public void reset() { offset = target = 0; }

    public void toEnd() { target = max; }

    public boolean atEnd() { return target >= max - 2; }

    void update(double dt) {
        offset += (target - offset) * Math.min(1, dt * 14);
        if (Math.abs(target - offset) < 0.1) offset = target;
    }

    private double clamp(double v) { return Math.max(0, Math.min(max, v)); }
}
