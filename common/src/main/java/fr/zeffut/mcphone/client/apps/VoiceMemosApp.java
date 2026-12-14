package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.net.VoiceNotes;
import fr.zeffut.mcphone.client.ui.*;
import fr.zeffut.mcphone.client.ui.TextField;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.awt.*;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Dictaphone : enregistre au micro du téléphone (Opus, jusqu'à 30 min), liste des enregistrements avec forme d'onde,
 * lecture, avance / retour de 15 s, renommage et suppression. Le son reste sur le PC (config/mcphone/memos).
 */
public final class VoiceMemosApp extends App {
    private static final long MAX_MS = 30 * 60_000L;
    private static final int MEMO_BARS = 64;
    private static final double ROW = 62, ROW_OPEN = 168;

    private VoiceNotes.Recording rec;
    private String recName = "";
    private double recT0 = -10, recEndT0 = -10;
    /** Enregistrement déplié (lecteur). */
    private long selected;
    private double selectT0 = -10;
    private final Map<Long, Double> pausedAt = new HashMap<>();
    /** Glisser sur la forme d'onde : position visée (0..1), ou -1. */
    private double scrub = -1;
    private boolean scrubWasPlaying;
    private final TextField nameField = new TextField(false);
    private long renaming;
    /** Hauteur animée du panneau du bas. */
    private double panelH = 118;
    private double lastT;

    public VoiceMemosApp() {
        super("voicememos", N_("Dictaphone"));
        nameField.maxLength = 40;
        nameField.onSubmit = s -> finishRename();
    }

    private static PhoneData data() { return PhoneData.get(); }

    private static VoiceNotes.Player player() { return VoiceNotes.player(); }

    private double now() { return PhoneOS.get().time(); }

    @Override
    public java.util.List<Shortcut> shortcuts() {
        return java.util.List.of(new Shortcut(tr("Nouvel enregistrement"), "mic", () -> { PhoneOS.get().open(id); startRecording(); }));
    }

    @Override
    public void onOpen() { renaming = 0; }

    @Override
    public void onClose() {
        // Pas de micro ouvert en cachette : quitter l'app termine et range l'enregistrement.
        if (rec != null) stopRecording();
        finishRename();
        stopPlayback();
    }

    @Override
    public boolean back() {
        if (renaming != 0) { finishRename(); return true; }
        if (rec != null) { stopRecording(); return true; }
        if (selected != 0) { stopPlayback(); selected = 0; return true; }
        return false;
    }

    @Override
    public void tick() {
        if (rec == null) return;
        if (rec.error() != null) {
            String e = rec.error();
            rec.cancel();
            rec = null;
            recEndT0 = now();
            PhoneOS.get().toast(I18n.trMsg(e));
        } else if (rec.full()) {
            stopRecording();
        }
    }

    @Override
    public boolean animating() {
        double t = now();
        return rec != null || isMemoPlaying() || t - recT0 < 0.8 || t - recEndT0 < 0.8
                || t - selectT0 < 0.6 || scrub >= 0 || Math.abs(panelH - targetPanel()) > 0.5;
    }

    private boolean isMemoPlaying() {
        for (PhoneData.Memo m : data().memos) if (player().playing(-m.id)) return true;
        return false;
    }

    // ---- Enregistrement ----------------------------------------------------------------------------

    public void startRecording() {
        if (rec != null) return;
        stopPlayback();
        VoiceNotes.Recording r = VoiceNotes.record(MAX_MS);
        if (r == null) { PhoneOS.get().toast(tr("Micro occupé par un appel")); return; }
        rec = r;
        recName = defaultName();
        recT0 = now();
        selected = 0;
        renaming = 0;
        PhoneOS.get().focus = null;
    }

    private void stopRecording() {
        VoiceNotes.Recording r = rec;
        if (r == null) return;
        rec = null;
        recEndT0 = now();
        VoiceNotes.Clip clip = r.finish(MEMO_BARS);
        if (clip == null) { PhoneOS.get().toast(tr("Enregistrement trop court")); return; }
        PhoneData.Memo m = new PhoneData.Memo();
        m.id = Math.max(1, System.currentTimeMillis());
        for (PhoneData.Memo o : data().memos) if (o.id >= m.id) m.id = o.id + 1;
        m.name = recName;
        m.created = System.currentTimeMillis();
        m.ms = clip.ms();
        m.bars = clip.bars();
        VoiceNotes.saveMemo(m.id, clip.data());
        data().memos.add(0, m);
        PhoneData.save();
        selected = m.id;
        selectT0 = now();
        scroll.reset();
    }

    /** Nom par défaut : le biome où l'on se trouve (comme le lieu sur un vrai téléphone), numéroté s'il existe déjà. */
    private String defaultName() {
        String base = tr("Nouvel enregistrement");
        Minecraft mc = Minecraft.getInstance();
        try {
            if (mc.player != null && mc.level != null) {
                base = mc.level.getBiome(mc.player.blockPosition()).unwrapKey()
                        .map(k -> Component.translatable("biome." + k.identifier().getNamespace() + "." + k.identifier().getPath()).getString())
                        .orElse(base);
            }
        } catch (Throwable ignored) {}
        String name = base;
        for (int n = 2; exists(name); n++) name = base + " " + n;
        return name;
    }

    private boolean exists(String name) {
        for (PhoneData.Memo m : data().memos) if (m.name.equals(name)) return true;
        return false;
    }

    // ---- Lecture -----------------------------------------------------------------------------------

    private double position(PhoneData.Memo m) {
        if (scrub >= 0 && m.id == selected) return scrub * m.ms / 1000.0;
        if (player().playing(-m.id)) return Math.min(m.ms / 1000.0, player().position(-m.id));
        return pausedAt.getOrDefault(m.id, 0.0);
    }

    private void toggle(PhoneData.Memo m) {
        if (rec != null) return;
        if (player().playing(-m.id)) {
            pausedAt.put(m.id, player().position(-m.id));
            player().stop();
            return;
        }
        if (!VoiceNotes.available(-m.id)) { PhoneOS.get().toast(tr("Fichier introuvable")); return; }
        double from = pausedAt.getOrDefault(m.id, 0.0);
        if (from > m.ms / 1000.0 - 0.2) from = 0;
        play(m, from);
    }

    private void play(PhoneData.Memo m, double from) {
        pausedAt.remove(m.id);
        player().onEnd(mid -> { if (mid == -m.id) pausedAt.remove(m.id); });
        player().play(-m.id, Math.max(0, from));
    }

    private void seek(PhoneData.Memo m, double sec) {
        double dur = m.ms / 1000.0;
        sec = Math.max(0, Math.min(dur - 0.05, sec));
        if (player().playing(-m.id)) play(m, sec);
        else pausedAt.put(m.id, sec);
    }

    private void stopPlayback() {
        for (PhoneData.Memo m : data().memos)
            if (player().playing(-m.id)) { pausedAt.put(m.id, player().position(-m.id)); player().stop(); }
    }

    private void delete(PhoneData.Memo m) {
        VoiceNotes.deleteMemo(m.id);
        data().memos.remove(m);
        pausedAt.remove(m.id);
        if (selected == m.id) selected = 0;
        if (renaming == m.id) { renaming = 0; PhoneOS.get().focus = null; }
        PhoneData.save();
        PhoneOS.get().toast(tr("Enregistrement supprimé"));
    }

    private void startRename(PhoneData.Memo m) {
        renaming = m.id;
        nameField.set(m.name);
        nameField.focus();
    }

    private void finishRename() {
        if (renaming == 0) return;
        for (PhoneData.Memo m : data().memos) {
            if (m.id != renaming) continue;
            String n = nameField.text.strip();
            if (!n.isEmpty()) { m.name = n; PhoneData.save(); }
        }
        renaming = 0;
        if (PhoneOS.get().focus == nameField) PhoneOS.get().focus = null;
    }

    // ---- Dessin ------------------------------------------------------------------------------------

    private double targetPanel() { return rec != null ? 300 : 118; }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        double t = now();
        double dt = Math.max(0, Math.min(0.1, t - lastT));
        lastT = t;
        panelH += (targetPanel() - panelH) * (1 - Math.exp(-dt * 12));
        if (Math.abs(targetPanel() - panelH) < 0.5) panelH = targetPanel();

        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        double panelTop = Ui.H - panelH;
        List<PhoneData.Memo> memos = data().memos;

        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, panelTop - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, tr("Dictaphone"), null, null);
        double contentTop = y;
        if (memos.isEmpty()) {
            empty(g, tr("Aucun enregistrement"), tr("Touche le bouton rouge pour enregistrer ta voix, une idée ou l'ambiance autour de toi."), y + 110);
        } else {
            for (PhoneData.Memo m : memos) {
                double h = m.id == selected ? ROW + (ROW_OPEN - ROW) * Anim.easeOut((t - selectT0) / 0.35) : ROW;
                drawRow(g, ctx, m, y, h);
                y += h;
            }
        }
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(y - contentTop + contentTop + 30, panelTop);

        drawPanel(g, ctx, panelTop, t);
    }

    private void drawRow(Graphics2D g, Ctx ctx, PhoneData.Memo m, double ry, double h) {
        boolean open = m.id == selected;
        if (open) Ui.fill(g, Ui.card(), 0, ry, Ui.W, h, 0);
        else if (ctx.hover(0, ry, Ui.W, h)) Ui.fill(g, Ui.alpha(Ui.card(), 0.6), 0, ry, Ui.W, h, 0);
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, ry, Ui.W, h));
        double x = 18, w = Ui.W - 36;
        if (renaming == m.id) {
            Ui.fill(g, Ui.card2(), x - 6, ry + 8, w + 12, 26, 8);
            nameField.draw(g, ctx, x, ry + 26, w, 20, Ui.font(600, 15), Ui.text());
        } else {
            Ui.text(g, Ui.ellipsize(g, m.name, Ui.font(600, 15), w - (open ? 30 : 0)), x, ry + 26, Ui.font(600, 15), Ui.text());
            if (open) {
                Ui.glyph(g, "edit", Ui.ACCENT, Ui.W - 38, ry + 12, 18);
                ctx.button(Ui.W - 50, ry + 4, 46, 34, () -> startRename(m));
            }
        }
        String date = new SimpleDateFormat(tr("dd/MM HH:mm")).format(new Date(m.created));
        Ui.text(g, date, x, ry + 46, Ui.font(400, 12), Ui.text2());
        if (!open) Ui.text(g, VoiceNotes.clock(m.ms / 1000.0), Ui.W - 18, ry + 46, Ui.font(400, 12), Ui.text2(), Ui.Align.RIGHT);
        if (!open) {
            ctx.button(0, ry, Ui.W, h, () -> {
                finishRename();
                if (rec != null) return;
                stopPlayback();
                selected = m.id;
                selectT0 = now();
            });
            ctx.longPress(0, ry, Ui.W, h, () -> delete(m));
        } else if (h > ROW + 20) {
            drawPlayer(g, ctx, m, ry);
        }
        g.setClip(clip);
        Ui.fill(g, Ui.separator(), open ? 0 : 18, ry + h - 0.7, Ui.W, 0.7, 0);
    }

    private void drawPlayer(Graphics2D g, Ctx ctx, PhoneData.Memo m, double ry) {
        double dur = Math.max(0.1, m.ms / 1000.0);
        double pos = position(m), frac = Math.max(0, Math.min(1, pos / dur));
        boolean playing = player().playing(-m.id);
        // Forme d'onde : jouée en couleur du texte, le reste en gris, tête de lecture bleue.
        double wx = 18, ww = Ui.W - 36, wy = ry + 58, wh = 34;
        float[] bars = m.bars == null || m.bars.length == 0 ? new float[]{0.1f} : m.bars;
        double step = ww / bars.length;
        for (int i = 0; i < bars.length; i++) {
            double bh = Math.max(2.5, bars[i] * wh);
            double bx = wx + i * step + step * 0.2;
            boolean played = (i + 0.5) / bars.length <= frac;
            Ui.fill(g, played ? Ui.text() : Ui.alpha(Ui.text2(), 0.45), bx, wy + (wh - bh) / 2, Math.max(1.4, step * 0.6), bh, 1);
        }
        double hx = wx + ww * frac;
        Ui.fill(g, Ui.ACCENT, hx - 1, wy - 6, 2, wh + 12, 1);
        Ui.circle(g, Ui.ACCENT, hx, wy - 6, 3.5);
        ctx.press(wx - 8, wy - 12, ww + 16, wh + 24, new Ctx.Press() {
            private double frac(double x) {
                return Math.max(0, Math.min(1, (x - wx) / ww));
            }
            @Override public void down(double x, double y) {
                scrubWasPlaying = player().playing(-m.id);
                if (scrubWasPlaying) { player().stop(); }
                scrub = frac(x);
            }
            @Override public void move(double x, double y) { scrub = frac(x); }
            @Override public void up(double x, double y, boolean cancel) {
                double target = scrub * dur;
                scrub = -1;
                pausedAt.put(m.id, target);
                if (scrubWasPlaying && !cancel) play(m, target);
            }
        });
        // Temps
        Ui.text(g, VoiceNotes.clock(pos), wx, ry + 110, Ui.font(400, 11), Ui.text2());
        Ui.text(g, "-" + VoiceNotes.clock(dur - pos), wx + ww, ry + 110, Ui.font(400, 11), Ui.text2(), Ui.Align.RIGHT);
        // Commandes : -15 s, lecture, +15 s, corbeille
        double cy = ry + 138, cx = Ui.W / 2.0;
        skipIcon(g, cx - 64, cy, false);
        ctx.button(cx - 86, cy - 20, 44, 40, () -> seek(m, position(m) - 15));
        Ui.glyph(g, playing ? "pause" : "play", Ui.text(), cx - 14, cy - 14, 28);
        ctx.button(cx - 24, cy - 22, 48, 44, () -> toggle(m));
        skipIcon(g, cx + 64, cy, true);
        ctx.button(cx + 42, cy - 20, 44, 40, () -> seek(m, position(m) + 15));
        Ui.glyph(g, "trash", Ui.ACCENT, Ui.W - 40, cy - 11, 22);
        ctx.button(Ui.W - 52, cy - 20, 46, 40, () -> delete(m));
    }

    /** Flèche circulaire « 15 » (avance ou retour). */
    private static void skipIcon(Graphics2D g, double cx, double cy, boolean forward) {
        Color c = Ui.text();
        double r = 12;
        Stroke old = g.getStroke();
        g.setStroke(new BasicStroke(1.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(c);
        // Arc ouvert en haut, flèche au bout.
        double start = forward ? 120 : 60, extent = forward ? 290 : -290;
        g.draw(new Arc2D.Double(cx - r, cy - r, r * 2, r * 2, start, extent, Arc2D.OPEN));
        double a = Math.toRadians(start);
        double ax = cx + r * Math.cos(a), ay = cy - r * Math.sin(a);
        Path2D head = new Path2D.Double();
        double d = forward ? 1 : -1;
        head.moveTo(ax - 4.5 * d, ay - 3.5);
        head.lineTo(ax, ay);
        head.lineTo(ax - 4.5 * d, ay + 3.5);
        g.draw(head);
        g.setStroke(old);
        Ui.text(g, "15", cx, cy + 4, Ui.font(700, 9), c, Ui.Align.CENTER);
    }

    private void drawPanel(Graphics2D g, Ctx ctx, double top, double t) {
        Ui.fill(g, Ui.card(), 0, top, Ui.W, Ui.H - top + 40, 22);
        Ui.fill(g, Ui.separator(), 0, top, Ui.W, 0.7, 0);
        double open = Anim.clamp01((panelH - 118) / (300 - 118));
        double by = Ui.H - 68;

        if (open > 0.02) {
            Composite oc = g.getComposite();
            g.setComposite(AlphaComposite.SrcOver.derive((float) open));
            String name = rec != null ? recName : "";
            Ui.text(g, Ui.ellipsize(g, name, Ui.font(600, 17), Ui.W - 40), Ui.W / 2.0, top + 38, Ui.font(600, 17), Ui.text(), Ui.Align.CENTER);
            long ms = rec != null ? rec.ms() : 0;
            String clock = String.format("%d:%02d,%d", ms / 60000, ms / 1000 % 60, ms / 100 % 10);
            Ui.text(g, clock, Ui.W / 2.0, top + 70, Ui.font(400, 15), Ui.text2(), Ui.Align.CENTER);
            // Forme d'onde en direct : défile vers la gauche, ligne rouge = maintenant.
            double wy = top + 92, wh = 72, mid = wy + wh / 2, lineX = Ui.W - 70;
            int n = 56;
            float[] lv = rec != null ? rec.recent(n) : new float[n];
            double step = (lineX - 14) / n;
            for (int i = 0; i < n; i++) {
                double bh = Math.max(2, lv[i] * wh);
                Ui.fill(g, Ui.text2(), 14 + i * step, mid - bh / 2, Math.max(1.4, step * 0.55), bh, 1);
            }
            Ui.fill(g, Ui.alpha(Ui.text2(), 0.35), lineX, mid - 0.4, Ui.W - 14 - lineX, 0.8, 0);
            Ui.fill(g, Ui.RED, lineX - 1, wy - 6, 2, wh + 12, 1);
            Ui.circle(g, Ui.RED, lineX, wy - 6, 3.5);
            if (rec != null && rec.paused()) Ui.text(g, tr("En pause"), Ui.W / 2.0, wy + wh + 22, Ui.font(600, 12), Ui.RED, Ui.Align.CENTER);
            else if (rec != null) Ui.text(g, tr("Max. %d min", MAX_MS / 60000), Ui.W / 2.0, wy + wh + 22, Ui.font(400, 11), Ui.text2(), Ui.Align.CENTER);
            // Pause / reprise (à gauche du bouton)
            if (rec != null) {
                VoiceNotes.Recording r = rec;
                double px = 62;
                Ui.circle(g, Ui.card2(), px, by, 22);
                if (r.paused()) Ui.circle(g, Ui.RED, px, by, 8);
                else Ui.glyph(g, "pause", Ui.RED, px - 10, by - 10, 20);
                ctx.button(px - 26, by - 26, 52, 52, () -> r.pause(!r.paused()));
                Ui.text(g, r.paused() ? tr("Reprendre") : tr("Pause"), px, by + 38, Ui.font(400, 10), Ui.text2(), Ui.Align.CENTER);
            }
            g.setComposite(oc);
        }

        // Bouton d'enregistrement : rond rouge → carré arrondi pendant l'enregistrement.
        Color ring = Ui.dark() ? new Color(0xEDEDF0) : new Color(0xC7C7CC);
        Stroke old = g.getStroke();
        g.setStroke(new BasicStroke(3.5f));
        g.setColor(ring);
        g.draw(new java.awt.geom.Ellipse2D.Double(Ui.W / 2.0 - 31, by - 31, 62, 62));
        g.setStroke(old);
        double k = rec != null ? Anim.spring(t - recT0, 3, 0.7) : 1 - Anim.easeOut((t - recEndT0) / 0.3);
        k = Anim.clamp01(k);
        double size = Anim.lerp(52, 26, k), rad = Anim.lerp(26, 6, k);
        if (rec != null) {
            // Respiration au rythme de la voix.
            size += rec.level() * 2;
        }
        g.setColor(Ui.RED);
        g.fill(new RoundRectangle2D.Double(Ui.W / 2.0 - size / 2, by - size / 2, size, size, rad * 2, rad * 2));
        ctx.button(Ui.W / 2.0 - 34, by - 34, 68, 68, () -> { if (rec != null) stopRecording(); else startRecording(); });
    }
}
