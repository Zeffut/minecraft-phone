package fr.zeffut.mcphone.client.apps;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.ui.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.registries.Registries;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.JukeboxSong;
import com.mojang.blaze3d.platform.InputConstants;

import java.awt.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/** Musique : écoute des disques du jeu dans les écouteurs (le son suit le joueur, rangé ou non). */
public final class MusicApp extends App {
    record Track(String title, String artist, SoundEvent sound, float length) {}

    private List<Track> tracks = List.of();
    private int playing = -1;
    private long startedAt;
    private PhoneSound sound;
    private boolean shuffle, repeat;
    private final Random random = new Random();
    private boolean nowPlayingView;

    public MusicApp() { super("music", "Musique"); }

    /** Son de musique non spatialisé dont le volume suit les réglages du téléphone. */
    static final class PhoneSound extends AbstractTickableSoundInstance {
        PhoneSound(SoundEvent e) {
            super(e, SoundSource.RECORDS, SoundInstance.createUnseededRandom());
            this.relative = true;
            this.attenuation = SoundInstance.Attenuation.NONE;
            this.volume = PhoneData.get().settings.musicVolume;
        }

        @Override
        public void tick() { this.volume = Math.max(0.0001f, PhoneData.get().settings.musicVolume); }

        void halt() { stop(); }
    }

    public static void applyVolume() { /* le volume est relu à chaque tick par PhoneSound */ }

    private void loadTracks() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) { if (tracks.isEmpty()) tracks = List.of(); return; }
        List<Track> out = new ArrayList<>();
        mc.level.registryAccess().lookupOrThrow(Registries.JUKEBOX_SONG).listElements().forEach(h -> {
            JukeboxSong s = h.value();
            String desc = s.description().getString();
            String artist = "Minecraft", title = desc;
            int dash = desc.indexOf(" - ");
            if (dash > 0) { artist = desc.substring(0, dash); title = desc.substring(dash + 3); }
            out.add(new Track(title, artist, s.soundEvent().value(), s.lengthInSeconds()));
        });
        out.sort(Comparator.comparing(Track::title, String.CASE_INSENSITIVE_ORDER));
        tracks = out;
    }

    @Override
    public void onOpen() { loadTracks(); nowPlayingView = false; }

    @Override
    public boolean back() {
        if (nowPlayingView) { nowPlayingView = false; return true; }
        return false;
    }

    @Override
    public java.util.List<Shortcut> shortcuts() {
        return java.util.List.of(
                new Shortcut(isPlaying() ? "Pause" : "Lecture", isPlaying() ? "pause" : "play", this::toggle),
                new Shortcut("Morceau suivant", "next", () -> next(1)));
    }

    public boolean isPlaying() { return playing >= 0 && sound != null; }

    public String nowPlaying() { return playing >= 0 && playing < tracks.size() ? tracks.get(playing).title : null; }

    private void play(int i) {
        stop();
        if (tracks.isEmpty()) return;
        playing = Math.floorMod(i, tracks.size());
        Minecraft mc = Minecraft.getInstance();
        mc.getMusicManager().stopPlaying();
        sound = new PhoneSound(tracks.get(playing).sound);
        mc.getSoundManager().play(sound);
        startedAt = System.currentTimeMillis();
    }

    private void stop() {
        if (sound != null) {
            Minecraft.getInstance().getSoundManager().stop(sound);
            sound.halt();
            sound = null;
        }
    }

    public void next(int d) {
        if (tracks.isEmpty()) return;
        if (shuffle) play(random.nextInt(tracks.size()));
        else play((playing < 0 ? 0 : playing) + d);
    }

    public void toggle() {
        if (tracks.isEmpty()) loadTracks();
        if (sound != null) stop();
        else play(playing < 0 ? 0 : playing);
    }

    @Override
    public void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) { stop(); playing = -1; return; }
        if (sound != null) {
            long el = System.currentTimeMillis() - startedAt;
            Track t = tracks.get(playing);
            boolean finished = el > 3000 && !mc.getSoundManager().isActive(sound) || el > (t.length + 2) * 1000L;
            if (finished) {
                if (repeat) play(playing);
                else next(1);
            } else {
                mc.getMusicManager().stopPlaying(); // pas de musique d'ambiance par-dessus
            }
        }
    }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        if (tracks.isEmpty()) loadTracks();
        if (nowPlayingView && playing >= 0) { renderNowPlaying(g, ctx); return; }
        Shape clip = g.getClip();
        double bottom = playing >= 0 ? 74 : 0;
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40 - bottom));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, "Musique", null, null);
        Ui.text(g, "Disques · " + tracks.size() + " titres", 16, y + 4, Ui.font(400, 12), Ui.text2());
        y += 14;
        for (int i = 0; i < tracks.size(); i++) {
            Track t = tracks.get(i);
            double ry = y + i * 56;
            boolean cur = i == playing;
            if (ctx.hover(0, ry, Ui.W, 56)) Ui.fill(g, Ui.card2(), 8, ry + 2, Ui.W - 16, 52, 10);
            cover(g, t, 16, ry + 6, 44);
            Ui.text(g, Ui.ellipsize(g, t.title, Ui.font(600, 14), 170), 70, ry + 26, Ui.font(600, 14), cur ? Ui.RED : Ui.text());
            Ui.text(g, t.artist + " · " + time(t.length), 70, ry + 43, Ui.font(400, 12), Ui.text2());
            if (cur && sound != null) bars(g, ctx, Ui.W - 34, ry + 20);
            final int idx = i;
            ctx.button(0, ry, Ui.W, 56, () -> { play(idx); });
        }
        double contentH = y + tracks.size() * 56 + 20;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H - bottom);
        if (playing >= 0) miniPlayer(g, ctx);
    }

    private void miniPlayer(Graphics2D g, Ctx ctx) {
        Track t = tracks.get(playing);
        double y = Ui.H - 82;
        Ui.fill(g, new Color(0, 0, 0, 30), 9, y + 1, Ui.W - 18, 58, 14);
        Ui.fill(g, Ui.card(), 8, y, Ui.W - 16, 58, 14);
        cover(g, t, 16, y + 8, 42);
        Ui.text(g, Ui.ellipsize(g, t.title, Ui.font(600, 13), 140), 68, y + 26, Ui.font(600, 13), Ui.text());
        Ui.text(g, t.artist, 68, y + 43, Ui.font(400, 11), Ui.text2());
        ctx.button(8, y, Ui.W - 110, 58, () -> nowPlayingView = true);
        playButton(g, ctx, Ui.W - 78, y + 29, 13, Ui.text());
        Ui.glyph(g, "next", Ui.text(), Ui.W - 48, y + 18, 22);
        ctx.button(Ui.W - 56, y, 40, 58, () -> next(1));
    }

    private void renderNowPlaying(Graphics2D g, Ctx ctx) {
        Track t = tracks.get(playing);
        Color c = Ui.colorFor(t.title);
        g.setPaint(new GradientPaint(0, 0, Ui.mix(c, Color.BLACK, 0.2), 0, Ui.H, Ui.mix(c, Color.BLACK, 0.75)));
        g.fillRect(0, 0, Ui.W, Ui.H);
        Ui.fill(g, new Color(255, 255, 255, 120), Ui.W / 2.0 - 20, 46, 40, 5, 2.5);
        ctx.button(0, 36, Ui.W, 30, () -> nowPlayingView = false);
        cover(g, t, 30, 80, Ui.W - 60);
        double y = 80 + Ui.W - 60 + 36;
        Ui.text(g, Ui.ellipsize(g, t.title, Ui.font(700, 20), Ui.W - 60), 30, y, Ui.font(700, 20), Color.WHITE);
        Ui.text(g, t.artist, 30, y + 22, Ui.font(400, 15), new Color(255, 255, 255, 170));
        // Progression
        double el = sound != null ? (System.currentTimeMillis() - startedAt) / 1000.0 : 0;
        double k = Math.min(1, el / t.length);
        y += 48;
        Ui.fill(g, new Color(255, 255, 255, 60), 30, y, Ui.W - 60, 5, 2.5);
        Ui.fill(g, Color.WHITE, 30, y, (Ui.W - 60) * k, 5, 2.5);
        Ui.text(g, time(el), 30, y + 22, Ui.font(400, 11), new Color(255, 255, 255, 150));
        Ui.text(g, "-" + time(Math.max(0, t.length - el)), Ui.W - 30, y + 22, Ui.font(400, 11), new Color(255, 255, 255, 150), Ui.Align.RIGHT);
        // Commandes
        y += 62;
        Ui.glyph(g, "prev", Color.WHITE, Ui.W / 2.0 - 90, y - 16, 32);
        ctx.button(Ui.W / 2.0 - 100, y - 26, 52, 52, () -> next(-1));
        playButton(g, ctx, Ui.W / 2.0, y, 24, Color.WHITE);
        Ui.glyph(g, "next", Color.WHITE, Ui.W / 2.0 + 58, y - 16, 32);
        ctx.button(Ui.W / 2.0 + 48, y - 26, 52, 52, () -> next(1));
        y += 56;
        Ui.glyph(g, "shuffle", shuffle ? Color.WHITE : new Color(255, 255, 255, 90), 40, y - 10, 22);
        ctx.button(26, y - 20, 50, 40, () -> shuffle = !shuffle);
        Ui.glyph(g, "repeat", repeat ? Color.WHITE : new Color(255, 255, 255, 90), Ui.W - 62, y - 10, 22);
        ctx.button(Ui.W - 76, y - 20, 50, 40, () -> repeat = !repeat);
        Ui.glyph(g, "speaker", new Color(255, 255, 255, 150), Ui.W / 2.0 - 11, y - 10, 22);
    }

    @Override public boolean lightStatusBar() { return nowPlayingView && playing >= 0 || Ui.dark(); }

    private void playButton(Graphics2D g, Ctx ctx, double cx, double cy, double r, Color c) {
        if (sound != null) Ui.fill(g, c, cx - r * 0.75, cy - r * 0.75, r * 1.5, r * 1.5, r * 0.2); // stop
        else Ui.glyph(g, "play", c, cx - r, cy - r, r * 2);
        ctx.button(cx - r - 8, cy - r - 8, r * 2 + 16, r * 2 + 16, this::toggle);
    }

    /** Pochette générée (couleur dérivée du titre + disque). */
    private static void cover(Graphics2D g, Track t, double x, double y, double s) {
        Color c = Ui.colorFor(t.title);
        g.setPaint(new GradientPaint((float) x, (float) y, Ui.mix(c, Color.WHITE, 0.25), (float) (x + s), (float) (y + s), Ui.mix(c, Color.BLACK, 0.35)));
        g.fill(new java.awt.geom.RoundRectangle2D.Double(x, y, s, s, s * 0.2, s * 0.2));
        Ui.circle(g, new Color(0x1C1C1E), x + s / 2, y + s / 2, s * 0.32);
        Ui.circle(g, Ui.mix(c, Color.WHITE, 0.3), x + s / 2, y + s / 2, s * 0.1);
        Ui.circle(g, new Color(0x1C1C1E), x + s / 2, y + s / 2, s * 0.03);
    }

    private void bars(Graphics2D g, Ctx ctx, double x, double y) {
        for (int i = 0; i < 3; i++) {
            double h = 5 + 9 * Math.abs(Math.sin(ctx.time * (4 + i * 1.7) + i));
            Ui.fill(g, Ui.RED, x + i * 6, y + 14 - h, 3.5, h, 1.5);
        }
    }

    private static String time(double sec) {
        int s = (int) sec;
        return s / 60 + ":" + String.format("%02d", s % 60);
    }

    @Override
    public boolean keyPressed(int key, int mods) {
        if (key == InputConstants.KEY_SPACE) { toggle(); return true; }
        if (key == InputConstants.KEY_RIGHT) { next(1); return true; }
        if (key == InputConstants.KEY_LEFT) { next(-1); return true; }
        return false;
    }
}
