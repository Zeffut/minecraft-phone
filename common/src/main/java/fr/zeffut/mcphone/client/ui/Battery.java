package fr.zeffut.mcphone.client.ui;

/** Batterie décorative : se vide doucement quand le téléphone est en main, se recharge sinon. */
public final class Battery {
    private static double level = 0.86;
    private Battery() {}

    public static double level() { return level; }

    /** Tick client. */
    public static void tick(boolean inUse) {
        level += inUse ? -1.0 / (20 * 60 * 90) : 1.0 / (20 * 60 * 20);
        level = Math.max(0.05, Math.min(1, level));
    }
}
