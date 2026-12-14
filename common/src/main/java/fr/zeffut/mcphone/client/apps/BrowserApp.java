package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.data.PhoneData.WebLink;
import fr.zeffut.mcphone.client.ui.*;
import net.minecraft.client.Minecraft;

import java.awt.*;
import fr.zeffut.mcphone.client.ui.TextField;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Navigateur façon Safari : vraies pages web (Chromium), barre d'adresse en bas, favoris et historique. */
public final class BrowserApp extends WebApp {
    private static final double BAR = 96; // barre d'outils du bas (adresse + boutons)
    private static final String BLANK = "about:blank";
    private static final String SEARCH = "https://www.google.com/search?q=";

    private final TextField address = new TextField(false);
    private boolean startPage = true;
    private String lastUrl = "";

    public BrowserApp() {
        super("browser", N_("Navigateur"));
        address.placeholder = N_("Recherche ou adresse");
        address.maxLength = 2048;
        address.onSubmit = this::go;
    }

    @Override protected String startUrl() { return BLANK; }

    @Override public boolean lightStatusBar() { return Ui.dark(); }

    private static List<WebLink> defaults() {
        List<WebLink> l = new ArrayList<>();
        l.add(new WebLink("Google", "https://www.google.com/"));
        l.add(new WebLink("YouTube", "https://m.youtube.com/"));
        l.add(new WebLink("Wikipédia", "https://www.wikipedia.org/"));
        l.add(new WebLink("Minecraft Wiki", "https://minecraft.wiki/"));
        l.add(new WebLink("Modrinth", "https://modrinth.com/"));
        l.add(new WebLink("CurseForge", "https://www.curseforge.com/minecraft"));
        l.add(new WebLink("Reddit", "https://www.reddit.com/"));
        l.add(new WebLink("Twitch", "https://m.twitch.tv/"));
        return l;
    }

    private static List<WebLink> favorites() {
        PhoneData d = PhoneData.get();
        if (d.webFavorites == null) d.webFavorites = defaults();
        return d.webFavorites;
    }

    /** Adresse ou recherche tapée dans la barre. */
    private void go(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return;
        String url;
        if (t.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) url = t;
        else if (!t.contains(" ") && (t.matches("(?i)^[^/]+\\.[a-z]{2,}(:\\d+)?(/.*)?$") || t.startsWith("localhost"))) url = "https://" + t;
        else url = SEARCH + URLEncoder.encode(t, StandardCharsets.UTF_8);
        open(url);
    }

    /** Ouvre une adresse (depuis la page d'accueil, un favori, la barre). */
    public void open(String url) {
        PhoneOS.get().focus = null;
        startPage = false;
        if (view != null) view.load(url);
        else pending = url;
    }

    private String pending;

    @Override protected void onViewCreated() {
        if (pending != null) { view.load(pending); pending = null; }
    }

    @Override
    public void tick() {
        super.tick();
        if (view == null) return;
        String u = view.url();
        if (u != null && !u.isEmpty() && !u.equals(lastUrl) && !u.startsWith("about:") && !u.startsWith("data:")) {
            lastUrl = u;
            remember(u, view.title());
        } else if (u != null && u.equals(lastUrl)) {
            List<WebLink> h = PhoneData.get().webHistory;
            String title = view.title();
            if (!h.isEmpty() && u.equals(h.get(0).url) && title != null && !title.isEmpty() && !title.equals(h.get(0).title)) {
                h.get(0).title = title;
                PhoneData.save();
            }
        }
    }

    private void remember(String url, String title) {
        List<WebLink> h = PhoneData.get().webHistory;
        h.removeIf(l -> url.equals(l.url));
        h.add(0, new WebLink(title == null || title.isEmpty() ? host(url) : title, url));
        while (h.size() > 40) h.remove(h.size() - 1);
        PhoneData.save();
    }

    private boolean isFavorite(String url) {
        for (WebLink l : favorites()) if (l.url.equals(url)) return true;
        return false;
    }

    private void toggleFavorite() {
        if (view == null || startPage) return;
        String url = view.url();
        if (url == null || url.isEmpty() || url.startsWith("about:")) return;
        List<WebLink> f = favorites();
        if (f.removeIf(l -> l.url.equals(url))) PhoneOS.get().toast(tr("Retiré des favoris"));
        else {
            String t = view.title();
            f.add(new WebLink(t == null || t.isEmpty() ? host(url) : t, url));
            PhoneOS.get().toast(tr("Ajouté aux favoris"));
        }
        PhoneData.save();
    }

    private void share() {
        if (view == null || startPage) return;
        Minecraft.getInstance().keyboardHandler.setClipboard(view.url());
        PhoneOS.get().toast(tr("Lien copié"));
    }

    static String host(String url) {
        try {
            String h = URI.create(url).getHost();
            if (h == null) return url;
            return h.startsWith("www.") ? h.substring(4) : h.startsWith("m.") ? h.substring(2) : h;
        } catch (Exception e) {
            return url;
        }
    }

    @Override
    public boolean back() {
        if (PhoneOS.get().focus == address) { PhoneOS.get().focus = null; return true; }
        if (!startPage && super.back()) return true;
        if (!startPage) { startPage = true; return true; }
        return false;
    }

    // ---- Dessin ------------------------------------------------------------------------------------------

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        boolean fs = view != null && view.fullscreen() && !startPage;
        Color page = pageColor();
        Ui.fill(g, page, 0, 0, Ui.W, Ui.H, 0);
        if (fs) {
            Ui.fill(g, Color.BLACK, 0, 0, Ui.W, Ui.H, 0);
            drawPage(g, ctx, 0, 0, Ui.W, Ui.H);
            return;
        }
        double top = 44, bottom = Ui.H - BAR;
        if (!engineReady()) {
            drawPage(g, ctx, 0, top, Ui.W, Ui.H - top);
            return;
        }
        if (startPage || view == null) {
            ensureView(Ui.W, bottom - top);
            hidePage();
            drawStart(g, ctx, top, bottom);
        } else {
            drawPage(g, ctx, 0, top, Ui.W, bottom - top);
            String err = view.loadError();
            if (err != null && !view.loading()) drawError(g, ctx, err, top, bottom);
        }
        drawBar(g, ctx, bottom);
    }

    private void drawBar(Graphics2D g, Ctx ctx, double y) {
        boolean dark = Ui.dark();
        Color barBg = dark ? new Color(0x1C1C1E) : new Color(0xF7F7F9);
        Ui.fill(g, barBg, 0, y, Ui.W, Ui.H - y, 0);
        Ui.line(g, Ui.separator(), 0, y, Ui.W, y, 0.6f);
        // Barre d'adresse
        double px = 12, pw = Ui.W - 24, ph = 36, py = y + 8;
        Ui.fill(g, dark ? new Color(0x2C2C2E) : new Color(0xE3E3E8), px, py, pw, ph, 12);
        boolean editing = PhoneOS.get().focus == address;
        if (editing) {
            Ui.glyph(g, "search", Ui.text2(), px + 10, py + 11, 14);
            address.draw(g, ctx, px + 30, py + 10, pw - 64, 18, Ui.font(400, 14), Ui.text());
            if (!address.text.isEmpty()) {
                Ui.circle(g, Ui.alpha(Ui.text2(), 0.5), px + pw - 18, py + ph / 2, 8);
                Ui.glyph(g, "close", Ui.card(), px + pw - 23, py + ph / 2 - 5, 10);
                ctx.button(px + pw - 32, py, 32, ph, () -> address.set(""));
            }
        } else {
            String shown;
            boolean secure = false;
            if (startPage || view == null) shown = tr("Recherche ou adresse");
            else {
                String u = view.url();
                secure = u != null && u.startsWith("https://");
                shown = u == null || u.isEmpty() ? tr("Chargement…") : host(u);
            }
            Font f = Ui.font(startPage ? 400 : 500, 14);
            double tw = Math.min(pw - 80, Ui.width(g, shown, f));
            double tx = Ui.W / 2.0 - tw / 2 + (secure ? 8 : 0);
            if (secure) Ui.glyph(g, "lock", Ui.text2(), tx - 17, py + 11, 12);
            if (startPage || view == null) Ui.glyph(g, "search", Ui.text2(), tx - 20, py + 11, 14);
            Ui.text(g, Ui.ellipsize(g, shown, f, pw - 80), tx, py + 23, f, startPage ? Ui.text2() : Ui.text());
            ctx.button(px, py, pw - 36, ph, () -> {
                address.set(startPage || view == null ? "" : view.url());
                address.focus();
                address.cursor = 0;
                address.selected = !address.text.isEmpty();
            });
            if (view != null && !startPage) {
                boolean loading = view.loading();
                Ui.glyph(g, loading ? "close" : "reload", Ui.text(), px + pw - 26, py + 10, 16);
                ctx.button(px + pw - 36, py, 36, ph, loading ? view::stop : view::reload);
                if (loading) {
                    double p = view.loadProgress();
                    Ui.fill(g, Ui.ACCENT, px + 6, py + ph - 3, (pw - 12) * p, 2.5, 1.25);
                }
            }
        }
        // Boutons
        double by = y + 52, step = Ui.W / 5.0;
        boolean can = view != null && !startPage;
        boolean back = can, fwd = can && view.canGoForward();
        tool(g, ctx, "back", 0, by, step, back, this::back);
        tool(g, ctx, "forward", 1, by, step, fwd, () -> view.forward());
        tool(g, ctx, "share", 2, by, step, can, this::share);
        boolean fav = can && isFavorite(view.url());
        tool(g, ctx, fav ? "starfill" : "star", 3, by, step, can, this::toggleFavorite);
        tool(g, ctx, "book", 4, by, step, true, () -> { PhoneOS.get().focus = null; startPage = !startPage || view == null; });
    }

    private void tool(Graphics2D g, Ctx ctx, String glyph, int i, double y, double step, boolean enabled, Runnable action) {
        double cx = step * i + step / 2;
        Color c = enabled ? Ui.ACCENT : Ui.alpha(Ui.text2(), 0.45);
        Ui.glyph(g, glyph.equals("starfill") ? "star" : glyph.equals("star") ? "starline" : glyph, c, cx - 10, y + 2, 20);
        if (enabled) ctx.button(cx - step / 2, y - 6, step, 34, action);
    }

    private void drawError(Graphics2D g, Ctx ctx, String err, double top, double bottom) {
        Ui.fill(g, Ui.bg(), 0, top, Ui.W, bottom - top, 0);
        double y = top + (bottom - top) * 0.32;
        Ui.text(g, tr("Impossible d'ouvrir la page"), Ui.W / 2.0, y, Ui.font(700, 18), Ui.text(), Ui.Align.CENTER);
        y += 24;
        for (String l : Ui.wrap(g, tr("Vérifie l'adresse ou ta connexion à Internet.") + " (" + err + ")", Ui.font(400, 13), 230)) {
            Ui.text(g, l, Ui.W / 2.0, y, Ui.font(400, 13), Ui.text2(), Ui.Align.CENTER);
            y += 17;
        }
        pill(g, ctx, tr("Réessayer"), Ui.W / 2.0 - 60, y + 14, 120, 34, Ui.ACCENT, Color.WHITE, view::reload);
    }

    /** Page d'accueil : favoris et sites récents. */
    private void drawStart(Graphics2D g, Ctx ctx, double top, double bottom) {
        Ui.fill(g, Ui.bg(), 0, top, Ui.W, bottom - top, 0);
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(0, top, Ui.W, bottom - top));
        double off = scroll.offset();
        g.translate(0, -off);
        double y = top + 10;
        Ui.text(g, tr("Favoris"), 16, y + 22, Ui.font(700, 22), Ui.text());
        y += 40;
        List<WebLink> favs = favorites();
        int cols = 4;
        double cell = (Ui.W - 16) / (double) cols;
        for (int i = 0; i < favs.size(); i++) {
            WebLink l = favs.get(i);
            double cx = 8 + cell * (i % cols) + cell / 2, cy = y + (i / cols) * 86;
            tile(g, l, cx - 26, cy, 52);
            Font f = Ui.font(400, 11);
            Ui.text(g, Ui.ellipsize(g, l.title, f, cell - 6), cx, cy + 68, f, Ui.text(), Ui.Align.CENTER);
            ctx.button(cx - cell / 2, cy - 4, cell, 84, () -> open(l.url));
            ctx.longPress(cx - cell / 2, cy - 4, cell, 84, () -> {
                favorites().remove(l);
                PhoneData.save();
                PhoneOS.get().toast(tr("Retiré des favoris"));
            });
        }
        y += Math.max(1, (favs.size() + cols - 1) / cols) * 86 + 10;
        List<WebLink> hist = PhoneData.get().webHistory;
        if (!hist.isEmpty()) {
            Ui.text(g, tr("Récents"), 16, y + 22, Ui.font(700, 22), Ui.text());
            Ui.text(g, tr("Effacer"), Ui.W - 16, y + 22, Ui.font(400, 14), Ui.ACCENT, Ui.Align.RIGHT);
            ctx.button(Ui.W - 80, y, 80, 30, () -> { PhoneData.get().webHistory.clear(); PhoneData.save(); });
            y += 36;
            int n = Math.min(12, hist.size());
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, n * 50, 12);
            for (int i = 0; i < n; i++) {
                WebLink l = hist.get(i);
                double ry = y + i * 50;
                tile(g, l, 22, ry + 9, 32);
                Font f1 = Ui.font(500, 14), f2 = Ui.font(400, 12);
                Ui.text(g, Ui.ellipsize(g, l.title, f1, Ui.W - 100), 64, ry + 22, f1, Ui.text());
                Ui.text(g, Ui.ellipsize(g, host(l.url), f2, Ui.W - 100), 64, ry + 39, f2, Ui.text2());
                if (i < n - 1) Ui.line(g, Ui.separator(), 64, ry + 50, Ui.W - 12, ry + 50, 0.5f);
                ctx.button(12, ry, Ui.W - 24, 50, () -> open(l.url));
            }
            y += n * 50 + 16;
        }
        g.translate(0, off);
        g.setClip(clip);
        scroll.setMax(y - top + 10, bottom - top);
    }

    /** Vignette d'un site : initiale sur une couleur propre au site. */
    private static void tile(Graphics2D g, WebLink l, double x, double y, double s) {
        String h = host(l.url);
        Color c = Ui.colorFor(h);
        Ui.fill(g, c, x, y, s, s, s * 0.24);
        String letter = (l.title != null && !l.title.isEmpty() ? l.title : h).substring(0, 1).toUpperCase();
        Ui.text(g, letter, x + s / 2, y + s * 0.68, Ui.font(700, (float) (s * 0.5)), Color.WHITE, Ui.Align.CENTER);
    }
}
