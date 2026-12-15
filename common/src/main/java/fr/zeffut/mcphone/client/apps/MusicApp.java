package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.trn;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import com.google.gson.JsonObject;
import fr.zeffut.mcphone.client.music.*;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.ui.*;
import net.minecraft.client.Minecraft;
import com.mojang.blaze3d.platform.InputConstants;

import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Musique : disques du jeu et sons perso dans les écouteurs (lecteur maison : pause, avance rapide),
 * télécommande de la musique du PC (Spotify, navigateur…), et écoute en groupe synchronisée via le relais.
 */
public final class MusicApp extends App {
    private enum Tab { LIBRARY, PC, PARTY }

    private Tab tab = Tab.LIBRARY;
    private boolean nowPlayingView;
    private boolean shuffle, repeat;
    private final Random random = new Random();
    /** File de lecture : la liste d'où vient le morceau en cours. */
    private List<Track> queue = List.of();

    public MusicApp() {
        super("music", N_("Musique"));
        Player.get().onEnd = this::trackEnded;
        fr.zeffut.mcphone.client.PhoneOverlay.addSource(this::overlay);
    }

    /** Île de l'écran de jeu (téléphone rangé) : ce qui joue, avec les commandes. */
    private fr.zeffut.mcphone.client.PhoneOverlay.Item overlay() {
        Src s = src();
        if (s == Src.NONE || Minecraft.getInstance().level == null) return null;
        Info in = info(s);
        if (!in.playing && !(s == Src.PLAYER && Player.get().track() != null)) return null;
        String sub = s == Src.PLAYER && in.badge == null ? in.artist : in.badge != null ? in.badge : in.artist;
        double prog = in.dur > 0 ? Math.max(0, Math.min(1, in.pos / in.dur)) : -1;
        List<fr.zeffut.mcphone.client.PhoneOverlay.Action> actions = !in.controls ? List.of() : List.of(
                new fr.zeffut.mcphone.client.PhoneOverlay.Action("prev", null, () -> next(-1)),
                new fr.zeffut.mcphone.client.PhoneOverlay.Action(in.playing ? "pause" : "play", null, this::toggle),
                new fr.zeffut.mcphone.client.PhoneOverlay.Action("next", null, () -> next(1)));
        return new fr.zeffut.mcphone.client.PhoneOverlay.Item(10, "music", in.title, sub, prog, actions);
    }

    /** Conservé pour la compatibilité des réglages : le volume est relu en continu par le lecteur. */
    public static void applyVolume() {}

    // ---- Source affichée / commandée -------------------------------------------------------------

    private enum Src { NONE, PLAYER, PC, REMOTE }

    private Src src() {
        Party party = Party.get();
        if (party.isListener()) return Src.REMOTE;
        MusicSource s = MusicSource.current();
        if (s == MusicSource.PC && PcMedia.get().state() != null) return Src.PC;
        if (Player.get().track() != null) return Src.PLAYER;
        return PcMedia.get().state() != null ? Src.PC : Src.NONE;
    }

    public boolean isPlaying() {
        return switch (src()) {
            case PLAYER -> Player.get().playing();
            case PC -> PcMedia.get().state().playing();
            case REMOTE -> Party.get().remote() != null && Party.get().remote().get("playing").getAsBoolean();
            case NONE -> false;
        };
    }

    public String nowPlaying() {
        return switch (src()) {
            case PLAYER -> Player.get().track().title;
            case PC -> PcMedia.get().state().title();
            case REMOTE -> Party.get().remote() == null ? null : Party.str(Party.get().remote(), "title");
            case NONE -> null;
        };
    }

    public void toggle() {
        switch (src()) {
            case PLAYER -> Player.get().toggle();
            case PC -> { MusicSource.chosen = MusicSource.PC; PcMedia.get().toggle(); }
            case REMOTE -> PhoneOS.get().toast(tr("C'est l'hôte qui choisit la musique"));
            case NONE -> {
                List<Track> l = !Library.get().mine().isEmpty() ? Library.get().mine() : Library.get().discs();
                if (!l.isEmpty()) play(l, 0);
            }
        }
    }

    public void next(int d) {
        switch (src()) {
            case PLAYER -> skip(d);
            case PC -> { if (d > 0) PcMedia.get().next(); else PcMedia.get().prev(); }
            case REMOTE -> PhoneOS.get().toast(tr("C'est l'hôte qui choisit la musique"));
            case NONE -> toggle();
        }
    }

    private void play(List<Track> list, int i) {
        if (Party.get().isListener()) { PhoneOS.get().toast(tr("Quitte l'écoute en groupe pour choisir")); return; }
        if (list.isEmpty()) return;
        queue = list;
        Track t = list.get(Math.floorMod(i, list.size()));
        MusicSource.chosen = MusicSource.PLAYER;
        // La musique du PC se met en pause quand on lance un son sur le téléphone.
        PcMedia.State pc = PcMedia.get().state();
        if (pc != null && pc.playing()) PcMedia.get().toggle();
        Player.get().play(t, 0, true);
    }

    private void skip(int d) {
        Player p = Player.get();
        if (d < 0 && p.position() > 4) { p.seek(0); return; }
        List<Track> q = queue.isEmpty() ? Library.get().discs() : queue;
        if (q.isEmpty()) return;
        int cur = indexOf(q, p.track());
        if (shuffle && q.size() > 1) {
            int n;
            do n = random.nextInt(q.size()); while (n == cur);
            play(q, n);
        } else play(q, (cur < 0 ? 0 : cur) + d);
    }

    private static int indexOf(List<Track> l, Track t) {
        for (int i = 0; i < l.size(); i++) if (l.get(i).sameAs(t)) return i;
        return -1;
    }

    private void trackEnded() {
        if (Party.get().isListener()) return;
        Track t = Player.get().track();
        if (t == null) return;
        if (repeat) Player.get().play(t, 0, true);
        else skip(1);
    }

    // ---- Cycle de vie ---------------------------------------------------------------------------

    @Override
    public void onOpen() {
        Library.get().loadDiscs();
        Library.get().refresh(false);
        nowPlayingView = false;
    }

    @Override
    public boolean back() {
        if (nowPlayingView) { nowPlayingView = false; return true; }
        return false;
    }

    @Override
    public List<Shortcut> shortcuts() {
        return List.of(
                new Shortcut(isPlaying() ? tr("Pause") : tr("Lecture"), isPlaying() ? "pause" : "play", this::toggle),
                new Shortcut(tr("Morceau suivant"), "next", () -> next(1)),
                new Shortcut(tr("Écouter ensemble"), "people", () -> { PhoneOS.get().open("music"); tab = Tab.PARTY; }));
    }

    private long leftWorldAt = -1;

    @Override
    public void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            // Changement de serveur (proxy Velocity/Bungee, transfert, reconfiguration) : le monde disparaît quelques
            // secondes ; la musique et l'écoute partagée continuent. On n'arrête que si le joueur a vraiment quitté
            // (menu principal / liste des serveurs, ou plus de monde depuis 45 s).
            if (leftWorldAt < 0) leftWorldAt = System.currentTimeMillis();
            boolean quit = mc.gui.screen() instanceof net.minecraft.client.gui.screens.TitleScreen
                    || mc.gui.screen() instanceof net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
                    || mc.gui.screen() instanceof net.minecraft.client.gui.screens.worldselection.SelectWorldScreen
                    || System.currentTimeMillis() - leftWorldAt > 45_000;
            if (quit) {
                if (Player.get().track() != null) Player.get().stop();
                return;
            }
            Party.get().tick();
            return;
        }
        leftWorldAt = -1;
        if (Player.get().playing()) mc.getMusicManager().stopPlaying(); // pas de musique d'ambiance par-dessus
        Party.get().tick();
        if (PhoneOS.get().current() == this && (tab == Tab.PC || src() == Src.PC) || Party.get().isHost()) PcMedia.get().touch();
        if (PhoneOS.get().current() == this) Library.get().refresh(false);
    }

    /** Fichiers glissés sur la fenêtre du jeu (vue rapprochée). */
    public void filesDropped(List<Path> paths) {
        int n = Library.get().importFiles(paths);
        if (n > 0) {
            tab = Tab.LIBRARY;
            PhoneOS.get().toast(trn(n, "%d son ajouté à ta musique", "%d sons ajoutés à ta musique"));
        } else PhoneOS.get().toast(tr("Formats acceptés : MP3, OGG, WAV"));
    }

    // ---- Rendu ----------------------------------------------------------------------------------

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        Src s = src();
        if (nowPlayingView && s != Src.NONE) { renderNowPlaying(g, ctx, s); return; }
        nowPlayingView = false;
        Shape clip = g.getClip();
        double bottom = s != Src.NONE ? 74 : 0;
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40 - bottom));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, tr("Musique"), null, null);
        y = tabs(g, ctx, y);
        double end = switch (tab) {
            case LIBRARY -> library(g, ctx, y);
            case PC -> pc(g, ctx, y);
            case PARTY -> party(g, ctx, y);
        };
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(end + 20, Ui.H - bottom);
        if (s != Src.NONE) miniPlayer(g, ctx, s);
        errorToast(g);
    }

    private double tabs(Graphics2D g, Ctx ctx, double y) {
        String[] names = {tr("Bibliothèque"), tr("Sur le PC"), tr("Ensemble")};
        double x = 16, w = Ui.W - 32, h = 30, cw = w / 3;
        Ui.fill(g, Ui.card2(), x, y, w, h, 9);
        int sel = tab.ordinal();
        Ui.fill(g, new Color(0, 0, 0, 25), x + 2 + cw * sel, y + 3, cw - 4, h - 4, 7);
        Ui.fill(g, Ui.dark() ? new Color(0x636366) : Color.WHITE, x + 2 + cw * sel, y + 2, cw - 4, h - 4, 7);
        for (int i = 0; i < 3; i++) {
            String label = names[i];
            if (i == 2 && Party.get().active()) label = "● " + label;
            else if (i == 2 && !Party.get().invites().isEmpty()) label = label + " (" + Party.get().invites().size() + ")";
            Color c = i == 2 && Party.get().active() && i != sel ? Ui.RED : Ui.text();
            Ui.text(g, label, x + cw * i + cw / 2, y + 20, Ui.font(i == sel ? 600 : 400, 12), c, Ui.Align.CENTER);
            final Tab t = Tab.values()[i];
            ctx.button(x + cw * i, y, cw, h, () -> { tab = t; scroll.reset(); });
        }
        return y + h + 12;
    }

    // ---- Bibliothèque -----------------------------------------------------------------------------

    private double library(Graphics2D g, Ctx ctx, double y) {
        Library lib = Library.get();
        List<Track> mine = lib.mine(), discs = lib.discs();
        Track cur = Player.get().track();
        // Mes sons
        Ui.text(g, tr("Mes sons"), 16, y + 14, Ui.font(700, 18), Ui.text());
        Ui.glyph(g, "folder", Ui.RED, Ui.W - 40, y - 2, 22);
        ctx.button(Ui.W - 50, y - 8, 44, 34, lib::openFolder);
        y += 24;
        if (mine.isEmpty()) {
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 118, 14);
            Ui.glyph(g, "music", Ui.RED, Ui.W / 2.0 - 14, y + 12, 28);
            Ui.text(g, lib.scanning() ? tr("Recherche de tes sons…") : tr("Ajoute tes propres sons"), Ui.W / 2.0, y + 58, Ui.font(600, 14), Ui.text(), Ui.Align.CENTER);
            double yy = y + 76;
            for (String l : Ui.wrap(g, tr("Glisse des MP3 / OGG sur la fenêtre du jeu (téléphone en grand), ou mets-les dans le dossier."), Ui.font(400, 12), Ui.W - 60)) {
                Ui.text(g, l, Ui.W / 2.0, yy, Ui.font(400, 12), Ui.text2(), Ui.Align.CENTER);
                yy += 15;
            }
            ctx.button(12, y, Ui.W - 24, 118, lib::openFolder);
            y += 130;
        } else {
            Ui.text(g, trn(mine.size(), "%d son", "%d sons") + " · " + tr("glisse des fichiers pour en ajouter"), 16, y + 4, Ui.font(400, 11), Ui.text2());
            y += 12;
            y = trackList(g, ctx, y, mine, cur);
        }
        // Disques
        y += 10;
        Ui.text(g, tr("Disques"), 16, y + 14, Ui.font(700, 18), Ui.text());
        Ui.text(g, trn(discs.size(), "%d titre", "%d titres"), Ui.W - 16, y + 14, Ui.font(400, 12), Ui.text2(), Ui.Align.RIGHT);
        y += 24;
        return trackList(g, ctx, y, discs, cur);
    }

    private double trackList(Graphics2D g, Ctx ctx, double y, List<Track> list, Track cur) {
        for (int i = 0; i < list.size(); i++) {
            Track t = list.get(i);
            double ry = y + i * 56;
            boolean isCur = t.sameAs(cur);
            if (ctx.hover(0, ry, Ui.W, 56)) Ui.fill(g, Ui.card2(), 8, ry + 2, Ui.W - 16, 52, 10);
            cover(g, t, 16, ry + 6, 44, 8);
            Ui.text(g, Ui.ellipsize(g, t.title, Ui.font(600, 14), 170), 70, ry + 26, Ui.font(600, 14), isCur ? Ui.RED : Ui.text());
            String sub = t.artist + (t.duration > 0 ? " · " + time(t.duration) : "");
            Ui.text(g, Ui.ellipsize(g, sub, Ui.font(400, 12), 175), 70, ry + 43, Ui.font(400, 12), Ui.text2());
            if (isCur && Player.get().playing()) bars(g, ctx, Ui.W - 34, ry + 20, Ui.RED);
            else if (isCur && Player.get().loading()) Ui.text(g, "…", Ui.W - 30, ry + 32, Ui.font(700, 16), Ui.RED);
            final int idx = i;
            ctx.button(0, ry, Ui.W, 56, () -> {
                if (isCur) nowPlayingView = true;
                else play(list, idx);
            });
        }
        return y + list.size() * 56;
    }

    // ---- Sur le PC --------------------------------------------------------------------------------

    private double pc(Graphics2D g, Ctx ctx, double y) {
        PcMedia pm = PcMedia.get();
        PcMedia.State s = pm.state();
        double cardH = 330;
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, cardH, 18);
        if (s == null) {
            Ui.glyph(g, "laptop", Ui.text2(), Ui.W / 2.0 - 24, y + 60, 48);
            String title = pm.problem() != null ? tr("Indisponible") : !pm.ready() ? tr("Connexion au PC…") : tr("Rien ne joue sur ton PC");
            String sub = pm.problem() != null ? tr(pm.problem())
                    : tr("Lance Spotify, Deezer, YouTube ou n'importe quel lecteur : tu pourras le piloter d'ici.");
            Ui.text(g, title, Ui.W / 2.0, y + 150, Ui.font(600, 16), Ui.text(), Ui.Align.CENTER);
            double yy = y + 172;
            for (String l : Ui.wrap(g, sub, Ui.font(400, 13), Ui.W - 70)) {
                Ui.text(g, l, Ui.W / 2.0, yy, Ui.font(400, 13), Ui.text2(), Ui.Align.CENTER);
                yy += 17;
            }
            return y + cardH;
        }
        double cs = 150, cx = (Ui.W - cs) / 2, cy = y + 18;
        BufferedImage img = pm.cover();
        if (img != null) { shadow(g, cx, cy, cs, 14); Ui.drawCover(g, img, cx, cy, cs, cs, 14); }
        else Covers.generated(g, s.title(), cx, cy, cs);
        // Pastille de l'appli
        String app = s.appName();
        double aw = Ui.width(g, app, Ui.font(600, 11)) + 22;
        Ui.fill(g, Ui.card2(), Ui.W / 2.0 - aw / 2, cy + cs + 10, aw, 20, 10);
        Ui.circle(g, s.playing() ? Ui.GREEN : Ui.text2(), Ui.W / 2.0 - aw / 2 + 10, cy + cs + 20, 3);
        Ui.text(g, app, Ui.W / 2.0 + 4, cy + cs + 24, Ui.font(600, 11), Ui.text(), Ui.Align.CENTER);
        double ty = cy + cs + 52;
        Ui.text(g, Ui.ellipsize(g, s.title(), Ui.font(700, 17), Ui.W - 50), Ui.W / 2.0, ty, Ui.font(700, 17), Ui.text(), Ui.Align.CENTER);
        Ui.text(g, Ui.ellipsize(g, s.artist(), Ui.font(400, 13), Ui.W - 50), Ui.W / 2.0, ty + 19, Ui.font(400, 13), Ui.text2(), Ui.Align.CENTER);
        ty += 34;
        progress(g, ctx, 32, ty, Ui.W - 64, s.position(), s.dur(), Ui.text(), Ui.text2(), s.canSeek() ? pm::seek : null);
        ty += 46;
        Color fg = Ui.text();
        Ui.glyph(g, "prev", s.canPrev() ? fg : Ui.text2(), Ui.W / 2.0 - 78, ty - 13, 26);
        ctx.button(Ui.W / 2.0 - 90, ty - 22, 46, 44, () -> { MusicSource.chosen = MusicSource.PC; pm.prev(); });
        Ui.circle(g, fg, Ui.W / 2.0, ty, 22);
        Ui.glyph(g, s.playing() ? "pause" : "play", Ui.card(), Ui.W / 2.0 - 11, ty - 11, 22);
        ctx.button(Ui.W / 2.0 - 24, ty - 24, 48, 48, () -> { MusicSource.chosen = MusicSource.PC; pm.toggle(); });
        Ui.glyph(g, "next", s.canNext() ? fg : Ui.text2(), Ui.W / 2.0 + 52, ty - 13, 26);
        ctx.button(Ui.W / 2.0 + 44, ty - 22, 46, 44, () -> { MusicSource.chosen = MusicSource.PC; pm.next(); });
        y += cardH + 10;
        Ui.text(g, tr("Le son reste sur ton PC. En écoute en groupe, tes amis voient ce que tu écoutes."), 16, y + 10, Ui.font(400, 11), Ui.text2());
        return y + 20;
    }

    // ---- Ensemble ---------------------------------------------------------------------------------

    private double party(Graphics2D g, Ctx ctx, double y) {
        if (!requireOnline(g, ctx, y)) return y + 260;
        Party p = Party.get();
        // Invitations reçues
        for (Party.Invite inv : new ArrayList<>(p.invites())) {
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 92, 14);
            Ui.avatar(g, inv.from().name(), inv.from().uuid(), 38, y + 30, 16);
            Ui.text(g, Ui.ellipsize(g, inv.from().name(), Ui.font(600, 14), 190), 62, y + 26, Ui.font(600, 14), Ui.text());
            String sub = inv.title() == null || inv.title().isEmpty() ? tr("t'invite à écouter ensemble") : tr("écoute « %s »", inv.title());
            Ui.text(g, Ui.ellipsize(g, sub, Ui.font(400, 12), 190), 62, y + 43, Ui.font(400, 12), Ui.text2());
            pill(g, ctx, tr("Rejoindre"), 24, y + 56, 120, 28, Ui.RED, Color.WHITE, () -> p.join(inv));
            pill(g, ctx, tr("Refuser"), 152, y + 56, 104, 28, Ui.card2(), Ui.text(), () -> p.decline(inv));
            y += 102;
        }
        if (!p.active()) {
            double h = 250;
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, h, 18);
            g.setPaint(new GradientPaint(0, (float) y, new Color(0xFF453A), Ui.W, (float) (y + 110), new Color(0xBF5AF2)));
            g.fill(new RoundRectangle2D.Double(12, y, Ui.W - 24, 110, 36, 36));
            g.fillRect(12, (int) (y + 90), Ui.W - 24, 20);
            Ui.glyph(g, "people", Color.WHITE, Ui.W / 2.0 - 26, y + 26, 52);
            Ui.text(g, tr("Écouter ensemble"), Ui.W / 2.0, y + 134, Ui.font(700, 18), Ui.text(), Ui.Align.CENTER);
            double yy = y + 154;
            for (String l : Ui.wrap(g, tr("Invite tes amis : ils entendent la même musique que toi, au même moment, où qu'ils soient."), Ui.font(400, 12), Ui.W - 64)) {
                Ui.text(g, l, Ui.W / 2.0, yy, Ui.font(400, 12), Ui.text2(), Ui.Align.CENTER);
                yy += 15;
            }
            pill(g, ctx, p.creating() ? tr("Création…") : tr("Lancer une écoute"), 40, y + h - 48, Ui.W - 80, 34, Ui.RED, Color.WHITE, p::create);
            return y + h;
        }
        if (p.isListener()) return listenerCard(g, ctx, y, p);
        // Hôte
        Ui.text(g, tr("Tu diffuses"), 16, y + 14, Ui.font(700, 18), Ui.text());
        pill(g, ctx, tr("Arrêter"), Ui.W - 92, y, 76, 24, Ui.alpha(Ui.RED, 0.15), Ui.RED, p::leave);
        y += 26;
        Src s = src();
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 62, 14);
        if (s == Src.NONE) {
            Ui.text(g, tr("Lance un son ou ta musique du PC"), 24, y + 36, Ui.font(400, 13), Ui.text2());
        } else {
            drawSourceCover(g, s, 22, y + 9, 44);
            Ui.text(g, Ui.ellipsize(g, nowPlaying(), Ui.font(600, 14), 170), 76, y + 28, Ui.font(600, 14), Ui.text());
            String sub = s != Src.PC ? tr("Son partagé avec le groupe")
                    : fr.zeffut.mcphone.client.music.PcStream.captureProblem() != null ? tr(fr.zeffut.mcphone.client.music.PcStream.captureProblem())
                    : tr("Sur le PC · %s · son partagé", PcMedia.get().state().appName());
            Ui.text(g, Ui.ellipsize(g, sub, Ui.font(400, 11), 175), 76, y + 45, Ui.font(400, 11), Ui.text2());
            if (isPlaying()) bars(g, ctx, Ui.W - 40, y + 22, Ui.RED);
            ctx.button(12, y, Ui.W - 24, 62, () -> nowPlayingView = true);
        }
        y += 74;
        // Participants
        Ui.text(g, p.listeners() == 0 ? tr("Personne n'écoute encore") : trn(p.listeners(), "%d personne écoute", "%d personnes écoutent"),
                16, y + 12, Ui.font(600, 13), Ui.text2());
        y += 20;
        for (Party.Member m : p.members()) {
            if (m.uuid().equals(Online.get().me.uuid())) continue;
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 44, 12);
            Ui.avatar(g, m.name(), m.uuid(), 34, y + 22, 14);
            Ui.text(g, m.name(), 56, y + 27, Ui.font(600, 14), Ui.text());
            boolean in = m.state().equals("in");
            String label = in ? tr("écoute") : tr("invité…");
            Color col = in ? Ui.GREEN : Ui.text2();
            Party.ListenerStatus st = in ? p.statusOf(m.uuid()) : null;
            if (st != null) {
                switch (st.code()) {
                    case "dl" -> { label = tr("réception %d %%", st.pct()); col = Ui.text2(); }
                    case "err" -> { label = tr("erreur de réception"); col = Ui.RED; }
                    case "mute" -> { label = tr("volume à 0"); col = Ui.ORANGE; }
                    case "noout" -> { label = tr("aucune sortie son"); col = Ui.RED; }
                    case "wait" -> { label = tr("en attente…"); col = Ui.text2(); }
                    default -> { }
                }
            }
            Ui.text(g, label, Ui.W - 24, y + 27, Ui.font(400, 12), col, Ui.Align.RIGHT);
            y += 50;
        }
        // Inviter
        y += 6;
        Ui.text(g, tr("Inviter"), 16, y + 14, Ui.font(700, 18), Ui.text());
        y += 24;
        Online on = Online.get();
        List<Online.Contact> cs = new ArrayList<>(on.contacts);
        cs.sort((a, b) -> Boolean.compare(on.isOnline(b.number()), on.isOnline(a.number())));
        if (cs.isEmpty()) {
            Ui.text(g, tr("Ajoute des contacts pour les inviter."), 16, y + 12, Ui.font(400, 13), Ui.text2());
            return y + 24;
        }
        for (Online.Contact c : cs) {
            boolean online = on.isOnline(c.number());
            String uuid = on.uuidOf(c.number());
            Party.Member mem = null;
            for (Party.Member m : p.members()) if (m.number().equals(c.number())) mem = m;
            Ui.avatar(g, c.name(), uuid, 34, y + 22, 14);
            Ui.text(g, Ui.ellipsize(g, c.name(), Ui.font(600, 14), 140), 56, y + 21, Ui.font(600, 14), Ui.text());
            Ui.text(g, online ? tr("En ligne") : tr("Hors ligne"), 56, y + 36, Ui.font(400, 11), online ? Ui.GREEN : Ui.text2());
            if (mem != null) Ui.text(g, mem.state().equals("in") ? tr("Avec toi") : tr("Invité"), Ui.W - 24, y + 27, Ui.font(600, 12), Ui.text2(), Ui.Align.RIGHT);
            else if (online) pill(g, ctx, tr("Inviter"), Ui.W - 94, y + 9, 74, 26, Ui.RED, Color.WHITE, () -> p.invite(c.number()));
            y += 46;
        }
        return y;
    }

    private double listenerCard(Graphics2D g, Ctx ctx, double y, Party p) {
        Party.Member host = p.host();
        String hostName = host == null ? tr("l'hôte") : host.name();
        Ui.text(g, tr("Avec %s", hostName), 16, y + 14, Ui.font(700, 18), Ui.text());
        pill(g, ctx, tr("Quitter"), Ui.W - 92, y, 76, 24, Ui.alpha(Ui.RED, 0.15), Ui.RED, p::leave);
        y += 26;
        JsonObject r = p.remote();
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 74, 14);
        if (r == null || p.remoteKind().equals("none")) {
            Ui.text(g, tr("%s ne joue rien pour l'instant", hostName), 24, y + 42, Ui.font(400, 13), Ui.text2());
        } else {
            drawSourceCover(g, Src.REMOTE, 22, y + 11, 52);
            Ui.text(g, Ui.ellipsize(g, Party.str(r, "title"), Ui.font(600, 14), 165), 84, y + 30, Ui.font(600, 14), Ui.text());
            Ui.text(g, Ui.ellipsize(g, Party.str(r, "artist"), Ui.font(400, 12), 165), 84, y + 47, Ui.font(400, 12), Ui.text2());
            String status = remoteStatus(p);
            if (status != null) Ui.text(g, Ui.ellipsize(g, status, Ui.font(600, 11), 165), 84, y + 63, Ui.font(600, 11), Ui.RED);
            ctx.button(12, y, Ui.W - 24, 74, () -> nowPlayingView = true);
        }
        y += 86;
        if (p.remoteKind().equals("pc") && r != null && !fr.zeffut.mcphone.client.music.PcStream.receiving()) {
            String q = Party.str(r, "title") + " " + Party.str(r, "artist");
            pill(g, ctx, tr("Écouter sur Spotify"), 24, y, Ui.W - 48, 32, new Color(0x1DB954), Color.WHITE, () -> openUrl("https://open.spotify.com/search/" + enc(q)));
            y += 40;
            pill(g, ctx, tr("Chercher sur YouTube"), 24, y, Ui.W - 48, 32, Ui.card2(), Ui.text(), () -> openUrl("https://www.youtube.com/results?search_query=" + enc(q)));
            y += 44;
        }
        // Son de l'écoute : volume et normalisation, réglables par chaque invité.
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 84, 14);
        volumeSlider(g, ctx, 26, y + 20, Ui.W - 52, Ui.text());
        normalizeSwitch(g, ctx, 26, y + 46, Ui.W - 52, Ui.text());
        y += 96;
        Ui.text(g, tr("Réagir"), 16, y + 14, Ui.font(700, 18), Ui.text());
        y += 24;
        String[] glyphs = {"heart", "star", "music", "fire"};
        double bw = (Ui.W - 24 - 3 * 8) / 4.0;
        for (int i = 0; i < 4; i++) {
            double x = 12 + i * (bw + 8);
            Ui.fill(g, Ui.card(), x, y, bw, 48, 12);
            Ui.glyph(g, glyphs[i], i == 0 ? Ui.PINK : i == 1 ? Ui.YELLOW : i == 2 ? Ui.ACCENT : Ui.ORANGE, x + bw / 2 - 12, y + 12, 24);
            final String gl = glyphs[i];
            ctx.button(x, y, bw, 48, () -> p.react(gl));
        }
        y += 60;
        Ui.text(g, trn(p.members().stream().filter(m -> m.state().equals("in")).count(), "%d personne dans l'écoute", "%d personnes dans l'écoute"), 16, y + 10, Ui.font(400, 12), Ui.text2());
        return y + 20;
    }

    private String remoteStatus(Party p) {
        String kind = p.remoteKind();
        if (kind.equals("pc")) return fr.zeffut.mcphone.client.music.PcStream.receiving()
                ? tr("En direct du PC de l'hôte · %s", Party.str(p.remote(), "app"))
                : tr("Sur le PC de l'hôte · %s", Party.str(p.remote(), "app"));
        if (p.downloadError() != null) return tr(p.downloadError());
        double d = p.download();
        if (d >= 0) return tr("Réception du son… %d %%", (int) (d * 100));
        if (Player.get().loading()) return tr("Chargement…");
        return null;
    }

    private static String enc(String s) { return URLEncoder.encode(s.trim(), StandardCharsets.UTF_8); }

    private static void openUrl(String url) {
        try { fr.zeffut.mcphone.compat.Sys.openUri(URI.create(url)); } catch (Exception ignored) { }
    }

    // ---- Mini lecteur et lecteur plein écran ------------------------------------------------------

    private record Info(String title, String artist, double pos, double dur, boolean playing, boolean controls, boolean canSeek, String badge) {}

    private Info info(Src s) {
        return switch (s) {
            case PLAYER -> {
                Player p = Player.get();
                Track t = p.track();
                String badge = Party.get().isHost() ? tr("En écoute avec %s", Party.get().listeners()) : tr(p.error());
                yield new Info(t.title, t.artist, p.position(), p.duration(), p.playing(), true, true, badge);
            }
            case PC -> {
                PcMedia.State st = PcMedia.get().state();
                yield new Info(st.title(), st.artist(), st.position(), st.dur(), st.playing(), true, st.canSeek(), tr("Sur le PC · %s", st.appName()));
            }
            case REMOTE -> {
                Party p = Party.get();
                JsonObject r = p.remote();
                Party.Member h = p.host();
                if (r == null) yield new Info(tr("En attente de l'hôte"), h == null ? "" : h.name(), 0, 0, false, false, false, null);
                String st = remoteStatus(p);
                double pos = p.remoteKind().equals("pc") ? p.remotePosition() : Player.get().track() != null ? Player.get().position() : p.remotePosition();
                yield new Info(Party.str(r, "title"), Party.str(r, "artist"), pos, r.has("dur") ? r.get("dur").getAsDouble() : 0,
                        r.get("playing").getAsBoolean(), false, false, st != null ? st : tr("Avec %s", h == null ? tr("l'hôte") : h.name()));
            }
            case NONE -> new Info("", "", 0, 0, false, false, false, null);
        };
    }

    private void drawSourceCover(Graphics2D g, Src s, double x, double y, double size) {
        BufferedImage img = switch (s) {
            case PLAYER -> Covers.of(Player.get().track(), 240);
            case PC -> PcMedia.get().cover();
            case REMOTE -> Party.get().remoteKind().equals("disc") && Player.get().track() != null ? Covers.of(Player.get().track(), 240) : Party.get().remoteCover();
            case NONE -> null;
        };
        double r = size * 0.16;
        if (img != null) Ui.drawCover(g, img, x, y, size, size, r);
        else Covers.generated(g, nowPlaying(), x, y, size);
    }

    private void miniPlayer(Graphics2D g, Ctx ctx, Src s) {
        Info in = info(s);
        double y = Ui.H - 82;
        Ui.fill(g, new Color(0, 0, 0, 30), 9, y + 1, Ui.W - 18, 58, 14);
        Ui.fill(g, Ui.card(), 8, y, Ui.W - 16, 58, 14);
        drawSourceCover(g, s, 16, y + 8, 42);
        if (s == Src.PC || s == Src.REMOTE || Party.get().isHost()) {
            Ui.circle(g, Ui.card(), 54, y + 46, 8);
            Ui.glyph(g, s == Src.PC ? "laptop" : "people", s == Src.REMOTE || Party.get().isHost() ? Ui.RED : Ui.text(), 48, y + 40, 12);
        }
        Ui.text(g, Ui.ellipsize(g, in.title, Ui.font(600, 13), 140), 68, y + 26, Ui.font(600, 13), Ui.text());
        Ui.text(g, Ui.ellipsize(g, in.badge != null && s != Src.PLAYER ? in.badge : in.artist, Ui.font(400, 11), 140), 68, y + 43, Ui.font(400, 11), Ui.text2());
        // Progression fine sous le mini lecteur
        if (in.dur > 0) {
            double k = Math.max(0, Math.min(1, in.pos / in.dur));
            Ui.fill(g, Ui.alpha(Ui.RED, 0.9), 22, y + 55, (Ui.W - 44) * k, 2, 1);
        }
        ctx.button(8, y, Ui.W - 110, 58, () -> nowPlayingView = true);
        if (in.controls) {
            Ui.glyph(g, in.playing ? "pause" : "play", Ui.text(), Ui.W - 90, y + 18, 22);
            ctx.button(Ui.W - 100, y, 40, 58, this::toggle);
            Ui.glyph(g, "next", Ui.text(), Ui.W - 48, y + 18, 22);
            ctx.button(Ui.W - 56, y, 40, 58, () -> next(1));
        } else if (s == Src.REMOTE && in.playing) bars(g, ctx, Ui.W - 44, y + 22, Ui.RED);
    }

    private void renderNowPlaying(Graphics2D g, Ctx ctx, Src s) {
        Info in = info(s);
        BufferedImage img = switch (s) {
            case PLAYER -> Covers.of(Player.get().track(), 480);
            case PC -> PcMedia.get().cover();
            case REMOTE -> Party.get().remoteKind().equals("disc") && Player.get().track() != null ? Covers.of(Player.get().track(), 480) : Party.get().remoteCover();
            case NONE -> null;
        };
        Color c = img != null ? Covers.tint(null, img) : s == Src.PLAYER ? Covers.tint(Player.get().track(), null) : Ui.colorFor(in.title);
        g.setPaint(new GradientPaint(0, 0, Ui.mix(c, Color.BLACK, 0.15), 0, Ui.H, Ui.mix(c, Color.BLACK, 0.78)));
        g.fillRect(0, 0, Ui.W, Ui.H);
        Ui.fill(g, new Color(255, 255, 255, 120), Ui.W / 2.0 - 20, 46, 40, 5, 2.5);
        ctx.button(0, 36, Ui.W, 30, () -> nowPlayingView = false);
        // Pochette : respire légèrement pendant la lecture, rétrécit en pause.
        double full = Ui.W - 60;
        double k = in.playing ? 1.0 + 0.012 * Math.sin(ctx.time * 2.2) : 0.86;
        double cs = full * k, cx = (Ui.W - cs) / 2, cy = 80 + (full - cs) / 2;
        shadow(g, cx, cy, cs, 16);
        if (img != null) Ui.drawCover(g, img, cx, cy, cs, cs, 14);
        else Covers.generated(g, in.title, cx, cy, cs);
        reactions(g, ctx, cx, cy, cs);
        double y = 80 + full + 36;
        Ui.text(g, Ui.ellipsize(g, in.title, Ui.font(700, 20), Ui.W - 60), 30, y, Ui.font(700, 20), Color.WHITE);
        Ui.text(g, Ui.ellipsize(g, in.artist, Ui.font(400, 15), Ui.W - 60), 30, y + 22, Ui.font(400, 15), new Color(255, 255, 255, 170));
        if (in.badge != null) {
            double bw = Math.min(Ui.W - 60, Ui.width(g, in.badge, Ui.font(600, 11)) + 20);
            Ui.fill(g, new Color(255, 255, 255, 40), 30, y + 32, bw, 20, 10);
            Ui.text(g, Ui.ellipsize(g, in.badge, Ui.font(600, 11), bw - 16), 40, y + 46, Ui.font(600, 11), Color.WHITE);
        }
        y += 66;
        java.util.function.DoubleConsumer seek = !in.canSeek ? null : s == Src.PC ? PcMedia.get()::seek : Player.get()::seek;
        progress(g, ctx, 30, y, Ui.W - 60, in.pos, in.dur, Color.WHITE, new Color(255, 255, 255, 150), seek);
        y += 58;
        Color dim = new Color(255, 255, 255, in.controls ? 255 : 90);
        Ui.glyph(g, "prev", dim, Ui.W / 2.0 - 90, y - 16, 32);
        ctx.button(Ui.W / 2.0 - 100, y - 26, 52, 52, () -> next(-1));
        if (in.playing) {
            Ui.fill(g, dim, Ui.W / 2.0 - 13, y - 17, 9, 34, 3);
            Ui.fill(g, dim, Ui.W / 2.0 + 4, y - 17, 9, 34, 3);
        } else Ui.glyph(g, "play", dim, Ui.W / 2.0 - 20, y - 20, 40);
        ctx.button(Ui.W / 2.0 - 30, y - 30, 60, 60, this::toggle);
        Ui.glyph(g, "next", dim, Ui.W / 2.0 + 58, y - 16, 32);
        ctx.button(Ui.W / 2.0 + 48, y - 26, 52, 52, () -> next(1));
        y += 54;
        if (s == Src.PLAYER) {
            Ui.glyph(g, "shuffle", shuffle ? Color.WHITE : new Color(255, 255, 255, 90), 40, y - 10, 22);
            ctx.button(26, y - 20, 50, 40, () -> shuffle = !shuffle);
            Ui.glyph(g, "repeat", repeat ? Color.WHITE : new Color(255, 255, 255, 90), Ui.W - 62, y - 10, 22);
            ctx.button(Ui.W - 76, y - 20, 50, 40, () -> repeat = !repeat);
        }
        volumeSlider(g, ctx, 30, y + 34, Ui.W - 60, Color.WHITE);
        // Raccourci vers l'écoute en groupe
        Party p = Party.get();
        Ui.glyph(g, "people", p.active() ? Ui.RED : new Color(255, 255, 255, 150), Ui.W / 2.0 - 11, y - 10, 22);
        ctx.button(Ui.W / 2.0 - 25, y - 20, 50, 40, () -> { nowPlayingView = false; tab = Tab.PARTY; scroll.reset(); });
        if (p.active()) {
            String[] glyphs = {"heart", "fire"};
            for (int i = 0; i < 2; i++) {
                double x = i == 0 ? 40 : Ui.W - 62;
                if (s == Src.PLAYER) continue; // la place est prise par aléatoire / répétition
                Ui.glyph(g, glyphs[i], new Color(255, 255, 255, 200), x, y - 10, 22);
                final String gl = glyphs[i];
                ctx.button(x - 14, y - 20, 50, 40, () -> p.react(gl));
            }
        }
    }

    /** Réactions de l'écoute en groupe : elles montent en flottant sur la pochette. */
    private void reactions(Graphics2D g, Ctx ctx, double cx, double cy, double cs) {
        long now = System.currentTimeMillis();
        for (Party.Reaction r : new ArrayList<>(Party.get().reactions)) {
            double t = (now - r.at()) / 3000.0;
            if (t < 0 || t > 1) continue;
            double x = cx + cs * r.x() + Math.sin(t * 9 + r.x() * 20) * 10;
            double y = cy + cs - t * cs * 0.9;
            int a = (int) (255 * (t < 0.15 ? t / 0.15 : 1 - Math.max(0, t - 0.6) / 0.4));
            Color col = switch (r.glyph()) {
                case "heart" -> Ui.PINK;
                case "star" -> Ui.YELLOW;
                case "fire" -> Ui.ORANGE;
                default -> Ui.ACCENT;
            };
            double size = 26 + 8 * Math.sin(t * Math.PI);
            Ui.circle(g, new Color(255, 255, 255, Math.max(0, Math.min(255, a * 3 / 4))), x, y, size * 0.62);
            Ui.glyph(g, r.glyph(), Ui.alpha(col, Math.max(0, Math.min(1, a / 255.0))), x - size / 2 + 4, y - size / 2 + 4, size - 8);
            if (t < 0.5) Ui.text(g, r.name(), x, y + size * 0.62 + 12, Ui.font(600, 10), new Color(255, 255, 255, Math.max(0, Math.min(255, a))), Ui.Align.CENTER);
        }
    }

    private void progress(Graphics2D g, Ctx ctx, double x, double y, double w, double pos, double dur, Color fg, Color fg2,
                          java.util.function.DoubleConsumer seek) {
        double k = dur > 0 ? Math.max(0, Math.min(1, pos / dur)) : 0;
        boolean hover = seek != null && ctx.hover(x - 6, y - 12, w + 12, 28);
        double h = hover ? 7 : 5;
        Ui.fill(g, Ui.alpha(fg, 0.25), x, y - (h - 5) / 2, w, h, h / 2);
        Ui.fill(g, fg, x, y - (h - 5) / 2, w * k, h, h / 2);
        if (hover) Ui.circle(g, fg, x + w * k, y + 2.5, 7);
        Ui.text(g, time(pos), x, y + 22, Ui.font(400, 11), fg2);
        Ui.text(g, dur > 0 ? "-" + time(Math.max(0, dur - pos)) : "--:--", x + w, y + 22, Ui.font(400, 11), fg2, Ui.Align.RIGHT);
        if (seek != null && dur > 0) ctx.button(x - 6, y - 12, w + 12, 28, () -> {
            double mx = ctx.mouseX;
            if (!Double.isNaN(mx)) seek.accept(Math.max(0, Math.min(1, (mx - x) / w)) * dur);
        });
    }

    /** Curseur de volume de la musique (le même que celui du centre de contrôle). */
    private void volumeSlider(Graphics2D g, Ctx ctx, double x, double y, double w, Color fg) {
        fr.zeffut.mcphone.client.data.PhoneData.Settings st = fr.zeffut.mcphone.client.data.PhoneData.get().settings;
        double v = Math.max(0, Math.min(1, st.musicVolume));
        Ui.glyph(g, "speaker", Ui.alpha(fg, 0.55), x, y - 6, 14);
        double sx = x + 24, sw = w - 48;
        boolean hover = ctx.hover(sx - 8, y - 12, sw + 16, 28);
        double h = hover ? 7 : 5;
        Ui.fill(g, Ui.alpha(fg, 0.25), sx, y - (h - 5) / 2, sw, h, h / 2);
        Ui.fill(g, fg, sx, y - (h - 5) / 2, sw * v, h, h / 2);
        Ui.circle(g, fg, sx + sw * v, y + 2.5, hover ? 8 : 6);
        Ui.glyph(g, "speaker", fg, x + w - 18, y - 8, 18);
        ctx.button(sx - 8, y - 12, sw + 16, 28, () -> {
            double mx = ctx.mouseX;
            if (Double.isNaN(mx)) return;
            st.musicVolume = (float) Math.max(0, Math.min(1, (mx - sx) / sw));
            fr.zeffut.mcphone.client.data.PhoneData.save();
        });
    }

    /** Interrupteur « Volume normalisé ». */
    private void normalizeSwitch(Graphics2D g, Ctx ctx, double x, double y, double w, Color fg) {
        fr.zeffut.mcphone.client.data.PhoneData.Settings st = fr.zeffut.mcphone.client.data.PhoneData.get().settings;
        Ui.text(g, tr("Volume normalisé"), x, y + 14, Ui.font(500, 13), fg);
        double sx = x + w - 42;
        Ui.fill(g, st.normalizeVolume ? Ui.GREEN : Ui.alpha(fg, 0.25), sx, y, 42, 24, 12);
        Ui.circle(g, Color.WHITE, st.normalizeVolume ? sx + 30 : sx + 12, y + 12, 10);
        ctx.button(x, y - 4, w, 32, () -> { st.normalizeVolume = !st.normalizeVolume; fr.zeffut.mcphone.client.data.PhoneData.save(); });
    }

    @Override public boolean lightStatusBar() { return nowPlayingView && src() != Src.NONE || Ui.dark(); }

    private static void shadow(Graphics2D g, double x, double y, double s, double r) {
        for (int i = 4; i >= 1; i--) Ui.fill(g, new Color(0, 0, 0, 12), x - i + 2, y - i + 6, s + 2 * i - 4, s + 2 * i - 4, r + i);
    }

    private void cover(Graphics2D g, Track t, double x, double y, double s, double r) {
        BufferedImage img = Covers.of(t, 120);
        if (img != null) Ui.drawCover(g, img, x, y, s, s, r);
        else Covers.generated(g, t.title, x, y, s);
    }

    private void bars(Graphics2D g, Ctx ctx, double x, double y, Color c) {
        for (int i = 0; i < 3; i++) {
            double h = 5 + 9 * Math.abs(Math.sin(ctx.time * (4 + i * 1.7) + i));
            Ui.fill(g, c, x + i * 6, y + 14 - h, 3.5, h, 1.5);
        }
    }

    private static String time(double sec) {
        int s = (int) Math.max(0, sec);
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
