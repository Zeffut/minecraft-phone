package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import com.google.gson.JsonObject;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.*;
import fr.zeffut.mcphone.client.ui.TextField;

import java.awt.*;
import java.awt.geom.Path2D;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;

/**
 * MineBanque : solde en émeraudes (ém), bonus quotidien, envoi d'argent aux amis en deux gestes
 * (choisir un ami, taper un montant). Le solde fait foi côté relais : le téléphone n'affiche que ce qu'il confirme.
 * Chaque virement porte une clé unique : renvoyé après une coupure, il n'est jamais débité deux fois.
 */
public final class BankApp extends App {
    private enum Step { HOME, PICK, AMOUNT }

    private Step step = Step.HOME;
    private final TextField to = new TextField(false);
    private final TextField amount = new TextField(false);
    private final TextField memo = new TextField(false);
    /** Destinataire choisi (numéro, nom affiché, uuid si connu). */
    private String toNumber = "", toName = "", toUuid = null;
    private boolean manual;
    /** Virement en cours : clé d'idempotence, montant et destinataire liés à cette clé. */
    private String opRef, opKey;
    private long opSentAt;
    /** Animation de réussite. */
    private long doneAt;
    private String doneText = "";
    private long shownSent;

    public BankApp() {
        super("bank", N_("Banque"));
        to.placeholder = N_("Numéro (06…)");
        to.maxLength = 14;
        to.onSubmit = s -> pickNumber();
        amount.placeholder = "0";
        amount.maxLength = 7;
        amount.onSubmit = s -> memo.focus();
        memo.placeholder = N_("Pour quoi ? (facultatif)");
        memo.maxLength = 60;
        memo.onSubmit = s -> pay();
    }

    public static String money(long v) {
        String s = String.format("%,d", v).replace(',', ' ').replace(' ', ' ');
        return s + " " + tr("ém");
    }

    /** Ouvre le virement vers ce numéro (depuis une fiche de contact). */
    public void payTo(String number) {
        PhoneOS.get().open(id);
        Online.Person p = Online.get().people.get(number);
        choose(number, Online.get().displayName(number), p == null ? null : p.uuid());
    }

    private void choose(String number, String name, String uuid) {
        toNumber = number;
        toName = name;
        toUuid = uuid;
        step = Step.AMOUNT;
        amount.set("");
        memo.set("");
        amount.focus();
        opRef = null;
        scroll.reset();
    }

    private void pickNumber() {
        String n = to.text.replaceAll("[^0-9]", "");
        if (n.length() != 10) { Online.get().error(tr("Numéro à 10 chiffres requis")); return; }
        Online.Person p = Online.get().people.get(n);
        choose(n, Online.get().displayName(n), p == null ? null : p.uuid());
    }

    @Override
    public void onOpen() {
        step = Step.HOME;
        doneAt = 0;
        if (PhoneNet.online()) PhoneNet.send(Map.of("t", "bank"));
    }

    @Override
    public boolean back() {
        PhoneOS.get().focus = null;
        switch (step) {
            case AMOUNT -> { step = Step.PICK; opRef = null; return true; }
            case PICK -> { if (manual) manual = false; else step = Step.HOME; return true; }
            default -> { return false; }
        }
    }

    private long amountValue() {
        try { return Long.parseLong(amount.text.replaceAll("[^0-9]", "")); } catch (Exception e) { return 0; }
    }

    private void pay() {
        long a = amountValue();
        if (toNumber.length() != 10 || a <= 0) { Online.get().error(tr("Choisis un montant")); return; }
        if (a > Online.get().balance) { Online.get().error(tr("Solde insuffisant")); return; }
        if (pending()) return;
        String memoText = memo.text.isBlank() ? N_("Virement") : memo.text.strip();
        // Même virement (même ami, même montant, même motif) = même clé : un nouvel essai après une coupure
        // ne peut pas débiter deux fois.
        String key = toNumber + "|" + a + "|" + memoText;
        if (opRef == null || !key.equals(opKey)) { opRef = "p" + UUID.randomUUID().toString().replace("-", ""); opKey = key; }
        Map<String, Object> msg = new HashMap<>();
        msg.put("t", "pay");
        msg.put("to", toNumber);
        if (toUuid != null && !toUuid.isEmpty()) msg.put("uuid", toUuid);
        msg.put("amount", a);
        msg.put("memo", memoText);
        msg.put("ref", opRef);
        if (!PhoneNet.send(msg)) { Online.get().error(tr("Pas de connexion au réseau")); return; }
        opSentAt = System.currentTimeMillis();
        PhoneOS.get().focus = null;
    }

    private boolean pending() { return opSentAt > 0 && System.currentTimeMillis() - opSentAt < 8000; }

    @Override
    public void tick() {
        Online on = Online.get();
        // Confirmation du relais pour notre virement : animation, retour à l'accueil.
        if (opRef != null && on.lastSent != null && on.lastSentAt != shownSent && opRef.equals(str(on.lastSent, "op"))) {
            shownSent = on.lastSentAt;
            JsonObject s = on.lastSent;
            doneText = tr("%s envoyés à %s", money(s.get("amount").getAsLong()), toName);
            doneAt = System.currentTimeMillis();
            opRef = null;
            opSentAt = 0;
            step = Step.HOME;
            PhoneOS.playSound(net.minecraft.sounds.SoundEvents.PLAYER_LEVELUP, 1.8f, 0.35f);
            PhoneOS.playSound(net.minecraft.sounds.SoundEvents.EXPERIENCE_ORB_PICKUP, 1.2f, 0.5f);
        }
        // Refus du relais : on peut corriger et réessayer (l'erreur s'affiche déjà).
        if (opSentAt > 0 && on.recentError() != null && on.lastErrorAt > opSentAt) opSentAt = 0;
        if (opSentAt > 0 && System.currentTimeMillis() - opSentAt >= 8000) {
            opSentAt = 0;
            on.error(tr("Pas de réponse du relais. Réessaie : tu ne seras pas débité deux fois."));
        }
    }

    private static String str(JsonObject o, String k) {
        return o != null && o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
    }

    // ---- Rendu ----------------------------------------------------------------------------------

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        switch (step) {
            case PICK -> renderPick(g, ctx);
            case AMOUNT -> renderAmount(g, ctx);
            default -> renderHome(g, ctx);
        }
        renderDone(g);
        errorToast(g);
    }

    private void renderHome(Graphics2D g, Ctx ctx) {
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, tr("MineBanque"), null, null);
        if (!requireOnline(g, ctx, y)) { g.translate(0, scroll.offset()); g.setClip(clip); return; }
        Online on = Online.get();
        // Carte
        g.setPaint(new GradientPaint(12, (float) y, new Color(0x5E5CE6), Ui.W - 12, (float) y + 150, new Color(0x30D158)));
        g.fill(new java.awt.geom.RoundRectangle2D.Double(12, y, Ui.W - 24, 150, 36, 36));
        Ui.fill(g, new Color(255, 255, 255, 40), Ui.W - 120, y - 20, 140, 140, 70);
        Ui.text(g, tr("SOLDE"), 28, y + 30, Ui.font(600, 11), new Color(255, 255, 255, 200));
        Ui.text(g, money(on.balance), 28, y + 70, Ui.font(700, 32), Color.WHITE);
        Ui.text(g, on.me.name(), 28, y + 128, Ui.font(600, 13), Color.WHITE);
        Ui.text(g, Online.format(on.me.number()), Ui.W - 28, y + 128, Ui.font(400, 12), new Color(255, 255, 255, 210), Ui.Align.RIGHT);
        y += 166;
        double w = (Ui.W - 34) / 2.0;
        pill(g, ctx, tr("Envoyer"), 12, y, w, 38, Ui.ACCENT, Color.WHITE, () -> { step = Step.PICK; manual = false; scroll.reset(); });
        if (on.dailyReady) pill(g, ctx, tr("Bonus du jour"), 22 + w, y, w, 38, Ui.GREEN, Color.WHITE, () -> PhoneNet.send(Map.of("t", "daily")));
        else pill(g, ctx, tr("Bonus demain"), 22 + w, y, w, 38, Ui.card2(), Ui.text2(), null);
        y += 50;

        // Amis : envoi en un geste
        List<Online.Person> friends = friends();
        if (!friends.isEmpty()) {
            Ui.text(g, tr("ENVOYER À UN AMI"), 20, y + 12, Ui.font(400, 11), Ui.text2());
            y += 20;
            int n = Math.min(4, friends.size());
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 80, 12);
            double cw = (Ui.W - 24) / 4.0;
            for (int i = 0; i < n; i++) {
                Online.Person p = friends.get(i);
                double cx = 12 + cw * i + cw / 2;
                String nm = on.displayName(p.number());
                Ui.avatar(g, nm, p.uuid(), cx, y + 32, 20);
                Ui.text(g, Ui.ellipsize(g, nm, Ui.font(400, 11), cw - 8), cx, y + 68, Ui.font(400, 11), Ui.text(), Ui.Align.CENTER);
                ctx.button(12 + cw * i, y, cw, 80, () -> choose(p.number(), nm, p.uuid()));
            }
            y += 92;
        }

        Ui.text(g, tr("OPÉRATIONS"), 20, y + 12, Ui.font(400, 11), Ui.text2());
        y += 20;
        if (on.txs.isEmpty()) Ui.text(g, tr("Aucune opération."), 20, y + 20, Ui.font(400, 13), Ui.text2());
        else Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, on.txs.size() * 50, 12);
        SimpleDateFormat df = new SimpleDateFormat(tr("dd/MM HH:mm"));
        for (int i = 0; i < on.txs.size(); i++) {
            Online.Tx t = on.txs.get(i);
            double ry = y + i * 50;
            String other = t.incoming() ? (t.srcNumber().isEmpty() ? tr("MineBanque") : on.displayName(t.srcNumber())) : on.displayName(t.dstNumber());
            Ui.circle(g, t.incoming() ? new Color(0x30D158) : new Color(0x8E8E93), 34, ry + 25, 13);
            Ui.glyph(g, t.srcNumber().isEmpty() ? "star" : "money", Color.WHITE, 26, ry + 17, 16);
            Ui.text(g, Ui.ellipsize(g, other, Ui.font(600, 13), 130), 56, ry + 22, Ui.font(600, 13), Ui.text());
            Ui.text(g, Ui.ellipsize(g, tr(t.memo()) + " · " + df.format(new Date(t.ts())), Ui.font(400, 11), 140), 56, ry + 38, Ui.font(400, 11), Ui.text2());
            Ui.text(g, (t.incoming() ? "+" : "−") + money(t.amount()), Ui.W - 24, ry + 30, Ui.font(600, 13), t.incoming() ? new Color(0x30A14E) : Ui.text(), Ui.Align.RIGHT);
            if (i < on.txs.size() - 1) Ui.fill(g, Ui.separator(), 56, ry + 49.5, Ui.W - 68, 0.7, 0);
        }
        y += on.txs.size() * 50 + 30;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(y, Ui.H);
    }

    /** Amis, favoris d'abord. */
    private static List<Online.Person> friends() {
        Online on = Online.get();
        List<Online.Person> list = new ArrayList<>();
        for (Online.Contact c : on.contacts) {
            Online.Person p = on.people.get(c.number());
            if (p != null) list.add(p);
        }
        List<String> fav = PhoneData.get().favorites;
        list.sort(Comparator.comparingInt(p -> fav.contains(p.number()) ? 0 : 1));
        return list;
    }

    private void renderPick(Graphics2D g, Ctx ctx) {
        Online on = Online.get();
        double y = navBar(g, ctx, tr("Envoyer à…"), tr("Banque"), this::back);
        if (!requireOnline(g, ctx, y)) return;
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, y, Ui.W, Ui.H - y));
        g.translate(0, -scroll.offset());
        // Autre numéro (seulement avec un ancien relais : sinon, l'argent ne va qu'aux amis)
        if (!on.socialSeen) {
        Ui.fill(g, Ui.card(), 12, y + 4, Ui.W - 24, 44, 12);
        if (manual) {
            to.draw(g, ctx, 26, y + 17, Ui.W - 110, 20, Ui.font(400, 15), Ui.text());
            pill(g, ctx, tr("OK"), Ui.W - 70, y + 12, 50, 28, Ui.ACCENT, Color.WHITE, this::pickNumber);
        } else {
            Ui.glyph(g, "edit", Ui.ACCENT, 24, y + 17, 18);
            Ui.text(g, tr("Autre numéro"), 50, y + 31, Ui.font(400, 14), Ui.ACCENT);
            ctx.button(12, y + 4, Ui.W - 24, 44, () -> { manual = true; to.set(""); to.focus(); });
        }
        y += 60;
        }
        List<Online.Person> friends = friends();
        Ui.text(g, tr("AMIS"), 20, y + 8, Ui.font(400, 11), Ui.text2());
        y += 16;
        if (friends.isEmpty()) {
            for (String l : Ui.wrap(g, tr("Tu ne peux envoyer des émeraudes qu'à tes amis. Ajoute-les dans Contacts."), Ui.font(400, 12), Ui.W - 40)) {
                Ui.text(g, l, 20, y + 16, Ui.font(400, 12), Ui.text2());
                y += 16;
            }
        } else {
            // Grille d'avatars, 4 par ligne
            double cw = (Ui.W - 24) / 4.0;
            int rows = (friends.size() + 3) / 4;
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, rows * 84, 12);
            for (int i = 0; i < friends.size(); i++) {
                Online.Person p = friends.get(i);
                double cx = 12 + cw * (i % 4) + cw / 2, cy = y + (i / 4) * 84;
                String nm = on.displayName(p.number());
                boolean hover = ctx.hover(cx - cw / 2, cy, cw, 84);
                Ui.avatar(g, nm, p.uuid(), cx, cy + 34, hover ? 23 : 21);
                if (p.online()) { Ui.circle(g, Ui.card(), cx + 16, cy + 49, 6); Ui.circle(g, Ui.GREEN, cx + 16, cy + 49, 4.5); }
                Ui.text(g, Ui.ellipsize(g, nm, Ui.font(400, 11), cw - 8), cx, cy + 72, Ui.font(400, 11), Ui.text(), Ui.Align.CENTER);
                ctx.button(cx - cw / 2, cy, cw, 84, () -> choose(p.number(), nm, p.uuid()));
            }
            y += rows * 84;
        }
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(y + 40, Ui.H);
    }

    private void renderAmount(Graphics2D g, Ctx ctx) {
        Online on = Online.get();
        double y = navBar(g, ctx, "", tr("Retour"), this::back);
        if (!requireOnline(g, ctx, y)) return;
        Ui.avatar(g, toName, toUuid, Ui.W / 2.0, y + 34, 30);
        Ui.text(g, Ui.ellipsize(g, toName, Ui.font(600, 16), Ui.W - 40), Ui.W / 2.0, y + 86, Ui.font(600, 16), Ui.text(), Ui.Align.CENTER);
        Ui.text(g, Online.format(toNumber), Ui.W / 2.0, y + 103, Ui.font(400, 11), Ui.text2(), Ui.Align.CENTER);
        y += 120;
        // Gros montant, façon Apple Cash
        long a = amountValue();
        boolean tooMuch = a > on.balance;
        String big = (a > 0 ? String.format("%,d", a).replace(',', ' ') : "0");
        Font bf = Ui.font(700, big.length() > 6 ? 40 : 50);
        Color bc = tooMuch ? Ui.RED : a > 0 ? Ui.text() : Ui.text2();
        float bw = Ui.width(g, big, bf);
        Ui.text(g, big, Ui.W / 2.0 - 14, y + 52, bf, bc, Ui.Align.CENTER);
        Ui.text(g, tr("ém"), Ui.W / 2.0 - 14 + bw / 2 + 6, y + 52, Ui.font(600, 18), Ui.text2());
        // Champ invisible qui reçoit la frappe (clic = focus)
        Composite c = g.getComposite();
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0f));
        amount.draw(g, ctx, 40, y, Ui.W - 80, 60, Ui.font(400, 14), Ui.text());
        g.setComposite(c);
        if (PhoneOS.get().focus == amount && (System.currentTimeMillis() / 500) % 2 == 0) {
            Ui.fill(g, Ui.ACCENT, Ui.W / 2.0 - 14 + bw / 2 + 2, y + 16, 2, 42, 1);
        }
        Ui.text(g, tooMuch ? tr("Solde insuffisant (%s)", money(on.balance)) : tr("Solde : %s", money(on.balance)),
                Ui.W / 2.0, y + 78, Ui.font(400, 11), tooMuch ? Ui.RED : Ui.text2(), Ui.Align.CENTER);
        y += 92;
        // Montants rapides
        long[] quick = {5, 10, 50, 100};
        double qw = (Ui.W - 24 - 18) / 4.0;
        for (int i = 0; i < quick.length; i++) {
            final long q = quick[i];
            boolean sel = a == q;
            pill(g, ctx, q + " " + tr("ém"), 12 + i * (qw + 6), y, qw, 30, sel ? Ui.ACCENT : Ui.card(), sel ? Color.WHITE : Ui.ACCENT,
                    () -> { amount.set(String.valueOf(q)); PhoneOS.get().focus = null; });
        }
        y += 42;
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 42, 12);
        memo.draw(g, ctx, 26, y + 13, Ui.W - 52, 20, Ui.font(400, 14), Ui.text());
        y += 54;
        boolean busy = pending();
        boolean ok = a > 0 && !tooMuch && !busy;
        String label = busy ? tr("Envoi…") : a > 0 ? tr("Envoyer %s", money(a)) : tr("Choisis un montant");
        pill(g, ctx, label, 12, y, Ui.W - 24, 44, ok ? Ui.GREEN : Ui.card2(), ok ? Color.WHITE : Ui.text2(), ok ? this::pay : null);
        if (busy) {
            double t = (System.currentTimeMillis() % 1000) / 1000.0 * Math.PI * 2;
            for (int i = 0; i < 8; i++) {
                double ang = t + i * Math.PI / 4;
                Ui.circle(g, Ui.alpha(Ui.text2(), 0.2 + 0.1 * i), 40 + Math.cos(ang) * 7, y + 22 + Math.sin(ang) * 7, 1.6);
            }
        }
        y += 56;
        for (String l : Ui.wrap(g, tr("L'argent part tout de suite. Le relais vérifie chaque virement : pas de double envoi, même en cas de coupure."), Ui.font(400, 11), Ui.W - 40)) {
            Ui.text(g, l, Ui.W / 2.0, y, Ui.font(400, 11), Ui.text2(), Ui.Align.CENTER);
            y += 14;
        }
    }

    /** Coche verte animée + pluie d'émeraudes après un virement réussi. */
    private void renderDone(Graphics2D g) {
        if (doneAt == 0) return;
        double t = (System.currentTimeMillis() - doneAt) / 1000.0;
        if (t > 2.2) { doneAt = 0; return; }
        double fade = t < 0.15 ? t / 0.15 : t > 1.8 ? Math.max(0, (2.2 - t) / 0.4) : 1;
        Ui.fill(g, Ui.alpha(Ui.bg(), 0.92 * fade), 0, 0, Ui.W, Ui.H, 0);
        Random r = new Random(doneAt);
        for (int i = 0; i < 26; i++) {
            double x = 20 + r.nextDouble() * (Ui.W - 40);
            double y0 = -20 - r.nextDouble() * 200, sp = 180 + r.nextDouble() * 160;
            double yy = y0 + sp * t + 60 * t * t;
            double s = 4 + r.nextDouble() * 4;
            Path2D gem = new Path2D.Double();
            gem.moveTo(x, yy - s); gem.lineTo(x + s * 0.8, yy); gem.lineTo(x, yy + s); gem.lineTo(x - s * 0.8, yy); gem.closePath();
            g.setColor(Ui.alpha(new Color(0x30D158), 0.85 * fade));
            g.fill(gem);
        }
        double k = Math.min(1, t / 0.35);
        double scale = 1 + 0.25 * Math.sin(k * Math.PI) * (1 - k) + (k < 1 ? -(1 - k) : 0);
        double cx = Ui.W / 2.0, cy = Ui.H / 2.0 - 40, rad = 46 * Math.max(0, scale);
        Ui.circle(g, Ui.alpha(Ui.GREEN, fade), cx, cy, rad);
        if (k > 0.4) {
            double p = Math.min(1, (k - 0.4) / 0.6 + (t > 0.35 ? 1 : 0));
            g.setStroke(new BasicStroke(7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(Ui.alpha(Color.WHITE, fade));
            Path2D chk = new Path2D.Double();
            chk.moveTo(cx - 20, cy + 1);
            chk.lineTo(cx - 6, cy + 15);
            if (p > 0.4) chk.lineTo(cx - 6 + 28 * Math.min(1, (p - 0.4) / 0.6), cy + 15 - 30 * Math.min(1, (p - 0.4) / 0.6));
            g.draw(chk);
        }
        Ui.text(g, tr("Envoyé !"), cx, cy + 82, Ui.font(700, 22), Ui.alpha(Ui.text(), fade), Ui.Align.CENTER);
        for (String l : Ui.wrap(g, doneText, Ui.font(400, 13), Ui.W - 50)) {
            Ui.text(g, l, cx, cy + 106, Ui.font(400, 13), Ui.alpha(Ui.text2(), fade), Ui.Align.CENTER);
            cy += 17;
        }
    }
}
