package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.ui.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

import java.awt.*;

/** Météo du monde : temps qu'il fait, heure du jeu, phase de lune, prévision « fun ». */
public final class WeatherApp extends App {
    public WeatherApp() { super("weather", N_("Météo")); }

    private static final String[] MOON = {N_("Pleine lune"), N_("Gibbeuse décroissante"), N_("Dernier quartier"), N_("Dernier croissant"),
            N_("Nouvelle lune"), N_("Premier croissant"), N_("Premier quartier"), N_("Gibbeuse croissante")};

    @Override public boolean lightStatusBar() { return true; }

    @Override
    public Color background() { return new Color(0x3A7BD5); }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer p = mc.player;
        long day = level != null ? level.getOverworldClockTime() : 6000;
        long tod = Math.floorMod(day, 24000L);
        boolean night = tod > 12800 && tod < 23200;
        boolean rain = level != null && level.isRaining();
        boolean thunder = level != null && level.isThundering();
        Color top = night ? new Color(0x0F1B3D) : rain ? new Color(0x5B6B7F) : new Color(0x3A7BD5);
        Color bottom = night ? new Color(0x2B3A6B) : rain ? new Color(0x8D9BAA) : new Color(0x6FB1FC);
        g.setPaint(new GradientPaint(0, 0, top, 0, Ui.H, bottom));
        g.fillRect(0, 0, Ui.W, Ui.H);

        String place = PhoneOS.get().<GpsApp>app("gps").placeName();
        boolean nether = level != null && level.dimension() == Level.NETHER;
        boolean end = level != null && level.dimension() == Level.END;
        String cond;
        String glyph;
        int temp;
        float baseTemp = 0.8f;
        boolean snowy = false;
        if (level != null && p != null) {
            BlockPos pos = p.blockPosition();
            Biome biome = level.getBiome(pos).value();
            baseTemp = biome.getBaseTemperature();
            snowy = baseTemp < 0.15f;
        }
        temp = (int) Math.round(baseTemp * 25 + (night ? -6 : 3) + (rain ? -3 : 0));
        if (nether) { cond = tr("Canicule infernale"); glyph = "sun"; temp = 66; }
        else if (end) { cond = tr("Néant, sans nuages"); glyph = "moon"; temp = -12; }
        else if (thunder) { cond = tr("Orage"); glyph = "storm"; }
        else if (rain) { cond = snowy ? tr("Neige") : tr("Pluie"); glyph = snowy ? "cloud" : "rain"; }
        else if (night) { cond = tr("Nuit claire"); glyph = "moon"; }
        else { cond = tr("Ensoleillé"); glyph = "sun"; }

        Ui.text(g, Ui.ellipsize(g, place, Ui.font(400, 26), Ui.W - 40), Ui.W / 2.0, 104, Ui.font(400, 26), Color.WHITE, Ui.Align.CENTER);
        Ui.text(g, temp + "°", Ui.W / 2.0 + 10, 190, Ui.font(400, 80), Color.WHITE, Ui.Align.CENTER);
        Ui.text(g, cond, Ui.W / 2.0, 222, Ui.font(600, 16), Color.WHITE, Ui.Align.CENTER);
        Ui.text(g, tr("Heure du jeu : %s · Jour %d", PhoneOS.get().clockGame(), day / 24000 + 1), Ui.W / 2.0, 244, Ui.font(400, 13),
                new Color(255, 255, 255, 200), Ui.Align.CENTER);

        // Carte « prévisions »
        double y = 272;
        Ui.fill(g, new Color(255, 255, 255, 40), 14, y, Ui.W - 28, 128, 16);
        Ui.text(g, tr("PRÉVISIONS HEURE PAR HEURE"), 28, y + 22, Ui.font(600, 10), new Color(255, 255, 255, 170));
        Ui.fill(g, new Color(255, 255, 255, 60), 28, y + 32, Ui.W - 56, 0.7, 0);
        for (int i = 0; i < 5; i++) {
            long t = Math.floorMod(tod + i * 1000L, 24000L);
            boolean n = t > 12800 && t < 23200;
            int h = (int) ((t / 1000 + 6) % 24);
            double cx = 28 + 14 + i * ((Ui.W - 84) / 4.0);
            Ui.text(g, i == 0 ? tr("Maint.") : h + "h", cx, y + 56, Ui.font(600, 12), Color.WHITE, Ui.Align.CENTER);
            String gl = rain ? (thunder ? "storm" : "rain") : n ? "moon" : "star";
            Ui.glyph(g, gl, Color.WHITE, cx - 11, y + 66, 22);
            int tt = (int) Math.round(baseTemp * 25 + (n ? -6 : 3) + (rain ? -3 : 0));
            if (nether) tt = 66; else if (end) tt = -12;
            Ui.text(g, tt + "°", cx, y + 112, Ui.font(600, 13), Color.WHITE, Ui.Align.CENTER);
        }
        // Lune + précipitations
        y += 140;
        double w = (Ui.W - 40) / 2.0;
        tile(g, 14, y, w, tr("LUNE"), tr(MOON[(int) Math.floorMod(day / 24000L, 8L)]), "moon");
        tile(g, 26 + w, y, w, tr("CIEL"), rain ? (thunder ? tr("Éclairs prévus") : tr("Pluie en cours")) : tr("Pas de pluie"), rain ? "rain" : "cloud");
    }

    private void tile(Graphics2D g, double x, double y, double w, String title, String value, String glyph) {
        Ui.fill(g, new Color(255, 255, 255, 40), x, y, w, 96, 16);
        Ui.glyph(g, glyph, new Color(255, 255, 255, 170), x + 12, y + 12, 14);
        Ui.text(g, title, x + 30, y + 24, Ui.font(600, 10), new Color(255, 255, 255, 170));
        double yy = y + 52;
        for (String l : Ui.wrap(g, value, Ui.font(600, 15), w - 24)) {
            Ui.text(g, l, x + 12, yy, Ui.font(600, 15), Color.WHITE);
            yy += 19;
        }
    }
}
