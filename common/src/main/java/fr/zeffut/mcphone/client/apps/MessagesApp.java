package fr.zeffut.mcphone.client.apps;

import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.*;
import fr.zeffut.mcphone.client.ui.TextField;

import java.awt.*;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Map;

/** Messages : SMS entre joueurs, quel que soit leur serveur. */
public final class MessagesApp extends App {
    private String thread; // numéro de la conversation ouverte
    private boolean composing;
    private final TextField input = new TextField(false);
    private final TextField to = new TextField(false);
    private int lastCount;

    public MessagesApp() {
        super("messages", "Messages");
        input.placeholder = "Message";
        input.maxLength = 1000;
        input.onSubmit = s -> send();
        to.placeholder = "Numéro (06…)";
        to.maxLength = 14;
        to.onSubmit = s -> startThread(s.replaceAll("[^0-9]", ""));
    }

    public String openThread() { return thread; }

    /** Ouvre directement une conversation (depuis Contacts). */
    public void newMessage() { thread = null; composing = true; to.set(""); to.focus(); }

    @Override
    public java.util.List<Shortcut> shortcuts() {
        return java.util.List.of(new Shortcut("Nouveau message", "edit", () -> { PhoneOS.get().open(id); newMessage(); }));
    }

    public void openWith(String number) {
        PhoneOS.get().open(id);
        startThread(number);
    }

    private void startThread(String number) {
        if (number.length() != 10) { Online.get().error("Numéro à 10 chiffres attendu"); return; }
        thread = number;
        composing = false;
        input.set("");
        input.focus();
        scroll.reset();
        lastCount = -1;
        PhoneNet.send(Map.of("t", "lookup", "number", number));
    }

    @Override
    public void onOpen() { thread = null; composing = false; }

    @Override
    public boolean back() {
        if (thread != null || composing) { thread = null; composing = false; PhoneOS.get().focus = null; scroll.reset(); return true; }
        return false;
    }

    private void send() {
        String body = input.text.strip();
        if (body.isEmpty() || thread == null) return;
        PhoneNet.send(Map.of("t", "sms", "to", thread, "body", body));
        input.set("");
    }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        if (thread != null) { renderThread(g, ctx); errorToast(g); return; }
        Online on = Online.get();
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, "Messages", null, null);
        Ui.glyph(g, "edit", Ui.ACCENT, Ui.W - 40, 78, 22);
        ctx.button(Ui.W - 52, 68, 48, 40, this::newMessage);
        if (!requireOnline(g, ctx, y)) { g.translate(0, scroll.offset()); g.setClip(clip); return; }
        if (composing) {
            Ui.fill(g, Ui.card(), 12, y - 4, Ui.W - 24, 40, 10);
            Ui.text(g, "À :", 24, y + 21, Ui.font(400, 14), Ui.text2());
            to.draw(g, ctx, 50, y + 8, Ui.W - 140, 20, Ui.font(400, 14), Ui.text());
            pill(g, ctx, "OK", Ui.W - 74, y + 2, 52, 28, Ui.ACCENT, Color.WHITE, () -> startThread(to.text.replaceAll("[^0-9]", "")));
            y += 46;
            // Suggestions : contacts
            for (Online.Contact c : on.contacts) {
                if (!to.text.isBlank() && !c.name().toLowerCase().contains(to.text.toLowerCase()) && !c.number().contains(to.text.replaceAll("[^0-9]", "x"))) continue;
                Ui.avatarOf(g, c.number(), 34, y + 20, 14);
                Ui.text(g, c.name(), 58, y + 18, Ui.font(600, 13), Ui.text());
                Ui.text(g, Online.format(c.number()), 58, y + 33, Ui.font(400, 11), Ui.text2());
                ctx.button(12, y, Ui.W - 24, 40, () -> startThread(c.number()));
                y += 42;
            }
        }
        List<String> convs = on.conversations();
        if (convs.isEmpty() && !composing) {
            empty(g, "Aucun message", "Touche le crayon pour écrire à un joueur avec son numéro. Ton numéro : " + Online.format(on.me.number()), y + 110);
        }
        for (String n : convs) {
            Online.Msg last = on.lastMessage(n);
            int unread = on.unread(n);
            if (ctx.hover(0, y, Ui.W, 66)) Ui.fill(g, Ui.card2(), 6, y + 2, Ui.W - 12, 62, 10);
            if (unread > 0) Ui.circle(g, Ui.ACCENT, 9, y + 33, 4.5);
            String name = on.displayName(n);
            Ui.avatarOf(g, n, 40, y + 33, 21);
            if (on.isOnline(n)) { Ui.circle(g, Ui.bg(), 55, y + 48, 6); Ui.circle(g, Ui.GREEN, 55, y + 48, 4.5); }
            Ui.text(g, Ui.ellipsize(g, name, Ui.font(600, 14), 140), 70, y + 27, Ui.font(600, 14), Ui.text());
            Ui.text(g, when(last.ts()), Ui.W - 16, y + 27, Ui.font(400, 11), Ui.text2(), Ui.Align.RIGHT);
            String prefix = last.src().equals(on.me.number()) ? "Toi : " : "";
            Ui.text(g, Ui.ellipsize(g, prefix + last.body(), Ui.font(400, 13), 190), 70, y + 46, Ui.font(400, 13), unread > 0 ? Ui.text() : Ui.text2());
            Ui.fill(g, Ui.separator(), 70, y + 65.5, Ui.W - 70, 0.7, 0);
            ctx.button(0, y, Ui.W, 66, () -> startThread(n));
            y += 66;
        }
        double contentH = y + 30;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
        errorToast(g);
    }

    private void renderThread(Graphics2D g, Ctx ctx) {
        Online on = Online.get();
        String name = on.displayName(thread);
        // En-tête
        Ui.fill(g, Ui.alpha(Ui.card(), 0.96), 0, 0, Ui.W, 108, 0);
        Ui.fill(g, Ui.separator(), 0, 107.5, Ui.W, 0.7, 0);
        Ui.glyph(g, "back", Ui.ACCENT, 6, 54, 20);
        ctx.button(0, 40, 50, 50, this::back);
        Ui.avatarOf(g, thread, Ui.W / 2.0, 66, 18);
        Ui.text(g, Ui.ellipsize(g, name, Ui.font(600, 12), 180), Ui.W / 2.0, 99, Ui.font(600, 12), Ui.text(), Ui.Align.CENTER);
        if (on.isOnline(thread)) Ui.circle(g, Ui.GREEN, Ui.W / 2.0 + 14, 80, 4.5);
        Ui.glyph(g, "video", Ui.ACCENT, Ui.W - 72, 56, 22);
        ctx.button(Ui.W - 80, 46, 38, 40, () -> fr.zeffut.mcphone.client.net.Calls.get().call(thread, true));
        Ui.glyph(g, "call", Ui.ACCENT, Ui.W - 36, 57, 20);
        ctx.button(Ui.W - 44, 46, 40, 40, () -> fr.zeffut.mcphone.client.net.Calls.get().call(thread, false));

        // Bulles
        List<Online.Msg> msgs = on.thread(thread);
        if (msgs.size() != lastCount) { lastCount = msgs.size(); scroll.toEnd(); on.markRead(thread); }
        double top = 108, bottom = Ui.H - 58;
        if (!on.isContact(thread)) {
            // Numéro inconnu : ajout en un geste (avec le pseudo du joueur).
            Ui.fill(g, Ui.alpha(Ui.card(), 0.96), 0, 108, Ui.W, 36, 0);
            Ui.fill(g, Ui.separator(), 0, 143.5, Ui.W, 0.7, 0);
            Ui.glyph(g, "plus", Ui.ACCENT, Ui.W / 2.0 - 78, 117, 16);
            Ui.text(g, "Ajouter aux contacts", Ui.W / 2.0 + 8, 130, Ui.font(600, 13), Ui.ACCENT, Ui.Align.CENTER);
            ctx.button(0, 108, Ui.W, 36, () -> PhoneOS.get().<ContactsApp>app("contacts").add(thread));
            top = 144;
        }
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, top, Ui.W, bottom - top));
        g.translate(0, -scroll.offset());
        double y = top + 12;
        Font f = Ui.font(400, 13.5f);
        long prevTs = 0;
        for (Online.Msg m : msgs) {
            if (m.ts() - prevTs > 30 * 60_000) {
                Ui.text(g, when(m.ts()), Ui.W / 2.0, y + 10, Ui.font(400, 10), Ui.text2(), Ui.Align.CENTER);
                y += 20;
            }
            prevTs = m.ts();
            boolean mine = m.src().equals(on.me.number());
            List<String> lines = Ui.wrap(g, m.body(), f, 180);
            double w = 0;
            for (String l : lines) w = Math.max(w, Ui.width(g, l, f));
            double h = lines.size() * 17 + 14, bw = w + 24;
            double x = mine ? Ui.W - 12 - bw : 12;
            Color bg = mine ? Ui.ACCENT : (Ui.dark() ? new Color(0x262629) : new Color(0xE9E9EB));
            Ui.fill(g, bg, x, y, bw, h, 15);
            double ty = y + 19;
            for (String l : lines) { Ui.text(g, l, x + 12, ty, f, mine ? Color.WHITE : Ui.text()); ty += 17; }
            y += h + 5;
        }
        double contentH = y - top + 10;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, bottom - top);
        // Saisie
        Ui.fill(g, Ui.alpha(Ui.card(), 0.96), 0, bottom, Ui.W, Ui.H - bottom, 0);
        Ui.stroke(g, Ui.separator(), 12, bottom + 8, Ui.W - 64, 32, 16, 1f);
        input.draw(g, ctx, 26, bottom + 16, Ui.W - 92, 18, Ui.font(400, 13.5f), Ui.text());
        roundButton(g, ctx, "send", Ui.W - 30, bottom + 24, 15, input.text.isBlank() ? Ui.separator() : Ui.ACCENT, Color.WHITE, this::send);
    }

    private static String when(long ts) {
        Calendar now = Calendar.getInstance(), c = Calendar.getInstance();
        c.setTimeInMillis(ts);
        boolean today = now.get(Calendar.YEAR) == c.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR);
        return new SimpleDateFormat(today ? "HH:mm" : "dd/MM HH:mm").format(new Date(ts));
    }
}
