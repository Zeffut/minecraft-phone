package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.trn;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.*;

import java.awt.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Réglages : apparence, fond d'écran, heure, sons, confidentialité, à propos. */
public final class SettingsApp extends App {
    private enum Page { MAIN, WALLPAPER, ABOUT, PRIVACY, CHOICE, BLOCKED, STORAGE, LANGUAGE, MIC, WEB_ZOOM, RINGTONE, MESSAGE_TONE }
    private Page page = Page.MAIN;

    /** Un réglage à choix multiple : clé côté relais, libellé, valeurs possibles et leurs noms, explication. */
    private record Choice(String key, String label, String def, String[] values, String[] names, String help) {
        String name(String v) {
            for (int i = 0; i < values.length; i++) if (values[i].equals(v)) return tr(names[i]);
            return v;
        }
    }

    // Règle de base : seuls les amis réciproques peuvent communiquer. Ces réglages ne font qu'ajouter des restrictions.
    private static final String[] LF = {"friends", "nobody"};
    private static final String[] NF = {N_("Mes amis"), N_("Personne")};
    private static final Choice SMS = new Choice("sms", N_("Messages"), "friends", LF, NF,
            N_("Seuls tes amis peuvent t'écrire, c'est la règle. « Personne » coupe aussi les messages de tes amis."));
    private static final Choice CALLS = new Choice("calls", N_("Appels"), "friends", LF, NF,
            N_("Seuls tes amis peuvent t'appeler. « Personne » refuse aussi leurs appels."));
    private static final Choice VIDEO = new Choice("video", N_("Appel vidéo"), "friends", LF, NF,
            N_("Seuls tes amis peuvent t'appeler en vidéo. « Personne » refuse aussi leurs appels vidéo."));
    private static final Choice MONEY = new Choice("money", N_("Virements"), "friends", LF, NF,
            N_("Seuls tes amis peuvent t'envoyer des émeraudes. « Personne » refuse tous les virements."));
    private static final Choice ADDS = new Choice("adds", N_("Demandes d'ami"), "all", new String[]{"all", "fof", "nobody"},
            new String[]{N_("Tout le monde"), N_("Amis d'amis"), N_("Personne")},
            N_("Qui peut t'envoyer une demande d'ami. Avec « Personne », c'est toi qui fais les demandes."));
    private static final Choice ONLINE = new Choice("online", N_("Statut en ligne"), "friends", LF, NF,
            N_("Qui voit le point vert quand tu es connecté. Jamais les inconnus."));
    private static final Choice NUMBER = new Choice("number", N_("Mon numéro"), "all", new String[]{"all", "friends"},
            new String[]{N_("Tout le monde"), N_("Mes amis")},
            N_("Avec « Mes amis », ton numéro est masqué dans les recherches, les demandes et la liste des joueurs du serveur, et on ne peut plus te trouver en le tapant."));
    private static final Choice PHONE = new Choice("phone", N_("Téléphone en main"), "all", new String[]{"all", "friends", "nobody"},
            new String[]{N_("Tout le monde"), N_("Mes amis"), N_("Personne")},
            N_("Qui, sur ton serveur, voit le téléphone dans ta main quand tu le sors."));
    private Choice choice;

    public SettingsApp() { super("settings", N_("Réglages")); }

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
            case LANGUAGE -> renderLanguage(g, ctx);
            case MIC -> renderMic(g, ctx);
            case WEB_ZOOM -> renderWebZoom(g, ctx);
            case RINGTONE -> renderTones(g, ctx, true);
            case MESSAGE_TONE -> renderTones(g, ctx, false);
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
        rowY = header(g, ctx, tr("Réglages"), null, null) - 10;

        section(g, null, 1);
        Ui.avatar(g, playerName(), 42, rowY + 22, 16);
        Ui.text(g, playerName(), 68, rowY + 20, Ui.font(600, 14), Ui.text());
        Ui.text(g, tr("Compte Minecraft"), 68, rowY + 36, Ui.font(400, 11), Ui.text2());
        rowY += 44;

        section(g, tr("Apparence"), 2);
        linkRow(g, ctx, "wallpaper", Ui.ACCENT, tr("Fond d'écran"), wallpaperName(), () -> { page = Page.WALLPAPER; scroll.reset(); }, false);
        toggleRow(g, ctx, "moon", new Color(0x5E5CE6), tr("Mode sombre"), () -> s.dark, v -> s.dark = v, true);

        section(g, tr("Général"), 7);
        linkRow(g, ctx, "globe", Ui.ACCENT, tr("Langue"), languageLabel(), () -> { page = Page.LANGUAGE; scroll.reset(); }, false);
        fr.zeffut.mcphone.client.data.Storage.Usage u = fr.zeffut.mcphone.client.data.Storage.last();
        if (u == null) fr.zeffut.mcphone.client.data.Storage.scan();
        linkRow(g, ctx, "grid", new Color(0x8E8E93), tr("Stockage"), u == null ? "" : fr.zeffut.mcphone.client.data.Storage.format(u.total()),
                () -> { page = Page.STORAGE; scroll.reset(); fr.zeffut.mcphone.client.data.Storage.scan(); }, false);
        linkRow(g, ctx, "mic", Ui.GREEN, tr("Micro du téléphone"), micLabel(), () -> { page = Page.MIC; scroll.reset(); }, false);
        linkRow(g, ctx, "search", Ui.ACCENT, tr("Zoom des pages web"), s.webZoom + " %", () -> { page = Page.WEB_ZOOM; scroll.reset(); }, false);
        toggleRow(g, ctx, "clock", new Color(0x8E8E93), tr("Heure réelle"), () -> s.realTime, v -> s.realTime = v, false);
        toggleRow(g, ctx, "bell", Ui.RED, tr("Notifications"), () -> s.notifications, v -> s.notifications = v, false);
        toggleRow(g, ctx, "speaker", Ui.PINK, tr("Sons des touches"), () -> s.clickSounds, v -> s.clickSounds = v, true);

        section(g, tr("Sons"), 2);
        linkRow(g, ctx, "bell", Ui.RED, tr("Sonnerie"), tr(fr.zeffut.mcphone.client.Tones.ringtone().name()), () -> { page = Page.RINGTONE; scroll.reset(); }, false);
        linkRow(g, ctx, "music", Ui.GREEN, tr("Son des messages"), tr(fr.zeffut.mcphone.client.Tones.messageTone().name()), () -> { page = Page.MESSAGE_TONE; scroll.reset(); }, true);

        section(g, null, 1);
        linkRow(g, ctx, "lock", new Color(0x0A84FF), tr("Confidentialité"), null, () -> { page = Page.PRIVACY; scroll.reset(); }, true);

        section(g, tr("Musique"), 1);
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
        linkRow(g, ctx, "info", new Color(0x8E8E93), tr("À propos"), null, () -> { page = Page.ABOUT; scroll.reset(); }, true);
        double contentH = rowY + 40;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
    }

    // ---- Langue -----------------------------------------------------------------------------------

    private static String languageLabel() {
        String l = PhoneData.get().settings.language;
        return l == null || l.isEmpty() || l.equals("auto") ? tr("Langue du jeu") : fr.zeffut.mcphone.client.ui.I18n.languageName(l);
    }

    private void renderLanguage(Graphics2D g, Ctx ctx) {
        PhoneData.Settings s = PhoneData.get().settings;
        String[][] langs = fr.zeffut.mcphone.client.ui.I18n.LANGUAGES;
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        rowY = header(g, ctx, tr("Langue"), tr("Réglages"), () -> { page = Page.MAIN; scroll.reset(); }) - 10;
        String cur = s.language == null || s.language.isEmpty() ? "auto" : s.language;
        section(g, null, 1);
        langRow(g, ctx, tr("Langue du jeu"), tr("Suit la langue choisie dans Minecraft"), "auto", cur, true);
        section(g, null, langs.length);
        for (int i = 0; i < langs.length; i++) langRow(g, ctx, langs[i][1], null, langs[i][0], cur, i == langs.length - 1);
        rowY += 4;
        note(g, tr("Une erreur de traduction ? Signale-la sur GitHub (Zeffut/minecraft-phone)."));
        double contentH = rowY + 40;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
    }

    /** Choix de la sonnerie ou du son des messages : toucher une ligne la choisit et la fait écouter. */
    private void renderTones(Graphics2D g, Ctx ctx, boolean ring) {
        PhoneData.Settings s = PhoneData.get().settings;
        fr.zeffut.mcphone.client.Tones.Tone[] list = ring ? fr.zeffut.mcphone.client.Tones.RINGTONES : fr.zeffut.mcphone.client.Tones.MESSAGE_TONES;
        int cur = Math.floorMod(ring ? s.ringtone : s.messageTone, list.length);
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        rowY = header(g, ctx, ring ? tr("Sonnerie") : tr("Son des messages"), tr("Réglages"), () -> { page = Page.MAIN; scroll.reset(); }) - 10;
        section(g, null, list.length);
        for (int i = 0; i < list.length; i++) {
            final int idx = i;
            Ui.text(g, tr(list[i].name()), 26, rowY + 27, Ui.font(400, 14), Ui.text());
            if (i == cur) Ui.glyph(g, "check", Ui.ACCENT, Ui.W - 44, rowY + 13, 18);
            ctx.button(12, rowY, Ui.W - 24, 44, () -> {
                if (ring) s.ringtone = idx; else s.messageTone = idx;
                PhoneData.save();
                fr.zeffut.mcphone.client.Tones.play(list[idx], 1f); // aperçu
            });
            separator(g, i == list.length - 1);
            rowY += 44;
        }
        rowY += 4;
        note(g, tr("Touche un son pour l'écouter."));
        double contentH = rowY + 40;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
    }

    private static String micLabel() {
        String m = PhoneData.get().settings.micDevice;
        return m == null || m.isEmpty() ? tr("Par défaut") : shortMic(m);
    }

    /** « OpenAL Soft on Microphone (Realtek…) » → « Microphone (Realtek…) ». */
    private static String shortMic(String m) { return m.replaceFirst("^OpenAL Soft on ", ""); }

    private java.util.List<String> mics;
    private double micsAt = -10;

    private void renderMic(Graphics2D g, Ctx ctx) {
        if (mics == null || ctx.time - micsAt > 3) { mics = fr.zeffut.mcphone.client.net.VoiceIO.microphones(); micsAt = ctx.time; }
        PhoneData.Settings s = PhoneData.get().settings;
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        rowY = header(g, ctx, tr("Micro du téléphone"), tr("Réglages"), () -> { page = Page.MAIN; scroll.reset(); }) - 10;
        String cur = s.micDevice == null ? "" : s.micDevice;
        section(g, null, 1 + mics.size());
        micRow(g, ctx, tr("Par défaut"), "", cur, mics.isEmpty());
        for (int i = 0; i < mics.size(); i++) micRow(g, ctx, shortMic(mics.get(i)), mics.get(i), cur, i == mics.size() - 1);
        rowY += 4;
        note(g, tr("Le micro des appels est indépendant de Simple Voice Chat : couper ton micro dans Voice Chat ne coupe pas tes appels, et inversement."));
        double contentH = rowY + 40;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
    }

    private void renderWebZoom(Graphics2D g, Ctx ctx) {
        PhoneData.Settings s = PhoneData.get().settings;
        int[] zooms = fr.zeffut.mcphone.client.web.WebView.ZOOMS;
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        rowY = header(g, ctx, tr("Zoom des pages web"), tr("Réglages"), () -> { page = Page.MAIN; scroll.reset(); }) - 10;
        section(g, null, zooms.length);
        for (int i = 0; i < zooms.length; i++) {
            final int z = zooms[i];
            Ui.text(g, z + " %" + (z == 80 ? "  " + tr("(par défaut)") : ""), 26, rowY + 27, Ui.font(400, 14), Ui.text());
            if (z == s.webZoom) Ui.glyph(g, "check", Ui.ACCENT, Ui.W - 44, rowY + 13, 18);
            ctx.button(12, rowY, Ui.W - 24, 44, () -> {
                PhoneData.get().settings.webZoom = z;
                PhoneData.save();
                PhoneOS.get().click();
            });
            separator(g, i == zooms.length - 1);
            rowY += 44;
        }
        rowY += 4;
        note(g, tr("Taille des sites dans le Navigateur, YouTube et ChatGPT. Plus petit = plus de contenu à l'écran."));
        double contentH = rowY + 40;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
    }

    private void micRow(Graphics2D g, Ctx ctx, String name, String dev, String cur, boolean last) {
        Ui.text(g, Ui.ellipsize(g, name, Ui.font(400, 14), Ui.W - 90), 26, rowY + 27, Ui.font(400, 14), Ui.text());
        if (dev.equals(cur)) Ui.glyph(g, "check", Ui.ACCENT, Ui.W - 44, rowY + 13, 18);
        ctx.button(12, rowY, Ui.W - 24, 44, () -> {
            PhoneData.get().settings.micDevice = dev;
            PhoneData.save();
            PhoneOS.get().click();
            fr.zeffut.mcphone.client.net.Calls.get().restartMic(); // appel en cours : bascule tout de suite
        });
        separator(g, last);
        rowY += 44;
    }

    private void langRow(Graphics2D g, Ctx ctx, String name, String sub, String code, String cur, boolean last) {
        Ui.text(g, name, 26, rowY + (sub == null ? 27 : 20), Ui.font(400, 14), Ui.text());
        if (sub != null) Ui.text(g, Ui.ellipsize(g, sub, Ui.font(400, 11), Ui.W - 100), 26, rowY + 36, Ui.font(400, 11), Ui.text2());
        if (code.equals(cur)) Ui.glyph(g, "check", Ui.ACCENT, Ui.W - 44, rowY + 13, 18);
        ctx.button(12, rowY, Ui.W - 24, 44, () -> {
            PhoneData.get().settings.language = code;
            PhoneData.save();
            PhoneOS.get().click();
        });
        separator(g, last);
        rowY += 44;
    }

    // ---- Confidentialité ------------------------------------------------------------------------

    private void choiceRow(Graphics2D g, Ctx ctx, String glyph, Color c, Choice ch, boolean last) {
        String v = Online.get().priv(ch.key, ch.def);
        linkRow(g, ctx, glyph, c, tr(ch.label), shortName(v), () -> { choice = ch; page = Page.CHOICE; scroll.reset(); }, last);
    }

    /** Valeur courte affichée à droite d'une ligne (la page de choix donne le libellé complet). */
    private static String shortName(String v) {
        return switch (v) {
            case "all" -> tr("Tous");
            case "fof" -> tr("Amis d'amis");
            case "friends" -> tr("Amis");
            case "nobody" -> tr("Personne");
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
        rowY = header(g, ctx, tr("Confidentialité"), tr("Réglages"), () -> { page = Page.MAIN; scroll.reset(); }) - 10;
        if (!PhoneNet.online() || !on.privacyLoaded) {
            note(g, tr("Connecte-toi au réseau du téléphone pour régler qui peut te joindre. Tes choix sont gardés en ligne et te suivent sur tous tes PC."));
        } else {
            section(g, tr("Qui peut me joindre"), 4);
            choiceRow(g, ctx, "comment", Ui.GREEN, SMS, false);
            choiceRow(g, ctx, "call", Ui.GREEN, CALLS, false);
            choiceRow(g, ctx, "video", Ui.GREEN, VIDEO, false);
            choiceRow(g, ctx, "money", new Color(0x30A14E), MONEY, true);
            note(g, tr("Sécurité : personne ne peut te joindre sans être ton ami des deux côtés (demande acceptée). Ici, tu peux restreindre encore."));

            section(g, tr("Amis"), 4);
            choiceRow(g, ctx, "user", Ui.ACCENT, ADDS, false);
            privToggle(g, ctx, "search", Ui.ACCENT, tr("Trouvable par pseudo"), "findName", true, false);
            privToggle(g, ctx, "search", Ui.ACCENT, tr("Trouvable par numéro"), "findNumber", true, false);
            privToggle(g, ctx, "globe", Ui.ACCENT, tr("Visible à proximité"), "nearby", true, true);
            note(g, tr("« Visible à proximité » : tu apparais dans la liste des joueurs à ajouter quand vous jouez sur le même serveur. Tes amis te trouvent toujours."));

            section(g, tr("Ce que les autres voient"), 4);
            choiceRow(g, ctx, "info", Ui.PURPLE, NUMBER, false);
            choiceRow(g, ctx, "clock", Ui.PURPLE, ONLINE, false);
            toggleRow(g, ctx, "check", Ui.PURPLE, tr("Accusés de lecture"), () -> s.readReceipts,
                    v -> { s.readReceipts = v; on.setPrivacy("reads", v); }, false);
            choiceRow(g, ctx, "phone", Ui.PURPLE, PHONE, true);
            note(g, tr("Accusés de lecture désactivés : tes correspondants ne savent pas quand tu as lu leurs messages."));

            section(g, tr("Appels"), 2);
            toggleRow(g, ctx, "bolt", Ui.ORANGE, tr("Appels directs (HD)"), () -> s.directCalls, v -> s.directCalls = v, false);
            toggleRow(g, ctx, "moon", new Color(0x5E5CE6), tr("Ne pas déranger"), () -> s.dnd, v -> s.dnd = v, true);
            note(g, tr("Appels directs : l'appel avec un ami passe d'ordinateur à ordinateur (meilleure qualité) ; ton ami peut alors voir ton adresse IP. Désactive-le pour tout faire passer par le relais."));

            section(g, null, 1);
            linkRow(g, ctx, "block", Ui.RED, tr("Joueurs bloqués"), on.blocked.isEmpty() ? tr("Aucun") : String.valueOf(on.blocked.size()),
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
        rowY = header(g, ctx, tr(ch.label), tr("Confidentialité"), () -> { page = Page.PRIVACY; scroll.reset(); }) - 10;
        String cur = Online.get().priv(ch.key, ch.def);
        section(g, null, ch.values.length);
        for (int i = 0; i < ch.values.length; i++) {
            final String v = ch.values[i];
            Ui.text(g, tr(ch.names[i]), 26, rowY + 27, Ui.font(400, 14), Ui.text());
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
        note(g, tr(ch.help));
    }

    private void renderBlocked(Graphics2D g, Ctx ctx) {
        Online on = Online.get();
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        rowY = header(g, ctx, tr("Bloqués"), tr("Confidentialité"), () -> { page = Page.PRIVACY; scroll.reset(); }) - 10;
        if (on.blocked.isEmpty()) {
            rowY += 10;
            note(g, tr("Personne. Pour bloquer un joueur, ouvre sa fiche dans Contacts. Un joueur bloqué ne peut plus t'écrire, t'appeler, te payer ni te trouver, et n'en est pas prévenu."));
        } else {
            section(g, null, on.blocked.size());
            for (int i = 0; i < on.blocked.size(); i++) {
                Online.Person p = on.blocked.get(i).person();
                Ui.avatar(g, p.name(), p.uuid(), 38, rowY + 22, 14);
                Ui.text(g, Ui.ellipsize(g, p.name(), Ui.font(400, 14), 120), 60, rowY + 27, Ui.font(400, 14), Ui.text());
                pill(g, ctx, tr("Débloquer"), Ui.W - 108, rowY + 8, 84, 28, Ui.card2(), Ui.ACCENT, () -> Online.friendAction("unblock", p.uuid()));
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
        return mc.getUser() != null ? mc.getUser().getName() : tr("Joueur");
    }

    private static String wallpaperName() {
        PhoneData.Settings s = PhoneData.get().settings;
        return !s.wallpaperPhoto.isEmpty() ? tr("Photo") : tr(Wallpapers.NAMES[Math.floorMod(s.wallpaper, Wallpapers.COUNT)]);
    }

    private void renderWallpaper(Graphics2D g, Ctx ctx) {
        PhoneData.Settings s = PhoneData.get().settings;
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, tr("Fond d'écran"), tr("Réglages"), () -> { page = Page.MAIN; scroll.reset(); });
        double w = (Ui.W - 24 - 20) / 3.0, h = w * Ui.H / Ui.W;
        for (int i = 0; i < Wallpapers.COUNT; i++) {
            double x = 12 + (i % 3) * (w + 10), yy = y + (i / 3) * (h + 34);
            Ui.drawCover(g, Wallpapers.builtin(i), x, yy, w, h, 10);
            boolean sel = s.wallpaperPhoto.isEmpty() && s.wallpaper == i;
            if (sel) Ui.stroke(g, Ui.ACCENT, x - 1.5, yy - 1.5, w + 3, h + 3, 11, 3f);
            Ui.text(g, tr(Wallpapers.NAMES[i]), x + w / 2, yy + h + 18, Ui.font(sel ? 600 : 400, 12), sel ? Ui.ACCENT : Ui.text(), Ui.Align.CENTER);
            final int idx = i;
            ctx.button(x, yy, w, h + 24, () -> { s.wallpaper = idx; s.wallpaperPhoto = ""; PhoneData.save(); });
        }
        double yy = y + 2 * (h + 34) + 6;
        for (String l : Ui.wrap(g, tr("Astuce : dans la Galerie, ouvre une photo et touche « Fond d'écran » pour l'utiliser ici."), Ui.font(400, 12), Ui.W - 40)) {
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
            java.awt.Font sf = Ui.fit(g, labels[i], i == sel ? 600 : 500, 12, 9, cw - 8);
            Ui.text(g, Ui.ellipsize(g, labels[i], sf, cw - 8), x0 + i * cw + cw / 2, y + 19.5, sf, Ui.text(), Ui.Align.CENTER);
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
        rowY = header(g, ctx, tr("Stockage"), tr("Réglages"), () -> { page = Page.MAIN; scroll.reset(); }) - 10;

        // Barre d'espace utilisé, comme Réglages > Général > Stockage de l'iPhone.
        rowY += 10;
        Ui.fill(g, Ui.card(), 12, rowY, Ui.W - 24, 118, 12);
        Ui.text(g, tr("MinePhone"), 26, rowY + 26, Ui.font(600, 15), Ui.text());
        String used = u == null ? tr("Calcul…") : tr("%s utilisés", fr.zeffut.mcphone.client.data.Storage.format(u.total()));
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
            double pw = 12 + Ui.width(g, tr(p.name()), lf);
            if (lx + pw > Ui.W - 24) { lx = 26; ly += 15; }
            Ui.circle(g, p.color(), lx + 4, ly - 4, 4);
            Ui.text(g, tr(p.name()), lx + 12, ly, lf, Ui.text2());
            lx += pw + 10;
        }
        rowY += 118;
        if (u != null && u.free() > 0) footer(g, tr("Espace libre sur l'ordinateur : %s.", fr.zeffut.mcphone.client.data.Storage.format(u.free())));

        // Détail par catégorie
        section(g, null, 4);
        String[] glyphs = {"photos", "image", "comment", "grid"};
        Color[] colors = {new Color(0xFF9F0A), Ui.GREEN, Ui.ACCENT, new Color(0x8E8E93)};
        for (int i = 0; i < 4; i++) {
            var p = u == null ? null : u.parts().get(i);
            String name = p == null ? new String[]{tr("Photos"), tr("Médias reçus"), tr("Messages"), tr("Cache")}[i] : tr(p.name());
            iconBox(g, glyphs[i], colors[i], rowY);
            Ui.text(g, name, 58, rowY + 21, Ui.font(400, 14), Ui.text());
            if (p != null) {
                String sub = i == 2 ? trn(p.files(), "%d message", "%d messages") : trn(p.files(), "%d fichier", "%d fichiers");
                Ui.text(g, sub, 58, rowY + 35, Ui.font(400, 10.5f), Ui.text2());
                Ui.text(g, fr.zeffut.mcphone.client.data.Storage.format(p.bytes()), Ui.W - 26, rowY + 27, Ui.font(400, 13), Ui.text2(), Ui.Align.RIGHT);
            }
            if (i == 0) ctx.button(12, rowY, Ui.W - 24, 44, () -> PhoneOS.get().open("gallery"));
            separator(g, i == 3);
            rowY += 44;
        }
        section(g, null, 1);
        boolean freed = PhoneOS.get().time() - cacheFreedT0 < 2.5;
        Ui.text(g, freed ? tr("Cache vidé") : tr("Vider le cache"), Ui.W / 2.0, rowY + 27, Ui.font(400, 14), freed ? Ui.text2() : Ui.RED, Ui.Align.CENTER);
        ctx.button(12, rowY, Ui.W - 24, 44, () -> fr.zeffut.mcphone.client.data.Storage.clearCache(n -> {
            cacheFreedT0 = PhoneOS.get().time();
            PhoneOS.get().toast(tr("%s libérés", fr.zeffut.mcphone.client.data.Storage.format(n)));
        }));
        rowY += 44;
        footer(g, tr("Têtes de skin, vignettes et photos de messages déjà vues : elles seront retéléchargées au besoin."));

        // Qualité des photos
        section(g, tr("Appareil photo"), 1);
        segmented(g, ctx, new String[]{tr("Efficace"), tr("Haute"), tr("Maximale")}, Math.max(0, Math.min(2, s.photoQuality)), v -> s.photoQuality = v);
        footer(g, switch (Math.max(0, Math.min(2, s.photoQuality))) {
            case 0 -> tr("JPEG 1600 px : environ 250 Ko par photo.");
            case 1 -> tr("JPEG 2560 px : environ 700 Ko par photo.");
            default -> tr("PNG sans perte en pleine définition : plusieurs Mo par photo.");
        });

        // Historique des messages
        section(g, tr("Conserver les messages et médias"), 1);
        int keep = s.keepDays <= 0 ? 0 : s.keepDays <= 30 ? 2 : 1;
        segmented(g, ctx, new String[]{tr("Toujours"), tr("1 an"), tr("30 jours")}, keep, v -> {
            s.keepDays = v == 0 ? 0 : v == 1 ? 365 : 30;
            fr.zeffut.mcphone.client.net.Online.get().dropOld();
            fr.zeffut.mcphone.client.data.Storage.autoClean(true);
            fr.zeffut.mcphone.client.data.Storage.scan();
        });
        footer(g, tr("Les messages et photos reçues plus anciens sont supprimés automatiquement de ce téléphone."));

        section(g, tr("Messages"), 1);
        toggleRow(g, ctx, "image", Ui.GREEN, tr("Télécharger les photos"), () -> s.autoDownload, v -> s.autoDownload = v, true);
        footer(g, s.autoDownload ? tr("Les photos reçues sont téléchargées automatiquement.")
                : tr("Les photos reçues s'affichent avec « Toucher pour télécharger »."));

        double contentH = rowY + 40;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
    }

    private void renderAbout(Graphics2D g, Ctx ctx) {
        rowY = header(g, ctx, tr("À propos"), tr("Réglages"), () -> page = Page.MAIN) - 10;
        section(g, null, 4);
        linkRow(g, ctx, "info", new Color(0x8E8E93), tr("Modèle"), tr("MinePhone"), null, false);
        linkRow(g, ctx, "star", Ui.ORANGE, tr("Version"), fr.zeffut.mcphone.PhoneMod.version(), null, false);
        linkRow(g, ctx, "user", Ui.ACCENT, tr("Joueur"), playerName(), null, false);
        linkRow(g, ctx, "globe", Ui.GREEN, tr("Monde"), worldLabel(), null, true);
        double y = rowY + 24;
        for (String l : Ui.wrap(g, tr("Minecraft Phone par Zeffut. Police Inter (SIL Open Font License)."), Ui.font(400, 12), Ui.W - 40)) {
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
