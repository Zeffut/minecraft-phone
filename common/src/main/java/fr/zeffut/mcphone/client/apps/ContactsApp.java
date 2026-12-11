package fr.zeffut.mcphone.client.apps;

import fr.zeffut.mcphone.client.net.Calls;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.*;
import fr.zeffut.mcphone.client.ui.TextField;

import java.awt.*;
import java.util.Map;

/** Contacts : synchronisés avec le compte (on les retrouve sur tous ses ordinateurs). */
public final class ContactsApp extends App {
    private Online.Contact selected;
    private boolean adding;
    private final TextField name = new TextField(false);
    private final TextField number = new TextField(false);

    public ContactsApp() {
        super("contacts", "Contacts");
        name.placeholder = "Nom";
        name.maxLength = 32;
        name.onSubmit = s -> number.focus();
        number.placeholder = "Numéro (06…)";
        number.maxLength = 14;
        number.onSubmit = s -> save();
    }

    @Override public void onOpen() { selected = null; adding = false; }

    @Override
    public boolean back() {
        if (adding || selected != null) { adding = false; selected = null; PhoneOS.get().focus = null; return true; }
        return false;
    }

    /** Ouvre la fiche « nouveau contact » pré-remplie. */
    public void add(String num) {
        PhoneOS.get().open(id);
        adding = true;
        name.set("");
        number.set(Online.format(num));
        name.focus();
    }

    private void save() {
        String n = number.text.replaceAll("[^0-9]", "");
        if (n.length() != 10 || name.text.isBlank()) { Online.get().error("Nom et numéro à 10 chiffres requis"); return; }
        PhoneNet.send(Map.of("t", "contact_set", "number", n, "name", name.text.strip()));
        adding = false;
        PhoneOS.get().focus = null;
    }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        if (adding) { renderAdd(g, ctx); errorToast(g); return; }
        if (selected != null) { renderContact(g, ctx); return; }
        Online on = Online.get();
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, "Contacts", null, null);
        // « + » aligné sur le titre (il ne doit pas passer sous la carte « ma fiche »).
        Ui.circle(g, Ui.card(), Ui.W - 30, 64, 16);
        Ui.glyph(g, "plus", Ui.ACCENT, Ui.W - 41, 53, 22);
        ctx.button(Ui.W - 56, 40, 52, 46, () -> add(""));
        if (!requireOnline(g, ctx, y)) { g.translate(0, scroll.offset()); g.setClip(clip); return; }
        // Ma fiche
        Ui.fill(g, Ui.card(), 12, y - 4, Ui.W - 24, 62, 12);
        Ui.avatar(g, on.me.name(), 42, y + 27, 20);
        Ui.text(g, on.me.name(), 72, y + 22, Ui.font(600, 15), Ui.text());
        Ui.text(g, "Mon numéro : " + Online.format(on.me.number()), 72, y + 40, Ui.font(400, 12), Ui.text2());
        y += 72;
        if (on.contacts.isEmpty()) {
            empty(g, "Aucun contact", "Ajoute tes amis avec « + ». Donne-leur ton numéro pour qu'ils t'écrivent.", y + 60);
        } else {
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, on.contacts.size() * 48, 12);
            String lastLetter = "";
            for (int i = 0; i < on.contacts.size(); i++) {
                Online.Contact c = on.contacts.get(i);
                double ry = y + i * 48;
                if (ctx.hover(12, ry, Ui.W - 24, 48)) Ui.fill(g, Ui.card2(), 12, ry, Ui.W - 24, 48, 12);
                Ui.avatar(g, c.name(), 38, ry + 24, 15);
                Ui.text(g, Ui.ellipsize(g, c.name(), Ui.font(600, 14), 170), 62, ry + 22, Ui.font(600, 14), Ui.text());
                Ui.text(g, Online.format(c.number()), 62, ry + 38, Ui.font(400, 11), Ui.text2());
                if (on.isOnline(c.number())) {
                    Ui.circle(g, Ui.GREEN, Ui.W - 34, ry + 24, 4.5);
                }
                if (i < on.contacts.size() - 1) Ui.fill(g, Ui.separator(), 62, ry + 47.5, Ui.W - 74, 0.7, 0);
                ctx.button(12, ry, Ui.W - 24, 48, () -> selected = c);
            }
            y += on.contacts.size() * 48;
        }
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(y + 40, Ui.H);
        errorToast(g);
    }

    private void renderAdd(Graphics2D g, Ctx ctx) {
        double y = navBar(g, ctx, "Nouveau contact", "Annuler", this::back);
        Ui.text(g, "OK", Ui.W - 16, 62, Ui.font(600, 14), Ui.ACCENT, Ui.Align.RIGHT);
        ctx.button(Ui.W - 56, 40, 56, 34, this::save);
        Ui.avatar(g, name.text.isBlank() ? "?" : name.text, Ui.W / 2.0, y + 50, 38);
        y += 110;
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 88, 12);
        name.draw(g, ctx, 26, y + 14, Ui.W - 52, 20, Ui.font(400, 15), Ui.text());
        Ui.fill(g, Ui.separator(), 26, y + 43.5, Ui.W - 38, 0.7, 0);
        number.draw(g, ctx, 26, y + 58, Ui.W - 52, 20, Ui.font(400, 15), Ui.text());
        y += 104;
        for (String l : Ui.wrap(g, "Le numéro de chaque joueur est affiché dans son app Contacts.", Ui.font(400, 12), Ui.W - 40)) {
            Ui.text(g, l, 20, y, Ui.font(400, 12), Ui.text2());
            y += 16;
        }
    }

    private void renderContact(Graphics2D g, Ctx ctx) {
        Online on = Online.get();
        Online.Contact c = selected;
        navBar(g, ctx, "", "Contacts", () -> selected = null);
        Ui.avatar(g, c.name(), Ui.W / 2.0, 140, 44);
        Ui.text(g, c.name(), Ui.W / 2.0, 214, Ui.font(700, 22), Ui.text(), Ui.Align.CENTER);
        Online.Person p = on.people.get(c.number());
        String sub = (p != null ? "Joueur " + p.name() + " · " : "") + (on.isOnline(c.number()) ? "en ligne" : "hors ligne");
        Ui.text(g, sub, Ui.W / 2.0, 234, Ui.font(400, 12), on.isOnline(c.number()) ? Ui.GREEN : Ui.text2(), Ui.Align.CENTER);
        // Actions
        String[][] acts = {{"comment", "message"}, {"call", "appel"}, {"video", "FaceTime"}, {"money", "payer"}};
        double w = (Ui.W - 24 - 18) / 4.0;
        for (int i = 0; i < 4; i++) {
            double x = 12 + i * (w + 6), y = 252;
            Ui.fill(g, Ui.card(), x, y, w, 56, 10);
            Ui.glyph(g, acts[i][0], Ui.ACCENT, x + w / 2 - 10, y + 9, 20);
            Ui.text(g, acts[i][1], x + w / 2, y + 45, Ui.font(400, 11), Ui.ACCENT, Ui.Align.CENTER);
            final int k = i;
            ctx.button(x, y, w, 56, () -> {
                switch (k) {
                    case 0 -> PhoneOS.get().<MessagesApp>app("messages").openWith(c.number());
                    case 1 -> Calls.get().call(c.number(), false);
                    case 2 -> Calls.get().call(c.number(), true);
                    default -> PhoneOS.get().<BankApp>app("bank").payTo(c.number());
                }
            });
        }
        double y = 322;
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 54, 12);
        Ui.text(g, "téléphone", 26, y + 20, Ui.font(400, 11), Ui.text());
        Ui.text(g, Online.format(c.number()), 26, y + 40, Ui.font(400, 15), Ui.ACCENT);
        y += 66;
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 44, 12);
        Ui.text(g, "Supprimer le contact", 26, y + 27, Ui.font(400, 14), Ui.RED);
        ctx.button(12, y, Ui.W - 24, 44, () -> {
            PhoneNet.send(Map.of("t", "contact_del", "number", c.number()));
            selected = null;
        });
    }
}
