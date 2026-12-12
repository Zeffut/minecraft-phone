package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.tr;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.net.Calls;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.ui.*;
import com.mojang.blaze3d.platform.InputConstants;

import java.awt.*;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/** Téléphone : clavier, appels récents (journal local). Aussi utilisé pour FaceTime (vidéo = true). */
public final class PhoneApp extends App {
    private final boolean videoApp;
    private boolean keypad;
    private boolean voicemail;
    private String dial = "";

    public PhoneApp(String id, String name, boolean video) {
        super(id, name);
        this.videoApp = video;
        this.keypad = !video;
    }

    @Override public void onOpen() { keypad = !videoApp && PhoneData.get().calls.isEmpty(); voicemail = false; }

    public void showVoicemail() { voicemail = true; keypad = false; }

    private static final String[] KEYS = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#"};

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        // Onglets en bas
        double tabY = Ui.H - 62;
        if (voicemail && !videoApp) renderVoicemail(g, ctx, tabY);
        else if (keypad && !videoApp) renderKeypad(g, ctx);
        else renderRecents(g, ctx, tabY);
        errorToast(g);
        Ui.fill(g, Ui.alpha(Ui.card(), 0.96), 0, tabY, Ui.W, Ui.H - tabY, 0);
        Ui.fill(g, Ui.separator(), 0, tabY, Ui.W, 0.7, 0);
        if (!videoApp) {
            tab(g, ctx, "clock", tr("Récents"), Ui.W / 6.0, tabY, !keypad && !voicemail, () -> { keypad = false; voicemail = false; });
            tab(g, ctx, "call", tr("Clavier"), Ui.W / 2.0, tabY, keypad && !voicemail, () -> { keypad = true; voicemail = false; });
            tab(g, ctx, "mic", tr("Messagerie"), Ui.W * 5 / 6.0, tabY, voicemail, () -> voicemail = true);
            int n = Calls.get().voicemails.size();
            if (n > 0) {
                Ui.circle(g, Ui.RED, Ui.W * 5 / 6.0 + 13, tabY + 9, 8);
                Ui.text(g, String.valueOf(n), Ui.W * 5 / 6.0 + 13, tabY + 13, Ui.font(600, 10), Color.WHITE, Ui.Align.CENTER);
            }
        } else {
            tab(g, ctx, "video", tr("Appel vidéo"), Ui.W / 4.0, tabY, true, null);
            tab(g, ctx, "user", tr("Contacts"), Ui.W * 3 / 4.0, tabY, false, () -> PhoneOS.get().open("contacts"));
        }
    }

    private void tab(Graphics2D g, Ctx ctx, String glyph, String label, double cx, double y, boolean sel, Runnable a) {
        Color c = sel ? Ui.ACCENT : Ui.text2();
        Ui.glyph(g, glyph, c, cx - 11, y + 8, 22);
        Ui.text(g, label, cx, y + 42, Ui.font(400, 10), c, Ui.Align.CENTER);
        ctx.button(cx - 50, y, 100, 50, a);
    }

    /** Messagerie vocale : messages laissés quand on n'a pas répondu. */
    private void renderVoicemail(Graphics2D g, Ctx ctx, double bottom) {
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, bottom - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, tr("Messagerie"), null, null);
        Calls calls = Calls.get();
        List<Calls.Voicemail> list = calls.voicemails;
        if (list.isEmpty()) empty(g, tr("Aucun message"), tr("Quand tu ne réponds pas, tes amis peuvent te laisser un message vocal."), y + 110);
        SimpleDateFormat df = new SimpleDateFormat(tr("dd/MM HH:mm"));
        Online on = Online.get();
        for (Calls.Voicemail v : List.copyOf(list)) {
            String name = on.displayName(v.peer().number());
            boolean playing = calls.player().playing(v.id());
            Ui.avatar(g, name, v.peer().uuid(), 34, y + 26, 16);
            Ui.text(g, Ui.ellipsize(g, name, Ui.font(600, 14), 140), 60, y + 22, Ui.font(600, 14), Ui.text());
            Ui.text(g, df.format(new Date(v.ts())) + " · " + v.secs() + " s", 60, y + 38, Ui.font(400, 11), Ui.text2());
            // Barre de lecture
            Ui.fill(g, Ui.separator(), 60, y + 46, Ui.W - 150, 3, 1.5);
            Ui.fill(g, Ui.ACCENT, 60, y + 46, (Ui.W - 150) * calls.player().progress(v.id()), 3, 1.5);
            Ui.circle(g, Ui.alpha(Ui.ACCENT, 0.14), Ui.W - 74, y + 26, 16);
            Ui.glyph(g, playing ? "pause" : "play", Ui.ACCENT, Ui.W - 84, y + 16, 20);
            ctx.button(Ui.W - 92, y + 6, 36, 40, () -> calls.playVoicemail(v));
            Ui.glyph(g, "call", Ui.GREEN, Ui.W - 48, y + 16, 18);
            ctx.button(Ui.W - 54, y + 6, 32, 40, () -> calls.call(v.peer().number(), false));
            ctx.longPress(0, y, Ui.W, 58, () -> calls.deleteVoicemail(v));
            Ui.fill(g, Ui.separator(), 60, y + 57.5, Ui.W - 60, 0.7, 0);
            y += 58;
        }
        if (!list.isEmpty()) Ui.text(g, tr("Appui long sur un message pour le supprimer."), Ui.W / 2.0, y + 22, Ui.font(400, 11), Ui.text2(), Ui.Align.CENTER);
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(y + 60, bottom);
    }

    private void renderKeypad(Graphics2D g, Ctx ctx) {
        String shown = Online.format(dial.length() == 10 ? dial : "") ;
        if (shown.isEmpty()) shown = dial;
        Font f = Ui.font(400, 30);
        Ui.text(g, shown, Ui.W / 2.0, 120, f, Ui.text(), Ui.Align.CENTER);
        if (dial.length() == 10) {
            String n = Online.get().displayName(dial);
            if (!n.equals(Online.format(dial))) Ui.text(g, n, Ui.W / 2.0, 142, Ui.font(400, 13), Ui.ACCENT, Ui.Align.CENTER);
            else {
                Ui.text(g, tr("Ajouter le numéro"), Ui.W / 2.0, 142, Ui.font(400, 13), Ui.ACCENT, Ui.Align.CENTER);
                ctx.button(60, 128, 160, 22, () -> PhoneOS.get().<ContactsApp>app("contacts").add(dial));
            }
        }
        double size = 62, gapX = 20, gapY = 12;
        double x0 = (Ui.W - 3 * size - 2 * gapX) / 2, y0 = 166;
        for (int i = 0; i < KEYS.length; i++) {
            double x = x0 + (i % 3) * (size + gapX), y = y0 + (i / 3) * (size + gapY);
            Color bg = Ui.dark() ? new Color(0x333333) : new Color(0xE5E5EA);
            if (ctx.hover(x, y, size, size)) bg = Ui.mix(bg, Ui.dark() ? Color.WHITE : Color.BLACK, 0.08);
            Ui.circle(g, bg, x + size / 2, y + size / 2, size / 2);
            Ui.text(g, KEYS[i], x + size / 2, y + size / 2 + 10, Ui.font(400, 28), Ui.text(), Ui.Align.CENTER);
            final String k = KEYS[i];
            ctx.button(x, y, size, size, () -> { if (dial.length() < 10 && Character.isDigit(k.charAt(0))) dial += k; });
        }
        double cy = y0 + 4 * (size + gapY) + size / 2 - 4;
        roundButton(g, ctx, "call", Ui.W / 2.0, cy, size / 2, Ui.GREEN, Color.WHITE, () -> { if (dial.length() == 10) Calls.get().call(dial, false); });
        if (!dial.isEmpty()) {
            Ui.text(g, tr("effacer"), Ui.W / 2.0 + 88, cy + 5, Ui.font(400, 13), Ui.text2(), Ui.Align.CENTER);
            ctx.button(Ui.W / 2.0 + 56, cy - 20, 64, 40, () -> dial = dial.substring(0, dial.length() - 1));
        }
    }

    private void renderRecents(Graphics2D g, Ctx ctx, double bottom) {
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, bottom - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, videoApp ? tr("Appel vidéo") : tr("Récents"), null, null);
        if (videoApp) {
            // Contacts en ligne, pour lancer un FaceTime en un clic.
            Online on = Online.get();
            if (!requireOnline(g, ctx, y)) { g.translate(0, scroll.offset()); g.setClip(clip); return; }
            Ui.text(g, tr("CONTACTS"), 18, y + 8, Ui.font(400, 11), Ui.text2());
            y += 16;
            if (on.contacts.isEmpty()) { Ui.text(g, tr("Ajoute des contacts pour les appeler en vidéo."), 18, y + 20, Ui.font(400, 12), Ui.text2()); y += 40; }
            for (Online.Contact c : on.contacts) {
                Ui.avatar(g, c.name(), on.uuidOf(c.number()), 34, y + 22, 15);
                Ui.text(g, c.name(), 58, y + 20, Ui.font(600, 14), Ui.text());
                Ui.text(g, on.isOnline(c.number()) ? tr("en ligne") : tr("hors ligne"), 58, y + 35, Ui.font(400, 11), on.isOnline(c.number()) ? Ui.GREEN : Ui.text2());
                Ui.glyph(g, "video", Ui.GREEN, Ui.W - 42, y + 11, 24);
                ctx.button(0, y, Ui.W, 44, () -> Calls.get().call(c.number(), true));
                y += 46;
            }
            y += 10;
            Ui.text(g, tr("RÉCENTS"), 18, y + 8, Ui.font(400, 11), Ui.text2());
            y += 16;
        }
        List<PhoneData.CallLog> calls = PhoneData.get().calls;
        SimpleDateFormat df = new SimpleDateFormat(tr("dd/MM HH:mm"));
        int shown = 0;
        for (PhoneData.CallLog c : calls) {
            if (videoApp && !c.video) continue;
            shown++;
            String name = Online.get().displayName(c.number);
            Ui.glyph(g, c.video ? "video" : "call", Ui.text2(), 14, y + 14, 16);
            Ui.text(g, Ui.ellipsize(g, name, Ui.font(600, 14), 150), 40, y + 21, Ui.font(600, 14), c.missed ? Ui.RED : Ui.text());
            String sub = (c.group > 0 ? tr("Groupe (%d)", c.group + 1) + " · " : "") + (c.outgoing ? tr("Sortant") : c.missed ? tr("Manqué") : tr("Entrant")) + (c.seconds > 0 ? " · " + tr("%d min %d s", c.seconds / 60, c.seconds % 60) : "");
            Ui.text(g, sub, 40, y + 37, Ui.font(400, 11), Ui.text2());
            Ui.text(g, df.format(new Date(c.ts)), Ui.W - 16, y + 21, Ui.font(400, 11), Ui.text2(), Ui.Align.RIGHT);
            Ui.fill(g, Ui.separator(), 40, y + 47.5, Ui.W - 40, 0.7, 0);
            ctx.button(0, y, Ui.W, 48, () -> Calls.get().call(c.number, c.video));
            if (!Online.get().isContact(c.number) && Online.get().me != null) {
                // Pas encore contact : « + » pour l'ajouter depuis l'historique.
                Ui.circle(g, Ui.alpha(Ui.ACCENT, 0.14), Ui.W - 104, y + 24, 12);
                Ui.glyph(g, "plus", Ui.ACCENT, Ui.W - 112, y + 16, 16);
                final String num = c.number;
                ctx.button(Ui.W - 120, y + 6, 34, 36, () -> PhoneOS.get().<ContactsApp>app("contacts").add(num));
            }
            y += 48;
        }
        if (shown == 0) Ui.text(g, tr("Aucun appel récent."), 18, y + 20, Ui.font(400, 13), Ui.text2());
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(y + 40, bottom);
    }

    @Override
    public boolean charTyped(char c) {
        if (keypad && Character.isDigit(c) && dial.length() < 10) { dial += c; return true; }
        return false;
    }

    @Override
    public boolean keyPressed(int key, int mods) {
        if (!keypad) return false;
        if (key == InputConstants.KEY_BACKSPACE && !dial.isEmpty()) { dial = dial.substring(0, dial.length() - 1); return true; }
        if ((key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) && dial.length() == 10) { Calls.get().call(dial, false); return true; }
        return false;
    }
}
