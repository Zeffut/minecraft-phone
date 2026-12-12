package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.trn;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.net.Calls;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.*;
import fr.zeffut.mcphone.client.ui.TextField;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.awt.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Contacts = amis : une relation réciproque (demande puis acceptation), synchronisée avec le compte.
 * Ajout rapide : joueur visé, joueurs du même serveur, recherche par pseudo, fiche envoyée (« AirDrop »).
 * Les demandes reçues s'acceptent en un geste ; on peut retirer un ami ou bloquer un joueur depuis sa fiche.
 */
public final class ContactsApp extends App {
    private enum Mode { LIST, ADD, MANUAL, SHARE, CARD }

    private Mode mode = Mode.LIST;
    private Online.Contact selected;
    private final TextField name = new TextField(false);
    private final TextField number = new TextField(false);
    private final TextField search = new TextField(false);
    private String sentQuery = "";
    private long searchChanged, nearbyAsked;
    /** Action dangereuse (retirer, bloquer) en attente de confirmation, et quand. */
    private String confirm;
    private long confirmAt;

    public ContactsApp() {
        super("contacts", N_("Contacts"));
        name.placeholder = N_("Nom");
        name.maxLength = 32;
        name.onSubmit = s -> number.focus();
        number.placeholder = N_("Numéro (06…)");
        // (le nom saisi devient le surnom de l'ami une fois la demande acceptée)
        number.maxLength = 14;
        number.onSubmit = s -> saveManual();
        search.placeholder = N_("Pseudo ou numéro");
        search.maxLength = 16;
        search.onChange = () -> searchChanged = System.currentTimeMillis();
    }

    @Override public void onOpen() { mode = Mode.LIST; selected = null; }

    @Override
    public boolean back() {
        PhoneOS.get().focus = null;
        switch (mode) {
            case MANUAL -> mode = Mode.ADD;
            case ADD, SHARE, CARD -> { mode = Mode.LIST; selected = null; }
            default -> { return false; }
        }
        return true;
    }

    /** Ouvre l'ajout de contact ; avec un numéro, directement la saisie pré-remplie. */
    public void add(String num) {
        PhoneOS.get().open(id);
        if (num == null || num.isEmpty()) {
            mode = Mode.ADD;
            search.set("");
            sentQuery = "";
            Online.get().searchResults.clear();
            nearbyAsked = 0;
            return;
        }
        mode = Mode.MANUAL;
        Online.Person p = Online.get().people.get(num);
        name.set(p != null ? p.name() : "");
        number.set(Online.format(num));
        (p != null ? number : name).focus();
        if (p != null) PhoneOS.get().focus = null;
    }

    public void focusSearch() { search.focus(); }

    /** Ouvre la fiche d'un contact. */
    public void show(String num) {
        PhoneOS.get().open(id);
        for (Online.Contact c : Online.get().contacts) if (c.number().equals(num)) { selected = c; mode = Mode.CARD; return; }
        add(num);
    }

    private void saveManual() {
        String n = number.text.replaceAll("[^0-9]", "");
        if (n.length() != 10 || name.text.isBlank()) { Online.get().error(tr("Nom et numéro à 10 chiffres requis")); return; }
        // Demande d'ami par numéro (avec retour d'erreur), puis le nom choisi comme surnom.
        PhoneNet.send(Map.of("t", "friend_req", "number", n));
        PhoneNet.send(Map.of("t", "contact_set", "number", n, "name", name.text.strip()));
        mode = Mode.LIST;
        PhoneOS.get().focus = null;
    }

    private static void addPerson(Online.Person p) {
        if (p == null || Online.get().isFriendUuid(p.uuid()) || Online.get().isContact(p.number())) return;
        if (Online.get().socialSeen) Online.requestFriend(p);
        else PhoneNet.send(Map.of("t", "contact_set", "number", p.number(), "name", p.name()));
        Online.get().shares.removeIf(x -> x.uuid().equals(p.uuid()));
        PhoneOS.playSound(net.minecraft.sounds.SoundEvents.EXPERIENCE_ORB_PICKUP, 1.6f, 0.4f);
    }

    private static boolean favorite(String num) { return PhoneData.get().favorites.contains(num); }

    private static void toggleFavorite(String num) {
        List<String> f = PhoneData.get().favorites;
        if (!f.remove(num)) f.add(num);
        PhoneData.save();
    }

    // ---- Rendu ----------------------------------------------------------------------------------------

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        switch (mode) {
            case ADD -> renderAdd(g, ctx);
            case MANUAL -> renderManual(g, ctx);
            case SHARE -> renderShare(g, ctx);
            case CARD -> { if (selected != null) renderContact(g, ctx); else mode = Mode.LIST; }
            default -> renderList(g, ctx);
        }
        errorToast(g);
    }

    private void renderList(Graphics2D g, Ctx ctx) {
        Online on = Online.get();
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, on.socialSeen ? tr("Amis") : tr("Contacts"), null, null);
        // « + » aligné sur le titre (il ne doit pas passer sous la carte « ma fiche »).
        Ui.circle(g, Ui.card(), Ui.W - 30, 64, 16);
        Ui.glyph(g, "plus", Ui.ACCENT, Ui.W - 41, 53, 22);
        ctx.button(Ui.W - 56, 40, 52, 46, () -> add(""));
        if (!requireOnline(g, ctx, y)) { g.translate(0, scroll.offset()); g.setClip(clip); return; }
        // Ma fiche, avec « Partager » (envoie sa fiche aux joueurs autour).
        Ui.fill(g, Ui.card(), 12, y - 4, Ui.W - 24, 62, 12);
        Ui.avatar(g, on.me.name(), on.me.uuid(), 42, y + 27, 20);
        Ui.text(g, Ui.ellipsize(g, on.me.name(), Ui.font(600, 15), 110), 72, y + 22, Ui.font(600, 15), Ui.text());
        Ui.text(g, Online.format(on.me.number()), 72, y + 40, Ui.font(400, 12), Ui.text2());
        pill(g, ctx, tr("Partager"), Ui.W - 100, y + 13, 78, 28, Ui.alpha(Ui.ACCENT, 0.14), Ui.ACCENT, () -> { mode = Mode.SHARE; nearbyAsked = 0; });
        y += 72;

        // Demandes d'ami reçues
        if (!on.incoming.isEmpty()) {
            Ui.text(g, trn(on.incoming.size(), "%d DEMANDE D'AMI", "%d DEMANDES D'AMI"), 18, y + 8, Ui.font(600, 11), Ui.ACCENT);
            y += 16;
        }
        for (Online.Request r : new ArrayList<>(on.incoming)) {
            Online.Person p = r.person();
            boolean note = r.note() != null && !r.note().isEmpty();
            double h = note ? 76 : 58;
            // Petite pulsation pour attirer l'œil sur une demande toute neuve.
            double age = (System.currentTimeMillis() - r.ts()) / 1000.0;
            double glow = age < 8 ? 0.10 + 0.06 * Math.sin(age * 5) : 0.10;
            Ui.fill(g, Ui.alpha(Ui.ACCENT, glow), 12, y, Ui.W - 24, h, 14);
            Ui.avatar(g, p.name(), p.uuid(), 38, y + 29, 16);
            double aw = pillW(g, tr("Accepter"), 80), ax = Ui.W - 56 - aw, tw = ax - 68;
            Ui.text(g, Ui.ellipsize(g, p.name(), Ui.font(600, 14), Math.min(96, tw)), 62, y + 25, Ui.font(600, 14), Ui.text());
            fitText(g, tr("veut être ton ami"), 62, y + 41, tw);
            if (note) Ui.text(g, Ui.ellipsize(g, "« " + r.note() + " »", Ui.font(400, 12), Ui.W - 74), 24, y + 64, Ui.font(400, 12), Ui.text());
            pill(g, ctx, tr("Accepter"), ax, y + 15, aw, 28, Ui.ACCENT, Color.WHITE, () -> {
                Online.friendAction("friend_accept", p.uuid());
                PhoneOS.playSound(net.minecraft.sounds.SoundEvents.EXPERIENCE_ORB_PICKUP, 1.6f, 0.4f);
            });
            Ui.circle(g, Ui.card2(), Ui.W - 36, y + 29, 14);
            Ui.glyph(g, "close", Ui.text2(), Ui.W - 45, y + 20, 18);
            ctx.button(Ui.W - 54, y + 11, 36, 36, () -> Online.friendAction("friend_decline", p.uuid()));
            y += h + 8;
        }

        // Fiches reçues (relais sans amis)
        for (Online.Person p : new ArrayList<>(on.shares)) {
            Ui.fill(g, Ui.alpha(Ui.ACCENT, 0.10), 12, y, Ui.W - 24, 54, 12);
            Ui.avatar(g, p.name(), p.uuid(), 38, y + 27, 15);
            double pw = pillW(g, tr("Ajouter"), 70), px = Ui.W - 54 - pw, sw = px - 68;
            Ui.text(g, Ui.ellipsize(g, p.name(), Ui.font(600, 13), Math.min(100, sw)), 62, y + 23, Ui.font(600, 13), Ui.text());
            fitText(g, tr("t'envoie sa fiche"), 62, y + 39, sw);
            pill(g, ctx, tr("Ajouter"), px, y + 13, pw, 28, Ui.ACCENT, Color.WHITE, () -> addPerson(p));
            Ui.glyph(g, "close", Ui.text2(), Ui.W - 46, y + 18, 18);
            ctx.button(Ui.W - 52, y + 8, 36, 38, () -> on.shares.remove(p));
            y += 62;
        }

        if (on.contacts.isEmpty()) {
            empty(g, on.socialSeen ? tr("Pas encore d'amis") : tr("Aucun contact"),
                    tr("Touche « + » pour inviter le joueur que tu regardes, ceux de ton serveur, ou n'importe qui par son pseudo."), y + 60);
            y += 150;
        } else {
            // Favoris : bulles en haut, comme sur iPhone.
            List<Online.Contact> favs = on.contacts.stream().filter(c -> favorite(c.number())).limit(4).toList();
            if (!favs.isEmpty()) {
                Ui.text(g, tr("FAVORIS"), 18, y + 8, Ui.font(400, 11), Ui.text2());
                y += 16;
                Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 82, 12);
                double cw = (Ui.W - 24) / 4.0;
                for (int i = 0; i < favs.size(); i++) {
                    Online.Contact c = favs.get(i);
                    double cx = 12 + cw * i + cw / 2;
                    Ui.avatar(g, c.name(), on.uuidOf(c.number()), cx, y + 32, 21);
                    if (on.isOnline(c.number())) { Ui.circle(g, Ui.card(), cx + 16, y + 47, 6); Ui.circle(g, Ui.GREEN, cx + 16, y + 47, 4.5); }
                    Ui.text(g, Ui.ellipsize(g, c.name(), Ui.font(400, 11), cw - 8), cx, y + 70, Ui.font(400, 11), Ui.text(), Ui.Align.CENTER);
                    ctx.button(12 + cw * i, y, cw, 82, () -> { selected = c; mode = Mode.CARD; });
                }
                y += 92;
            }
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, on.contacts.size() * 48, 12);
            for (int i = 0; i < on.contacts.size(); i++) {
                Online.Contact c = on.contacts.get(i);
                double ry = y + i * 48;
                if (ctx.hover(12, ry, Ui.W - 24, 48)) Ui.fill(g, Ui.card2(), 12, ry, Ui.W - 24, 48, 12);
                Ui.avatar(g, c.name(), on.uuidOf(c.number()), 38, ry + 24, 15);
                Ui.text(g, Ui.ellipsize(g, c.name(), Ui.font(600, 14), 160), 62, ry + 22, Ui.font(600, 14), Ui.text());
                Ui.text(g, Online.format(c.number()), 62, ry + 38, Ui.font(400, 11), Ui.text2());
                if (favorite(c.number())) Ui.glyph(g, "star", Ui.YELLOW, Ui.W - 62, ry + 16, 14);
                if (on.isOnline(c.number())) Ui.circle(g, Ui.GREEN, Ui.W - 34, ry + 24, 4.5);
                if (i < on.contacts.size() - 1) Ui.fill(g, Ui.separator(), 62, ry + 47.5, Ui.W - 74, 0.7, 0);
                ctx.button(12, ry, Ui.W - 24, 48, () -> { selected = c; mode = Mode.CARD; });
            }
            y += on.contacts.size() * 48;
        }
        // Demandes envoyées, en attente
        if (!on.outgoing.isEmpty()) {
            y += 14;
            Ui.text(g, tr("DEMANDES ENVOYÉES"), 18, y + 8, Ui.font(400, 11), Ui.text2());
            y += 16;
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, on.outgoing.size() * 48, 12);
            for (int i = 0; i < on.outgoing.size(); i++) {
                Online.Person p = on.outgoing.get(i).person();
                double ry = y + i * 48;
                Ui.avatar(g, p.name(), p.uuid(), 38, ry + 24, 15);
                Ui.text(g, Ui.ellipsize(g, p.name(), Ui.font(600, 14), 120), 62, ry + 22, Ui.font(600, 14), Ui.text2());
                Ui.text(g, tr("en attente…"), 62, ry + 38, Ui.font(400, 11), Ui.text2());
                pill(g, ctx, tr("Annuler"), Ui.W - 98, ry + 10, 74, 28, Ui.card2(), Ui.text(), () -> Online.friendAction("friend_cancel", p.uuid()));
                if (i < on.outgoing.size() - 1) Ui.fill(g, Ui.separator(), 62, ry + 47.5, Ui.W - 74, 0.7, 0);
            }
            y += on.outgoing.size() * 48;
        }
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(y + 40, Ui.H);
    }

    /** Joueurs du même serveur (avec le mod), le plus proche d'abord ; rafraîchi toutes les 4 s. */
    private List<Online.Person> nearby() {
        Online on = Online.get();
        long now = System.currentTimeMillis();
        if (now - nearbyAsked > 4000 && PhoneNet.online()) { nearbyAsked = now; PhoneNet.send(Map.of("t", "nearby")); }
        List<Online.Person> list = new ArrayList<>(on.nearby);
        Minecraft mc = Minecraft.getInstance();
        list.sort(Comparator.comparingDouble(p -> {
            Player pl = worldPlayer(p.uuid());
            return pl == null || mc.player == null ? 1e9 : pl.distanceToSqr(mc.player);
        }));
        return list;
    }

    private static Player worldPlayer(String uuid) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || uuid == null || uuid.length() != 32) return null;
        try {
            UUID id = UUID.fromString(uuid.replaceFirst("(.{8})(.{4})(.{4})(.{4})(.{12})", "$1-$2-$3-$4-$5"));
            return mc.level.getPlayerByUUID(id);
        } catch (Exception e) {
            return null;
        }
    }

    /** Le joueur visé au viseur, s'il a le mod (il est dans la liste du serveur). */
    private static Online.Person aimed(List<Online.Person> nearby) {
        Entity e = Minecraft.getInstance().crosshairPickEntity;
        if (!(e instanceof Player pl)) return null;
        String id = pl.getUUID().toString().replace("-", "");
        for (Online.Person p : nearby) if (id.equalsIgnoreCase(p.uuid())) return p;
        return null;
    }

    private void renderAdd(Graphics2D g, Ctx ctx) {
        Online on = Online.get();
        double y = navBar(g, ctx, tr("Nouveau contact"), tr("Annuler"), this::back);
        if (!requireOnline(g, ctx, y)) return;
        // Recherche par pseudo / numéro (autocomplétion).
        Ui.fill(g, Ui.card(), 12, y + 4, Ui.W - 24, 38, 10);
        Ui.glyph(g, "search", Ui.text2(), 22, y + 14, 18);
        search.draw(g, ctx, 46, y + 14, Ui.W - 70, 20, Ui.font(400, 15), Ui.text());
        String q = search.text.strip();
        long now = System.currentTimeMillis();
        if (!q.equals(sentQuery) && now - searchChanged > 250) {
            sentQuery = q;
            if (q.length() >= 2) PhoneNet.send(Map.of("t", "search", "q", q));
            else on.searchResults.clear();
        }
        y += 52;

        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, y, Ui.W, Ui.H - y));
        g.translate(0, -scroll.offset());
        double top = y;
        if (q.length() >= 2) {
            Ui.text(g, tr("RÉSULTATS"), 18, y + 8, Ui.font(400, 11), Ui.text2());
            y += 16;
            List<Online.Person> res = q.equals(on.searchQuery) ? on.searchResults : List.of();
            if (res.isEmpty()) {
                Ui.text(g, q.equals(on.searchQuery) ? tr("Aucun joueur trouvé. Il doit avoir ouvert son téléphone au moins une fois.") : tr("Recherche…"),
                        18, y + 20, Ui.font(400, 12), Ui.text2());
                y += 40;
            } else y = people(g, ctx, res, y);
        } else {
            List<Online.Person> near = nearby();
            Online.Person aim = aimed(near);
            if (aim != null) {
                Ui.text(g, tr("JOUEUR QUE TU REGARDES"), 18, y + 8, Ui.font(400, 11), Ui.text2());
                y += 16;
                y = people(g, ctx, List.of(aim), y) + 6;
            }
            Ui.text(g, tr("SUR CE SERVEUR"), 18, y + 8, Ui.font(400, 11), Ui.text2());
            y += 16;
            if (near.isEmpty()) {
                String why = Minecraft.getInstance().getCurrentServer() == null
                        ? tr("En solo, personne autour. Cherche un ami par son pseudo ci-dessus.")
                        : tr("Personne d'autre avec le mod sur ce serveur pour l'instant.");
                for (String l : Ui.wrap(g, why, Ui.font(400, 12), Ui.W - 40)) { Ui.text(g, l, 18, y + 18, Ui.font(400, 12), Ui.text2()); y += 16; }
                y += 16;
            } else y = people(g, ctx, near, y);
        }
        y += 8;
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 44, 12);
        Ui.glyph(g, "edit", Ui.ACCENT, 24, y + 13, 18);
        Ui.text(g, tr("Saisir un numéro"), 50, y + 27, Ui.font(400, 14), Ui.ACCENT);
        Ui.glyph(g, "chevron", Ui.text2(), Ui.W - 38, y + 15, 14);
        ctx.button(12, y, Ui.W - 24, 44, () -> { mode = Mode.MANUAL; name.set(""); number.set(""); name.focus(); });
        y += 56;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(y + 40, Ui.H);
    }

    /** Liste de joueurs avec un bouton « Ajouter » (ou une coche s'ils sont déjà contacts). */
    private double people(Graphics2D g, Ctx ctx, List<Online.Person> list, double y) {
        Online on = Online.get();
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, list.size() * 50, 12);
        for (int i = 0; i < list.size(); i++) {
            Online.Person p = list.get(i);
            double ry = y + i * 50;
            Ui.avatar(g, p.name(), p.uuid(), 38, ry + 25, 16);
            Ui.text(g, Ui.ellipsize(g, p.name(), Ui.font(600, 14), 120), 63, ry + 22, Ui.font(600, 14), Ui.text());
            Player pl = worldPlayer(p.uuid());
            Minecraft mc = Minecraft.getInstance();
            String sub = p.number().isEmpty() ? tr("numéro masqué") : Online.format(p.number());
            if (pl != null && mc.player != null) sub = Math.round(Math.sqrt(pl.distanceToSqr(mc.player))) + " m · " + sub;
            Ui.text(g, sub, 63, ry + 38, Ui.font(400, 11), p.online() ? Ui.text2() : Ui.alpha(Ui.text2(), 0.7));
            if (on.isFriendUuid(p.uuid()) || (!on.socialSeen && on.isContact(p.number()))) {
                Ui.glyph(g, "check", Ui.GREEN, Ui.W - 46, ry + 16, 18);
                ctx.button(12, ry, Ui.W - 24, 50, () -> show(p.number()));
            } else if (on.incomingFrom(p.uuid()) != null) {
                pill(g, ctx, tr("Accepter"), Ui.W - 100, ry + 11, 76, 28, Ui.GREEN, Color.WHITE, () -> Online.friendAction("friend_accept", p.uuid()));
            } else if (on.outgoingTo(p.uuid())) {
                pill(g, ctx, tr("Envoyée"), Ui.W - 96, ry + 11, 72, 28, Ui.card2(), Ui.text2(), () -> Online.friendAction("friend_cancel", p.uuid()));
            } else {
                ctx.button(12, ry, Ui.W - 24, 50, () -> addPerson(p));
                pill(g, ctx, tr("Ajouter"), Ui.W - 96, ry + 11, 72, 28, Ui.ACCENT, Color.WHITE, () -> addPerson(p));
            }
            if (i < list.size() - 1) Ui.fill(g, Ui.separator(), 63, ry + 49.5, Ui.W - 75, 0.7, 0);
        }
        return y + list.size() * 50 + 6;
    }

    private void renderManual(Graphics2D g, Ctx ctx) {
        double y = navBar(g, ctx, tr("Nouveau contact"), tr("Retour"), this::back);
        Ui.text(g, tr("OK"), Ui.W - 16, 62, Ui.font(600, 14), Ui.ACCENT, Ui.Align.RIGHT);
        ctx.button(Ui.W - 56, 40, 56, 34, this::saveManual);
        Ui.avatar(g, name.text.isBlank() ? "?" : name.text, Ui.W / 2.0, y + 50, 38);
        y += 110;
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 88, 12);
        name.draw(g, ctx, 26, y + 14, Ui.W - 52, 20, Ui.font(400, 15), Ui.text());
        Ui.fill(g, Ui.separator(), 26, y + 43.5, Ui.W - 38, 0.7, 0);
        number.draw(g, ctx, 26, y + 58, Ui.W - 52, 20, Ui.font(400, 15), Ui.text());
        y += 104;
        for (String l : Ui.wrap(g, tr("Le numéro de chaque joueur est affiché dans son app Contacts. Il reçoit une demande d'ami : vous pourrez vous écrire et vous appeler une fois qu'il l'aura acceptée."), Ui.font(400, 12), Ui.W - 40)) {
            Ui.text(g, l, 20, y, Ui.font(400, 12), Ui.text2());
            y += 16;
        }
    }

    private void renderShare(Graphics2D g, Ctx ctx) {
        Online on = Online.get();
        double y = navBar(g, ctx, tr("Partager ma fiche"), tr("Contacts"), this::back);
        if (!requireOnline(g, ctx, y)) return;
        for (String l : Ui.wrap(g, tr("Touche un joueur : il reçoit ta fiche et devient ton ami en un geste."), Ui.font(400, 12), Ui.W - 40)) {
            Ui.text(g, l, 20, y + 14, Ui.font(400, 12), Ui.text2());
            y += 16;
        }
        y += 14;
        List<Online.Person> near = nearby();
        Ui.text(g, tr("SUR CE SERVEUR"), 18, y + 8, Ui.font(400, 11), Ui.text2());
        y += 16;
        if (near.isEmpty()) {
            Ui.text(g, tr("Personne d'autre avec le mod ici."), 18, y + 18, Ui.font(400, 12), Ui.text2());
            y += 34;
        }
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, near.size() * 50, 12);
        for (int i = 0; i < near.size(); i++) {
            Online.Person p = near.get(i);
            double ry = y + i * 50;
            Ui.avatar(g, p.name(), p.uuid(), 38, ry + 25, 16);
            Ui.text(g, Ui.ellipsize(g, p.name(), Ui.font(600, 14), 130), 63, ry + 29, Ui.font(600, 14), Ui.text());
            Ui.glyph(g, "send", Ui.ACCENT, Ui.W - 48, ry + 15, 20);
            ctx.button(12, ry, Ui.W - 24, 50, () -> PhoneNet.send(Map.of("t", "share", "uuid", p.uuid())));
            if (i < near.size() - 1) Ui.fill(g, Ui.separator(), 63, ry + 49.5, Ui.W - 75, 0.7, 0);
        }
    }

    private void renderContact(Graphics2D g, Ctx ctx) {
        Online on = Online.get();
        Online.Contact c = selected;
        navBar(g, ctx, "", tr("Contacts"), this::back);
        boolean fav = favorite(c.number());
        Ui.glyph(g, "star", fav ? Ui.YELLOW : Ui.text2(), Ui.W - 40, 46, 24);
        ctx.button(Ui.W - 52, 38, 48, 40, () -> toggleFavorite(c.number()));
        Ui.avatar(g, c.name(), on.uuidOf(c.number()), Ui.W / 2.0, 140, 44);
        Ui.text(g, c.name(), Ui.W / 2.0, 214, Ui.font(700, 22), Ui.text(), Ui.Align.CENTER);
        Online.Person p = on.people.get(c.number());
        String sub = (p != null ? tr("Joueur %s", p.name()) + " · " : "") + (on.isOnline(c.number()) ? tr("en ligne") : tr("hors ligne"));
        Ui.text(g, sub, Ui.W / 2.0, 234, Ui.font(400, 12), on.isOnline(c.number()) ? Ui.GREEN : Ui.text2(), Ui.Align.CENTER);
        // Actions
        String[][] acts = {{"comment", N_("message")}, {"call", N_("appel")}, {"video", N_("FaceTime")}, {"money", N_("payer")}};
        double w = (Ui.W - 24 - 18) / 4.0;
        for (int i = 0; i < 4; i++) {
            double x = 12 + i * (w + 6), y = 252;
            Ui.fill(g, Ui.card(), x, y, w, 56, 10);
            Ui.glyph(g, acts[i][0], Ui.ACCENT, x + w / 2 - 10, y + 9, 20);
            Ui.text(g, tr(acts[i][1]), x + w / 2, y + 45, Ui.font(400, 11), Ui.ACCENT, Ui.Align.CENTER);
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
        Ui.text(g, tr("téléphone"), 26, y + 20, Ui.font(400, 11), Ui.text());
        Ui.text(g, Online.format(c.number()), 26, y + 40, Ui.font(400, 15), Ui.ACCENT);
        y += 66;
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 44, 12);
        Ui.text(g, fav ? tr("Retirer des favoris") : tr("Ajouter aux favoris"), 26, y + 27, Ui.font(400, 14), Ui.ACCENT);
        ctx.button(12, y, Ui.W - 24, 44, () -> toggleFavorite(c.number()));
        y += 52;
        Online.Person who = on.people.get(c.number());
        if (on.socialSeen && who != null) {
            dangerRow(g, ctx, y, "del", tr("Retirer des amis"), () -> {
                PhoneNet.send(Map.of("t", "friend_del", "uuid", who.uuid()));
                PhoneData.get().favorites.remove(c.number());
                PhoneData.save();
                selected = null;
                mode = Mode.LIST;
            });
            y += 52;
            dangerRow(g, ctx, y, "block", tr("Bloquer %s", Ui.ellipsize(g, who.name(), Ui.font(400, 14), 130)), () -> {
                PhoneNet.send(Map.of("t", "block", "uuid", who.uuid()));
                PhoneData.get().favorites.remove(c.number());
                PhoneData.save();
                selected = null;
                mode = Mode.LIST;
                PhoneOS.get().toast(tr("%s est bloqué", who.name()));
            });
            y += 50;
            for (String l : Ui.wrap(g, tr("Un joueur bloqué ne peut plus t'écrire, t'appeler, te payer ni te trouver. Il n'en est pas prévenu."), Ui.font(400, 11), Ui.W - 40)) {
                Ui.text(g, l, 20, y + 4, Ui.font(400, 11), Ui.text2());
                y += 14;
            }
            return;
        }
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 44, 12);
        Ui.text(g, tr("Supprimer le contact"), 26, y + 27, Ui.font(400, 14), Ui.RED);
        ctx.button(12, y, Ui.W - 24, 44, () -> {
            PhoneNet.send(Map.of("t", "contact_del", "number", c.number()));
            PhoneData.get().favorites.remove(c.number());
            PhoneData.save();
            selected = null;
            mode = Mode.LIST;
        });
    }

    /** Ligne rouge à confirmer d'un second geste (3 s). */
    private void dangerRow(Graphics2D g, Ctx ctx, double y, String key, String label, Runnable action) {
        boolean armed = key.equals(confirm) && System.currentTimeMillis() - confirmAt < 3000;
        Ui.fill(g, armed ? Ui.RED : Ui.card(), 12, y, Ui.W - 24, 44, 12);
        Ui.text(g, armed ? tr("Toucher encore pour confirmer") : label, 26, y + 27, Ui.font(armed ? 600 : 400, 14), armed ? Color.WHITE : Ui.RED);
        ctx.button(12, y, Ui.W - 24, 44, () -> {
            if (armed) { confirm = null; action.run(); }
            else { confirm = key; confirmAt = System.currentTimeMillis(); }
        });
    }

    /** Largeur d'une pastille : élargie pour les traductions longues, le bord droit restant fixe (bouton ✕ à côté). */
    private static double pillW(java.awt.Graphics2D g, String label, double min) {
        return Math.min(110, Math.max(min, Ui.width(g, label, Ui.font(600, 14)) + 24));
    }

    /** Sous-titre gris : rétrécit puis coupe avec « … » pour ne pas passer sous les boutons. */
    private static void fitText(java.awt.Graphics2D g, String s, double x, double y, double maxW) {
        java.awt.Font f = Ui.font(400, 11);
        if (Ui.width(g, s, f) <= maxW) { Ui.text(g, s, x, y, f, Ui.text2()); return; }
        // Trop long : deux lignes plus petites sous le nom.
        f = Ui.font(400, 10);
        java.util.List<String> lines = Ui.wrap(g, s, f, maxW);
        Ui.text(g, Ui.ellipsize(g, lines.get(0), f, maxW), x, y - 2, f, Ui.text2());
        if (lines.size() > 1) Ui.text(g, Ui.ellipsize(g, String.join(" ", lines.subList(1, lines.size())), f, maxW), x, y + 10, f, Ui.text2());
    }
}
