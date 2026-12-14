package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.trn;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.ui.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;

import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;

/**
 * Boussole : cadran qui tourne avec le regard du joueur (cap réel du monde, nord = -Z), cap en degrés, repères GPS
 * sur le cadran, niveau à bulle selon l'inclinaison de la tête, coordonnées et altitude. Toucher le cadran verrouille
 * un cap (l'écart s'affiche en rouge). Dans le Nether et l'End, l'aiguille s'affole comme une vraie boussole.
 */
public final class CompassApp extends App {
    private static final double CX = Ui.W / 2.0, CY = 268, R = 100;
    private static final String[] POINTS = {N_("N"), N_("NE"), N_("E"), N_("SE"), N_("S"), N_("SO"), N_("O"), N_("NO")};

    /** Cap affiché (degrés, non borné) et sa vitesse : un petit ressort, comme une aiguille qui flotte. */
    private double shown = Double.NaN, vel;
    private double pitchShown;
    private double lastT;
    /** Cap verrouillé, ou NaN. */
    private double locked = Double.NaN;
    private double lockT0 = -10;

    public CompassApp() { super("compass", N_("Boussole")); }

    private double now() { return PhoneOS.get().time(); }

    @Override
    public boolean lightStatusBar() { return true; }

    @Override
    public Color background() { return Color.BLACK; }

    @Override
    public boolean animating() { return true; }

    @Override
    public void onOpen() { shown = Double.NaN; locked = Double.NaN; }

    @Override
    public boolean back() {
        if (!Double.isNaN(locked)) { locked = Double.NaN; return true; }
        return false;
    }

    /** Cap (0 = nord, 90 = est) à partir de la rotation Minecraft (0 = sud, 90 = ouest). */
    public static double bearing(float yaw) { return Math.floorMod(Math.round((yaw + 180.0) * 10), 3600) / 10.0; }

    static String point(double bearing) { return I18n.tr(POINTS[(int) Math.floorMod(Math.round(bearing / 45.0), 8L)]); }

    private static boolean unstable(ClientLevel level) {
        return level != null && level.dimension() != Level.OVERWORLD;
    }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        double t = now();
        double dt = Math.max(0, Math.min(0.05, t - lastT));
        lastT = t;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        ClientLevel level = mc.level;
        boolean crazy = unstable(level);

        // Cap visé : le vrai cap, ou une aiguille affolée hors de la surface.
        double target = p == null ? 0 : bearing(p.getYRot());
        if (crazy) target = t * 140 + Math.sin(t * 1.7) * 160 + Math.sin(t * 4.3) * 40;
        if (Double.isNaN(shown)) { shown = target; vel = 0; }
        double diff = ((target - shown) % 360 + 540) % 360 - 180;
        // Ressort légèrement sous-amorti : l'aiguille suit vite et se pose avec un petit rebond.
        vel += (diff * 120 - vel * 16) * dt;
        shown += vel * dt;
        double heading = Math.floorMod(Math.round(shown * 10), 3600) / 10.0;
        double pitch = p == null ? 0 : p.getXRot();
        pitchShown += (pitch - pitchShown) * (1 - Math.exp(-dt * 14));

        Ui.fill(g, Color.BLACK, 0, 0, Ui.W, Ui.H, 0);
        Color white = Color.WHITE, grey = new Color(0x8E8E93);

        // Cap en grand
        int deg = (int) Math.round(heading) % 360;
        Font big = Ui.font(400, 52);
        String ds = deg + "°";
        float dw = Ui.width(g, ds, big);
        String pt = point(heading);
        Font pf = Ui.font(600, 22);
        float pw = Ui.width(g, pt, pf);
        double total = dw + 10 + pw;
        Ui.text(g, ds, CX - total / 2, 114, big, white);
        Ui.text(g, pt, CX - total / 2 + dw + 10, 114, pf, crazy ? Ui.ORANGE : white);


        // ---- Cadran (tourne de -cap) ----
        AffineTransform base = g.getTransform();
        g.translate(CX, CY);
        g.rotate(Math.toRadians(-shown));
        Stroke old = g.getStroke();
        for (int d = 0; d < 360; d += 2) {
            boolean major = d % 30 == 0, mid = d % 10 == 0;
            double len = major ? 14 : mid ? 10 : 6;
            double a = Math.toRadians(d);
            double sx = Math.sin(a), sy = -Math.cos(a);
            g.setStroke(new BasicStroke(major ? 2.4f : mid ? 1.6f : 1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
            g.setColor(major || mid ? white : grey);
            g.draw(new java.awt.geom.Line2D.Double(sx * R, sy * R, sx * (R - len), sy * (R - len)));
        }
        g.setStroke(old);
        // Écart avec le cap verrouillé (arc rouge)
        if (!Double.isNaN(locked)) {
            double d = ((heading - locked) % 360 + 540) % 360 - 180;
            g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(Ui.RED);
            g.draw(new Arc2D.Double(-R + 3, -R + 3, (R - 3) * 2, (R - 3) * 2, 90 - locked, -d, Arc2D.OPEN));
            g.setStroke(old);
            drawAt(g, locked, R + 8, (gg) -> {
                Path2D tri = new Path2D.Double();
                tri.moveTo(0, 4); tri.lineTo(-5, -4); tri.lineTo(5, -4); tri.closePath();
                gg.setColor(Ui.RED);
                gg.fill(tri);
            });
        }
        // Degrés (tous les 30°) et points cardinaux, toujours lisibles (redressés)
        for (int d = 0; d < 360; d += 30) {
            final String s = String.valueOf(d);
            drawUpright(g, d, R + 18, shown, gg -> Ui.text(gg, s, 0, 4, Ui.font(400, 11), white, Ui.Align.CENTER));
        }
        String[] card = {POINTS[0], POINTS[2], POINTS[4], POINTS[6]};
        for (int i = 0; i < 4; i++) {
            final String s = I18n.tr(card[i]);
            final Color c = i == 0 ? Ui.RED : white;
            drawUpright(g, i * 90, R - 32, shown, gg -> Ui.text(gg, s, 0, 8, Ui.font(700, 22), c, Ui.Align.CENTER));
        }
        // Triangle rouge du nord, à l'extérieur
        drawAt(g, 0, R + 32, gg -> {
            Path2D tri = new Path2D.Double();
            tri.moveTo(0, 5); tri.lineTo(-6, -5); tri.lineTo(6, -5); tri.closePath();
            gg.setColor(Ui.RED);
            gg.fill(tri);
        });
        // Repères GPS de cette dimension, sur le bord du cadran
        PhoneData.Waypoint ahead = null;
        double aheadDist = 0, aheadGap = 999;
        if (p != null && level != null && !crazy) {
            String dim = level.dimension().identifier().toString();
            for (PhoneData.Waypoint w : PhoneData.get().currentWaypoints()) {
                if (!dim.equals(w.dimension)) continue;
                double dx = w.x + 0.5 - p.getX(), dz = w.z + 0.5 - p.getZ();
                double b = Math.toDegrees(Math.atan2(dx, -dz));
                final Color c = Ui.colorFor(w.name);
                drawAt(g, b, R - 54, gg -> {
                    gg.setColor(Color.BLACK);
                    gg.fill(new Ellipse2D.Double(-6.5, -6.5, 13, 13));
                    gg.setColor(c);
                    gg.fill(new Ellipse2D.Double(-5, -5, 10, 10));
                });
                double gap = Math.abs(((b - heading) % 360 + 540) % 360 - 180);
                if (gap < 12 && gap < aheadGap) { ahead = w; aheadGap = gap; aheadDist = Math.sqrt(dx * dx + dz * dz); }
            }
        }
        g.setTransform(base);

        // Repère fixe en haut du cadran (sur les graduations, sous les chiffres)
        Ui.fill(g, white, CX - 1.5, CY - R - 6, 3, 24, 1.5);

        // Niveau à bulle au centre : la bulle suit l'inclinaison de la tête.
        double off = Math.max(-34, Math.min(34, pitchShown / 90.0 * 54));
        boolean level0 = Math.abs(pitchShown) < 2;
        Ui.line(g, grey, CX - 18, CY, CX + 18, CY, 1.2f);
        Ui.line(g, grey, CX, CY - 18, CX, CY + 18, 1.2f);
        g.setStroke(new BasicStroke(1.6f));
        g.setColor(level0 ? Ui.GREEN : white);
        g.draw(new Ellipse2D.Double(CX - 11, CY + off - 11, 22, 22));
        g.setStroke(old);

        // Toucher le cadran : verrouiller / libérer le cap.
        ctx.button(CX - R, CY - R, R * 2, R * 2, () -> {
            if (Double.isNaN(locked)) { locked = heading; lockT0 = now(); }
            else locked = Double.NaN;
        });

        // ---- Infos sous le cadran ----
        double y = CY + R + 52;
        if (crazy) {
            Ui.text(g, tr("Champ magnétique instable"), CX, y, Ui.font(600, 15), Ui.ORANGE, Ui.Align.CENTER);
            Ui.text(g, tr("La boussole ne marche qu'à la surface."), CX, y + 20, Ui.font(400, 12), grey, Ui.Align.CENTER);
        } else if (ahead != null) {
            Ui.text(g, Ui.ellipsize(g, ahead.name, Ui.font(600, 15), Ui.W - 40), CX, y, Ui.font(600, 15), Ui.colorFor(ahead.name), Ui.Align.CENTER);
            int dist = (int) Math.round(aheadDist);
            Ui.text(g, tr("Droit devant · %s", trn(dist, "%d bloc", "%d blocs")), CX, y + 20, Ui.font(400, 12), grey, Ui.Align.CENTER);
        } else if (!Double.isNaN(locked)) {
            int d = (int) Math.round(((heading - locked) % 360 + 540) % 360 - 180);
            Ui.text(g, tr("Cap verrouillé : %d°", (int) Math.round(locked) % 360), CX, y, Ui.font(600, 15), Ui.RED, Ui.Align.CENTER);
            Ui.text(g, d == 0 ? tr("Pile dans l'axe") : tr("Écart : %s", (d > 0 ? "+" : "") + d + "°"), CX, y + 20, Ui.font(400, 12), grey, Ui.Align.CENTER);
        } else {
            Ui.text(g, tr("Touche le cadran pour verrouiller le cap"), CX, y + 10, Ui.font(400, 12), grey, Ui.Align.CENTER);
        }

        y += 40;
        Ui.fill(g, new Color(0x1C1C1E), 16, y, Ui.W - 32, 86, 14);
        if (p != null) {
            Ui.text(g, "X\u2009" + p.getBlockX() + "   ·   Z\u2009" + p.getBlockZ(), CX, y + 26, Ui.font(600, 16), white, Ui.Align.CENTER);
            Ui.text(g, tr("Altitude : %s", trn(p.getBlockY(), "%d bloc", "%d blocs")), CX, y + 48, Ui.font(400, 13), grey, Ui.Align.CENTER);
            String place = "";
            try {
                place = level == null ? "" : level.getBiome(p.blockPosition()).unwrapKey()
                        .map(k -> Component.translatable("biome." + k.identifier().getNamespace() + "." + k.identifier().getPath()).getString())
                        .orElse("");
            } catch (Throwable ignored) {}
            String tilt = tr("Inclinaison %d°", (int) Math.round(-pitchShown));
            Ui.text(g, Ui.ellipsize(g, place + (place.isEmpty() ? "" : "  ·  ") + tilt, Ui.font(400, 12), Ui.W - 56), CX, y + 70, Ui.font(400, 12), grey, Ui.Align.CENTER);
        } else {
            Ui.text(g, tr("Position inconnue"), CX, y + 56, Ui.font(400, 13), grey, Ui.Align.CENTER);
        }
    }

    private interface Draw { void at(Graphics2D g); }

    /** Dessine à l'angle {@code deg} du cadran (repère déjà tourné), orienté vers l'extérieur. */
    private static void drawAt(Graphics2D g, double deg, double r, Draw d) {
        AffineTransform t = g.getTransform();
        g.rotate(Math.toRadians(deg));
        g.translate(0, -r);
        d.at(g);
        g.setTransform(t);
    }

    /** Dessine à l'angle {@code deg} du cadran, mais redressé (lisible quel que soit le cap). */
    private static void drawUpright(Graphics2D g, double deg, double r, double dialRot, Draw d) {
        AffineTransform t = g.getTransform();
        double a = Math.toRadians(deg);
        g.translate(Math.sin(a) * r, -Math.cos(a) * r);
        g.rotate(Math.toRadians(dialRot));
        d.at(g);
        g.setTransform(t);
    }
}
