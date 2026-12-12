package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.trn;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.ui.*;

import java.awt.*;
import fr.zeffut.mcphone.client.ui.TextField;
import java.text.SimpleDateFormat;
import java.util.Comparator;
import java.util.Date;
import java.util.List;

/** Notes : liste + éditeur plein écran, sauvegardées localement. */
public final class NotesApp extends App {
    private PhoneData.Note editing;
    private final TextField field = new TextField(true);

    public NotesApp() {
        super("notes", N_("Notes"));
        field.placeholder = N_("Écris ta note…");
        field.maxLength = 5000;
        field.onChange = () -> {
            if (editing != null) { editing.text = field.text; editing.updated = System.currentTimeMillis(); PhoneData.save(); }
        };
    }

    @Override
    public void onOpen() { editing = null; }

    @Override
    public void onClose() { closeEditor(); }

    @Override
    public boolean back() {
        if (editing != null) { closeEditor(); return true; }
        return false;
    }

    private void closeEditor() {
        if (editing != null && editing.text.isBlank()) { PhoneData.get().notes.remove(editing); PhoneData.save(); }
        editing = null;
        PhoneOS.get().focus = null;
        scroll.reset();
    }

    public void newNote() {
        PhoneData.Note n = new PhoneData.Note();
        PhoneData.get().notes.add(0, n);
        edit(n);
    }

    @Override
    public java.util.List<Shortcut> shortcuts() {
        return java.util.List.of(new Shortcut(tr("Nouvelle note"), "edit", () -> { PhoneOS.get().open(id); newNote(); }));
    }

    private void edit(PhoneData.Note n) {
        editing = n;
        field.set(n.text);
        field.focus();
        scroll.reset();
    }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        if (editing != null) { renderEditor(g, ctx); return; }
        List<PhoneData.Note> notes = PhoneData.get().notes;
        notes.sort(Comparator.comparingLong((PhoneData.Note n) -> n.updated).reversed());

        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        double y = header(g, ctx, tr("Notes"), null, null);
        if (notes.isEmpty()) {
            empty(g, tr("Aucune note"), tr("Touche le crayon en bas pour écrire ta première note."), y + 120);
        } else {
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, notes.size() * 58, 12);
            SimpleDateFormat df = new SimpleDateFormat(tr("dd/MM HH:mm"));
            for (int i = 0; i < notes.size(); i++) {
                PhoneData.Note n = notes.get(i);
                double ry = y + i * 58;
                if (ctx.hover(12, ry, Ui.W - 24, 58)) Ui.fill(g, Ui.card2(), 12, ry, Ui.W - 24, 58, 12);
                Ui.text(g, Ui.ellipsize(g, n.title(), Ui.font(600, 14), 230), 26, ry + 24, Ui.font(600, 14), Ui.text());
                String body = n.text.strip();
                int nl = body.indexOf('\n');
                body = nl < 0 ? "" : body.substring(nl + 1).replace('\n', ' ').strip();
                String sub = df.format(new Date(n.updated)) + "  " + body;
                Ui.text(g, Ui.ellipsize(g, sub, Ui.font(400, 12), 230), 26, ry + 43, Ui.font(400, 12), Ui.text2());
                if (i < notes.size() - 1) Ui.fill(g, Ui.separator(), 26, ry + 57.5, Ui.W - 38, 0.7, 0);
                ctx.button(12, ry, Ui.W - 24, 58, () -> edit(n));
                ctx.longPress(12, ry, Ui.W - 24, 58, () -> { PhoneData.get().notes.remove(n); PhoneData.save(); PhoneOS.get().toast(tr("Note supprimée")); });
            }
        }
        double contentH = y + notes.size() * 58 + 80 + scroll.offset() * 0;
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(contentH, Ui.H);
        // Barre du bas
        Ui.fill(g, Ui.alpha(Ui.bg(), 0.94), 0, Ui.H - 56, Ui.W, 56, 0);
        Ui.text(g, trn(notes.size(), "%d note", "%d notes"), Ui.W / 2.0, Ui.H - 28, Ui.font(400, 11), Ui.text2(), Ui.Align.CENTER);
        Ui.glyph(g, "edit", Ui.ORANGE, Ui.W - 44, Ui.H - 46, 24);
        ctx.button(Ui.W - 56, Ui.H - 56, 56, 46, this::newNote);
    }

    private void renderEditor(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.card(), 0, 0, Ui.W, Ui.H, 0);
        double top = 44;
        Ui.glyph(g, "back", Ui.ORANGE, 6, top + 4, 18);
        Ui.text(g, tr("Notes"), 24, top + 18, Ui.font(400, 14), Ui.ORANGE);
        ctx.button(0, top - 4, 90, 32, this::closeEditor);
        Ui.glyph(g, "trash", Ui.ORANGE, Ui.W - 36, top + 3, 20);
        ctx.button(Ui.W - 46, top - 4, 46, 32, () -> { editing.text = ""; closeEditor(); });
        if (field.focused()) {
            Ui.text(g, tr("OK"), Ui.W - 56, top + 18, Ui.font(600, 14), Ui.ORANGE, Ui.Align.RIGHT);
            ctx.button(Ui.W - 90, top - 4, 40, 32, () -> PhoneOS.get().focus = null);
        }
        double y0 = top + 38;
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, y0, Ui.W, Ui.H - y0 - 14));
        g.translate(0, -scroll.offset());
        double h = field.draw(g, ctx, 18, y0 + 4, Ui.W - 36, Math.max(Ui.H - y0, 0) + scroll.offset(), Ui.font(400, 14), Ui.text());
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(h + 60, Ui.H - y0);
    }
}
