package fr.zeffut.mcphone.client.apps;

import fr.zeffut.mcphone.client.data.Photos;
import fr.zeffut.mcphone.client.net.Calls;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.*;
import fr.zeffut.mcphone.client.ui.TextField;
import net.minecraft.client.Minecraft;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Réseau social « Blocstagram » : fil public de tous les joueurs du mod, texte + photos, j'aime. */
public final class SocialApp extends App {
    private boolean composing;
    private final TextField text = new TextField(true);
    private File photo;
    private boolean publishing;

    public SocialApp() {
        super("social", "Social");
        text.placeholder = "Quoi de neuf ?";
        text.maxLength = 500;
    }

    @Override
    public void onOpen() {
        composing = false;
        if (PhoneNet.online()) PhoneNet.send(Map.of("t", "feed"));
    }

    @Override
    public boolean back() {
        if (composing) { composing = false; PhoneOS.get().focus = null; return true; }
        return false;
    }

    /** Ouvre l'éditeur avec une photo (depuis la Galerie). */
    public void share(File f) {
        PhoneOS.get().open(id);
        composing = true;
        photo = f;
        text.set("");
        text.focus();
    }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        if (composing) { renderCompose(g, ctx); errorToast(g); return; }
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, 40, Ui.W, Ui.H - 40));
        g.translate(0, -scroll.offset());
        Ui.text(g, "Blocstagram", 16, 74, Ui.font(700, 24), Ui.text());
        Ui.glyph(g, "plus", Ui.text(), Ui.W - 40, 56, 24);
        ctx.button(Ui.W - 52, 46, 48, 40, () -> { composing = true; photo = null; text.set(""); text.focus(); });
        double y = 92;
        if (!requireOnline(g, ctx, y)) { g.translate(0, scroll.offset()); g.setClip(clip); return; }
        Online on = Online.get();
        if (on.posts.isEmpty()) empty(g, "Aucune publication", "Partage ta première photo avec « + ».", y + 120);
        for (Online.Post p : on.posts) {
            double top = y;
            boolean visible = top - scroll.offset() < Ui.H && top - scroll.offset() > -600;
            Ui.avatar(g, p.name, on.uuidOf(p.number), 30, y + 20, 14);
            Ui.text(g, p.name, 52, y + 18, Ui.font(600, 13), Ui.text());
            Ui.text(g, ago(p.ts), 52, y + 32, Ui.font(400, 10), Ui.text2());
            if (on.me != null && p.number.equals(on.me.number())) {
                Ui.glyph(g, "trash", Ui.text2(), Ui.W - 34, y + 10, 18);
                ctx.button(Ui.W - 44, y, 40, 36, () -> PhoneNet.send(Map.of("t", "post_del", "id", p.id)));
            } else if (on.me != null) {
                Ui.glyph(g, "comment", Ui.text2(), Ui.W - 34, y + 10, 18);
                ctx.button(Ui.W - 44, y, 40, 36, () -> PhoneOS.get().<MessagesApp>app("messages").openWith(p.number));
            }
            y += 44;
            if (p.hasImage) {
                BufferedImage img = visible ? on.postImage(p) : on.postImages.get(p.id);
                double h = img != null ? Math.min(340, Ui.W * img.getHeight() / (double) img.getWidth()) : Ui.W * 0.75;
                if (img != null) Ui.drawCover(g, img, 0, y, Ui.W, h, 0);
                else Ui.fill(g, Ui.card2(), 0, y, Ui.W, h, 0);
                y += h;
            }
            // J'aime
            Ui.glyph(g, "heart", p.liked ? Ui.PINK : Ui.text2(), 14, y + 8, 22);
            ctx.button(4, y, 44, 38, () -> PhoneNet.send(Map.of("t", "like", "id", p.id)));
            Ui.text(g, p.likes + (p.likes > 1 ? " j'aime" : " j'aime"), 42, y + 24, Ui.font(600, 12), Ui.text());
            y += 36;
            if (!p.text.isEmpty()) {
                List<String> lines = Ui.wrap(g, p.text, Ui.font(400, 13), Ui.W - 32);
                for (String l : lines) { Ui.text(g, l, 16, y + 4, Ui.font(400, 13), Ui.text()); y += 17; }
                y += 4;
            }
            Ui.fill(g, Ui.separator(), 0, y + 8, Ui.W, 0.7, 0);
            y += 18;
        }
        g.translate(0, scroll.offset());
        g.setClip(clip);
        scroll.setMax(y + 30, Ui.H);
        errorToast(g);
    }

    private void renderCompose(Graphics2D g, Ctx ctx) {
        navBar(g, ctx, "Nouvelle publication", "Annuler", this::back);
        Ui.text(g, publishing ? "…" : "Publier", Ui.W - 14, 62, Ui.font(600, 14), Ui.ACCENT, Ui.Align.RIGHT);
        ctx.button(Ui.W - 70, 40, 70, 34, this::publish);
        double y = 92;
        if (photo != null) {
            BufferedImage t = Photos.thumb(photo);
            if (t != null) Ui.drawCover(g, t, 12, y, 90, 90, 8);
            Ui.glyph(g, "close", Color.WHITE, 80, y + 4, 18);
            ctx.button(76, y, 28, 28, () -> photo = null);
            text.draw(g, ctx, 112, y + 2, Ui.W - 124, 160, Ui.font(400, 14), Ui.text());
            y += 170;
        } else {
            text.draw(g, ctx, 16, y + 2, Ui.W - 32, 130, Ui.font(400, 14), Ui.text());
            y += 140;
        }
        Ui.text(g, "AJOUTER UNE PHOTO", 16, y, Ui.font(400, 11), Ui.text2());
        y += 10;
        List<File> photos = Photos.list(false);
        if (photos.isEmpty()) Ui.text(g, "Prends une photo avec l'app Caméra.", 16, y + 24, Ui.font(400, 12), Ui.text2());
        double s = (Ui.W - 24 - 12) / 4.0;
        for (int i = 0; i < Math.min(8, photos.size()); i++) {
            File f = photos.get(i);
            double x = 12 + (i % 4) * (s + 4), yy = y + (i / 4) * (s + 4);
            BufferedImage t = Photos.thumb(f);
            if (t != null) Ui.drawCover(g, t, x, yy, s, s, 6);
            else Ui.fill(g, Ui.card2(), x, yy, s, s, 6);
            if (f.equals(photo)) Ui.stroke(g, Ui.ACCENT, x, yy, s, s, 6, 3f);
            ctx.button(x, yy, s, s, () -> photo = f);
        }
    }

    private void publish() {
        if (publishing) return;
        String body = text.text.strip();
        File f = photo;
        if (body.isEmpty() && f == null) { Online.get().error("Écris un texte ou ajoute une photo"); return; }
        publishing = true;
        Thread t = new Thread(() -> {
            Map<String, Object> msg = new HashMap<>();
            msg.put("t", "post");
            msg.put("text", body);
            try {
                if (f != null) {
                    BufferedImage img = ImageIO.read(f);
                    if (img != null) {
                        String b64 = null;
                        for (int side : new int[]{720, 540, 400}) {
                            byte[] jpg = Calls.jpeg(Photos.scale(img, side), 0.72f);
                            b64 = Base64.getEncoder().encodeToString(jpg);
                            if (b64.length() < 190_000) break;
                        }
                        msg.put("image", b64);
                    }
                }
                PhoneNet.send(msg);
            } catch (Exception e) {
                Minecraft.getInstance().execute(() -> Online.get().error("Photo illisible"));
            }
            Minecraft.getInstance().execute(() -> { publishing = false; composing = false; PhoneOS.get().focus = null; scroll.reset(); });
        }, "mcphone-publication");
        t.setDaemon(true);
        t.start();
    }

    private static String ago(long ts) {
        long s = (System.currentTimeMillis() - ts) / 1000;
        if (s < 60) return "à l'instant";
        if (s < 3600) return "il y a " + s / 60 + " min";
        if (s < 86400) return "il y a " + s / 3600 + " h";
        return "il y a " + s / 86400 + " j";
    }
}
