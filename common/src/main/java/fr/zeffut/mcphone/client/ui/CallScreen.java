package fr.zeffut.mcphone.client.ui;
import static fr.zeffut.mcphone.client.ui.I18n.tr;

import fr.zeffut.mcphone.client.net.Calls;
import fr.zeffut.mcphone.client.net.Online;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Écran d'appel (au-dessus de toutes les apps) : appel entrant / sortant / en cours, voix ou FaceTime,
 * à plusieurs, double appel (attente, basculer, fusionner), ajout d'un participant et message vocal.
 */
final class CallScreen {
    private CallScreen() {}

    /** Liste « ajouter un participant » ouverte. */
    private static boolean picking;

    static boolean visible() {
        return Calls.get().active() || Calls.get().endReason() != null;
    }

    static void render(Graphics2D g, Ctx ctx) {
        Calls c = Calls.get();
        if (c.recording()) { renderRecording(g, ctx, c); return; }
        Calls.State st = c.state();
        Calls.Call call = c.shown();
        if (st == Calls.State.NONE || call == null) { picking = false; renderEnd(g, ctx, c); return; }
        Online.Person peer = c.peer();
        String name = call.title().isEmpty() && peer != null ? Online.get().displayName(peer.number()) : call.title();
        boolean onHoldOnly = c.current() == null && c.incoming() == null;
        boolean videoView = c.video() && st == Calls.State.ACTIVE && !onHoldOnly;
        boolean group = call.group();

        // Fond : image(s) des autres, sinon dégradé.
        Map<Integer, BufferedImage> frames = c.remoteFrames();
        List<Calls.Member> cams = new ArrayList<>();
        if (videoView) for (Calls.Member m : call.others()) if (frames.containsKey(m.slot()) && c.cameraOn(m.slot())) cams.add(m);
        if (!cams.isEmpty()) {
            grid(g, c, cams);
            g.setPaint(new GradientPaint(0, 0, new Color(0, 0, 0, 120), 0, 150, new Color(0, 0, 0, 0)));
            g.fillRect(0, 0, Ui.W, 150);
            g.setPaint(new GradientPaint(0, Ui.H - 250, new Color(0, 0, 0, 0), 0, Ui.H, new Color(0, 0, 0, 160)));
            g.fillRect(0, Ui.H - 250, Ui.W, 250);
        } else {
            Color base = Ui.colorFor(name);
            g.setPaint(new GradientPaint(0, 0, Ui.mix(base, Color.BLACK, 0.35), 0, Ui.H, Ui.mix(base, Color.BLACK, 0.85)));
            g.fillRect(0, 0, Ui.W, Ui.H);
        }

        String status = switch (st) {
            case OUTGOING -> c.video() ? tr("FaceTime…") : tr("Appel…");
            case INCOMING -> (c.video() ? tr("FaceTime vidéo") : tr("Appel entrant")) + (group ? " · " + tr("%d personnes", call.others().size() + 1) : "");
            default -> onHoldOnly ? tr("En attente") : String.format("%d:%02d", c.seconds() / 60, c.seconds() % 60) + (c.direct() ? "  ·  HD" : "");
        };
        double topY = c.held() != null && !onHoldOnly ? 40 : 0; // place pour le bandeau « en attente »
        if (!cams.isEmpty()) {
            Ui.text(g, Ui.ellipsize(g, name, Ui.font(600, 17), Ui.W - 40), Ui.W / 2.0, 76 + topY, Ui.font(600, 17), Color.WHITE, Ui.Align.CENTER);
            Ui.text(g, status, Ui.W / 2.0, 94 + topY, Ui.font(400, 12), new Color(255, 255, 255, 200), Ui.Align.CENTER);
        } else {
            double ay = 150 + topY * 0.5;
            if (group) avatars(g, c, call, ay);
            else {
                double pulse = st == Calls.State.ACTIVE && !onHoldOnly ? c.voice().level(soloSlot(call)) * 14 : (Math.sin(ctx.time * 4) + 1) * 4;
                Ui.circle(g, new Color(255, 255, 255, 40), Ui.W / 2.0, ay, 50 + pulse);
                Ui.avatar(g, name, peer == null ? null : peer.uuid(), Ui.W / 2.0, ay, 46);
            }
            Ui.text(g, Ui.ellipsize(g, name, Ui.font(600, 22), Ui.W - 30), Ui.W / 2.0, ay + 80, Ui.font(600, group ? 18 : 24), Color.WHITE, Ui.Align.CENTER);
            Ui.text(g, status, Ui.W / 2.0, ay + 102, Ui.font(400, 14), new Color(255, 255, 255, 200), Ui.Align.CENTER);
            String extra = null;
            if (videoView && !c.peerCameraOn()) extra = tr("Caméra coupée");
            else if (videoView) extra = tr("En attente de l'image…");
            if (st == Calls.State.ACTIVE && c.voice().micError() != null) extra = c.voice().micError();
            if (c.reconnecting()) extra = tr("Reconnexion au réseau…");
            if (extra != null) Ui.text(g, extra, Ui.W / 2.0, ay + 122, Ui.font(400, 12), new Color(255, 255, 255, 160), Ui.Align.CENTER);
        }

        // Ma caméra (vignette)
        BufferedImage local = c.localFrame();
        if (videoView && c.cameraOn()) {
            double vy = 106 + topY;
            Ui.fill(g, new Color(0, 0, 0, 80), Ui.W - 96, vy, 82, 132, 12);
            // Vignette au FPS du jeu (viseur GPU) ; sinon la dernière image envoyée.
            if (!PhoneOS.get().live(g, Ui.W - 95, vy + 1, 80, 130, 11) && local != null) Ui.drawCover(g, local, Ui.W - 95, vy + 1, 80, 130, 11);
        }

        // Bandeau de l'appel en attente.
        Calls.Call held = c.held();
        if (held != null && !onHoldOnly) {
            Ui.fill(g, new Color(0, 0, 0, 110), 10, 40, Ui.W - 20, 34, 17);
            Ui.text(g, Ui.ellipsize(g, held.title(), Ui.font(600, 12), 130), 24, 62, Ui.font(600, 12), Color.WHITE);
            Ui.text(g, tr("en attente"), 24 + Math.min(130, Ui.width(g, held.title(), Ui.font(600, 12))) + 6, 62, Ui.font(400, 12), new Color(255, 255, 255, 170));
            Ui.fill(g, new Color(255, 255, 255, 60), Ui.W - 92, 45, 74, 24, 12);
            Ui.text(g, tr("Basculer"), Ui.W - 55, 61, Ui.font(600, 12), Color.WHITE, Ui.Align.CENTER);
            ctx.button(10, 40, Ui.W - 20, 34, c::swap);
        }

        double by = Ui.H - 92;
        if (st == Calls.State.INCOMING) {
            button(g, ctx, "hangup", tr("Refuser"), 70, by, Ui.RED, c::hangup);
            button(g, ctx, c.video() ? "video" : "call", tr("Accepter"), Ui.W - 70, by, Ui.GREEN, c::answer);
            return;
        }
        if (onHoldOnly) {
            button(g, ctx, "hangup", tr("Raccrocher"), 70, by, Ui.RED, c::hangup);
            button(g, ctx, "call", tr("Reprendre"), Ui.W - 70, by, Ui.GREEN, c::swap);
            return;
        }
        if (st == Calls.State.ACTIVE) {
            double r1 = by - 166, r2 = by - 86;
            boolean muted = c.voice().muted();
            boolean svc = c.voice().svcMuted();
            toggle(g, ctx, muted ? "micoff" : "mic", svc ? tr("Muet (Voice Chat)") : muted ? tr("Micro coupé") : tr("Micro"), 48, r1, muted,
                    () -> c.voice().setMuted(!c.voice().muted()));
            if (c.video()) toggle(g, ctx, "video", c.cameraOn() ? tr("Caméra") : tr("Caméra coupée"), Ui.W / 2.0, r1, !c.cameraOn(), c::toggleCamera);
            else toggle(g, ctx, "plus", tr("Ajouter"), Ui.W / 2.0, r1, false, () -> picking = true);
            toggle(g, ctx, "speaker", c.speaker() ? tr("Haut-parleur") : tr("Écouteur"), Ui.W - 48, r1, c.speaker(), c::toggleSpeaker);
            if (c.video()) toggle(g, ctx, "plus", tr("Ajouter"), 48, r2, false, () -> picking = true);
            if (held != null) {
                toggle(g, ctx, "repeat", tr("Basculer"), c.video() ? Ui.W / 2.0 : 48, r2, false, c::swap);
                toggle(g, ctx, "grid", tr("Fusionner"), Ui.W - 48, r2, false, c::merge);
            } else if (c.video() && c.cameraOn()) {
                // Caméra avant (selfie : on se voit, le décor derrière) / arrière (ce qu'on regarde).
                boolean front = fr.zeffut.mcphone.client.Selfie.active();
                toggle(g, ctx, "flip", front ? tr("Caméra avant") : tr("Caméra arrière"), Ui.W / 2.0, r2, front, () -> {
                    if (fr.zeffut.mcphone.client.Selfie.active()) fr.zeffut.mcphone.client.Selfie.stop();
                    else fr.zeffut.mcphone.client.Selfie.startCall();
                });
            }
        }
        button(g, ctx, "hangup", tr("Raccrocher"), Ui.W / 2.0, by, Ui.RED, c::hangup);

        // Double appel : quelqu'un d'autre appelle.
        Calls.Call waiting = c.waiting();
        if (waiting != null) renderWaiting(g, ctx, c, waiting);
        else if (picking && st == Calls.State.ACTIVE) renderPicker(g, ctx, c, call);
        if (st != Calls.State.ACTIVE) picking = false;
    }

    /** Vidéo d'un participant : par la carte graphique (fluide, sans coût pour le jeu), sinon en Java2D. */
    private static void cover(Graphics2D g, Map<Integer, BufferedImage> frames, int slot, double x, double y, double w, double h) {
        if (PhoneOS.get().video(g, slot, x, y, w, h)) return;
        BufferedImage img = frames.get(slot);
        if (img != null) Ui.drawCover(g, img, x, y, w, h, 0);
    }

    private static int soloSlot(Calls.Call call) {
        List<Calls.Member> o = call.others();
        return o.isEmpty() ? -1 : o.get(0).slot();
    }

    /** Images des autres participants : plein écran à deux, en mosaïque à plusieurs. */
    private static void grid(Graphics2D g, Calls c, List<Calls.Member> cams) {
        Map<Integer, BufferedImage> frames = c.remoteFrames();
        int n = cams.size();
        if (n == 1) { cover(g, frames, cams.get(0).slot(), 0, 0, Ui.W, Ui.H); return; }
        int cols = n <= 2 ? 1 : 2, rows = (n + cols - 1) / cols;
        double cw = Ui.W / (double) cols, ch = Ui.H / (double) rows;
        for (int i = 0; i < n; i++) {
            Calls.Member m = cams.get(i);
            double x = (i % cols) * cw, y = (i / cols) * ch;
            cover(g, frames, m.slot(), x + 1, y + 1, cw - 2, ch - 2);
            // Contour vert quand il parle, comme sur FaceTime.
            if (c.voice().level(m.slot()) > 0.08) {
                g.setColor(Ui.GREEN);
                g.setStroke(new BasicStroke(3f));
                g.draw(new Rectangle.Double(x + 2.5, y + 2.5, cw - 5, ch - 5));
            }
            String nm = Online.get().displayName(m.person().number());
            double w = Ui.width(g, nm, Ui.font(600, 11)) + 16;
            Ui.fill(g, new Color(0, 0, 0, 120), x + 8, y + ch - 30, w, 20, 10);
            Ui.text(g, nm, x + 16, y + ch - 16, Ui.font(600, 11), Color.WHITE);
        }
    }

    /** Avatars des participants (appel de groupe), animés quand ils parlent. */
    private static void avatars(Graphics2D g, Calls c, Calls.Call call, double cy) {
        List<Calls.Member> o = call.others();
        int n = Math.min(4, o.size());
        double r = n <= 2 ? 34 : 28, gap = r * 2 + 8;
        double x0 = Ui.W / 2.0 - gap * (n - 1) / 2.0;
        for (int i = 0; i < n; i++) {
            Calls.Member m = o.get(i);
            double x = x0 + i * gap;
            boolean ringing = m.state().equals("ringing");
            float lv = c.voice().level(m.slot());
            if (lv > 0.05) Ui.circle(g, new Color(52, 199, 89, 150), x, cy, r + 3 + lv * 6);
            Ui.avatar(g, Online.get().displayName(m.person().number()), m.person().uuid(), x, cy, r);
            if (ringing) {
                Ui.circle(g, new Color(0, 0, 0, 120), x, cy, r);
                Ui.text(g, tr("Appel…"), x, cy + 4, Ui.font(600, 10), Color.WHITE, Ui.Align.CENTER);
            } else if (m.state().equals("held")) {
                Ui.circle(g, new Color(0, 0, 0, 120), x, cy, r);
                Ui.text(g, tr("Attente"), x, cy + 4, Ui.font(600, 10), Color.WHITE, Ui.Align.CENTER);
            }
        }
        if (o.size() > n) Ui.text(g, "+" + (o.size() - n), x0 + n * gap - 4, cy + 5, Ui.font(600, 14), Color.WHITE);
    }

    /** Carte « double appel » : refuser, mettre en attente et répondre, ou raccrocher et répondre. */
    private static void renderWaiting(Graphics2D g, Ctx ctx, Calls c, Calls.Call w) {
        g.setColor(new Color(0, 0, 0, 120));
        g.fillRect(0, 0, Ui.W, Ui.H);
        double y = 110;
        Ui.fill(g, new Color(40, 40, 44, 245), 12, y, Ui.W - 24, 236, 22);
        Online.Person p = w.main();
        String nm = w.title();
        Ui.avatar(g, nm, p == null ? null : p.uuid(), Ui.W / 2.0, y + 44, 26);
        Ui.text(g, Ui.ellipsize(g, nm, Ui.font(600, 17), Ui.W - 60), Ui.W / 2.0, y + 94, Ui.font(600, 17), Color.WHITE, Ui.Align.CENTER);
        Ui.text(g, (w.video ? tr("FaceTime entrant") : tr("Appel entrant")), Ui.W / 2.0, y + 112, Ui.font(400, 12), new Color(255, 255, 255, 170), Ui.Align.CENTER);
        double bw = (Ui.W - 24 - 36) / 3.0, bx = 24, byy = y + 130;
        choice(g, ctx, "hangup", tr("Refuser"), bx, byy, bw, Ui.RED, c::decline);
        choice(g, ctx, "pause", tr("Attente + répondre"), bx + bw + 6, byy, bw, Ui.GREEN, c::answer);
        choice(g, ctx, "call", tr("Fin + répondre"), bx + (bw + 6) * 2, byy, bw, Ui.GREEN, c::answerEnd);
    }

    private static void choice(Graphics2D g, Ctx ctx, String glyph, String label, double x, double y, double w, Color bg, Runnable a) {
        Ui.circle(g, bg, x + w / 2, y + 28, 24);
        Ui.glyph(g, glyph, Color.WHITE, x + w / 2 - 11, y + 17, 22);
        List<String> lines = Ui.wrap(g, label, Ui.font(400, 11), w);
        double ly = y + 70;
        for (String l : lines) { Ui.text(g, l, x + w / 2, ly, Ui.font(400, 11), Color.WHITE, Ui.Align.CENTER); ly += 13; }
        ctx.button(x, y, w, 96, a);
    }

    /** Ajouter quelqu'un à l'appel : liste des contacts (en ligne d'abord). */
    private static void renderPicker(Graphics2D g, Ctx ctx, Calls c, Calls.Call call) {
        g.setColor(new Color(0, 0, 0, 130));
        g.fillRect(0, 0, Ui.W, Ui.H);
        ctx.button(0, 0, Ui.W, Ui.H, () -> picking = false);
        double y = 96;
        Online on = Online.get();
        List<Online.Contact> list = new ArrayList<>(on.contacts);
        list.removeIf(ct -> call.members.stream().anyMatch(m -> m.person().number().equals(ct.number())));
        list.sort((a, b) -> Boolean.compare(on.isOnline(b.number()), on.isOnline(a.number())));
        int n = Math.min(7, list.size());
        double h = 56 + Math.max(1, n) * 46;
        Ui.fill(g, new Color(40, 40, 44, 250), 12, y, Ui.W - 24, h, 20);
        ctx.button(12, y, Ui.W - 24, h, () -> { });
        Ui.text(g, tr("Ajouter à l'appel"), 28, y + 30, Ui.font(700, 16), Color.WHITE);
        Ui.glyph(g, "close", new Color(255, 255, 255, 170), Ui.W - 48, y + 14, 20);
        ctx.button(Ui.W - 58, y + 4, 44, 40, () -> picking = false);
        y += 46;
        if (list.isEmpty()) Ui.text(g, tr("Aucun autre contact."), 28, y + 26, Ui.font(400, 12), new Color(255, 255, 255, 170));
        for (int i = 0; i < n; i++) {
            Online.Contact ct = list.get(i);
            boolean online = on.isOnline(ct.number());
            Ui.avatar(g, ct.name(), on.uuidOf(ct.number()), 44, y + 23, 15);
            Ui.text(g, Ui.ellipsize(g, ct.name(), Ui.font(600, 14), 150), 68, y + 21, Ui.font(600, 14), online ? Color.WHITE : new Color(255, 255, 255, 120));
            Ui.text(g, online ? tr("en ligne") : tr("hors ligne"), 68, y + 36, Ui.font(400, 11), online ? Ui.GREEN : new Color(255, 255, 255, 110));
            Ui.glyph(g, "plus", Ui.GREEN, Ui.W - 52, y + 13, 20);
            ctx.button(12, y, Ui.W - 24, 46, () -> { c.add(ct.number()); picking = false; });
            y += 46;
        }
    }

    /** Fin d'appel, avec « Laisser un message » si personne n'a répondu. */
    private static void renderEnd(Graphics2D g, Ctx ctx, Calls c) {
        String name = c.endName() == null ? "" : I18n.trMsg(c.endName());
        Color base = Ui.colorFor(name);
        g.setPaint(new GradientPaint(0, 0, Ui.mix(base, Color.BLACK, 0.35), 0, Ui.H, Ui.mix(base, Color.BLACK, 0.85)));
        g.fillRect(0, 0, Ui.W, Ui.H);
        Ui.avatar(g, name, null, Ui.W / 2.0, 190, 46);
        Ui.text(g, Ui.ellipsize(g, name, Ui.font(600, 22), Ui.W - 30), Ui.W / 2.0, 272, Ui.font(600, 22), Color.WHITE, Ui.Align.CENTER);
        String reason = c.endReason() == null ? "" : I18n.trMsg(c.endReason());
        Ui.text(g, reason, Ui.W / 2.0, 298, Ui.font(400, 14), new Color(255, 255, 255, 190), Ui.Align.CENTER);
        if (c.voicemailTarget() != null) {
            double by = Ui.H - 92;
            button(g, ctx, "close", tr("Fermer"), 70, by, new Color(255, 255, 255, 60), c::dismissEnd);
            button(g, ctx, "mic", tr("Message vocal"), Ui.W - 70, by, Ui.ACCENT, c::startVoicemail);
        }
    }

    /** Enregistrement d'un message vocal. */
    private static void renderRecording(Graphics2D g, Ctx ctx, Calls c) {
        g.setPaint(new GradientPaint(0, 0, new Color(30, 30, 34), 0, Ui.H, new Color(8, 8, 10)));
        g.fillRect(0, 0, Ui.W, Ui.H);
        int s = c.recordSeconds();
        float lv = c.voice().level();
        Ui.circle(g, new Color(255, 59, 48, 60), Ui.W / 2.0, 200, 52 + lv * 24);
        Ui.circle(g, Ui.RED, Ui.W / 2.0, 200, 44);
        Ui.glyph(g, "mic", Color.WHITE, Ui.W / 2.0 - 18, 182, 36);
        Ui.text(g, tr("Message vocal"), Ui.W / 2.0, 284, Ui.font(600, 20), Color.WHITE, Ui.Align.CENTER);
        Ui.text(g, String.format("0:%02d / 0:%02d", s, Calls.VOICEMAIL_MAX), Ui.W / 2.0, 308, Ui.font(400, 14), new Color(255, 255, 255, 190), Ui.Align.CENTER);
        // Barre de progression
        Ui.fill(g, new Color(255, 255, 255, 40), 40, 330, Ui.W - 80, 4, 2);
        Ui.fill(g, Ui.RED, 40, 330, (Ui.W - 80) * Math.min(1, s / (double) Calls.VOICEMAIL_MAX), 4, 2);
        double by = Ui.H - 92;
        button(g, ctx, "close", tr("Annuler"), 70, by, new Color(255, 255, 255, 60), c::cancelVoicemail);
        button(g, ctx, "send", tr("Envoyer"), Ui.W - 70, by, Ui.GREEN, c::sendVoicemail);
    }

    private static void button(Graphics2D g, Ctx ctx, String glyph, String label, double cx, double cy, Color bg, Runnable a) {
        Ui.circle(g, bg, cx, cy, 31);
        Ui.glyph(g, glyph, Color.WHITE, cx - 15, cy - 15, 30);
        Ui.text(g, label, cx, cy + 50, Ui.font(400, 12), Color.WHITE, Ui.Align.CENTER);
        ctx.button(cx - 34, cy - 34, 68, 68, a);
    }

    private static void toggle(Graphics2D g, Ctx ctx, String glyph, String label, double cx, double cy, boolean on, Runnable a) {
        Ui.circle(g, on ? Color.WHITE : new Color(255, 255, 255, 50), cx, cy, 26);
        Ui.glyph(g, glyph, on ? Color.BLACK : Color.WHITE, cx - 12, cy - 12, 24);
        Ui.text(g, label, cx, cy + 42, Ui.font(400, 11), Color.WHITE, Ui.Align.CENTER);
        ctx.button(cx - 28, cy - 28, 56, 56, a);
    }
}
