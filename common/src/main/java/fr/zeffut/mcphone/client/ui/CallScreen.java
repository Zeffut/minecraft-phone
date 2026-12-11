package fr.zeffut.mcphone.client.ui;

import fr.zeffut.mcphone.client.net.Calls;
import fr.zeffut.mcphone.client.net.Online;

import java.awt.*;
import java.awt.image.BufferedImage;

/** Écran d'appel (au-dessus de toutes les apps) : appel entrant / sortant / en cours, voix ou FaceTime. */
final class CallScreen {
    private CallScreen() {}

    static boolean visible() {
        return Calls.get().active() || Calls.get().endReason() != null;
    }

    static void render(Graphics2D g, Ctx ctx) {
        Calls c = Calls.get();
        Calls.State st = c.state();
        Online.Person peer = c.peer();
        String name = peer == null ? "" : Online.get().displayName(peer.number());
        boolean videoView = c.video() && st == Calls.State.ACTIVE;

        // Fond
        BufferedImage remote = c.remoteFrame();
        if (videoView && remote != null && c.peerCameraOn()) {
            Ui.drawCover(g, remote, 0, 0, Ui.W, Ui.H, 0);
            g.setPaint(new GradientPaint(0, 0, new Color(0, 0, 0, 120), 0, 150, new Color(0, 0, 0, 0)));
            g.fillRect(0, 0, Ui.W, 150);
            g.setPaint(new GradientPaint(0, Ui.H - 170, new Color(0, 0, 0, 0), 0, Ui.H, new Color(0, 0, 0, 150)));
            g.fillRect(0, Ui.H - 170, Ui.W, 170);
        } else {
            Color base = Ui.colorFor(name);
            g.setPaint(new GradientPaint(0, 0, Ui.mix(base, Color.BLACK, 0.35), 0, Ui.H, Ui.mix(base, Color.BLACK, 0.85)));
            g.fillRect(0, 0, Ui.W, Ui.H);
        }

        if (!c.active()) {
            Ui.avatar(g, name, peer == null ? null : peer.uuid(), Ui.W / 2.0, 190, 46);
            Ui.text(g, name, Ui.W / 2.0, 272, Ui.font(600, 22), Color.WHITE, Ui.Align.CENTER);
            Ui.text(g, c.endReason(), Ui.W / 2.0, 298, Ui.font(400, 14), new Color(255, 255, 255, 190), Ui.Align.CENTER);
            return;
        }

        String status = switch (st) {
            case OUTGOING -> c.video() ? "FaceTime…" : "Appel…";
            case INCOMING -> c.video() ? "FaceTime vidéo" : "Appel entrant";
            default -> String.format("%d:%02d", c.seconds() / 60, c.seconds() % 60) + (c.direct() ? "  ·  HD" : "");
        };
        if (videoView && remote != null && c.peerCameraOn()) {
            Ui.text(g, name, Ui.W / 2.0, 76, Ui.font(600, 17), Color.WHITE, Ui.Align.CENTER);
            Ui.text(g, status, Ui.W / 2.0, 94, Ui.font(400, 12), new Color(255, 255, 255, 200), Ui.Align.CENTER);
        } else {
            double pulse = st == Calls.State.ACTIVE ? c.voice().level() * 14 : (Math.sin(ctx.time * 4) + 1) * 4;
            Ui.circle(g, new Color(255, 255, 255, 40), Ui.W / 2.0, 170, 50 + pulse);
            Ui.avatar(g, name, peer == null ? null : peer.uuid(), Ui.W / 2.0, 170, 46);
            Ui.text(g, name, Ui.W / 2.0, 252, Ui.font(600, 24), Color.WHITE, Ui.Align.CENTER);
            Ui.text(g, status, Ui.W / 2.0, 276, Ui.font(400, 14), new Color(255, 255, 255, 200), Ui.Align.CENTER);
            if (videoView && !c.peerCameraOn()) Ui.text(g, "Caméra coupée", Ui.W / 2.0, 298, Ui.font(400, 12), new Color(255, 255, 255, 160), Ui.Align.CENTER);
            else if (videoView) Ui.text(g, "En attente de l'image…", Ui.W / 2.0, 298, Ui.font(400, 12), new Color(255, 255, 255, 160), Ui.Align.CENTER);
        }
        if (st == Calls.State.ACTIVE && c.voice().micError() != null) {
            Ui.text(g, c.voice().micError(), Ui.W / 2.0, 320, Ui.font(600, 12), new Color(0xFF9F0A), Ui.Align.CENTER);
        }

        // Ma caméra (vignette)
        BufferedImage local = c.localFrame();
        if (videoView && c.cameraOn()) {
            Ui.fill(g, new Color(0, 0, 0, 80), Ui.W - 96, 106, 82, 132, 12);
            // Vignette au FPS du jeu (viseur GPU) ; sinon la dernière image envoyée.
            if (!PhoneOS.get().live(g, Ui.W - 95, 107, 80, 130) && local != null) Ui.drawCover(g, local, Ui.W - 95, 107, 80, 130, 11);
        }

        double by = Ui.H - 92;
        if (st == Calls.State.INCOMING) {
            button(g, ctx, "hangup", "Refuser", 70, by, Ui.RED, c::hangup);
            button(g, ctx, c.video() ? "video" : "call", "Accepter", Ui.W - 70, by, Ui.GREEN, c::answer);
            return;
        }
        if (st == Calls.State.ACTIVE) {
            boolean muted = c.voice().muted();
            boolean svc = c.voice().svcMuted();
            toggle(g, ctx, muted ? "micoff" : "mic", svc ? "Muet (Voice Chat)" : muted ? "Micro coupé" : "Micro", 48, by - 86, muted,
                    () -> c.voice().setMuted(!c.voice().muted()));
            if (c.video()) toggle(g, ctx, "video", c.cameraOn() ? "Caméra" : "Caméra coupée", Ui.W / 2.0, by - 86, !c.cameraOn(), c::toggleCamera);
            toggle(g, ctx, "speaker", "Volume", Ui.W - 48, by - 86, false, null);
        }
        button(g, ctx, "hangup", "Raccrocher", Ui.W / 2.0, by, Ui.RED, c::hangup);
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
