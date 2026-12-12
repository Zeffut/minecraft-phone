package fr.zeffut.mcphone.client.apps;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.*;

import java.awt.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Réglages : apparence, fond d'écran, heure, sons, confidentialité, à propos. */
public final class SettingsApp extends App {
    private enum Page { MAIN, WALLPAPER, ABOUT, PRIVACY, CHOICE, BLOCKED, STORAGE }
    private Page page = Page.MAIN;

    /** Un réglage à choix multiple : clé côté relais, libellé, valeurs possibles et leurs noms, explication. */
    private record Choice(String key, String label, String def, String[] values, String[] names, String help) {
        String name(String v) {
            for (int i = 0; i < values.length; i++) if (values[i].equals(v)) return names[i];
            return v;
        }
    }

    private static final String[] L4 = {"all", "fof", "friends", "nobody"};
    private static final String[] N4 = {"Tout le monde", "Amis d'amis", "Mes amis", "Personne"};
    private static final Choice SMS = new Choice("sms", "Messages", "friends", new String[]{"all", "fof", "friends"},
            new String[]{"Tout le monde", "Amis d'amis", "Mes amis"},
            "Les autres ne peuvent pas t'écrire directement : leur premier message arrive avec une demande d'ami, que tu acceptes ou non. Tu peux toujours répondre à quelqu'un qui t'a écrit.");
    private static final Choice CALLS = new Choice("calls", "Appels", "friends", L4, N4,
            "Qui peut te faire sonner. Les autres entendent que tu n'acceptes pas leurs appels.");
    private static final Choice VIDEO = new Choice("video", "FaceTime", "friends", L4, N4,
            "Qui peut t'appeler en vidéo.");
    private static final Choice MONEY = new Choice("money", "Virements", "friends", L4, N4,
            "Qui peut t'envoyer des émeraudes à la MineBanque.");
    private static final Choice ADDS = new Choice("adds", "Demandes d'ami", "all", new String[]{"all", "fof", "nobody"},
            new String[]{"Tout le monde", "Amis d'amis", "Personne"},
            "Qui peut t'envoyer une demande d'ami. Avec « Personne », c'est toi qui fais les demandes.");
    private static final Choice ONLINE = new Choice("online", "Statut en ligne", "friends", L4, N4,
            "Qui voit le point vert quand tu es connecté.");
    private static final Choice NUMBER = new Choice("number", "Mon numéro", "all", new String[]{"all", "friends"},
            new String[]{"Tout le monde", "Mes amis"},
            "Avec « Mes amis », ton numéro est masqué dans les recherches, les demandes et la liste des joueurs du serveur, et on ne peut plus te trouver en le tapant. Les gens que tu appelles ou à qui tu écris le voient toujours.");
    private static final Choice PHONE = new Choice("phone", "Téléphone en main", "all", new String[]{"all", "friends", "nobody"},
            new String[]{"Tout le monde", "Mes amis", "Personne"},
            "Qui, sur ton serveur, voit le téléphone dans ta main quand tu le sors.");
    private Choice choice;

    public SettingsApp() { super("settings", "Réglages"); }

    @Override public void onOpen() { page = Page.MAIN; }

    /** Ouvre directement Réglages > Stockage. */
    public void openStorage() {
        PhoneOS.get().open(id);
        page = Page.STORAGE;
        scroll.reset();
        fr.zeffut.mcphone.client.data.Storage.scan();
    }

    @Override
    public boolean back() {
        if (page == Page.CHOICE || page == Page.BLOCKED) { page = Page.PRIVACY; scroll.reset(); return true; }
        if (page != Page.MAIN) { page = Page.MAIN; scroll.reset(); return true; }
        return false;
    }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        switch (page) {
            case MAIN -> renderMain(g, ctx);
            case WALLPAPER -> renderWallpaper(g, ctx);
            case ABOUT -> renderAbout(g, ctx);
            case PRIVACY -> renderPrivacy(g, ctx);
            case CHOICE -> renderChoice(g, ctx);
            case BLOCKED -> renderBlocked(g, ctx);
            case STORAGE -> renderStorage(g, ctx);
        }
    }

    // ---- Lignes -------------------------------------------------------------------------------

    private double rowY;

    private void section(Graphics2D g, String title, int rows) {
        rowY += 10;
        if (title != null) { Ui.text(g, title.toUpperCase(), 28, rowY + 12, Ui.font(400, 11), Ui.text2()); rowY += 20; }
        Ui.fill(g, Ui.card(), 12, rowY, Ui.W - 24, rows * 44, 12);
    }

    private void iconBox(Graphics2D g, String glyph, Color c, double y) {
        Ui.fill(g, c, 22, y + 9, 26, 26, 7);
        Ui.glyph(g, glyph, Color.WHITE, 26, y + 13, 18);
    }

    private void separator(Graphics2D g, boolean last) {
        if (!last) Ui.fill(g, Ui.separator(), 58, rowY + 43.5, Ui.W - 70, 0.7, 0);
    }

    private void toggleRow(Graphics2D g, Ctx ctx, String glyph, Color c, String label, Supplier<Boolean> get, Consumer<Boolean> set, boolean last) {
        iconBox(g, glyph, c, rowY);
        Ui.text(g, label, 58, rowY + 27, Ui.font(400, 14), Ui.text());
        boolean on = get.get();
        double sx = Ui.W - 70, sy = rowY + 10;
        Ui.fill(g, on ? Ui.GREEN : Ui.card2(), sx, sy, 46, 24, 12);
        Ui.circle(g, Color.WHITE, on ? sx + 34 : sx + 12, sy + 12, 10);
        ctx.button(12, rowY, Ui.W - 24, 44, () -> { set.accept(!on); PhoneData.save(); });
        separator(g, last);
        rowY += 44;
    }

    private void linkRow(Graphics2D g, Ctx ctx, String glyph, Color c, String label, String value, Runnable action, boolean last) {
        iconBox(g, glyph, c, rowY);
        Ui.text(g, label, 58, rowY + 27, Ui.font(400, 14), Ui.text());
        if (value != null) Ui.text(g, value, Ui.W - 42, rowY + 27, Ui.font(400, 14), Ui.text2(), Ui.Align.RIGHT);
        if (action != null) {
            Ui.glyph(g, "chevron", Ui.text2(), Ui.W - 38, rowY + 14, 16);
            ctx.button(12, rowY, Ui.W - 24, 44, action);
        }
        separator(g, last);
        rowY += 44;
    }

    // ---- Pages --------------------------------------------------------------------------------

    private void renderMain(Graphics2D g, Ctx ctx) {
        PhoneData.Settings s = PhoneData.get().settings;
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        rowY = header(g, ctx, "Réglages", null, null) - 10;

        section(g, null, 1);
        Ui.avatar(g, playerName(), 42, rowY + 22, 16);
        Ui.text(g, playerName(), 68, rowY + 20, Ui.font(600, 14), Ui.text());
        Ui.text(g, "Compte Minecraft", 68, rowY + 36, Ui.font(400, 11), Ui.text2());
        rowY += 44;

        section(g, "Apparence", 2);
        linkRow(g, ctx, "wallpaper", Ui.ACCENT, "Fond d'écran", wallpaperName(), () -> { page = Page.WALLPAPER; scroll.reset(); }, false);
        toggleRow(g, ctx, "moon", new Color(0x5E5CE6), "Mode sombre", () -> s.dark, v -> s.dark = v, true);

        section(g, "Général", 4);
        fr.zeffut.mcphone.client.data.Storage.Usage u = fr.zeffut.mcphone.client.data.Storage.last();
        if (u == null) fr.zeffut.mcphone.client.data.Storage.scan();
        linkRow(g, ctx, "grid", new Color(0x8E8E93), "Stockage", u == null ? "" : fr.zeffut.mcphone.client.data.Storage.format(u.total()),
                () -> { page = Page.STORAGE; scroll.reset(); fr.zeffut.mcphone.client.data.Storage.scan(); }, false);
        toggleRow(g, ctx, "clock", new Color(0x8E8E93), "Heure réelle", () -> s.realTime, v -> s.realTime = v, false);
        toggleRow(g, ctx, "bell", Ui.RED, "Notifications", () -> s.notifications, v -> s.notifications = v, false);
        toggleRow(g, ctx, "speaker", Ui.PINK, "Sons des touches", () -> s.clickSounds, v -> s.clickSounds = v, true);

        section(g, null, 1);
        linkRow(g, ctx, "lock", new Color(0x0A84FF), "Confidentialité", null, () -> { page = Page.PRIVACY; scroll.reset(); }, true);

        section(g, "Musique", 1);
        iconBox(g, "speaker", Ui.ORANGE, rowY);
        double bx = 58, bw = Ui.W - 92, by = rowY + 20;
        Ui.fill(g, Ui.card2(), bx, by, bw, 5, 2.5);
        Ui.fill(g, Ui.ACCENT, bx, by, bw * s.musicVolume, 5, 2.5);
        Ui.circle(g, Color.WHITE, bx + bw * s.musicVolume, by + 2.5, 9);
        Ui.stroke(g, Ui.separator(), bx + bw * s.musicVolume - 9, by - 6.5, 18, 18, 9, 0.8f);
        for (int i = 0; i <= 10; i++) {
            final float v = i / 10f;
            ctx.button(bx + bw * v - bw / 20, rowY, bw / 10, 44, () -> { s.musicVolume = v; PhoneData.save(); MusicApp.applyVolume(); });
        }
        rowY += 44;

        section(g, null, 1);
        linkRow(g, ctx, "info", new Color(0x8E8E93), "À propos", null, () -> { page = Page.ABOUT; scroll.reset(); }, true);
        double contentH = rowY + 40;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
    }

    // ---- Confidentialité ------------------------------------------------------------------------

    private void choiceRow(Graphics2D g, Ctx ctx, String glyph, Color c, Choice ch, boolean last) {
        String v = Online.get().priv(ch.key, ch.def);
        linkRow(g, ctx, glyph, c, ch.label, shortName(v), () -> { choice = ch; page = Page.CHOICE; scroll.reset(); }, last);
    }

    /** Valeur courte affichée à droite d'une ligne (la page de choix donne le libellé complet). */
    private static String shortName(String v) {
        return switch (v) {
            case "all" -> "Tous";
            case "fof" -> "Amis d'amis";
            case "friends" -> "Amis";
            case "nobody" -> "Personne";
            default -> v;
        };
    }

    private void privToggle(Graphics2D g, Ctx ctx, String glyph, Color c, String label, String key, boolean def, boolean last) {
        toggleRow(g, ctx, glyph, c, label, () -> Online.get().privOn(key, def), v -> Online.get().setPrivacy(key, v), last);
    }

    private double note(Graphics2D g, String text) {
        for (String l : Ui.wrap(g, text, Ui.font(400, 11), Ui.W - 56)) {
            Ui.text(g, l, 28, rowY + 14, Ui.font(400, 11), Ui.text2());
            rowY += 14;
        }
        rowY += 4;
        return rowY;
    }

    private void renderPrivacy(Graphics2D g, Ctx ctx) {
        PhoneData.Settings s = PhoneData.get().settings;
        Online on = Online.get();
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        rowY = header(g, ctx, "Confidentialité", "Réglages", () -> { page = Page.MAIN; scroll.reset(); }) - 10;
        if (!PhoneNet.online() || !on.privacyLoaded) {
            note(g, "Connecte-toi au réseau du téléphone pour régler qui peut te joindre. Tes choix sont gardés en ligne et te suivent sur tous tes PC.");
        } else {
            section(g, "Qui peut me joindre", 4);
            choiceRow(g, ctx, "comment", Ui.GREEN, SMS, false);
            choiceRow(g, ctx, "call", Ui.GREEN, CALLS, false);
            choiceRow(g, ctx, "video", Ui.GREEN, VIDEO, false);
            choiceRow(g, ctx, "money", new Color(0x30A14E), MONEY, true);
            note(g, "Anti-spam : par défaut, seuls tes amis t'appellent et t'écrivent directement.");

            section(g, "Amis", 4);
            choiceRow(g, ctx, "user", Ui.ACCENT, ADDS, false);
            privToggle(g, ctx, "search", Ui.ACCENT, "Trouvable par pseudo", "findName", true, false);
            privToggle(g, ctx, "search", Ui.ACCENT, "Trouvable par numéro", "findNumber", true, false);
            privToggle(g, ctx, "globe", Ui.ACCENT, "Visible à proximité", "nearby", true, true);
            note(g, "« Visible à proximité » : tu apparais dans la liste des joueurs à ajouter quand vous jouez sur le même serveur. Tes amis te trouvent toujours.");

            section(g, "Ce que les autres voient", 4);
            choiceRow(g, ctx, "info", Ui.PURPLE, NUMBER, false);
            choiceRow(g, ctx, "clock", Ui.PURPLE, ONLINE, false);
            toggleRow(g, ctx, "check", Ui.PURPLE, "Accusés de lecture", () -> s.readReceipts,
                    v -> { s.readReceipts = v; on.setPrivacy("reads", v); }, false);
            choiceRow(g, ctx, "phone", Ui.PURPLE, PHONE, true);
            note(g, "Accusés de lecture désactivés : tes correspondants ne savent pas quand tu as lu leurs messages.");

            section(g, "Appels", 2);
            toggleRow(g, ctx, "bolt", Ui.ORANGE, "Appels directs (HD)", () -> s.directCalls, v -> s.directCalls = v, false);
            toggleRow(g, ctx, "moon", new Color(0x5E5CE6), "Ne pas déranger", () -> s.dnd, v -> s.dnd = v, true);
            note(g, "Appels directs : avec tes amis, l'appel passe d'ordinateur à ordinateur (meilleure qualité) ; ton ami peut alors voir ton adresse IP. Désactive-le pour tout faire passer par le relais.");

            section(g, null, 1);
            linkRow(g, ctx, "block", Ui.RED, "Joueurs bloqués", on.blocked.isEmpty() ? "Aucun" : String.valueOf(on.blocked.size()),
                    () -> { page = Page.BLOCKED; scroll.reset(); }, true);
        }
        double contentH = rowY + 40;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
    }

    private void renderChoice(Graphics2D g, Ctx ctx) {
        Choice ch = choice;
        if (ch == null) { page = Page.PRIVACY; return; }
        rowY = header(g, ctx, ch.label, "Confidentialité", () -> { page = Page.PRIVACY; scroll.reset(); }) - 10;
        String cur = Online.get().priv(ch.key, ch.def);
        section(g, null, ch.values.length);
        for (int i = 0; i < ch.values.length; i++) {
            final String v = ch.values[i];
            Ui.text(g, ch.names[i], 26, rowY + 27, Ui.font(400, 14), Ui.text());
            if (v.equals(cur)) Ui.glyph(g, "check", Ui.ACCENT, Ui.W - 44, rowY + 13, 18);
            ctx.button(12, rowY, Ui.W - 24, 44, () -> {
                Online.get().setPrivacy(ch.key, v);
                if (ch == PHONE) { PhoneData.get().settings.showToOthers = !v.equals("nobody"); PhoneData.save(); }
                PhoneOS.get().click();
            });
            if (i < ch.values.length - 1) Ui.fill(g, Ui.separator(), 26, rowY + 43.5, Ui.W - 38, 0.7, 0);
            rowY += 44;
        }
        rowY += 4;
        note(g, ch.help);
    }

    private void renderBlocked(Graphics2D g, Ctx ctx) {
        Online on = Online.get();
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        rowY = header(g, ctx, "Bloqués", "Confidentialité", () -> { page = Page.PRIVACY; scroll.reset(); }) - 10;
        if (on.blocked.isEmpty()) {
            rowY += 10;
            note(g, "Personne. Pour bloquer un joueur, ouvre sa fiche dans Contacts. Un joueur bloqué ne peut plus t'écrire, t'appeler, te payer ni te trouver, et n'en est pas prévenu.");
        } else {
            section(g, null, on.blocked.size());
            for (int i = 0; i < on.blocked.size(); i++) {
                Online.Person p = on.blocked.get(i).person();
                Ui.avatar(g, p.name(), p.uuid(), 38, rowY + 22, 14);
                Ui.text(g, Ui.ellipsize(g, p.name(), Ui.font(400, 14), 120), 60, rowY + 27, Ui.font(400, 14), Ui.text());
                pill(g, ctx, "Débloquer", Ui.W - 108, rowY + 8, 84, 28, Ui.card2(), Ui.ACCENT, () -> Online.friendAction("unblock", p.uuid()));
                separator(g, i == on.blocked.size() - 1);
                rowY += 44;
            }
        }
        double contentH = rowY + 40;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
    }

    private static String playerName() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        return mc.getUser() != null ? mc.getUser().getName() : "Joueur";
    }

    private static String wallpaperName() {
        PhoneData.Settings s = PhoneData.get().settings;
        return !s.wallpaperPhoto.isEmpty() ? "Photo" : Wallpapers.NAMES[Math.floorMod(s.wallpaper, Wallpapers.COUNT)];
    }

    private void renderWallpaper(Graphics2D g, Ctx ctx) {
        PhoneData.Settings s = PhoneData.get().settings;
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, "Fond d'écran", "Réglages", () -> { page = Page.MAIN; scroll.reset(); });
        double w = (Ui.W - 24 - 20) / 3.0, h = w * Ui.H / Ui.W;
        for (int i = 0; i < Wallpapers.COUNT; i++) {
            double x = 12 + (i % 3) * (w + 10), yy = y + (i / 3) * (h + 34);
            Ui.drawCover(g, Wallpapers.builtin(i), x, yy, w, h, 10);
            boolean sel = s.wallpaperPhoto.isEmpty() && s.wallpaper == i;
            if (sel) Ui.stroke(g, Ui.ACCENT, x - 1.5, yy - 1.5, w + 3, h + 3, 11, 3f);
            Ui.text(g, Wallpapers.NAMES[i], x + w / 2, yy + h + 18, Ui.font(sel ? 600 : 400, 12), sel ? Ui.ACCENT : Ui.text(), Ui.Align.CENTER);
            final int idx = i;
            ctx.button(x, yy, w, h + 24, () -> { s.wallpaper = idx; s.wallpaperPhoto = ""; PhoneData.save(); });
        }
        double yy = y + 2 * (h + 34) + 6;
        for (String l : Ui.wrap(g, "Astuce : dans la Galerie, ouvre une photo et touche « Fond d'écran » pour l'utiliser ici.", Ui.font(400, 12), Ui.W - 40)) {
            Ui.text(g, l, 20, yy, Ui.font(400, 12), Ui.text2());
            yy += 16;
        }
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(yy + 40, Ui.H);
    }

    /** Contrôle segmenté façon iOS (dans une carte de 44 de haut). */
    private void segmented(Graphics2D g, Ctx ctx, String[] labels, int sel, java.util.function.IntConsumer pick) {
        double x0 = 20, w = Ui.W - 40, h = 30, y = rowY + 7;
        Ui.fill(g, Ui.dark() ? new Color(0x2C2C2E) : new Color(0xEEEEF0), x0, y, w, h, 9);
        double cw = w / labels.length;
        if (sel >= 0) {
            Ui.fill(g, new Color(0, 0, 0, Ui.dark() ? 60 : 18), x0 + sel * cw + 2, y + 2.6, cw - 4, h - 4, 7.5);
            Ui.fill(g, Ui.dark() ? new Color(0x636366) : Color.WHITE, x0 + sel * cw + 2, y + 2, cw - 4, h - 4, 7.5);
        }
        for (int i = 0; i < labels.length; i++) {
            if (i > 0 && i != sel && i - 1 != sel) Ui.fill(g, Ui.separator(), x0 + i * cw, y + 8, 0.8, h - 16, 0);
            Ui.text(g, labels[i], x0 + i * cw + cw / 2, y + 19.5, Ui.font(i == sel ? 600 : 500, 12), Ui.text(), Ui.Align.CENTER);
            int idx = i;
            ctx.button(x0 + i * cw, rowY, cw, 44, () -> { pick.accept(idx); PhoneData.save(); PhoneOS.get().click(); });
        }
        rowY += 44;
    }

    private void footer(Graphics2D g, String text) {
        rowY += 6;
        for (String l : Ui.wrap(g, text, Ui.font(400, 11), Ui.W - 56)) {
            Ui.text(g, l, 28, rowY + 10, Ui.font(400, 11), Ui.text2());
            rowY += 14;
        }
    }

    private double cacheFreedT0 = -10;

    private void renderStorage(Graphics2D g, Ctx ctx) {
        PhoneData.Settings s = PhoneData.get().settings;
        fr.zeffut.mcphone.client.data.Storage.Usage u = fr.zeffut.mcphone.client.data.Storage.last();
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        rowY = header(g, ctx, "Stockage", "Réglages", () -> { page = Page.MAIN; scroll.reset(); }) - 10;

        // Barre d'espace utilisé, comme Réglages > Général > Stockage de l'iPhone.
        rowY += 10;
        Ui.fill(g, Ui.card(), 12, rowY, Ui.W - 24, 118, 12);
        Ui.text(g, "MinePhone", 26, rowY + 26, Ui.font(600, 15), Ui.text());
        String used = u == null ? "Calcul…" : fr.zeffut.mcphone.client.data.Storage.format(u.total()) + " utilisés";
        Ui.text(g, used, Ui.W - 26, rowY + 26, Ui.font(400, 12.5f), Ui.text2(), Ui.Align.RIGHT);
        double bx = 26, bw = Ui.W - 52, by = rowY + 40, bh = 18;
        Ui.fill(g, Ui.card2(), bx, by, bw, bh, 5);
        if (u != null && u.total() > 0) {
            Shape c0 = g.getClip();
            g.clip(new java.awt.geom.RoundRectangle2D.Double(bx, by, bw, bh, 10, 10));
            // L'échelle garde chaque catégorie visible (au moins un trait), le reste en gris.
            double scale = bw * 0.92 / u.total(), x = bx;
            for (var p : u.parts()) {
                if (p.bytes() <= 0) continue;
                double w = Math.max(3, p.bytes() * scale);
                Ui.fill(g, p.color(), x, by, w, bh, 0);
                Ui.fill(g, Ui.card(), x + w - 0.8, by, 0.8, bh, 0);
                x += w;
            }
            g.setClip(c0);
        }
        double lx = 26, ly = by + bh + 20;
        Font lf = Ui.font(400, 10.5f);
        if (u != null) for (var p : u.parts()) {
            double pw = 12 + Ui.width(g, p.name(), lf);
            if (lx + pw > Ui.W - 24) { lx = 26; ly += 15; }
            Ui.circle(g, p.color(), lx + 4, ly - 4, 4);
            Ui.text(g, p.name(), lx + 12, ly, lf, Ui.text2());
            lx += pw + 10;
        }
        rowY += 118;
        if (u != null && u.free() > 0) footer(g, "Espace libre sur l'ordinateur : " + fr.zeffut.mcphone.client.data.Storage.format(u.free()) + ".");

        // Détail par catégorie
        section(g, null, 4);
        String[] glyphs = {"photos", "image", "comment", "grid"};
        Color[] colors = {new Color(0xFF9F0A), Ui.GREEN, Ui.ACCENT, new Color(0x8E8E93)};
        for (int i = 0; i < 4; i++) {
            var p = u == null ? null : u.parts().get(i);
            String name = p == null ? new String[]{"Photos", "Médias reçus", "Messages", "Cache"}[i] : p.name();
            iconBox(g, glyphs[i], colors[i], rowY);
            Ui.text(g, name, 58, rowY + 21, Ui.font(400, 14), Ui.text());
            if (p != null) {
                String sub = i == 2 ? p.files() + (p.files() > 1 ? " messages" : " message") : p.files() + (p.files() > 1 ? " fichiers" : " fichier");
                Ui.text(g, sub, 58, rowY + 35, Ui.font(400, 10.5f), Ui.text2());
                Ui.text(g, fr.zeffut.mcphone.client.data.Storage.format(p.bytes()), Ui.W - 26, rowY + 27, Ui.font(400, 13), Ui.text2(), Ui.Align.RIGHT);
            }
            if (i == 0) ctx.button(12, rowY, Ui.W - 24, 44, () -> PhoneOS.get().open("gallery"));
            separator(g, i == 3);
            rowY += 44;
        }
        section(g, null, 1);
        boolean freed = PhoneOS.get().time() - cacheFreedT0 < 2.5;
        Ui.text(g, freed ? "Cache vidé" : "Vider le cache", Ui.W / 2.0, rowY + 27, Ui.font(400, 14), freed ? Ui.text2() : Ui.RED, Ui.Align.CENTER);
        ctx.button(12, rowY, Ui.W - 24, 44, () -> fr.zeffut.mcphone.client.data.Storage.clearCache(n -> {
            cacheFreedT0 = PhoneOS.get().time();
            PhoneOS.get().toast(fr.zeffut.mcphone.client.data.Storage.format(n) + " libérés");
        }));
        rowY += 44;
        footer(g, "Têtes de skin, vignettes et photos de messages déjà vues : elles seront retéléchargées au besoin.");

        // Qualité des photos
        section(g, "Appareil photo", 1);
        segmented(g, ctx, new String[]{"Efficace", "Haute", "Maximale"}, Math.max(0, Math.min(2, s.photoQuality)), v -> s.photoQuality = v);
        footer(g, switch (Math.max(0, Math.min(2, s.photoQuality))) {
            case 0 -> "JPEG 1600 px : environ 250 Ko par photo.";
            case 1 -> "JPEG 2560 px : environ 700 Ko par photo.";
            default -> "PNG sans perte en pleine définition : plusieurs Mo par photo.";
        });

        // Historique des messages
        section(g, "Conserver les messages et médias", 1);
        int keep = s.keepDays <= 0 ? 0 : s.keepDays <= 30 ? 2 : 1;
        segmented(g, ctx, new String[]{"Toujours", "1 an", "30 jours"}, keep, v -> {
            s.keepDays = v == 0 ? 0 : v == 1 ? 365 : 30;
            fr.zeffut.mcphone.client.net.Online.get().dropOld();
            fr.zeffut.mcphone.client.data.Storage.autoClean(true);
            fr.zeffut.mcphone.client.data.Storage.scan();
        });
        footer(g, "Les messages et photos reçues plus anciens sont supprimés automatiquement de ce téléphone.");

        section(g, "Messages", 1);
        toggleRow(g, ctx, "image", Ui.GREEN, "Télécharger les photos", () -> s.autoDownload, v -> s.autoDownload = v, true);
        footer(g, s.autoDownload ? "Les photos reçues sont téléchargées automatiquement."
                : "Les photos reçues s'affichent avec « Toucher pour télécharger ».");

        double contentH = rowY + 40;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
    }

    private void renderAbout(Graphics2D g, Ctx ctx) {
        rowY = header(g, ctx, "À propos", "Réglages", () -> page = Page.MAIN) - 10;
        section(g, null, 4);
        linkRow(g, ctx, "info", new Color(0x8E8E93), "Modèle", "MinePhone", null, false);
        linkRow(g, ctx, "star", Ui.ORANGE, "Version", fr.zeffut.mcphone.PhoneMod.version(), null, false);
        linkRow(g, ctx, "user", Ui.ACCENT, "Joueur", playerName(), null, false);
        linkRow(g, ctx, "globe", Ui.GREEN, "Monde", worldLabel(), null, true);
        double y = rowY + 24;
        for (String l : Ui.wrap(g, "Minecraft Phone par Zeffut. Police Inter (SIL Open Font License).", Ui.font(400, 12), Ui.W - 40)) {
            Ui.text(g, l, 20, y, Ui.font(400, 12), Ui.text2());
            y += 16;
        }
    }

    private static String worldLabel() {
        String k = PhoneData.worldKey();
        int i = k.indexOf(':');
        return i < 0 ? k : k.substring(i + 1);
    }
}
