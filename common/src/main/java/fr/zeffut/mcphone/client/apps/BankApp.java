package fr.zeffut.mcphone.client.apps;

import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.*;
import fr.zeffut.mcphone.client.ui.TextField;

import java.awt.*;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Map;

/** MineBanque : solde en émeraudes (ém), bonus quotidien, virements entre joueurs par numéro. */
public final class BankApp extends App {
    private boolean sending;
    private final TextField to = new TextField(false);
    private final TextField amount = new TextField(false);
    private final TextField memo = new TextField(false);

    public BankApp() {
        super("bank", "Banque");
        to.placeholder = "Numéro du destinataire";
        to.maxLength = 14;
        to.onSubmit = s -> amount.focus();
        amount.placeholder = "Montant";
        amount.maxLength = 7;
        amount.onSubmit = s -> memo.focus();
        memo.placeholder = "Motif (facultatif)";
        memo.maxLength = 60;
        memo.onSubmit = s -> pay();
    }

    public static String money(long v) {
        String s = String.format("%,d", v).replace(',', ' ').replace(' ', ' ');
        return s + " ém";
    }

    /** Ouvre le formulaire de virement vers ce numéro. */
    public void payTo(String number) {
        PhoneOS.get().open(id);
        sending = true;
        to.set(Online.format(number));
        amount.set("");
        memo.set("");
        amount.focus();
    }

    @Override
    public void onOpen() { sending = false; if (PhoneNet.online()) PhoneNet.send(Map.of("t", "bank")); }

    @Override
    public boolean back() {
        if (sending) { sending = false; PhoneOS.get().focus = null; return true; }
        return false;
    }

    private void pay() {
        String n = to.text.replaceAll("[^0-9]", "");
        long a;
        try { a = Long.parseLong(amount.text.replaceAll("[^0-9]", "")); } catch (Exception e) { a = 0; }
        if (n.length() != 10 || a <= 0) { Online.get().error("Numéro et montant requis"); return; }
        PhoneNet.send(Map.of("t", "pay", "to", n, "amount", a, "memo", memo.text.isBlank() ? "Virement" : memo.text.strip()));
        sending = false;
        PhoneOS.get().focus = null;
    }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, "MineBanque", null, null);
        if (!requireOnline(g, ctx, y)) { g.translate(0, scroll.offset()); g.setClip(clip); return; }
        Online on = Online.get();
        // Carte
        g.setPaint(new GradientPaint(12, (float) y, new Color(0x5E5CE6), Ui.W - 12, (float) y + 150, new Color(0x30D158)));
        g.fill(new java.awt.geom.RoundRectangle2D.Double(12, y, Ui.W - 24, 150, 36, 36));
        Ui.fill(g, new Color(255, 255, 255, 40), Ui.W - 120, y - 20, 140, 140, 70);
        Ui.text(g, "SOLDE", 28, y + 30, Ui.font(600, 11), new Color(255, 255, 255, 200));
        Ui.text(g, money(on.balance), 28, y + 70, Ui.font(700, 32), Color.WHITE);
        Ui.text(g, on.me.name(), 28, y + 128, Ui.font(600, 13), Color.WHITE);
        Ui.text(g, Online.format(on.me.number()), Ui.W - 28, y + 128, Ui.font(400, 12), new Color(255, 255, 255, 210), Ui.Align.RIGHT);
        y += 166;
        double w = (Ui.W - 34) / 2.0;
        pill(g, ctx, "Envoyer", 12, y, w, 38, Ui.ACCENT, Color.WHITE, () -> {
            sending = !sending;
            if (sending) { to.set(""); amount.set(""); memo.set(""); to.focus(); }
        });
        if (on.dailyReady) pill(g, ctx, "Bonus du jour", 22 + w, y, w, 38, Ui.GREEN, Color.WHITE, () -> PhoneNet.send(Map.of("t", "daily")));
        else pill(g, ctx, "Bonus demain", 22 + w, y, w, 38, Ui.card2(), Ui.text2(), null);
        y += 50;
        if (sending) {
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 132, 12);
            to.draw(g, ctx, 26, y + 13, Ui.W - 52, 20, Ui.font(400, 14), Ui.text());
            Ui.fill(g, Ui.separator(), 26, y + 41.5, Ui.W - 38, 0.7, 0);
            amount.draw(g, ctx, 26, y + 55, Ui.W - 52, 20, Ui.font(400, 14), Ui.text());
            Ui.fill(g, Ui.separator(), 26, y + 83.5, Ui.W - 38, 0.7, 0);
            memo.draw(g, ctx, 26, y + 97, Ui.W - 52, 20, Ui.font(400, 14), Ui.text());
            y += 140;
            String n = to.text.replaceAll("[^0-9]", "");
            String who = n.length() == 10 ? on.displayName(n) : "";
            pill(g, ctx, who.isEmpty() || who.equals(Online.format(n)) ? "Valider le virement" : "Envoyer à " + Ui.ellipsize(g, who, Ui.font(600, 14), 120),
                    12, y, Ui.W - 24, 38, Ui.ACCENT, Color.WHITE, this::pay);
            y += 50;
        }
        Ui.text(g, "OPÉRATIONS", 20, y + 12, Ui.font(400, 11), Ui.text2());
        y += 20;
        if (on.txs.isEmpty()) Ui.text(g, "Aucune opération.", 20, y + 20, Ui.font(400, 13), Ui.text2());
        else Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, on.txs.size() * 50, 12);
        SimpleDateFormat df = new SimpleDateFormat("dd/MM HH:mm");
        for (int i = 0; i < on.txs.size(); i++) {
            Online.Tx t = on.txs.get(i);
            double ry = y + i * 50;
            String other = t.incoming() ? (t.srcNumber().isEmpty() ? "MineBanque" : on.displayName(t.srcNumber())) : on.displayName(t.dstNumber());
            Ui.circle(g, t.incoming() ? new Color(0x30D158) : new Color(0x8E8E93), 34, ry + 25, 13);
            Ui.glyph(g, t.srcNumber().isEmpty() ? "star" : "money", Color.WHITE, 26, ry + 17, 16);
            Ui.text(g, Ui.ellipsize(g, other, Ui.font(600, 13), 130), 56, ry + 22, Ui.font(600, 13), Ui.text());
            Ui.text(g, Ui.ellipsize(g, t.memo() + " · " + df.format(new Date(t.ts())), Ui.font(400, 11), 140), 56, ry + 38, Ui.font(400, 11), Ui.text2());
            Ui.text(g, (t.incoming() ? "+" : "−") + money(t.amount()), Ui.W - 24, ry + 30, Ui.font(600, 13), t.incoming() ? new Color(0x30A14E) : Ui.text(), Ui.Align.RIGHT);
            if (i < on.txs.size() - 1) Ui.fill(g, Ui.separator(), 56, ry + 49.5, Ui.W - 68, 0.7, 0);
        }
        y += on.txs.size() * 50 + 30;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(y, Ui.H);
        errorToast(g);
    }
}
