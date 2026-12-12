package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.data.Photos;
import fr.zeffut.mcphone.client.net.Media;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.net.VoiceNotes;
import fr.zeffut.mcphone.client.net.Chat;
import fr.zeffut.mcphone.client.ui.*;
import fr.zeffut.mcphone.client.ui.TextField;
import net.minecraft.sounds.SoundEvents;

import java.awt.*;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;

/**
 * Messages façon iMessage : liste des conversations, bulles à queue, photos, réactions (« tapback »),
 * accusés « Distribué / Lu », « en train d'écrire », conversations de groupe.
 */
public final class MessagesApp extends App {
    private enum Screen { LIST, THREAD, COMPOSE, INFO }

    /** Réactions proposées, dans l'ordre d'iMessage. */
    private static final String[] REACTIONS = {"heart", "like", "dislike", "haha", "emph", "question"};
    private static final Color BLUE_TOP = new Color(0x2A9BFF), BLUE_BOTTOM = new Color(0x0A7CFF);

    private Screen screen = Screen.LIST;
    private String thread; // clé de la conversation ouverte (numéro ou « g:<id> »)

    // Transition entre écrans (glissement façon iOS)
    private Screen navFrom;
    private String navFromThread;
    private double navT0 = -10, navFromOffset;
    private int navDir = 1;
    private static final double NAV_DUR = 0.42;

    private final TextField input = new TextField(false);
    private final TextField to = new TextField(false);
    private final TextField search = new TextField(false);
    private final TextField groupName = new TextField(false);
    private final List<String> recipients = new ArrayList<>();

    // Pièce jointe en attente (photo choisie)
    private BufferedImage attach;
    private double attachT0;
    private boolean picker;
    private double pickerT0 = -10, pickerCloseT0 = -10;
    private final Scroller pickerScroll = new Scroller();

    // Message vocal en cours d'enregistrement (maintenir le micro)
    private VoiceNotes.Recording rec;
    private String recKey;
    private double recT0 = -10, recDownX, recDownY, recDX, recDY, recLockT0 = -10;
    private boolean recLocked;
    /** Fin de l'enregistrement : 1 = envoyé, 2 = annulé (animation de la corbeille). */
    private int recEnd;
    private double recEndT0 = -10;
    private static final double CANCEL_DX = 95, LOCK_DY = 70;

    // Animations des bulles
    private final Map<Long, Double> appear = new HashMap<>();
    private final Map<Long, Double> reactPop = new HashMap<>();
    private final Set<Long> known = new HashSet<>();
    private boolean stickBottom;
    private double sendButtonT0 = -10;
    private boolean sendShown;
    private double typingT0 = -10;
    private boolean typingShown;

    // Appui long sur une bulle : réactions
    private Online.Msg menuMsg;
    private Rectangle2D menuRect;
    private double menuT0 = -10, menuCloseT0 = -10;
    private long lastTapId;
    private double lastTapT;

    // Visionneuse de photo
    private long viewMedia;
    private Rectangle2D viewFrom;
    private double viewT0 = -10, viewCloseT0 = -10, viewDragY;
    private Online.Msg viewMsg;

    // Balayage d'une ligne de la liste
    private String swipeKey;
    private double swipeX, swipeBase, swipeT0 = -10, swipeFromX;
    private boolean swipeDragging;
    private double swipeTarget;
    private String deletingKey;
    private double deleteT0 = -10;
    private final Map<String, Double> rowY = new HashMap<>();

    // Disposition de la conversation (calculée à chaque image)
    private record Item(Online.Msg msg, double x, double y, double w, double h, List<String> lines, boolean mine,
                        boolean tail, boolean showName, boolean showAvatar, String label, String receipt) {}
    private final List<Item> items = new ArrayList<>();

    public MessagesApp() {
        super("messages", N_("Messages"));
        input.placeholder = "iMessage";
        input.maxLength = 1000;
        input.onSubmit = s -> send();
        input.onChange = () -> {
            if (thread != null && screen == Screen.THREAD) Online.get().typing(thread, !input.text.isBlank());
        };
        to.placeholder = "";
        to.maxLength = 24;
        to.onSubmit = s -> addRecipientFromText();
        search.placeholder = N_("Rechercher");
        search.maxLength = 30;
        groupName.placeholder = N_("Nom du groupe");
        groupName.maxLength = 32;
        groupName.onSubmit = s -> { Online.get().renameGroup(thread, s.strip()); PhoneOS.get().focus = null; PhoneOS.get().toast(tr("Groupe renommé")); };
    }

    @Override public Color background() { return Ui.dark() ? Color.BLACK : Color.WHITE; }

    private static Color pageBg() { return Ui.dark() ? Color.BLACK : Color.WHITE; }

    private static Color grayBubble() { return Ui.dark() ? new Color(0x262628) : new Color(0xE9E9EB); }

    @Override
    public boolean lightStatusBar() { return viewMedia != 0 || Ui.dark(); }

    /** Conversation ouverte (pour les notifications), ou null. */
    public String openThread() { return screen == Screen.THREAD ? thread : null; }

    @Override
    public java.util.List<Shortcut> shortcuts() {
        return java.util.List.of(new Shortcut(tr("Nouveau message"), "edit", () -> { PhoneOS.get().open(id); newMessage(); }));
    }

    // ---- Navigation ---------------------------------------------------------------------------------

    private double now() { return PhoneOS.get().time(); }

    private void go(Screen next, String key, int dir) {
        navFrom = screen;
        navFromThread = thread;
        navFromOffset = scroll.offset();
        navT0 = now();
        navDir = dir;
        if (screen == Screen.THREAD && thread != null) Online.get().typing(thread, false);
        screen = next;
        thread = key;
        menuMsg = null;
        picker = false;
        swipeKey = null;
        scroll.reset();
        PhoneOS.get().focus = null;
    }

    /** Nouveau message (depuis le crayon ou un raccourci). */
    public void newMessage() {
        recipients.clear();
        to.set("");
        go(Screen.COMPOSE, null, 1);
        to.focus();
    }

    /** Ouvre directement une conversation (depuis Contacts, Téléphone…). */
    public void openWith(String number) {
        PhoneOS.get().open(id);
        openThread(number, false);
    }

    /** Partage d'une photo de la galerie : choisir le destinataire, la photo est jointe. */
    public void sharePhoto(BufferedImage img) {
        PhoneOS.get().open(id);
        newMessage();
        setAttach(img);
    }

    /** Photo prise avec l'appareil photo depuis le bouton « + ». */
    public void attachFromCamera(BufferedImage img) {
        PhoneOS.get().open(id);
        if (thread != null && screen != Screen.THREAD) openThread(thread, false);
        setAttach(img);
    }

    private void setAttach(BufferedImage img) {
        attach = img == null ? null : Photos.scale(img, 900);
        attachT0 = now();
        if (screen == Screen.THREAD) input.focus();
    }

    private void openThread(String key, boolean animate) {
        if (key == null) return;
        if (!Online.isGroupKey(key) && key.length() != 10) { Online.get().error(tr("Numéro à 10 chiffres attendu")); return; }
        if (animate) go(Screen.THREAD, key, 1);
        else { screen = Screen.THREAD; thread = key; navT0 = -10; scroll.reset(); }
        known.clear();
        appear.clear();
        for (Online.Msg m : Online.get().thread(key)) known.add(keyId(m));
        stickBottom = true;
        input.set("");
        input.focus();
        typingShown = false;
        // Liaison directe préparée dès l'ouverture (messagerie pair-à-pair).
        fr.zeffut.mcphone.client.net.Chat.get().warm(key);
        if (!Online.isGroupKey(key)) PhoneNet.send(Map.of("t", "lookup", "number", key));
        Online.get().markRead(key);
    }

    @Override
    public void onOpen() {
        if (screen == Screen.THREAD && thread != null) { stickBottom = true; Online.get().markRead(thread); }
        viewMedia = 0;
        menuMsg = null;
    }

    @Override
    public void onClose() {
        if (thread != null) Online.get().typing(thread, false);
        cancelRecording(false);
    }

    @Override
    public boolean back() {
        if (viewMedia != 0) { closeViewer(); return true; }
        if (menuMsg != null) { closeMenu(); return true; }
        if (picker) { closePicker(); return true; }
        if (memberSheet != null || addSheet) { memberSheet = null; addSheet = false; return true; }
        if (swipeKey != null) { swipeKey = null; return true; }
        switch (screen) {
            case INFO -> { go(Screen.THREAD, thread, -1); stickBottom = true; return true; }
            case THREAD, COMPOSE -> { go(Screen.LIST, null, -1); return true; }
            default -> { return false; }
        }
    }

    /** Tests : rectangle à l'écran de la n-ième bulle en partant de la fin (0 = dernière), ou null. */
    public Rectangle2D bubbleRect(int fromEnd) {
        int n = 0;
        for (int i = items.size() - 1; i >= 0; i--) {
            Item it = items.get(i);
            if (it.msg == null) continue;
            if (n++ == fromEnd) return new Rectangle2D.Double(it.x, it.y + 104 - scroll.offset(), it.w, it.h);
        }
        return null;
    }

    /** Tests : ouvre les infos de la conversation ouverte. */
    public void testInfo() { if (thread != null) go(Screen.INFO, thread, 1); }

    /** Tests : ouvre le choix de photo. */
    public void testOpenPicker() { openPicker(); }

    // ---- Évènements du réseau -----------------------------------------------------------------------

    private static long keyId(Online.Msg m) { return m.local() != 0 && m.id() < 0 ? -m.local() : m.canon(); }

    /** Nouveau message reçu (appelé par Online). */
    public void arrived(Online.Msg m) {
        if (PhoneOS.get().current() == this && screen == Screen.THREAD && Online.get().keyOf(m).equals(thread)) {
            PhoneOS.playSound(SoundEvents.ITEM_PICKUP, 1.7f, 0.25f);
        }
    }

    /** Réaction reçue sur un de mes messages : petite animation du badge. */
    public void reacted(long canon) { reactPop.put(canon, now()); }

    @Override
    public void tick() {
        // Les photos à joindre : rien. On nettoie les animations terminées.
        double t = now();
        appear.values().removeIf(t0 -> t - t0 > 2);
        // Ligne revenue en place : fin du balayage.
        if (swipeKey != null && !swipeDragging && swipeTarget == 0 && t - swipeT0 > 0.6) swipeKey = null;
        reactPop.values().removeIf(t0 -> t - t0 > 2);
        VoiceNotes.player().tick();
        tickRecording(t);
    }

    @Override
    public boolean animating() {
        double t = now();
        return t - navT0 < NAV_DUR || !appear.isEmpty() || !reactPop.isEmpty() || t - menuT0 < 0.8 || t - menuCloseT0 < 0.3
                || t - viewT0 < 0.6 || t - viewCloseT0 < 0.4 || t - pickerT0 < 0.5 || t - pickerCloseT0 < 0.35
                || swipeDragging || t - swipeT0 < 0.5 || t - deleteT0 < 0.5 || typingShown || t - sendButtonT0 < 0.5
                || t - attachT0 < 0.5 || viewMedia != 0 && viewDragY != 0
                || rec != null || t - recEndT0 < 0.8 || VoiceNotes.player().any();
    }

    // ---- Envoi --------------------------------------------------------------------------------------

    private void send() {
        String body = input.text.strip();
        if (body.isEmpty() && attach == null) return;
        if (screen == Screen.COMPOSE) { sendFromCompose(body); return; }
        if (thread == null) return;
        Online on = Online.get();
        String key = thread;
        if (attach != null) { on.sendPhoto(key, attach, body.isEmpty() ? null : () -> on.sendText(key, body)); attach = null; }
        else if (!body.isEmpty()) on.sendText(key, body);
        on.typing(thread, false);
        input.set("");
        stickBottom = true;
        PhoneOS.playSound(SoundEvents.PLAYER_ATTACK_SWEEP, 2.0f, 0.18f);
    }

    private void sendFromCompose(String body) {
        addRecipientFromText();
        if (recipients.isEmpty()) { Online.get().error(tr("Ajoute un destinataire")); return; }
        BufferedImage photo = attach;
        attach = null;
        input.set("");
        if (recipients.size() == 1) {
            String n = recipients.get(0);
            go(Screen.THREAD, n, 1);
            openThread(n, false);
            navT0 = now();
            deliver(n, body, photo);
            return;
        }
        List<String> members = new ArrayList<>(recipients);
        Online.get().createGroup(members, "", key -> {
            go(Screen.THREAD, key, 1);
            openThread(key, false);
            navT0 = now();
            deliver(key, body, photo);
        });
    }

    private void deliver(String key, String body, BufferedImage photo) {
        Online on = Online.get();
        if (photo != null) on.sendPhoto(key, photo, body.isEmpty() ? null : () -> on.sendText(key, body));
        else if (!body.isEmpty()) on.sendText(key, body);
        stickBottom = true;
        PhoneOS.playSound(SoundEvents.PLAYER_ATTACK_SWEEP, 2.0f, 0.18f);
    }

    private void addRecipientFromText() {
        String digits = to.text.replaceAll("[^0-9]", "");
        if (digits.length() == 10 && !recipients.contains(digits)) { addRecipient(digits); return; }
        if (!to.text.isBlank()) {
            // Nom de contact : premier qui correspond.
            for (Online.Contact c : Online.get().contacts) {
                if (c.name().toLowerCase().startsWith(to.text.strip().toLowerCase())) { addRecipient(c.number()); return; }
            }
            if (digits.length() > 0 && digits.length() != 10) Online.get().error(tr("Numéro à 10 chiffres attendu"));
        }
    }

    private void addRecipient(String n) {
        Online on = Online.get();
        if (!on.isFriendNumber(n)) {
            on.error(tr("%s n'est pas ton ami : envoie-lui d'abord une demande dans Contacts", on.displayName(n)));
            to.set("");
            return;
        }
        if (!recipients.contains(n)) recipients.add(n);
        to.set("");
        to.focus();
    }

    // ---- Rendu --------------------------------------------------------------------------------------

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, pageBg(), 0, 0, Ui.W, Ui.H, 0);
        double t = ctx.time;
        double p = (t - navT0) / NAV_DUR;
        if (p < 1 && navFrom != null && navFrom != screen) {
            double e = Anim.easeOut(p);
            // L'écran qui part glisse d'un tiers et s'assombrit ; le nouveau arrive par la droite (ou l'inverse au retour).
            java.awt.geom.AffineTransform old = g.getTransform();
            boolean fwd = navDir > 0;
            double outX = fwd ? -Ui.W * 0.3 * e : Ui.W * e;
            double inX = fwd ? Ui.W * (1 - e) : -Ui.W * 0.3 * (1 - e);
            if (fwd) {
                drawScreen(g, ctx, navFrom, navFromThread, navFromOffset, outX, true);
                Ui.fill(g, new Color(0, 0, 0, (int) (40 * e)), 0, 0, Ui.W, Ui.H, 0);
                shadow(g, inX);
                drawScreen(g, ctx, screen, thread, -1, inX, false);
            } else {
                drawScreen(g, ctx, screen, thread, -1, inX, false);
                Ui.fill(g, new Color(0, 0, 0, (int) (40 * (1 - e))), 0, 0, Ui.W, Ui.H, 0);
                shadow(g, outX);
                drawScreen(g, ctx, navFrom, navFromThread, navFromOffset, outX, true);
            }
            g.setTransform(old);
        } else {
            drawScreen(g, ctx, screen, thread, -1, 0, false);
        }
        if (menuMsg != null || t - menuCloseT0 < 0.25) renderMenu(g, ctx, t);
        if (viewMedia != 0) renderViewer(g, ctx, t);
        errorToast(g);
    }

    private void shadow(Graphics2D g, double x) {
        for (int i = 0; i < 10; i++) Ui.fill(g, new Color(0, 0, 0, 6), x - i * 1.2, 0, i * 1.2, Ui.H, 0);
    }

    private void drawScreen(Graphics2D g, Ctx ctx, Screen s, String key, double frozenOffset, double dx, boolean muted) {
        java.awt.geom.AffineTransform old = g.getTransform();
        Shape clip = g.getClip();
        boolean wasMuted = ctx.muted;
        ctx.muted = muted;
        g.translate(dx, 0);
        Ui.fill(g, pageBg(), 0, 0, Ui.W, Ui.H, 0);
        double off = frozenOffset >= 0 ? frozenOffset : scroll.offset();
        try {
            switch (s) {
                case LIST -> renderList(g, ctx, off, !muted);
                case THREAD -> renderThread(g, ctx, key, off, !muted);
                case COMPOSE -> renderCompose(g, ctx, !muted);
                case INFO -> renderInfo(g, ctx, key, off, !muted);
            }
        } finally {
            ctx.muted = wasMuted;
            g.setTransform(old);
            g.setClip(clip);
        }
    }

    // ---- Liste des conversations --------------------------------------------------------------------

    private void renderList(Graphics2D g, Ctx ctx, double off, boolean live) {
        Online on = Online.get();
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 0, Ui.W, Ui.H));
        g.translate(0, -off);
        double y = 44;
        Ui.glyph(g, "edit", Ui.ACCENT, Ui.W - 38, y + 2, 22);
        ctx.button(Ui.W - 50, y - 6, 48, 38, this::newMessage);
        Ui.text(g, tr("Messages"), 16, y + 58, Ui.fit(g, tr("Messages"), 700, 28, 18, 170), Ui.text());
        y += 72;
        // Recherche
        Ui.fill(g, Ui.dark() ? new Color(0x1C1C1E) : new Color(0xEEEEF0), 12, y, Ui.W - 24, 32, 10);
        Ui.glyph(g, "search", Ui.text2(), 21, y + 8, 16);
        search.draw(g, ctx, 42, y + 8, Ui.W - 70, 18, Ui.font(400, 14), Ui.text());
        y += 42;
        if (live && !requireOnline(g, ctx, y)) { g.translate(0, off); g.setClip(clip); return; }
        if (on.me == null) { g.translate(0, off); g.setClip(clip); return; }

        String q = search.text.strip().toLowerCase();
        List<String> convs = new ArrayList<>(on.conversations());
        if (!q.isEmpty()) convs.removeIf(k -> !on.title(k).toLowerCase().contains(q) && on.thread(k).stream().noneMatch(m -> m.body().toLowerCase().contains(q)));
        if (convs.isEmpty()) {
            empty(g, q.isEmpty() ? tr("Aucune conversation") : tr("Aucun résultat"),
                    q.isEmpty() ? tr("Touche le crayon pour écrire à un joueur. Ton numéro : %s", Online.format(on.me.number())) : tr("Essaie un autre nom."), y + 100);
        }
        double t = ctx.time;
        rowY.clear();
        final double rowH = 76;
        for (String k : convs) {
            double h = rowH;
            if (k.equals(deletingKey)) {
                double e = Anim.easeOut((t - deleteT0) / 0.35);
                if (e >= 1) { on.deleteThread(k); deletingKey = null; continue; }
                h = rowH * (1 - e);
            }
            rowY.put(k, y - off);
            Shape rc = g.getClip();
            g.clip(new Rectangle.Double(0, y, Ui.W, h));
            drawRow(g, ctx, on, k, y, rowH, t);
            g.setClip(rc);
            y += h;
        }
        double contentH = y + 40;
        g.translate(0, off);
        g.setClip(clip);
        if (live) {
            scroll.setMax(contentH, Ui.H);
            // Titre compact quand on a défilé (comme iOS).
            double a = Anim.clamp01((off - 40) / 20);
            if (a > 0) {
                Ui.fill(g, Ui.alpha(Ui.dark() ? new Color(0x121214) : new Color(0xF8F8FA), 0.94 * a), 0, 0, Ui.W, 74, 0);
                Ui.fill(g, Ui.alpha(Ui.separator(), a), 0, 73.5, Ui.W, 0.6, 0);
                Ui.text(g, tr("Messages"), Ui.W / 2.0, 62, Ui.font(600, 15), Ui.alpha(Ui.text(), a), Ui.Align.CENTER);
                Ui.glyph(g, "edit", Ui.alpha(Ui.ACCENT, a), Ui.W - 38, 46, 22);
                ctx.button(Ui.W - 50, 40, 48, 34, this::newMessage);
            }
        }
    }

    private void drawRow(Graphics2D g, Ctx ctx, Online on, String k, double y, double rowH, double t) {
        double sx = k.equals(swipeKey) ? currentSwipe(t) : 0;
        // Actions révélées par le balayage
        if (sx < -0.5) {
            double w = -sx;
            Ui.fill(g, Ui.RED, Ui.W - w, y, w, rowH, 0);
            double cx = Ui.W - Math.min(w, 80) / 2 - Math.max(0, w - 80);
            if (w > 200) cx = Ui.W - w + 40;
            Ui.glyph(g, "trash", Color.WHITE, cx - 10, y + rowH / 2 - 16, 20);
            Ui.text(g, tr("Supprimer"), cx, y + rowH / 2 + 18, Ui.font(600, 10.5f), Color.WHITE, Ui.Align.CENTER);
            ctx.button(Ui.W - w, y, w, rowH, () -> deleteRow(k));
        } else if (sx > 0.5) {
            boolean unread = on.unread(k) > 0;
            Ui.fill(g, Ui.ACCENT, 0, y, sx, rowH, 0);
            double cx = Math.min(sx, 80) / 2;
            Ui.glyph(g, "comment", Color.WHITE, cx - 10, y + rowH / 2 - 16, 20);
            Ui.text(g, unread ? tr("Lu") : tr("Non lu"), cx, y + rowH / 2 + 18, Ui.font(600, 10.5f), Color.WHITE, Ui.Align.CENTER);
        }
        java.awt.geom.AffineTransform old = g.getTransform();
        g.translate(sx, 0);
        Ui.fill(g, pageBg(), 0, y, Ui.W, rowH, 0);
        if (ctx.hover(0, y, Ui.W, rowH) && swipeKey == null) Ui.fill(g, Ui.dark() ? new Color(0x1C1C1E) : new Color(0xF2F2F5), 0, y, Ui.W, rowH, 0);
        Online.Msg last = on.lastMessage(k);
        int unread = on.unread(k);
        if (unread > 0) Ui.circle(g, Ui.ACCENT, 10, y + rowH / 2, 5);
        drawConvAvatar(g, on, k, 44, y + rowH / 2, 23);
        if (!Online.isGroupKey(k) && on.isOnline(k)) { Ui.circle(g, pageBg(), 61, y + rowH / 2 + 17, 6.5); Ui.circle(g, Ui.GREEN, 61, y + rowH / 2 + 17, 5); }
        String when = last == null ? "" : listTime(last.ts());
        Font tf = Ui.font(400, 11.5f);
        float ww = Ui.width(g, when, tf);
        Ui.text(g, Ui.ellipsize(g, on.title(k), Ui.font(600, 14.5f), Ui.W - 78 - ww - 28), 76, y + 26, Ui.font(600, 14.5f), Ui.text());
        Ui.text(g, when, Ui.W - 26, y + 26, tf, Ui.text2(), Ui.Align.RIGHT);
        Ui.glyph(g, "chevron", Ui.alpha(Ui.text2(), 0.6), Ui.W - 22, y + 16, 12);
        List<String> typers = on.typers(k);
        if (!typers.isEmpty()) {
            drawDots(g, 80, y + 45, t, Ui.text2(), 3.2);
            Ui.text(g, Online.isGroupKey(k) ? tr("%s écrit…", on.displayName(typers.get(0))) : tr("écrit…"), 104, y + 49, Ui.font(400, 12.5f), Ui.text2());
        } else if (last != null) {
            String prefix = Online.isGroupKey(k) && !on.mine(last) ? on.displayName(last.src()) + " : " : "";
            boolean voice = VoiceNotes.is(last);
            String body = last.media() != 0 ? tr("Photo") : voice ? tr("Message audio") + " · " + VoiceNotes.clock(VoiceNotes.duration(last) / 1000.0) : last.body();
            Map<String, String> r = on.reactionsOf(last);
            List<String> lines = Ui.wrap(g, prefix + body, Ui.font(400, 12.5f), Ui.W - 76 - 20);
            Color c = unread > 0 ? Ui.text() : Ui.text2();
            Ui.text(g, lines.isEmpty() ? "" : lines.get(0), 76, y + 46, Ui.font(400, 12.5f), c);
            if (lines.size() > 1) Ui.text(g, Ui.ellipsize(g, lines.get(1), Ui.font(400, 12.5f), Ui.W - 96), 76, y + 62, Ui.font(400, 12.5f), c);
            if ((last.media() != 0 || voice) && lines.size() <= 1) Ui.glyph(g, voice ? "mic" : "image", c, 76 + Ui.width(g, lines.get(0), Ui.font(400, 12.5f)) + 4, y + 36, 13);
            if (!r.isEmpty() && lines.size() <= 1) reactionIcon(g, r.values().iterator().next(), 76 + 4 + Ui.width(g, lines.get(0), Ui.font(400, 12.5f)) + (last.media() != 0 || voice ? 18 : 0), y + 34, 14, Ui.text2());
        }
        Ui.fill(g, Ui.separator(), 76, y + rowH - 0.6, Ui.W - 76, 0.6, 0);
        if (swipeKey == null || !swipeKey.equals(k) || Math.abs(sx) < 1) {
            ctx.button(0, y, Ui.W, rowH, () -> {
                if (swipeKey != null) { closeSwipe(); return; }
                openThread(k, true);
            });
            ctx.longPress(0, y, Ui.W, rowH, () -> { swipeKey = k; swipeBase = 0; swipeFromX = 0; swipeTarget = -80; swipeT0 = now(); });
        } else {
            ctx.button(0, y, Ui.W, rowH, this::closeSwipe);
        }
        g.setTransform(old);
    }

    private double currentSwipe(double t) {
        if (swipeDragging) return swipeX;
        double e = Anim.spring(t - swipeT0, 2.2, 0.8);
        return Anim.lerp(swipeFromX, swipeTarget, e);
    }

    private void closeSwipe() {
        swipeFromX = currentSwipe(now());
        swipeTarget = 0;
        swipeT0 = now();
        if (Math.abs(swipeFromX) < 1) swipeKey = null;
    }

    private void deleteRow(String k) {
        deletingKey = k;
        deleteT0 = now();
        swipeKey = null;
        PhoneOS.playSound(SoundEvents.ITEM_PICKUP, 0.6f, 0.2f);
    }

    @Override
    public boolean dragStart(double x, double y, boolean horizontal) {
        if (viewMedia != 0) {
            if (horizontal) return false;
            viewDragY = 0;
            return true;
        }
        if (picker) { pickerDrag = !horizontal; pickerBase = pickerScroll.offset(); return true; }
        if (menuMsg != null) return true; // pas de défilement derrière un menu
        if (screen == Screen.LIST && horizontal && navT0 + NAV_DUR < now()) {
            for (Map.Entry<String, Double> e : rowY.entrySet()) {
                if (y >= e.getValue() && y < e.getValue() + 76) {
                    String k = e.getKey();
                    if (swipeKey != null && !swipeKey.equals(k)) { swipeFromX = currentSwipe(now()); swipeTarget = 0; }
                    swipeBase = k.equals(swipeKey) ? currentSwipe(now()) : 0;
                    swipeKey = k;
                    swipeX = swipeBase;
                    swipeDragging = true;
                    return true;
                }
            }
        }
        return false;
    }

    private boolean pickerDrag;
    private double pickerBase;

    @Override
    public void drag(double dx, double dy) {
        if (picker) { if (pickerDrag) pickerScroll.jumpTo(pickerBase - dy); return; }
        if (viewMedia != 0) { viewDragY = Math.max(-40, dy); return; }
        if (swipeDragging) {
            double v = swipeBase + dx;
            // Résistance au-delà des actions
            if (v > 90) v = 90 + (v - 90) * 0.3;
            swipeX = Math.max(-Ui.W, v);
        }
    }

    @Override
    public void dragEnd(double vx, double vy) {
        if (viewMedia != 0) {
            if (viewDragY > 90 || vy > 600) closeViewer();
            else { viewDragY = 0; }
            return;
        }
        if (!swipeDragging) return;
        swipeDragging = false;
        swipeFromX = swipeX;
        swipeT0 = now();
        String k = swipeKey;
        if (swipeX < -200 || swipeX < -60 && vx < -900) { deleteRow(k); return; }
        if (swipeX > 70 || swipeX > 30 && vx > 700) {
            Online on = Online.get();
            if (on.unread(k) > 0) on.markRead(k); else on.markUnread(k);
            PhoneOS.get().click();
            swipeTarget = 0;
            return;
        }
        swipeTarget = swipeX < -40 || vx < -400 ? -80 : 0;
    }

    private void drawConvAvatar(Graphics2D g, Online on, String key, double cx, double cy, double r) {
        if (!Online.isGroupKey(key)) { Ui.avatarOf(g, key, cx, cy, r); return; }
        BufferedImage gp = fr.zeffut.mcphone.client.net.Chat.GroupPhotos.get(key.substring(2));
        if (gp != null) {
            Shape oc = g.getClip();
            g.clip(new java.awt.geom.Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2));
            Ui.drawCover(g, gp, cx - r, cy - r, r * 2, r * 2, 0);
            g.setClip(oc);
            return;
        }
        List<String> o = on.others(key);
        if (o.isEmpty()) { Ui.circle(g, Ui.card2(), cx, cy, r); Ui.glyph(g, "people", Ui.text2(), cx - r * 0.55, cy - r * 0.55, r * 1.1); return; }
        if (o.size() == 1) { Ui.avatarOf(g, o.get(0), cx, cy, r); return; }
        // Deux têtes qui se chevauchent (comme les groupes iMessage)
        double sr = r * 0.66;
        Ui.avatarOf(g, o.get(1), cx + r * 0.32, cy - r * 0.3, sr);
        Ui.circle(g, pageBg(), cx - r * 0.3, cy + r * 0.3, sr + 1.6);
        Ui.avatarOf(g, o.get(0), cx - r * 0.3, cy + r * 0.3, sr);
        if (o.size() > 2) {
            Ui.circle(g, pageBg(), cx + r * 0.62, cy + r * 0.55, 7.5);
            Ui.circle(g, Ui.card2(), cx + r * 0.62, cy + r * 0.55, 6.5);
            Ui.text(g, "+" + (o.size() - 2), cx + r * 0.62, cy + r * 0.55 + 3, Ui.font(700, 7.5f), Ui.text2(), Ui.Align.CENTER);
        }
    }

    // ---- Conversation -------------------------------------------------------------------------------

    private void renderThread(Graphics2D g, Ctx ctx, String key, double off, boolean live) {
        Online on = Online.get();
        if (key == null || on.me == null) return;
        double t = ctx.time;
        boolean group = Online.isGroupKey(key);
        double top = 104;
        double inputH = attach != null ? 104 : 50;
        double bottom = Ui.H - inputH - 10;

        List<Online.Msg> msgs = on.thread(key);
        // Nouveaux messages : animation d'arrivée
        boolean added = false;
        for (Online.Msg m : msgs) {
            long id = keyId(m);
            if (known.add(id)) {
                // Envoi confirmé : même bulle, pas de nouvelle animation
                Long local = on.confirmed.get(m.canon());
                if (local != null && known.contains(-local)) continue;
                appear.put(id, t);
                added = true;
            }
        }
        if (added && live) {
            if (scroll.atEnd() || msgs.get(msgs.size() - 1).src().equals(on.me.number())) stickBottom = true;
            on.markRead(key);
        }
        List<String> typers = on.typers(key);
        boolean typing = !typers.isEmpty();
        if (typing != typingShown) { typingShown = typing; typingT0 = t; if (typing && scroll.atEnd()) stickBottom = true; }

        layout(g, on, key, msgs, group);
        double contentH = 12;
        if (!items.isEmpty()) { Item last = items.get(items.size() - 1); contentH = last.y + last.h + (last.receipt != null ? 18 : 0) + 8; }
        double typingH = typing || t - typingT0 < 0.25 ? 46 : 0;
        contentH += typingH;

        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, top, Ui.W, bottom - top + inputH + 10));
        double viewH = bottom - top;
        double shift = top - off;
        g.translate(0, shift);
        String firstVisible = null;
        for (Item it : items) {
            double sy = it.y + shift;
            if (sy > Ui.H || sy + it.h < top - 40) continue;
            drawItem(g, ctx, on, it, t, group, live);
        }
        // Indicateur « en train d'écrire »
        if (typingH > 0) {
            double ty = contentH - typingH + 4;
            double s = typing ? Anim.spring(t - typingT0, 2.6, 0.55) : 1 - Anim.easeOut((t - typingT0) / 0.25);
            double bx = group ? 40 : 12;
            if (group && typing) Ui.avatarOf(g, typers.get(0), 22, ty + 18, 11);
            java.awt.geom.AffineTransform o2 = g.getTransform();
            g.translate(bx, ty + 34);
            g.scale(Math.max(0.01, s), Math.max(0.01, s));
            g.translate(-bx, -(ty + 34));
            bubbleShape(g, grayBubble(), bx, ty, 54, 34, false, true);
            drawDots(g, bx + 17, ty + 17, t, Ui.dark() ? new Color(0x8E8E93) : new Color(0x8E8E93), 3.6);
            g.setTransform(o2);
        }
        g.translate(0, -shift);
        g.setClip(clip);

        if (live) {
            scroll.setMax(contentH, viewH);
            if (stickBottom) { scroll.jumpTo(scroll.max()); stickBottom = false; }
        }

        // Barre du haut (verre)
        Ui.fill(g, Ui.alpha(Ui.dark() ? new Color(0x161618) : new Color(0xF6F6F8), 0.94), 0, 0, Ui.W, top, 0);
        Ui.fill(g, Ui.separator(), 0, top - 0.6, Ui.W, 0.6, 0);
        Ui.glyph(g, "back", Ui.ACCENT, 6, 56, 20);
        int other = 0;
        for (String c : on.conversations()) if (!c.equals(key)) other += on.unread(c);
        if (other > 0) {
            String n = other > 99 ? "99+" : String.valueOf(other);
            double w = Math.max(20, Ui.width(g, n, Ui.font(600, 11)) + 12);
            Ui.fill(g, Ui.ACCENT, 26, 57, w, 18, 9);
            Ui.text(g, n, 26 + w / 2, 70, Ui.font(600, 11), Color.WHITE, Ui.Align.CENTER);
        }
        ctx.button(0, 44, 64, 46, this::back);
        drawConvAvatar(g, on, key, Ui.W / 2.0, 64, 19);
        String title = on.title(key);
        Font nf = Ui.font(400, 11.5f);
        String shown = Ui.ellipsize(g, title, nf, 150);
        float tw = Ui.width(g, shown, nf);
        Ui.text(g, shown, Ui.W / 2.0 - 4, 98, nf, Ui.text(), Ui.Align.CENTER);
        Ui.glyph(g, "chevron", Ui.text2(), Ui.W / 2.0 + tw / 2 - 2, 89.5, 9);
        ctx.button(Ui.W / 2.0 - 80, 40, 160, 64, () -> go(Screen.INFO, key, 1));
        if (!group) {
            if (on.isOnline(key)) { Ui.circle(g, Ui.alpha(pageBg(), 1), Ui.W / 2.0 + 14, 78, 5.5); Ui.circle(g, Ui.GREEN, Ui.W / 2.0 + 14, 78, 4.2); }
            Ui.glyph(g, "video", Ui.ACCENT, Ui.W - 40, 55, 24);
            ctx.button(Ui.W - 50, 44, 48, 44, () -> fr.zeffut.mcphone.client.net.Calls.get().call(key, true));
        }
        if (!group && !on.isContact(key)) {
            Ui.fill(g, Ui.alpha(Ui.dark() ? new Color(0x161618) : new Color(0xF6F6F8), 0.94), 0, top, Ui.W, 30, 0);
            Ui.fill(g, Ui.separator(), 0, top + 29.4, Ui.W, 0.6, 0);
            boolean friends = on.friendsSupported();
            Ui.text(g, friends ? tr("Ajouter en ami") : tr("Ajouter aux contacts"), Ui.W / 2.0, top + 19, Ui.font(600, 12), Ui.ACCENT, Ui.Align.CENTER);
            ctx.button(0, top, Ui.W, 30, () -> {
                if (friends && on.askFriend(key)) PhoneOS.get().toast(tr("Demande d'ami envoyée"));
                else PhoneOS.get().<ContactsApp>app("contacts").add(key);
            });
        }

        renderInputBar(g, ctx, t, live);
        if (picker || t - pickerCloseT0 < 0.3) renderPicker(g, ctx, t);
    }

    private void layout(Graphics2D g, Online on, String key, List<Online.Msg> msgs, boolean group) {
        items.clear();
        Font f = Ui.font(400, 14);
        double maxW = Ui.W * 0.70;
        // Sous le bandeau « Ajouter aux contacts / en ami » (30 points) quand il est affiché.
        double y = 12 + (!group && !on.isContact(key) ? 30 : 0);
        long prevTs = 0;
        String prevSrc = null;
        Online.Msg lastMine = null;
        for (Online.Msg m : msgs) if (on.mine(m)) lastMine = m;
        for (int i = 0; i < msgs.size(); i++) {
            Online.Msg m = msgs.get(i);
            boolean mine = on.mine(m);
            String label = null;
            if (m.ts() - prevTs > 15 * 60_000) {
                label = sepTime(m.ts());
                y += prevTs == 0 ? 8 : 14;
                items.add(new Item(null, 0, y, Ui.W, 16, null, false, false, false, false, label, null));
                y += 22;
                prevSrc = null;
            }
            Online.Msg next = i + 1 < msgs.size() ? msgs.get(i + 1) : null;
            boolean runStart = prevSrc == null || !prevSrc.equals(m.src()) || m.ts() - prevTs > 60_000;
            boolean runEnd = next == null || !next.src().equals(m.src()) || next.ts() - m.ts() > 60_000 || next.ts() - m.ts() > 15 * 60_000;
            if (runStart && prevSrc != null) y += 8;
            boolean showName = group && !mine && runStart;
            if (showName) y += 14;
            if (!on.reactionsOf(m).isEmpty()) y += 10;
            double w, h;
            List<String> lines = null;
            if (m.media() != 0) {
                BufferedImage img = Media.image(m.media());
                double aspect = img != null ? img.getHeight() / (double) img.getWidth() : 0.75;
                w = 168;
                h = Math.max(90, Math.min(230, w * aspect));
            } else if (VoiceNotes.is(m)) {
                w = Math.max(158, Math.min(Ui.W * 0.72, 150 + VoiceNotes.duration(m) / 1000.0 * 2.2));
                h = 42;
            } else {
                lines = Ui.wrap(g, m.body(), f, maxW - 24);
                double lw = 0;
                for (String l : lines) lw = Math.max(lw, Ui.width(g, l, f));
                w = Math.max(34, lw + 24);
                h = lines.size() * 18 + 15;
            }
            double x = mine ? Ui.W - 12 - w : (group ? 40 : 12);
            String receipt = null;
            boolean failed = mine && on.isFailed(m);
            if (m == lastMine || failed) receipt = on.statusText(key, m);
            // Envoi refusé (pas amis) : la bulle se décale pour laisser la place au « ! » rouge, comme iMessage.
            if (failed) x -= 24;
            items.add(new Item(m, x, y, w, h, lines, mine, runEnd && m.media() == 0, showName, group && !mine && runEnd, null, receipt));
            y += h + 2;
            if (receipt != null) y += 16;
            if (failed) y += 30;
            prevTs = m.ts();
            prevSrc = m.src();
        }
    }


    private void drawItem(Graphics2D g, Ctx ctx, Online on, Item it, double t, boolean group, boolean live) {
        if (it.msg == null) {
            // Séparateur d'heure : « Aujourd'hui 14:32 »
            int sp = it.label.lastIndexOf(' ');
            Font b = Ui.font(600, 10.5f), r = Ui.font(400, 10.5f);
            String day = sp > 0 ? it.label.substring(0, sp) : it.label, hour = sp > 0 ? it.label.substring(sp + 1) : "";
            float w1 = Ui.width(g, day, b), w2 = Ui.width(g, hour, r);
            double x0 = Ui.W / 2.0 - (w1 + w2 + 4) / 2;
            Ui.text(g, day, x0, it.y + 11, b, Ui.text2());
            Ui.text(g, hour, x0 + w1 + 4, it.y + 11, r, Ui.text2());
            return;
        }
        Online.Msg m = it.msg;
        boolean hidden = menuMsg != null && keyId(menuMsg) == keyId(m) && viewMedia == 0;
        java.awt.geom.AffineTransform old = g.getTransform();
        Double a0 = appear.get(keyId(m));
        if (a0 != null) {
            double e = it.mine ? Anim.spring(t - a0, 2.3, 0.7) : Anim.spring(t - a0, 2.2, 0.55);
            double ax = it.mine ? it.x + it.w : it.x, ay = it.y + it.h;
            if (it.mine) g.translate(0, (1 - e) * 46);
            g.translate(ax, ay);
            double s = it.mine ? 0.85 + 0.15 * e : 0.4 + 0.6 * e;
            g.scale(s, s);
            g.translate(-ax, -ay);
            if (t - a0 > 1.6) appear.remove(keyId(m));
        }
        if (it.showName) Ui.text(g, on.displayName(m.src()), it.x + 12, it.y - 4 - (on.reactionsOf(m).isEmpty() ? 0 : 10), Ui.font(400, 10), Ui.text2());
        if (it.showAvatar) Ui.avatarOf(g, m.src(), 22, it.y + it.h - 12, 12);
        if (!hidden) drawBubble(g, on, it, t);
        boolean failed = it.mine && on.isFailed(m);
        if (it.receipt != null) {
            Ui.text(g, it.receipt, Ui.W - 14, it.y + it.h + 13, Ui.font(600, 10), failed ? Ui.RED : Ui.text2(), Ui.Align.RIGHT);
        }
        if (failed) {
            // « ! » rouge à droite de la bulle, et l'action qui débloque la situation.
            double cx = Ui.W - 22, cy = it.y + it.h / 2;
            Ui.circle(g, Ui.RED, cx, cy, 9);
            Ui.text(g, "!", cx, cy + 4.5, Ui.font(800, 13), Color.WHITE, Ui.Align.CENTER);
            String peer = Online.isGroupKey(on.keyOf(m)) ? null : on.keyOf(m);
            boolean friend = peer == null || on.isFriendNumber(peer);
            boolean asked = peer != null && on.people.get(peer) != null && on.outgoingTo(on.people.get(peer).uuid());
            String label = friend ? tr("Réessayer") : asked ? tr("Demande envoyée") : tr("Ajouter en ami");
            Font bf = Ui.font(600, 11.5f);
            double bw = Ui.width(g, label, bf) + (friend || asked ? 24 : 40), by = it.y + it.h + 20;
            double bx = Ui.W - 14 - bw;
            Ui.fill(g, asked ? Ui.card2() : Ui.alpha(Ui.ACCENT, 0.14), bx, by, bw, 24, 12);
            if (!friend && !asked) Ui.glyph(g, "plus", Ui.ACCENT, bx + 9, by + 5, 14);
            Ui.text(g, label, bx + (friend || asked ? 12 : 28), by + 16, bf, asked ? Ui.text2() : Ui.ACCENT);
            if (live && !asked) ctx.button(bx, by - 4, bw, 32, () -> {
                if (friend) { on.retryFailed(m); PhoneOS.get().toast(tr("Nouvel essai")); }
                else { on.addFriend(peer); PhoneOS.get().toast(tr("Demande d'ami envoyée")); PhoneOS.playSound(SoundEvents.ITEM_PICKUP, 1.4f, 0.25f); }
            });
        }
        if (live) {
            ctx.longPress(it.x, it.y, it.w, it.h, () -> openMenu(m, it, g));
            if (m.media() != 0) ctx.button(it.x, it.y, it.w, it.h, () -> tapBubble(m, it, true));
            else if (VoiceNotes.is(m)) {
                ctx.button(it.x, it.y, it.w, it.h, () -> toggleVoice(m, -1));
                double wx = it.x + 42, ww = it.w - 42 - 46;
                ctx.button(wx, it.y, ww, it.h, () -> toggleVoice(m, Anim.clamp01((ctx.mouseX - wx) / ww)));
            }
            else ctx.button(it.x, it.y, it.w, it.h, () -> tapBubble(m, it, false));
        }
        g.setTransform(old);
    }

    private void drawBubble(Graphics2D g, Online on, Item it, double t) {
        Online.Msg m = it.msg;
        if (VoiceNotes.is(m)) {
            drawVoiceBubble(g, on, it, t);
        } else if (m.media() != 0) {
            BufferedImage img = Media.image(m.media());
            if (img != null) {
                Ui.drawCover(g, img, it.x, it.y, it.w, it.h, 17);
                Ui.stroke(g, Ui.alpha(Ui.separator(), 0.6), it.x, it.y, it.w, it.h, 17, 0.6f);
            } else {
                Ui.fill(g, grayBubble(), it.x, it.y, it.w, it.h, 17);
                if (Media.missing(m.media())) {
                    Ui.glyph(g, "image", Ui.text2(), it.x + it.w / 2 - 12, it.y + it.h / 2 - 20, 24);
                    Ui.text(g, tr("Photo expirée"), it.x + it.w / 2, it.y + it.h / 2 + 18, Ui.font(400, 11), Ui.text2(), Ui.Align.CENTER);
                } else if (Media.needsTap(m.media())) {
                    // Téléchargement manuel (Réglages > Stockage) : pastille de téléchargement façon iOS.
                    double cx = it.x + it.w / 2, cy = it.y + it.h / 2 - 8;
                    Ui.circle(g, Ui.alpha(Ui.text(), 0.12), cx, cy, 17);
                    Ui.line(g, Ui.ACCENT, cx, cy - 8, cx, cy + 6, 2.4f);
                    Ui.line(g, Ui.ACCENT, cx - 6, cy, cx, cy + 6, 2.4f);
                    Ui.line(g, Ui.ACCENT, cx + 6, cy, cx, cy + 6, 2.4f);
                    Ui.text(g, tr("Toucher pour télécharger"), cx, it.y + it.h / 2 + 26, Ui.font(400, 10.5f), Ui.text2(), Ui.Align.CENTER);
                } else {
                    double pin = fr.zeffut.mcphone.client.net.Chat.isP2p(m.media()) ? fr.zeffut.mcphone.client.net.Chat.get().incoming(m.media()) : -1;
                    if (pin >= 0) ring(g, it.x + it.w / 2, it.y + it.h / 2, pin, t, Ui.text2());
                    else spinner(g, it.x + it.w / 2, it.y + it.h / 2, t);
                }
            }
            if (on.isWaiting(m)) {
                Ui.fill(g, new Color(0, 0, 0, 70), it.x, it.y, it.w, it.h, 17);
                double pr = fr.zeffut.mcphone.client.net.Chat.get().progress(m.mid());
                if (pr >= 0) ring(g, it.x + it.w / 2, it.y + it.h / 2, pr, t, Color.WHITE);
                else if (m.pending()) spinner(g, it.x + it.w / 2, it.y + it.h / 2, t);
                else {
                    // En attente : l'ami n'est pas en ligne, la photo partira dès que vous vous croiserez.
                    double cx = it.x + it.w / 2, cy = it.y + it.h / 2;
                    Ui.circle(g, new Color(0, 0, 0, 110), cx, cy, 16);
                    Ui.glyph(g, "clock", Color.WHITE, cx - 9, cy - 9, 18);
                }
            }
        } else {
            Color bg = it.mine ? null : grayBubble();
            if (it.mine) {
                // Dégradé bleu léger, comme iMessage
                Paint old = g.getPaint();
                g.setPaint(new GradientPaint(0, (float) it.y, BLUE_TOP, 0, (float) (it.y + it.h), BLUE_BOTTOM));
                bubblePath(g, it.x, it.y, it.w, it.h, true, it.tail);
                g.setPaint(old);
            } else bubbleShape(g, bg, it.x, it.y, it.w, it.h, false, it.tail);
            double ty = it.y + 20.5;
            Font f = Ui.font(400, 14);
            for (String l : it.lines) { Ui.text(g, l, it.x + 12, ty, f, it.mine ? Color.WHITE : Ui.text()); ty += 18; }
            if (on.isFailed(m)) Ui.fill(g, Ui.alpha(pageBg(), 0.35), it.x, it.y, it.w, it.h, 17);
            else if (on.isWaiting(m)) Ui.fill(g, new Color(255, 255, 255, 60), it.x, it.y, it.w, it.h, 17);
        }
        drawReactions(g, on, it, t);
    }

    /** Remplit une bulle (avec sa queue) d'une couleur unie. */
    private static void bubbleShape(Graphics2D g, Color c, double x, double y, double w, double h, boolean right, boolean tail) {
        g.setColor(c);
        bubblePath(g, x, y, w, h, right, tail);
    }

    /** Remplit la forme d'une bulle avec la peinture courante. La queue part du coin bas (droite = mes messages). */
    private static void bubblePath(Graphics2D g, double x, double y, double w, double h, boolean right, boolean tail) {
        double r = Math.min(17, h / 2);
        Area a = new Area(new RoundRectangle2D.Double(x, y, w, h, r * 2, r * 2));
        if (tail) {
            Path2D p = new Path2D.Double();
            double b = y + h;
            if (right) {
                double e = x + w;
                p.moveTo(e - 12, b - 12);
                p.lineTo(e - 4, b - 14);
                p.curveTo(e - 3.5, b - 6, e, b - 1.5, e + 5, b - 0.2);
                p.curveTo(e - 1, b + 0.8, e - 7, b - 0.5, e - 11, b - 3);
                p.closePath();
            } else {
                p.moveTo(x + 12, b - 12);
                p.lineTo(x + 4, b - 14);
                p.curveTo(x + 3.5, b - 6, x, b - 1.5, x - 5, b - 0.2);
                p.curveTo(x + 1, b + 0.8, x + 7, b - 0.5, x + 11, b - 3);
                p.closePath();
            }
            a.add(new Area(p));
        }
        g.fill(a);
    }

    private void drawReactions(Graphics2D g, Online on, Item it, double t) {
        Map<String, String> r = on.reactionsOf(it.msg);
        if (r.isEmpty()) return;
        Double p0 = reactPop.get(it.msg.canon());
        double s = p0 == null ? 1 : Anim.spring(t - p0, 2.6, 0.45);
        List<Map.Entry<String, String>> list = new ArrayList<>(r.entrySet());
        int n = Math.min(3, list.size());
        // Badge en haut, du côté opposé à la queue (gauche pour mes messages, droite pour les autres)
        double cx = it.mine ? it.x + 4 : it.x + it.w - 4, cy = it.y - 3;
        for (int i = n - 1; i >= 0; i--) {
            Map.Entry<String, String> e = list.get(list.size() - 1 - i);
            boolean me = on.me != null && e.getKey().equals(on.me.number());
            double bx = cx + (it.mine ? -i * 9 : i * 9);
            java.awt.geom.AffineTransform o = g.getTransform();
            g.translate(bx, cy);
            g.scale(s, s);
            Color bg = me ? Ui.ACCENT : (Ui.dark() ? new Color(0x3A3A3C) : new Color(0xE2E2E6));
            Color fg = me ? Color.WHITE : (e.getValue().equals("heart") ? Ui.PINK : Ui.dark() ? Color.WHITE : new Color(0x5A5A5F));
            Ui.circle(g, pageBg(), 0, 0, 14.5);
            Ui.circle(g, bg, 0, 0, 13);
            double tx = it.mine ? -9 : 9;
            Ui.circle(g, pageBg(), tx, 11, 4.2);
            Ui.circle(g, bg, tx, 11, 3.2);
            Ui.circle(g, bg, tx * 1.45, 15.5, 1.6);
            reactionIcon(g, e.getValue(), -7.5, -7.5, 15, fg);
            g.setTransform(o);
        }
    }

    /** Pictogramme d'une réaction dans un carré (x, y, taille). */
    private static void reactionIcon(Graphics2D g, String e, double x, double y, double s, Color c) {
        switch (e) {
            case "heart" -> Ui.glyph(g, "heart", c, x, y, s);
            case "like" -> Ui.glyph(g, "thumbup", c, x, y, s);
            case "dislike" -> Ui.glyph(g, "thumbdown", c, x, y + s * 0.08, s);
            case "haha" -> {
                Font f = Ui.font(700, (float) (s * 0.42));
                Ui.text(g, tr("HA"), x + s / 2, y + s * 0.47, f, c, Ui.Align.CENTER);
                Ui.text(g, tr("HA"), x + s / 2, y + s * 0.92, f, c, Ui.Align.CENTER);
            }
            case "emph" -> Ui.text(g, "!!", x + s / 2, y + s * 0.85, Ui.font(700, (float) (s * 0.9)), c, Ui.Align.CENTER);
            case "question" -> Ui.text(g, "?", x + s / 2, y + s * 0.88, Ui.font(700, (float) (s * 0.95)), c, Ui.Align.CENTER);
            default -> Ui.circle(g, c, x + s / 2, y + s / 2, s / 3);
        }
    }

    private static void drawDots(Graphics2D g, double x, double cy, double t, Color c, double r) {
        for (int i = 0; i < 3; i++) {
            double ph = (t * 1.6 - i * 0.18) % 1.0;
            double k = ph < 0.4 ? Math.sin(ph / 0.4 * Math.PI) : 0;
            Ui.circle(g, Ui.alpha(c, 0.45 + 0.55 * k), x + i * r * 2.9, cy - k * 1.5, r * (1 + 0.15 * k));
        }
    }

    private static void spinner(Graphics2D g, double cx, double cy, double t) {
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4;
            int k = (int) ((t * 10) % 8);
            double alpha = 0.25 + 0.75 * (((i - k) % 8 + 8) % 8) / 7.0;
            Ui.line(g, Ui.alpha(new Color(0x8E8E93), alpha), cx + Math.cos(a) * 5, cy + Math.sin(a) * 5, cx + Math.cos(a) * 9, cy + Math.sin(a) * 9, 2f);
        }
    }

    /** Anneau de progression (envoi / réception d'une photo en direct). */
    private static void ring(Graphics2D g, double cx, double cy, double p, double t, Color c) {
        Ui.circle(g, new Color(0, 0, 0, 90), cx, cy, 17);
        Stroke os = g.getStroke();
        g.setStroke(new BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(Ui.alpha(c, 0.3));
        g.draw(new java.awt.geom.Ellipse2D.Double(cx - 11, cy - 11, 22, 22));
        g.setColor(c);
        g.draw(new java.awt.geom.Arc2D.Double(cx - 11, cy - 11, 22, 22, 90, -360 * Math.max(0.04, Math.min(1, p)), java.awt.geom.Arc2D.OPEN));
        g.setStroke(os);
    }

    private void tapBubble(Online.Msg m, Item it, boolean photo) {
        double t = now();
        // Double-tap : cœur
        if (lastTapId == keyId(m) && t - lastTapT < 0.35 && !m.pending()) {
            Online.get().react(m, "heart");
            reactPop.put(m.canon(), t);
            lastTapId = 0;
            return;
        }
        lastTapId = keyId(m);
        lastTapT = t;
        if (photo && Media.image(m.media()) != null) {
            viewMedia = m.media();
            viewMsg = m;
            viewFrom = new Rectangle2D.Double(it.x, it.y + 104 - scroll.offset(), it.w, it.h);
            viewT0 = t;
            viewDragY = 0;
            PhoneOS.get().focus = null;
        } else if (photo && Media.missing(m.media())) Media.retry(m.media());
        else if (photo && Media.needsTap(m.media())) Media.download(m.media());
    }

    // ---- Barre de saisie ----------------------------------------------------------------------------

    private void renderInputBar(Graphics2D g, Ctx ctx, double t, boolean live) {
        double h = attach != null ? 104 : 50;
        double y0 = Ui.H - h - 10;
        Ui.fill(g, Ui.alpha(pageBg(), 0.96), 0, y0, Ui.W, h + 10, 0);
        // Bouton « + »
        Ui.circle(g, Ui.dark() ? new Color(0x2C2C2E) : new Color(0xE9E9EB), 24, y0 + h - 24, 15);
        Ui.glyph(g, "plus", Ui.text2(), 15, y0 + h - 33, 18);
        ctx.button(6, y0 + h - 42, 38, 38, () -> { if (picker) closePicker(); else { pickGroupPhoto = false; openPicker(); } });
        // Champ arrondi
        double fx = 46, fw = Ui.W - fx - 10, fh = attach != null ? 88 : 34, fy = y0 + h - 7 - fh;
        Ui.fill(g, pageBg(), fx, fy, fw, fh, 17);
        Ui.stroke(g, Ui.dark() ? new Color(0x3A3A3C) : new Color(0xD1D1D6), fx, fy, fw, fh, 17, 1f);
        if (attach != null) {
            double e = Anim.spring(t - attachT0, 2.4, 0.6);
            double tw = 64 * e, th = 54 * e;
            Ui.drawCover(g, attach, fx + 8, fy + 8, tw, th, 10);
            Ui.circle(g, new Color(0, 0, 0, 150), fx + 8 + tw - 6, fy + 14, 8);
            Ui.glyph(g, "close", Color.WHITE, fx + 8 + tw - 11, fy + 9, 10);
            ctx.button(fx + tw - 10, fy + 2, 28, 26, () -> attach = null);
        }
        input.placeholder = screen == Screen.COMPOSE ? tr("Message") : "iMessage";
        input.draw(g, ctx, fx + 13, fy + fh - 25, fw - 50, 18, Ui.font(400, 14), Ui.text());
        boolean canSend = !input.text.isBlank() || attach != null;
        if (canSend != sendShown) { sendShown = canSend; sendButtonT0 = t; }
        double s = sendShown ? Anim.spring(t - sendButtonT0, 3, 0.5) : 1 - Anim.easeOut((t - sendButtonT0) / 0.15);
        double bx = fx + fw - 17, by = fy + fh - 17;
        if (s > 0.01) {
            Ui.circle(g, Ui.ACCENT, bx, by, 13 * s);
            Ui.glyph(g, "send", Color.WHITE, bx - 8 * s, by - 8 * s, 16 * s);
            ctx.button(bx - 18, by - 18, 36, 36, this::send);
        } else if (rec == null) {
            Ui.glyph(g, "mic", Ui.alpha(Ui.text2(), 0.8), bx - 9, by - 9, 18);
            if (screen == Screen.THREAD) ctx.press(bx - 20, by - 20, 40, 40, micPress);
        }
        if (rec != null || t - recEndT0 < 0.7) renderRecording(g, ctx, t, y0, h, bx, by);
    }

    // ---- Messages vocaux --------------------------------------------------------------------------

    /** Maintenir le micro : enregistre ; glisser à gauche annule, vers le haut verrouille ; lâcher envoie. */
    private final Ctx.Press micPress = new Ctx.Press() {
        @Override public void down(double x, double y) { startRecording(x, y); }

        @Override public void move(double x, double y) {
            if (rec == null || recLocked) return;
            recDX = Math.min(0, x - recDownX);
            recDY = Math.min(0, y - recDownY);
            if (recDX < -CANCEL_DX) cancelRecording(true);
            else if (recDY < -LOCK_DY) {
                recLocked = true;
                recLockT0 = now();
                recDX = recDY = 0;
                PhoneOS.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 1.6f, 0.25f);
            }
        }

        @Override public void up(double x, double y, boolean cancel) {
            if (rec == null || recLocked) return;
            if (cancel) cancelRecording(false); else finishRecording();
        }
    };

    private void startRecording(double x, double y) {
        if (thread == null || rec != null) return;
        if (!Chat.get().capable(thread)) {
            PhoneOS.get().toast(PhoneNet.online() ? tr("Messages vocaux : ton ami doit mettre à jour le mod") : tr("Hors ligne"));
            return;
        }
        VoiceNotes.player().stop();
        rec = VoiceNotes.record();
        if (rec == null) { PhoneOS.get().toast(tr("Micro occupé par l'appel")); return; }
        recKey = thread;
        recT0 = now();
        recDownX = x; recDownY = y;
        recDX = recDY = 0;
        recLocked = false;
        recEnd = 0;
        PhoneOS.get().focus = null;
        PhoneOS.playSound(SoundEvents.NOTE_BLOCK_BELL.value(), 1.5f, 0.22f);
    }

    private void finishRecording() {
        VoiceNotes.Recording r = rec;
        if (r == null) return;
        rec = null;
        recEndT0 = now();
        VoiceNotes.Clip clip = r.finish();
        if (clip == null) {
            recEnd = 2;
            PhoneOS.get().toast(tr("Maintiens le micro pour enregistrer"));
            return;
        }
        recEnd = 1;
        Chat.get().sendVoice(recKey, clip);
        stickBottom = true;
        PhoneOS.playSound(SoundEvents.PLAYER_ATTACK_SWEEP, 2.0f, 0.18f);
    }

    private void cancelRecording(boolean animate) {
        if (rec == null) return;
        rec.cancel();
        rec = null;
        recEnd = 2;
        recEndT0 = animate ? now() : -10;
        if (animate) PhoneOS.playSound(SoundEvents.ITEM_BREAK.value(), 1.4f, 0.18f);
    }

    private void tickRecording(double t) {
        if (rec == null) return;
        // Téléphone rangé, autre app ou autre conversation : on annule sans rien envoyer.
        if (!fr.zeffut.mcphone.client.PhoneState.isOpen() || PhoneOS.get().current() != this || screen != Screen.THREAD || !Objects.equals(thread, recKey)) {
            cancelRecording(false);
            return;
        }
        if (rec.full()) { finishRecording(); PhoneOS.get().toast(tr("2 minutes maximum")); return; }
        if (t - recT0 > 1.5 && rec.ms() == 0) {
            String err = rec.error();
            cancelRecording(false);
            PhoneOS.get().toast(err != null ? err : tr("Micro indisponible"));
        }
    }

    /** Barre de saisie pendant l'enregistrement : chrono, « glisser pour annuler », micro géant qui suit la voix. */
    private void renderRecording(Graphics2D g, Ctx ctx, double t, double y0, double h, double bx, double by) {
        boolean live = rec != null;
        double cy = y0 + h - 24;
        double fade = live ? Anim.clamp01((t - recT0) / 0.18) : 1 - Anim.clamp01((t - recEndT0) / 0.35);
        if (fade <= 0.01) return;
        Composite oc = g.getComposite();
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) fade));
        Ui.fill(g, pageBg(), 0, y0 - 2, Ui.W, h + 12, 0);
        double secs = live ? rec.ms() / 1000.0 : 0;
        float level = live ? rec.level() : 0;
        if (live && recLocked) {
            // Verrouillé : corbeille | pastille rouge avec forme d'onde en direct | envoyer
            Ui.glyph(g, "trash", Ui.RED, 14, cy - 10, 20);
            ctx.button(4, cy - 20, 40, 40, () -> cancelRecording(true));
            double px = 48, pw = Ui.W - 48 - 52;
            double ein = Anim.spring(t - recLockT0, 2.6, 0.7);
            Ui.fill(g, Ui.alpha(Ui.RED, 0.12), px, cy - 17, pw * ein, 34, 17);
            Ui.circle(g, Ui.alpha(Ui.RED, 0.55 + 0.45 * Math.abs(Math.sin(t * 3))), px + 16, cy, 4.5);
            Ui.text(g, VoiceNotes.clock(secs), px + 26, cy + 5, Ui.font(600, 13), Ui.RED);
            int n = 26;
            float[] lv = rec.recent(n);
            double wx = px + 70, ww = pw - 82;
            for (int i = 0; i < n; i++) {
                double bh = 3 + lv[i] * 20;
                double x = wx + i * ww / n;
                Ui.line(g, Ui.RED, x, cy - bh / 2, x, cy + bh / 2, 2.4f);
            }
            double sx = Ui.W - 26;
            Ui.circle(g, Ui.ACCENT, sx, cy, 15 * ein);
            Ui.glyph(g, "send", Color.WHITE, sx - 8, cy - 8, 16);
            ctx.button(sx - 22, cy - 22, 44, 44, this::finishRecording);
        } else {
            // Maintenu : point rouge qui pulse + chrono ; « ‹ Glisser pour annuler » qui suit le doigt.
            double cancelK = Anim.clamp01(-recDX / CANCEL_DX);
            if (live || recEnd == 1) {
                Ui.circle(g, Ui.alpha(Ui.RED, 0.45 + 0.55 * Math.abs(Math.sin(t * 3))), 22, cy, 5);
                Ui.text(g, VoiceNotes.clock(secs), 33, cy + 5, Ui.font(600, 14), Ui.text());
            }
            if (live) {
                Font hf = Ui.font(400, 12.5f);
                String hint = "‹  " + tr("Glisser pour annuler");
                double hx = Ui.W / 2.0 + 18 + recDX * 0.9 + Math.sin(t * 4) * 2.5 * (1 - cancelK);
                Ui.text(g, hint, hx, cy + 4.5, hf, Ui.alpha(Ui.text2(), 1 - cancelK * 0.8), Ui.Align.CENTER);
                // Pastille du cadenas au-dessus du micro : glisser vers le haut pour enregistrer sans tenir.
                double lockK = Anim.clamp01(-recDY / LOCK_DY);
                double lx = bx, ly = y0 - 46 - lockK * 18 + Math.sin(t * 3.2) * 2 * (1 - lockK);
                double appear = Anim.spring(t - recT0 - 0.1, 2.4, 0.6);
                Ui.fill(g, Ui.alpha(Color.BLACK, 0.12), lx - 16, ly - 30 + 1.5, 32, 60 * appear, 16);
                Ui.fill(g, Ui.dark() ? new Color(0x2C2C2E) : Color.WHITE, lx - 16, ly - 30, 32, 60 * appear, 16);
                if (appear > 0.6) {
                    Ui.glyph(g, "lock", lockK > 0.95 ? Ui.ACCENT : Ui.text2(), lx - 8, ly - 23, 16);
                    double ay = ly + 12 - ((t * 1.4) % 1.0) * 6;
                    Color ac = Ui.alpha(Ui.text2(), 0.8);
                    Ui.line(g, ac, lx - 4.5, ay + 3, lx, ay - 1.5, 1.8f);
                    Ui.line(g, ac, lx + 4.5, ay + 3, lx, ay - 1.5, 1.8f);
                }
                // Le micro grossit, suit le doigt et respire avec la voix.
                double grow = Anim.spring(t - recT0, 2.8, 0.55);
                double mx = Math.min(bx, Ui.W - 34) + recDX * 0.6, my = by - 4 + recDY * 0.6;
                double r = (22 + level * 10) * grow;
                Color mc = cancelK > 0.6 ? Ui.RED : Ui.ACCENT;
                Ui.circle(g, Ui.alpha(mc, 0.18), mx, my, r + 10 + level * 8);
                Ui.circle(g, mc, mx, my, r);
                Ui.glyph(g, "mic", Color.WHITE, mx - 11, my - 11, 22);
            }
            if (!live && recEnd == 2) {
                // Annulé : le micro tombe dans la corbeille, qui se referme.
                double k = Anim.clamp01((t - recEndT0) / 0.5);
                double shake = Math.sin(k * Math.PI * 6) * (1 - k) * 0.25;
                java.awt.geom.AffineTransform o = g.getTransform();
                g.translate(24, cy + 8);
                g.rotate(shake);
                Ui.glyph(g, "trash", Ui.RED, -10, -18, 20);
                g.setTransform(o);
                double drop = Anim.easeOut(Math.min(1, k * 1.6));
                if (k < 0.6) Ui.glyph(g, "mic", Ui.RED, 24 - 7, cy - 40 + drop * 36, 14 * (1 - k));
            }
        }
        g.setComposite(oc);
    }

    /** Lecture / pause d'un message vocal ; {@code at} (0..1) = aller à cet endroit, -1 = basculer. */
    private void toggleVoice(Online.Msg m, double at) {
        VoiceNotes.Player p = VoiceNotes.player();
        if (m.pending() || m.mid() == 0) return;
        if (!VoiceNotes.available(m.mid())) {
            PhoneOS.get().toast(Online.get().mine(m) ? tr("Message vocal introuvable") : tr("Réception du message vocal…"));
            return;
        }
        double dur = VoiceNotes.duration(m) / 1000.0;
        if (at < 0 && p.playing(m.mid())) {
            voicePausedAt.put(m.mid(), p.position(m.mid()));
            p.stop();
            return;
        }
        double from = at >= 0 ? at * dur : voicePausedAt.getOrDefault(m.mid(), 0.0);
        if (from > dur - 0.2) from = 0;
        voicePausedAt.remove(m.mid());
        p.onEnd(this::voiceEnded);
        p.play(m.mid(), from);
        Chat.get().markHeard(m);
    }

    /** Positions des messages mis en pause (reprise au même endroit). */
    private final Map<Long, Double> voicePausedAt = new HashMap<>();

    /** Fin d'un message vocal : on enchaîne le suivant de la même personne s'il n'a pas encore été écouté. */
    private void voiceEnded(long mid) {
        if (thread == null) return;
        List<Online.Msg> msgs = Online.get().thread(thread);
        for (int i = 0; i < msgs.size(); i++) {
            if (msgs.get(i).mid() != mid) continue;
            Online.Msg cur = msgs.get(i);
            for (int k = i + 1; k < msgs.size(); k++) {
                Online.Msg n = msgs.get(k);
                if (!VoiceNotes.is(n)) continue;
                if (n.src().equals(cur.src()) && Chat.get().unheard(n) && VoiceNotes.available(n.mid())) {
                    PhoneOS.playSound(SoundEvents.NOTE_BLOCK_BELL.value(), 2.0f, 0.12f);
                    toggleVoice(n, 0);
                }
                return;
            }
            return;
        }
    }

    private void drawVoiceBubble(Graphics2D g, Online on, Item it, double t) {
        Online.Msg m = it.msg;
        boolean mine = it.mine;
        if (mine) {
            Paint old = g.getPaint();
            g.setPaint(new GradientPaint(0, (float) it.y, BLUE_TOP, 0, (float) (it.y + it.h), BLUE_BOTTOM));
            bubblePath(g, it.x, it.y, it.w, it.h, true, it.tail);
            g.setPaint(old);
        } else bubbleShape(g, grayBubble(), it.x, it.y, it.w, it.h, false, it.tail);
        Color fg = mine ? Color.WHITE : Ui.text();
        Color strong = mine ? Color.WHITE : Ui.ACCENT;
        VoiceNotes.Player p = VoiceNotes.player();
        long mid = m.mid();
        boolean playing = p.playing(mid);
        boolean ready = mid != 0 && VoiceNotes.available(mid);
        double dur = Math.max(0.04, VoiceNotes.duration(m) / 1000.0);
        double pos = playing ? p.position(mid) : voicePausedAt.getOrDefault(mid, 0.0);
        double frac = Anim.clamp01(pos / dur);
        double cx = it.x + 22, cy = it.y + it.h / 2;
        // Bouton lecture / pause (ou progression de la réception).
        if (ready) {
            if (playing) Ui.glyph(g, "pause", strong, cx - 9, cy - 9, 18);
            else Ui.glyph(g, "play", strong, cx - 8, cy - 9, 18);
        } else {
            double pin = mid != 0 ? Chat.get().incoming(mid) : -1;
            if (pin >= 0) ring(g, cx, cy, pin, t, fg);
            else spinner(g, cx, cy, t);
        }
        // Forme d'onde : la partie écoutée en couleur pleine, le reste estompé ; elle « pousse » à l'arrivée.
        float[] src = VoiceNotes.wave(m);
        double wx = it.x + 42, ww = it.w - 42 - 46;
        // Barres bien séparées (une tous les ~3,6 points), comme iMessage : on rééchantillonne la forme d'onde.
        int n = Math.max(8, (int) (ww / 3.6));
        float[] wave = new float[n];
        for (int i = 0; i < n; i++) {
            int a = i * src.length / n, b = Math.max(a + 1, (i + 1) * src.length / n);
            float v = 0;
            for (int k = a; k < b && k < src.length; k++) v = Math.max(v, src[k]);
            wave[i] = v;
        }
        Double a0 = appear.get(keyId(m));
        double step = ww / n;
        float bw = 2f;
        for (int i = 0; i < n; i++) {
            double grow = a0 == null ? 1 : Anim.clamp01((t - a0) * 3.2 - i * 0.025);
            double x = wx + (i + 0.5) * step;
            double v = wave[i];
            double played = (i + 0.5) / n;
            boolean done = played <= frac;
            // Barre sous la tête de lecture : petit rebond.
            if (playing && Math.abs(played - frac) < 1.5 / n) v = Math.min(1, v + 0.25 + 0.15 * Math.sin(t * 18));
            double bh = Math.max(2.4, (3 + v * 19) * Anim.easeOut(grow));
            Color c = done && (playing || frac > 0) ? strong : Ui.alpha(fg, mine ? 0.55 : 0.35);
            if (!ready) c = Ui.alpha(fg, 0.25);
            Ui.line(g, c, x, cy - bh / 2, x, cy + bh / 2, bw);
        }
        // Durée (le temps restant pendant la lecture, comme iMessage).
        String time = VoiceNotes.clock(playing ? Math.max(0, dur - pos) : frac > 0 ? dur - pos : dur);
        Ui.text(g, time, it.x + it.w - 13, cy + 4.5, Ui.font(600, 11.5f), Ui.alpha(fg, mine ? 0.9 : 0.7), Ui.Align.RIGHT);
        // Pastille bleue : message vocal reçu pas encore écouté.
        if (!mine && Chat.get().unheard(m)) Ui.circle(g, Ui.ACCENT, it.x + it.w + 10, cy, 4.2);
        if (on.isFailed(m)) Ui.fill(g, Ui.alpha(pageBg(), 0.35), it.x, it.y, it.w, it.h, 17);
        else if (on.isWaiting(m)) {
            Ui.fill(g, new Color(255, 255, 255, 60), it.x, it.y, it.w, it.h, 17);
            double pr = Chat.get().progress(mid);
            if (pr >= 0) Ui.fill(g, Ui.alpha(Color.WHITE, 0.6), it.x + 14, it.y + it.h - 5, (it.w - 28) * pr, 2, 1);
        }
    }

    // ---- Choix de photo -----------------------------------------------------------------------------

    private void openPicker() {
        picker = true;
        pickerT0 = now();
        pickerScroll.reset();
        PhoneOS.get().focus = null;
        Photos.invalidate();
    }

    private void closePicker() {
        if (!picker) return;
        picker = false;
        pickerCloseT0 = now();
    }

    private void applyGroupPhoto(BufferedImage img) {
        pickGroupPhoto = false;
        if (img == null || thread == null) return;
        Online.get().setGroupPhoto(thread, img);
        PhoneOS.get().toast(tr("Photo du groupe modifiée"));
    }

    private void renderPicker(Graphics2D g, Ctx ctx, double t) {
        double e = picker ? Anim.spring(t - pickerT0, 2.2, 0.82) : 1 - Anim.easeOut((t - pickerCloseT0) / 0.3);
        double sh = 300;
        double y0 = Ui.H - sh * e;
        Ui.fill(g, new Color(0, 0, 0, (int) (60 * Anim.clamp01(e))), 0, 0, Ui.W, Ui.H, 0);
        if (picker) ctx.button(0, 0, Ui.W, y0, this::closePicker);
        Ui.fill(g, new Color(0, 0, 0, 30), 0, y0 - 2, Ui.W, sh + 20, 18);
        Ui.fill(g, Ui.dark() ? new Color(0x1C1C1E) : new Color(0xF2F2F7), 0, y0, Ui.W, sh + 20, 18);
        Ui.fill(g, Ui.alpha(Ui.text2(), 0.5), Ui.W / 2.0 - 18, y0 + 6, 36, 4.5, 2.25);
        // Appareil photo
        Ui.fill(g, Ui.card(), 12, y0 + 20, Ui.W / 2.0 - 18, 50, 12);
        Ui.glyph(g, "camera", Ui.ACCENT, 24, y0 + 33, 24);
        Ui.text(g, tr("Appareil photo"), 54, y0 + 50, Ui.font(600, 12.5f), Ui.text());
        ctx.button(12, y0 + 20, Ui.W / 2.0 - 18, 50, () -> {
            closePicker();
            CameraApp cam = PhoneOS.get().app("camera");
            if (pickGroupPhoto) cam.captureFor(img -> { PhoneOS.get().open(id); applyGroupPhoto(img); });
            else cam.captureFor(this::attachFromCamera);
            PhoneOS.get().open("camera");
        });
        Ui.fill(g, Ui.card(), Ui.W / 2.0 + 6, y0 + 20, Ui.W / 2.0 - 18, 50, 12);
        Ui.glyph(g, "image", Ui.ORANGE, Ui.W / 2.0 + 18, y0 + 33, 24);
        Ui.text(g, tr("Photos"), Ui.W / 2.0 + 48, y0 + 50, Ui.font(600, 12.5f), Ui.text());
        ctx.button(Ui.W / 2.0 + 6, y0 + 20, Ui.W / 2.0 - 18, 50, () -> { closePicker(); PhoneOS.get().open("gallery"); });
        // Photos récentes
        List<File> files = Photos.list(false);
        double gy = y0 + 82;
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, gy, Ui.W, Ui.H - gy));
        double s = (Ui.W - 24 - 8) / 3.0;
        pickerScroll.setMax(Math.ceil(Math.min(30, files.size()) / 3.0) * (s + 4) + 20, Ui.H - gy);
        if (files.isEmpty()) Ui.text(g, tr("Aucune photo pour l'instant"), Ui.W / 2.0, gy + 60, Ui.font(400, 13), Ui.text2(), Ui.Align.CENTER);
        for (int i = 0; i < Math.min(30, files.size()); i++) {
            double x = 12 + (i % 3) * (s + 4), yy = gy + (i / 3) * (s + 4) - pickerScroll.offset();
            if (yy > Ui.H) break;
            File f = files.get(i);
            BufferedImage th = Photos.thumb(f);
            // Petite cascade d'apparition
            double k = picker ? Anim.easeOut((t - pickerT0 - i * 0.02) / 0.3) : 1;
            if (th != null) Ui.drawCover(g, th, x, yy + (1 - k) * 20, s, s, 6);
            else Ui.fill(g, Ui.card2(), x, yy, s, s, 6);
            if (picker) ctx.button(x, yy, s, s, () -> {
                BufferedImage full = Photos.full(f);
                BufferedImage chosen = full != null ? full : Photos.thumb(f);
                closePicker();
                if (pickGroupPhoto) { applyGroupPhoto(chosen); return; }
                setAttach(chosen);
                input.focus();
            });
        }
        g.setClip(clip);
    }

    // ---- Menu de réactions (appui long) ------------------------------------------------------------

    private void openMenu(Online.Msg m, Item it, Graphics2D g) {
        if (m.pending()) return;
        menuMsg = m;
        // Rectangle en coordonnées écran (la conversation est décalée de 104 - défilement)
        menuRect = new Rectangle2D.Double(it.x, it.y + 104 - scroll.offset(), it.w, it.h);
        menuT0 = now();
        menuBackdrop = null;
        needBackdrop = true;
        PhoneOS.get().focus = null;
    }

    private BufferedImage menuBackdrop;
    private boolean needBackdrop;

    /** Fond flouté du menu : la conversation dessinée hors écran, réduite puis agrandie (flou peu coûteux). */
    private void makeBackdrop(Ctx ctx) {
        needBackdrop = false;
        BufferedImage full = new BufferedImage(Ui.W, Ui.H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = full.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        Online.Msg keep = menuMsg;
        menuMsg = null; // la bulle choisie apparaît aussi floutée derrière
        try { drawScreen(g2, ctx, screen, thread, scroll.offset(), 0, true); } finally { menuMsg = keep; g2.dispose(); }
        BufferedImage small = full;
        for (int k : new int[]{4, 10}) {
            BufferedImage n = new BufferedImage(Math.max(1, Ui.W / k), Math.max(1, Ui.H / k), BufferedImage.TYPE_INT_RGB);
            Graphics2D gs = n.createGraphics();
            gs.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            gs.drawImage(small, 0, 0, n.getWidth(), n.getHeight(), null);
            gs.dispose();
            small = n;
        }
        menuBackdrop = small;
    }

    private void closeMenu() {
        if (menuMsg == null) return;
        menuCloseT0 = now();
        lastMenu = menuMsg;
        menuMsg = null;
    }

    private Online.Msg lastMenu;

    private void renderMenu(Graphics2D g, Ctx ctx, double t) {
        boolean open = menuMsg != null;
        Online.Msg m = open ? menuMsg : lastMenu;
        if (m == null || menuRect == null) return;
        Online on = Online.get();
        double e = open ? Anim.easeOut((t - menuT0) / 0.22) : 1 - Anim.easeOut((t - menuCloseT0) / 0.22);
        // Fond flouté (verre dépoli)
        if (needBackdrop) makeBackdrop(ctx);
        if (menuBackdrop != null) {
            Composite oc = g.getComposite();
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) Anim.clamp01(e)));
            Object oi = g.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            Ui.drawImage(g, menuBackdrop, 0, 0, Ui.W, Ui.H);
            if (oi != null) g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, oi);
            g.setComposite(oc);
        }
        Ui.fill(g, Ui.dark() ? new Color(0, 0, 0, (int) (120 * e)) : new Color(246, 246, 250, (int) (150 * e)), 0, 0, Ui.W, Ui.H, 0);
        if (open) ctx.button(0, 0, Ui.W, Ui.H, this::closeMenu);
        boolean mine = on.mine(m);
        // La bulle remonte un peu si elle est trop bas / trop haut pour le menu.
        double bh = menuRect.getHeight();
        double targetY = Math.max(150, Math.min(Ui.H - bh - 120, menuRect.getY()));
        double lift = Anim.spring(t - menuT0, 2.4, 0.7);
        double by = open ? Anim.lerp(menuRect.getY(), targetY, lift) : Anim.lerp(menuRect.getY(), targetY, e);
        double pop = open ? 1 + 0.04 * Math.sin(Math.min(1, (t - menuT0) / 0.25) * Math.PI) : 1;
        Item it = new Item(m, menuRect.getX(), by, menuRect.getWidth(), bh,
                m.media() == 0 && !VoiceNotes.is(m) ? Ui.wrap(g, m.body(), Ui.font(400, 14), Ui.W * 0.70 - 24) : null, mine, m.media() == 0, false, false, null, null);
        java.awt.geom.AffineTransform o = g.getTransform();
        g.translate(it.x + it.w / 2, by + bh / 2);
        g.scale(pop, pop);
        g.translate(-(it.x + it.w / 2), -(by + bh / 2));
        drawBubble(g, on, it, t);
        g.setTransform(o);
        if (open) ctx.button(it.x, by, it.w, bh, () -> { });

        // Sélecteur de réactions au-dessus
        double pw = REACTIONS.length * 34 + 10, ph = 42;
        double px = mine ? Math.max(8, it.x + it.w - pw) : Math.min(Ui.W - pw - 8, it.x);
        double py = by - ph - 12;
        double se = open ? Anim.spring(t - menuT0 - 0.03, 2.6, 0.62) : e;
        java.awt.geom.AffineTransform o2 = g.getTransform();
        double ax = mine ? px + pw - 20 : px + 20, ay = py + ph;
        g.translate(ax, ay);
        g.scale(Math.max(0.01, se), Math.max(0.01, se));
        g.translate(-ax, -ay);
        Ui.fill(g, new Color(0, 0, 0, 25), px, py + 2, pw, ph, ph / 2);
        Ui.fill(g, Ui.dark() ? new Color(0x2C2C2E) : Color.WHITE, px, py, pw, ph, ph / 2);
        String cur = on.me == null ? null : on.reactionsOf(m).get(on.me.number());
        for (int i = 0; i < REACTIONS.length; i++) {
            String r = REACTIONS[i];
            double cx = px + 5 + 17 + i * 34, cy = py + ph / 2;
            double k = open ? Anim.spring(t - menuT0 - 0.05 - i * 0.035, 3, 0.5) : 1;
            if (r.equals(cur)) Ui.circle(g, Ui.ACCENT, cx, cy, 15 * k);
            java.awt.geom.AffineTransform o3 = g.getTransform();
            g.translate(cx, cy);
            g.scale(Math.max(0.01, k), Math.max(0.01, k));
            Color c = r.equals(cur) ? Color.WHITE : r.equals("heart") ? Ui.PINK : Ui.dark() ? new Color(0xC7C7CC) : new Color(0x8E8E93);
            reactionIcon(g, r, -9, -9, 18, c);
            g.setTransform(o3);
            if (open) ctx.button(cx - 17, py, 34, ph, () -> {
                on.react(m, r);
                reactPop.put(m.canon(), now());
                PhoneOS.playSound(SoundEvents.ITEM_PICKUP, 1.9f, 0.2f);
                closeMenu();
            });
        }
        g.setTransform(o2);

        // Actions sous la bulle
        double mw = 170, mh = m.media() != 0 ? 44 : 44;
        double mx = mine ? Math.max(8, it.x + it.w - mw) : Math.min(Ui.W - mw - 8, it.x);
        double my = by + bh + 10;
        double ae = open ? Anim.spring(t - menuT0 - 0.05, 2.4, 0.75) : e;
        java.awt.geom.AffineTransform o4 = g.getTransform();
        double ox = mine ? mx + mw : mx;
        g.translate(ox, my);
        g.scale(Math.max(0.01, ae), Math.max(0.01, ae));
        g.translate(-ox, -my);
        Ui.fill(g, new Color(0, 0, 0, 25), mx, my + 2, mw, mh, 12);
        Ui.fill(g, Ui.dark() ? new Color(0x2C2C2E) : Color.WHITE, mx, my, mw, mh, 12);
        if (m.media() != 0) {
            Ui.text(g, tr("Voir la photo"), mx + 14, my + 27, Ui.font(400, 14), Ui.text());
            Ui.glyph(g, "image", Ui.text(), mx + mw - 32, my + 12, 20);
            if (open) ctx.button(mx, my, mw, mh, () -> {
                closeMenu();
                viewMedia = m.media();
                viewMsg = m;
                viewFrom = new Rectangle2D.Double(it.x, by, it.w, bh);
                viewT0 = now();
            });
        } else if (VoiceNotes.is(m)) {
            boolean pl = VoiceNotes.player().playing(m.mid());
            Ui.text(g, pl ? tr("Pause") : tr("Écouter"), mx + 14, my + 27, Ui.font(400, 14), Ui.text());
            Ui.glyph(g, pl ? "pause" : "play", Ui.text(), mx + mw - 32, my + 12, 20);
            if (open) ctx.button(mx, my, mw, mh, () -> { closeMenu(); toggleVoice(m, -1); });
        } else {
            Ui.text(g, tr("Copier"), mx + 14, my + 27, Ui.font(400, 14), Ui.text());
            Ui.glyph(g, "copy", Ui.text(), mx + mw - 32, my + 12, 20);
            if (open) ctx.button(mx, my, mw, mh, () -> {
                net.minecraft.client.Minecraft.getInstance().keyboardHandler.setClipboard(m.body());
                PhoneOS.get().toast(tr("Copié"));
                closeMenu();
            });
        }
        g.setTransform(o4);
    }

    // ---- Visionneuse --------------------------------------------------------------------------------

    private void closeViewer() {
        viewCloseT0 = now();
        closingDrag = viewDragY;
        viewDragY = 0;
        closingMedia = viewMedia;
        viewMedia = 0;
    }

    private long closingMedia;
    private double closingDrag;

    private void renderViewer(Graphics2D g, Ctx ctx, double t) {
        BufferedImage img = Media.image(viewMedia);
        if (img == null || viewFrom == null) return;
        Online on = Online.get();
        double e = Anim.spring(t - viewT0, 1.9, 0.86);
        double drag = Math.max(0, viewDragY);
        double fade = Anim.clamp01(1 - drag / 300);
        Ui.fill(g, new Color(0, 0, 0, (int) (255 * Math.min(1, e) * fade)), 0, 0, Ui.W, Ui.H, 0);
        double s = Math.min(Ui.W / (double) img.getWidth(), (Ui.H - 160) / (double) img.getHeight());
        double w = img.getWidth() * s, h = img.getHeight() * s;
        double tx = (Ui.W - w) / 2, ty = (Ui.H - h) / 2;
        double k = 1 - drag / 900;
        double x = Anim.lerp(viewFrom.getX(), tx, e), y = Anim.lerp(viewFrom.getY(), ty, e) + drag;
        double ww = Anim.lerp(viewFrom.getWidth(), w, e) * k, hh = Anim.lerp(viewFrom.getHeight(), h, e) * k;
        Ui.drawCover(g, img, x + (Anim.lerp(viewFrom.getWidth(), w, e) - ww) / 2, y, ww, hh, Anim.lerp(17, 0, Anim.clamp01(e)));
        double ui = Anim.clamp01((t - viewT0 - 0.15) / 0.2) * fade;
        if (ui > 0 && viewMsg != null) {
            Ui.fill(g, new Color(20, 20, 22, (int) (200 * ui)), 0, 0, Ui.W, 92, 0);
            Ui.text(g, on.mine(viewMsg) ? tr("Moi") : on.displayName(viewMsg.src()), Ui.W / 2.0, 64, Ui.font(600, 13), Ui.alpha(Color.WHITE, ui), Ui.Align.CENTER);
            Ui.text(g, sepTime(viewMsg.ts()), Ui.W / 2.0, 80, Ui.font(400, 10.5f), Ui.alpha(new Color(0xAEAEB2), ui), Ui.Align.CENTER);
            Ui.text(g, tr("OK"), 18, 72, Ui.font(600, 14), Ui.alpha(Ui.ACCENT, ui));
            ctx.button(0, 44, 70, 44, this::closeViewer);
            Ui.fill(g, new Color(20, 20, 22, (int) (200 * ui)), 0, Ui.H - 70, Ui.W, 70, 0);
            Ui.glyph(g, "share", Ui.alpha(Ui.ACCENT, ui), 24, Ui.H - 56, 22);
            ctx.button(10, Ui.H - 66, 50, 46, () -> {
                BufferedImage im = Media.image(viewMedia);
                closeViewer();
                if (im != null) { newMessage(); setAttach(im); }
            });
            Ui.glyph(g, "heartline", Ui.alpha(Ui.ACCENT, ui), Ui.W / 2.0 - 11, Ui.H - 56, 22);
            ctx.button(Ui.W / 2.0 - 25, Ui.H - 66, 50, 46, () -> { if (viewMsg != null) { on.react(viewMsg, "heart"); reactPop.put(viewMsg.canon(), now()); PhoneOS.get().toast(tr("Adoré")); } });
            Ui.glyph(g, "image", Ui.alpha(Ui.ACCENT, ui), Ui.W - 46, Ui.H - 56, 22);
            ctx.button(Ui.W - 60, Ui.H - 66, 50, 46, () -> { closeViewer(); PhoneOS.get().open("gallery"); });
        }
        ctx.button(0, 92, Ui.W, Ui.H - 162, () -> { });
    }

    // ---- Nouveau message ----------------------------------------------------------------------------

    private void renderCompose(Graphics2D g, Ctx ctx, boolean live) {
        Online on = Online.get();
        Ui.fill(g, Ui.alpha(Ui.dark() ? new Color(0x161618) : new Color(0xF6F6F8), 0.96), 0, 0, Ui.W, 84, 0);
        Ui.text(g, tr("Nouveau message"), Ui.W / 2.0, 70, Ui.font(600, 15), Ui.text(), Ui.Align.CENTER);
        Ui.text(g, tr("Annuler"), Ui.W - 14, 70, Ui.font(400, 14), Ui.ACCENT, Ui.Align.RIGHT);
        ctx.button(Ui.W - 80, 46, 80, 38, this::back);
        double y = 84;
        // Champ « À : » avec pastilles des destinataires
        Font cf = Ui.font(400, 13.5f);
        double x = 42, rowY = y + 8;
        Ui.text(g, "À :", 14, rowY + 15, Ui.font(400, 14), Ui.text2());
        for (String n : new ArrayList<>(recipients)) {
            String name = on.displayName(n);
            double w = Ui.width(g, name, cf) + 16;
            if (x + w > Ui.W - 14) { x = 42; rowY += 28; }
            Ui.fill(g, Ui.alpha(Ui.ACCENT, 0.14), x, rowY, w, 22, 11);
            Ui.text(g, name, x + 8, rowY + 15.5, cf, Ui.ACCENT);
            ctx.button(x, rowY, w, 22, () -> recipients.remove(n));
            x += w + 5;
        }
        if (x + 60 > Ui.W - 14) { x = 42; rowY += 28; }
        to.draw(g, ctx, x + 2, rowY + 3, Ui.W - x - 50, 18, cf, Ui.text());
        Ui.glyph(g, "plus", Ui.ACCENT, Ui.W - 34, rowY + 1, 20);
        ctx.button(Ui.W - 44, rowY - 4, 40, 30, () -> { if (!to.text.isBlank()) addRecipientFromText(); else PhoneOS.get().<ContactsApp>app("contacts").focusSearch(); });
        y = rowY + 32;
        Ui.fill(g, Ui.separator(), 0, y - 0.6, Ui.W, 0.6, 0);
        if (recipients.size() > 1) {
            Ui.glyph(g, "people", Ui.text2(), 14, y + 8, 16);
            Ui.text(g, tr("Conversation de groupe (%d personnes)", recipients.size() + 1), 36, y + 21, Ui.font(400, 11.5f), Ui.text2());
            y += 30;
        }
        // Suggestions : contacts et conversations récentes
        String q = to.text.strip().toLowerCase();
        String qd = to.text.replaceAll("[^0-9]", "");
        // Amis seulement (règle de sécurité : on n'écrit qu'à ses amis réciproques).
        LinkedHashSet<String> nums = new LinkedHashSet<>();
        for (String k : on.conversations()) if (!Online.isGroupKey(k) && on.isFriendNumber(k)) nums.add(k);
        for (Online.Contact c : on.contacts) if (on.isFriendNumber(c.number())) nums.add(c.number());
        Shape clip = g.getClip();
        double bottom = Ui.H - (attach != null ? 114 : 60);
        g.clip(new Rectangle.Double(0, y, Ui.W, bottom - y));
        int shown = 0;
        for (String n : nums) {
            if (recipients.contains(n) || on.me != null && n.equals(on.me.number())) continue;
            String name = on.displayName(n);
            if (!q.isEmpty() && !name.toLowerCase().contains(q) && (qd.isEmpty() || !n.contains(qd))) continue;
            if (shown == 0) { Ui.text(g, q.isEmpty() ? tr("SUGGESTIONS") : tr("CONTACTS"), 14, y + 18, Ui.font(600, 10.5f), Ui.text2()); y += 24; }
            Ui.avatarOf(g, n, 32, y + 22, 17);
            Ui.text(g, name, 58, y + 19, Ui.font(600, 13.5f), Ui.text());
            Ui.text(g, Online.format(n), 58, y + 35, Ui.font(400, 11), Ui.text2());
            if (on.isOnline(n)) Ui.circle(g, Ui.GREEN, Ui.W - 24, y + 22, 4);
            ctx.button(0, y, Ui.W, 44, () -> addRecipient(n));
            y += 46;
            if (++shown >= 8) break;
        }
        if (shown == 0 && !qd.isEmpty()) {
            Ui.text(g, qd.length() == 10 ? tr("Entrée pour ajouter %s", Online.format(qd)) : tr("Tape un numéro à 10 chiffres"), 14, y + 22, Ui.font(400, 12.5f), Ui.text2());
        }
        g.setClip(clip);
        renderInputBar(g, ctx, ctx.time, live);
        if (picker || ctx.time - pickerCloseT0 < 0.3) renderPicker(g, ctx, ctx.time);
    }

    // ---- Détails de la conversation -----------------------------------------------------------------

    private void renderInfo(Graphics2D g, Ctx ctx, String key, double off, boolean live) {
        Online on = Online.get();
        if (key == null) return;
        boolean group = Online.isGroupKey(key);
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        Shape clip = g.getClip();
        g.translate(0, -off);
        double y = 50;
        drawConvAvatar(g, on, key, Ui.W / 2.0, y + 40, 38);
        if (group) {
            // Photo du groupe : toucher pour la changer (envoyée en direct à chaque membre).
            Ui.circle(g, Ui.bg(), Ui.W / 2.0 + 28, y + 68, 12);
            Ui.circle(g, Ui.ACCENT, Ui.W / 2.0 + 28, y + 68, 10.5);
            Ui.glyph(g, "camera", Color.WHITE, Ui.W / 2.0 + 21, y + 61, 14);
            ctx.button(Ui.W / 2.0 - 40, y, 80, 80, () -> { pickGroupPhoto = true; openPicker(); });
        }
        y += 92;
        Ui.text(g, Ui.ellipsize(g, on.title(key), Ui.font(600, 19), Ui.W - 40), Ui.W / 2.0, y + 14, Ui.font(600, 19), Ui.text(), Ui.Align.CENTER);
        y += 22;
        if (!group) { Ui.text(g, Online.format(key), Ui.W / 2.0, y + 12, Ui.font(400, 12), Ui.text2(), Ui.Align.CENTER); y += 18; }
        y += 10;
        // Boutons d'action
        String[][] acts = group ? new String[][]{{"people", N_("Membres")}} : new String[][]{{"call", N_("appeler")}, {"video", N_("FaceTime")}, {"user", N_("contact")}};
        double bw = group ? 90 : (Ui.W - 24 - 16) / 3.0;
        double bx = group ? (Ui.W - bw) / 2 : 12;
        for (String[] a : acts) {
            Ui.fill(g, Ui.card(), bx, y, bw, 54, 12);
            Ui.glyph(g, a[0], Ui.ACCENT, bx + bw / 2 - 11, y + 8, 22);
            Ui.text(g, tr(a[1]), bx + bw / 2, y + 44, Ui.font(400, 11), Ui.ACCENT, Ui.Align.CENTER);
            String act = a[1];
            ctx.button(bx, y, bw, 54, () -> {
                switch (act) {
                    case "appeler" -> fr.zeffut.mcphone.client.net.Calls.get().call(key, false);
                    case "FaceTime" -> fr.zeffut.mcphone.client.net.Calls.get().call(key, true);
                    case "contact" -> PhoneOS.get().<ContactsApp>app("contacts").add(key);
                    default -> { }
                }
            });
            bx += bw + 8;
        }
        y += 68;
        if (group) {
            Ui.text(g, tr("NOM DU GROUPE"), 24, y + 10, Ui.font(400, 10.5f), Ui.text2());
            y += 16;
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 40, 12);
            if (!groupName.focused() && groupName.text.isEmpty() && on.group(key) != null) groupName.set(on.group(key).name());
            groupName.draw(g, ctx, 26, y + 12, Ui.W - 110, 18, Ui.font(400, 14), Ui.text());
            if (groupName.focused()) pill(g, ctx, tr("OK"), Ui.W - 70, y + 7, 50, 26, Ui.ACCENT, Color.WHITE, () -> groupName.onSubmit.accept(groupName.text));
            y += 52;
            Ui.text(g, tr("%d PERSONNES", on.others(key).size() + 1), 24, y + 10, Ui.font(400, 10.5f), Ui.text2());
            y += 16;
            List<String> mem = new ArrayList<>(on.others(key));
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 44 * (mem.size() + 2), 12);
            // Ajouter des membres (amis seulement)
            Ui.circle(g, Ui.alpha(Ui.ACCENT, 0.14), 34, y + 22, 15);
            Ui.glyph(g, "plus", Ui.ACCENT, 25, y + 13, 18);
            Ui.text(g, tr("Ajouter des membres"), 58, y + 26, Ui.font(400, 13.5f), Ui.ACCENT);
            ctx.button(12, y, Ui.W - 24, 44, () -> { addSheet = true; sheetT0 = now(); memberSheet = null; });
            Ui.fill(g, Ui.separator(), 58, y + 43.5, Ui.W - 70, 0.6, 0);
            y += 44;
            for (String n : mem) {
                Ui.avatarOf(g, n, 34, y + 22, 15);
                Ui.text(g, on.displayName(n), 58, y + 26, Ui.font(400, 13.5f), Ui.text());
                if (on.isOnline(n)) Ui.circle(g, Ui.GREEN, Ui.W - 48, y + 22, 4);
                Ui.glyph(g, "chevron", Ui.alpha(Ui.text2(), 0.6), Ui.W - 34, y + 16, 12);
                ctx.button(12, y, Ui.W - 24, 44, () -> { memberSheet = n; sheetT0 = now(); addSheet = false; });
                Ui.fill(g, Ui.separator(), 58, y + 43.5, Ui.W - 70, 0.6, 0);
                y += 44;
            }
            Ui.avatar(g, on.me.name(), on.me.uuid(), 34, y + 22, 15);
            Ui.text(g, tr("Moi"), 58, y + 26, Ui.font(400, 13.5f), Ui.text());
            y += 56;
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 40, 12);
            Ui.text(g, tr("Quitter la conversation"), Ui.W / 2.0, y + 25, Ui.font(400, 14), Ui.RED, Ui.Align.CENTER);
            ctx.button(12, y, Ui.W - 24, 40, () -> { on.leaveGroup(key); go(Screen.LIST, null, -1); PhoneOS.get().toast(tr("Tu as quitté le groupe")); });
            y += 52;
        } else {
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 44, 12);
            Ui.text(g, tr("Accusés de lecture"), 26, y + 27, Ui.font(400, 13.5f), Ui.text());
            boolean on2 = PhoneData.get().settings.readReceipts;
            double sx = Ui.W - 68;
            Ui.fill(g, on2 ? Ui.GREEN : Ui.card2(), sx, y + 9, 44, 26, 13);
            Ui.circle(g, Color.WHITE, on2 ? sx + 31 : sx + 13, y + 22, 11);
            ctx.button(12, y, Ui.W - 24, 44, () -> { PhoneData.get().settings.readReceipts = !PhoneData.get().settings.readReceipts; PhoneData.save(); });
            y += 56;
        }
        // Photos partagées dans la conversation
        List<Long> media = new ArrayList<>();
        for (Online.Msg m : on.thread(key)) if (m.media() > 0) media.add(0, m.media());
        if (!media.isEmpty()) {
            Ui.text(g, tr("PHOTOS"), 24, y + 10, Ui.font(400, 10.5f), Ui.text2());
            y += 16;
            double s = (Ui.W - 24 - 8) / 3.0;
            for (int i = 0; i < Math.min(12, media.size()); i++) {
                double x = 12 + (i % 3) * (s + 4), yy = y + (i / 3) * (s + 4);
                BufferedImage im = Media.image(media.get(i));
                if (im != null) Ui.drawCover(g, im, x, yy, s, s, 8);
                else Ui.fill(g, Ui.card2(), x, yy, s, s, 8);
            }
            y += Math.ceil(Math.min(12, media.size()) / 3.0) * (s + 4) + 10;
        }
        g.translate(0, off);
        g.setClip(clip);
        if (live) scroll.setMax(y + 40, Ui.H);
        // Barre du haut
        Ui.fill(g, Ui.alpha(Ui.bg(), 0.94), 0, 0, Ui.W, 44 + 30, 0);
        Ui.glyph(g, "back", Ui.ACCENT, 6, 50, 18);
        Ui.text(g, tr("Retour"), 24, 64, Ui.font(400, 14), Ui.ACCENT);
        ctx.button(0, 40, 90, 34, this::back);
        Ui.text(g, tr("Infos"), Ui.W / 2.0, 64, Ui.font(600, 15), Ui.text(), Ui.Align.CENTER);
        if (live && group && (memberSheet != null || addSheet)) renderGroupSheet(g, ctx, on, key);
        if (live && (picker || ctx.time - pickerCloseT0 < 0.3)) renderPicker(g, ctx, ctx.time);
    }

    // Feuilles d'action du groupe (membre touché / ajout de membres)
    private String memberSheet;
    private boolean addSheet, pickGroupPhoto;
    private double sheetT0 = -10;

    private void renderGroupSheet(Graphics2D g, Ctx ctx, Online on, String key) {
        double e = Anim.spring(ctx.time - sheetT0, 2.3, 0.82);
        Ui.fill(g, new Color(0, 0, 0, (int) (90 * Anim.clamp01(e))), 0, 0, Ui.W, Ui.H, 0);
        ctx.button(0, 0, Ui.W, Ui.H, () -> { memberSheet = null; addSheet = false; });
        if (memberSheet != null) {
            String n = memberSheet;
            double h = 196, y0 = Ui.H - 12 - h * Anim.clamp01(e) - (1 - Anim.clamp01(e)) * 40;
            Ui.fill(g, Ui.dark() ? new Color(0x2C2C2E) : new Color(0xF9F9FB), 10, y0, Ui.W - 20, 132, 14);
            Ui.avatarOf(g, n, Ui.W / 2.0, y0 + 26, 16);
            Ui.text(g, on.displayName(n), Ui.W / 2.0, y0 + 58, Ui.font(600, 12), Ui.text2(), Ui.Align.CENTER);
            Ui.fill(g, Ui.separator(), 10, y0 + 70, Ui.W - 20, 0.6, 0);
            Ui.text(g, tr("Envoyer un message"), Ui.W / 2.0, y0 + 94, Ui.font(400, 15), Ui.ACCENT, Ui.Align.CENTER);
            ctx.button(10, y0 + 70, Ui.W - 20, 31, () -> { memberSheet = null; openThread(n, true); });
            Ui.fill(g, Ui.separator(), 10, y0 + 101, Ui.W - 20, 0.6, 0);
            Ui.text(g, tr("Retirer du groupe"), Ui.W / 2.0, y0 + 123, Ui.font(400, 15), Ui.RED, Ui.Align.CENTER);
            ctx.button(10, y0 + 101, Ui.W - 20, 31, () -> {
                memberSheet = null;
                on.removeFromGroup(key, n);
                PhoneOS.get().toast(tr("%s retiré", on.displayName(n)));
            });
            Ui.fill(g, Ui.dark() ? new Color(0x2C2C2E) : Color.WHITE, 10, y0 + 140, Ui.W - 20, 48, 14);
            Ui.text(g, tr("Annuler"), Ui.W / 2.0, y0 + 170, Ui.font(600, 15), Ui.ACCENT, Ui.Align.CENTER);
            ctx.button(10, y0 + 140, Ui.W - 20, 48, () -> memberSheet = null);
            return;
        }
        // Ajout : mes amis qui ne sont pas encore dans le groupe.
        List<String> cand = new ArrayList<>();
        List<String> in = on.others(key);
        for (Online.Contact c : on.contacts) if (on.isFriendNumber(c.number()) && !in.contains(c.number())) cand.add(c.number());
        double h = Math.min(380, 92 + Math.max(1, cand.size()) * 46), y0 = Ui.H - h * Anim.clamp01(e);
        Ui.fill(g, Ui.dark() ? new Color(0x1C1C1E) : new Color(0xF2F2F7), 0, y0, Ui.W, h + 30, 18);
        ctx.button(0, y0, Ui.W, h, () -> { });
        Ui.fill(g, Ui.alpha(Ui.text2(), 0.5), Ui.W / 2.0 - 18, y0 + 6, 36, 4.5, 2.25);
        Ui.text(g, tr("Ajouter des membres"), Ui.W / 2.0, y0 + 36, Ui.font(600, 15), Ui.text(), Ui.Align.CENTER);
        Ui.text(g, "OK", Ui.W - 18, y0 + 36, Ui.font(600, 14), Ui.ACCENT, Ui.Align.RIGHT);
        ctx.button(Ui.W - 60, y0 + 14, 60, 34, () -> addSheet = false);
        double y = y0 + 54;
        if (cand.isEmpty()) Ui.text(g, tr("Tous tes amis sont déjà dans le groupe"), Ui.W / 2.0, y + 30, Ui.font(400, 12.5f), Ui.text2(), Ui.Align.CENTER);
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, cand.size() * 46, 12);
        for (String n : cand) {
            if (y > Ui.H - 40) break;
            Ui.avatarOf(g, n, 36, y + 23, 16);
            Ui.text(g, on.displayName(n), 62, y + 27, Ui.font(400, 13.5f), Ui.text());
            Ui.circle(g, Ui.ACCENT, Ui.W - 36, y + 23, 11);
            Ui.glyph(g, "plus", Color.WHITE, Ui.W - 44, y + 15, 16);
            ctx.button(12, y, Ui.W - 24, 46, () -> {
                on.addToGroup(key, List.of(n));
                PhoneOS.get().toast(tr("%s ajouté", on.displayName(n)));
                PhoneOS.playSound(SoundEvents.ITEM_PICKUP, 1.6f, 0.25f);
            });
            y += 46;
        }
    }

    // ---- Dates --------------------------------------------------------------------------------------

    private static String dayName(long ts) { return new SimpleDateFormat("EEEE", fr.zeffut.mcphone.client.ui.I18n.locale()).format(new Date(ts)); }

    private static String listTime(long ts) {
        Calendar now = Calendar.getInstance(), c = Calendar.getInstance();
        c.setTimeInMillis(ts);
        long days = daysBetween(c, now);
        if (days == 0) return new SimpleDateFormat("HH:mm").format(new Date(ts));
        if (days == 1) return tr("Hier");
        if (days < 7) return dayName(ts);
        return new SimpleDateFormat(tr("dd/MM/yyyy"), fr.zeffut.mcphone.client.ui.I18n.locale()).format(new Date(ts));
    }

    /** « Aujourd'hui 14:32 », « Hier 09:10 », « lundi 18:05 », « 12 déc. 14:32 ». */
    private static String sepTime(long ts) {
        Calendar now = Calendar.getInstance(), c = Calendar.getInstance();
        c.setTimeInMillis(ts);
        long days = daysBetween(c, now);
        String h = new SimpleDateFormat("HH:mm").format(new Date(ts));
        if (days == 0) return tr("Aujourd'hui %s", h);
        if (days == 1) return tr("Hier %s", h);
        if (days < 7) return dayName(ts) + " " + h;
        return new SimpleDateFormat(tr("d MMM"), fr.zeffut.mcphone.client.ui.I18n.locale()).format(new Date(ts)).replace(" ", " ") + " " + h;
    }

    private static long daysBetween(Calendar a, Calendar b) {
        Calendar x = (Calendar) a.clone(), y = (Calendar) b.clone();
        for (Calendar k : new Calendar[]{x, y}) { k.set(Calendar.HOUR_OF_DAY, 0); k.set(Calendar.MINUTE, 0); k.set(Calendar.SECOND, 0); k.set(Calendar.MILLISECOND, 0); }
        return Math.round((y.getTimeInMillis() - x.getTimeInMillis()) / 86400000.0);
    }

    @Override
    public void onScroll(double dy) {
        if (viewMedia != 0) return;
        if (picker) { pickerScroll.jumpTo(pickerScroll.offset() + dy); return; }
        super.onScroll(dy);
    }
}
