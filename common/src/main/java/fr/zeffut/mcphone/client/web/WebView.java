package fr.zeffut.mcphone.client.web;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.compat.GpuTex;
import net.minecraft.resources.Identifier;
import org.cef.CefClient;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefDevToolsClient;
import org.cef.browser.CefFrame;
import org.cef.browser.McPhoneBrowser;
import org.cef.callback.*;
import org.cef.handler.*;
import org.cef.misc.BoolRef;
import org.cef.network.CefRequest;

import java.awt.Rectangle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Vector;
import java.util.concurrent.CompletableFuture;

/**
 * Une page web affichée dans le téléphone : un navigateur Chromium hors écran dont chaque image est envoyée
 * telle quelle à la carte graphique (texture), et qui reçoit le tactile (événements « touch » comme sur un
 * vrai téléphone), la molette et le clavier.
 */
public final class WebView {
    private static final List<WebView> ALL = new ArrayList<>();
    private static int counter;

    private final int num = ++counter;
    private final CefClient client;
    private final McPhoneBrowser browser;
    private volatile CefDevToolsClient devtools;
    /** Pixels réels par pixel CSS de la page. */
    private final double scale;
    /**
     * Points d'écran du téléphone par pixel CSS. L'écran fait 280 points de large : sans ce facteur, la page
     * croit avoir 280 px CSS (plus étroit que tout vrai téléphone) et tout paraît trop gros. À 0,72 elle en
     * voit ~390, comme un iPhone, pour la même netteté (la définition en pixels ne change pas).
     */
    public static final double ZOOM = 0.72;

    // Image de la page (thread de Chromium -> thread de rendu)
    private final Object lock = new Object();
    private int[] pixels = new int[0], popupPx = new int[0];
    private int pw, ph, popW, popH;
    private Rectangle popup;
    private boolean dirty, hasFrame;
    private GpuTex tex;
    private int gen;
    private static final List<Object[]> RETIRED = new ArrayList<>();

    // État de la page (mis à jour par Chromium)
    private volatile String url = "", title = "";
    private volatile boolean loading, canBack, canForward, fullscreen, editable;
    private volatile double loadProgress;
    private volatile long loadStart;
    private volatile String loadError;
    private boolean closed;
    private final WebMic mic = new WebMic(this);
    private volatile boolean visible = true;
    private double zoomApplied = Double.NaN;
    /** Zoom de page appliqué (1 = 100 %) : les événements CDP sont en pixels CSS, donc divisés par lui aussi. */
    private volatile double pageZoom = 1;
    private String zoomHost = "";

    /** w, h : taille de la vue en points d'écran du téléphone. */
    public WebView(String startUrl, int w, int h) {
        this.scale = fr.zeffut.mcphone.client.ui.PhoneOS.SCALE * ZOOM;
        client = WebEngine.newClient();
        client.addDisplayHandler(new CefDisplayHandlerAdapter() {
            @Override public void onAddressChange(CefBrowser b, CefFrame f, String u) { if (f == null || f.isMain()) { url = u; applyZoom(); } }
            @Override public void onTitleChange(CefBrowser b, String t) { title = t == null ? "" : t; }
            @Override public void onFullscreenModeChange(CefBrowser b, boolean fs) { fullscreen = fs; }
            @Override public boolean onConsoleMessage(CefBrowser b, org.cef.CefSettings.LogSeverity l, String m, String s, int line) {
                if (m != null && m.startsWith(WebMic.SIGNAL)) {
                    // Pas de micro pour une page en arrière-plan : seulement celle qu'on a sous les yeux.
                    if (!m.endsWith(":start")) mic.stop();
                    else if (visible) mic.start();
                    else run("window.__mcpMicEnd&&__mcpMicEnd()");
                }
                return true;
            }
        });
        client.addLoadHandler(new CefLoadHandlerAdapter() {
            @Override public void onLoadingStateChange(CefBrowser b, boolean isLoading, boolean back, boolean fwd) {
                if (isLoading && !loading) { loadStart = System.currentTimeMillis(); loadError = null; mic.stop(); }
                loading = isLoading;
                canBack = back;
                canForward = fwd;
                if (!isLoading) { loadProgress = 1; afterLoad(); }
            }
            @Override public void onLoadError(CefBrowser b, CefFrame f, ErrorCode code, String text, String failed) {
                if (f != null && f.isMain() && code != ErrorCode.ERR_ABORTED) loadError = text;
            }
        });
        client.addLifeSpanHandler(new CefLifeSpanHandlerAdapter() {
            @Override public boolean onBeforePopup(CefBrowser b, CefFrame f, String target, String name) {
                // Pas de fenêtres : les liens « nouvel onglet » s'ouvrent dans la même vue.
                if (target != null && !target.isEmpty()) b.loadURL(target);
                return true;
            }
            @Override public void onAfterCreated(CefBrowser b) { setupDevtools(); }
        });
        client.addJSDialogHandler(new CefJSDialogHandlerAdapter() {
            @Override public boolean onJSDialog(CefBrowser b, String origin, JSDialogType type, String msg, String def, CefJSDialogCallback cb, BoolRef suppress) {
                // Pas de boîte de dialogue native possible ici : alert/confirm acceptés, prompt avec sa valeur par défaut.
                cb.Continue(type != JSDialogType.JSDIALOGTYPE_PROMPT || def != null, def == null ? "" : def);
                return true;
            }
            @Override public boolean onBeforeUnloadDialog(CefBrowser b, String msg, boolean reload, CefJSDialogCallback cb) { cb.Continue(true, ""); return true; }
        });
        client.addDialogHandler((b, mode, t, def, filters, exts, descs, cb) -> { cb.Cancel(); return true; });
        client.addDownloadHandler(new CefDownloadHandlerAdapter() {
            @Override public boolean onBeforeDownload(CefBrowser b, CefDownloadItem item, String name, CefBeforeDownloadCallback cb) { return true; }
        });
        client.addContextMenuHandler(new CefContextMenuHandlerAdapter() {
            @Override public void onBeforeContextMenu(CefBrowser b, CefFrame f, CefContextMenuParams p, CefMenuModel m) { m.clear(); }
        });
        browser = new McPhoneBrowser(client, startUrl, css(w), css(h), scale, 30, this::paint);
        browser.createImmediately();
        synchronized (ALL) { ALL.add(this); }
    }

    // ---- Image ----------------------------------------------------------------------------------------

    private void paint(ByteBuffer buf, int w, int h, boolean isPopup, Rectangle popRect) {
        IntBuffer ib = buf.order(ByteOrder.LITTLE_ENDIAN).asIntBuffer(); // BGRA en mémoire = 0xAARRGGBB
        synchronized (lock) {
            if (isPopup) {
                if (popupPx.length != w * h) popupPx = new int[w * h];
                ib.get(0, popupPx, 0, w * h);
                popW = w; popH = h;
                popup = popRect;
            } else {
                if (pixels.length != w * h) pixels = new int[w * h];
                ib.get(0, pixels, 0, w * h);
                pw = w; ph = h;
                if (popRect == null) popup = null;
            }
            dirty = true;
            hasFrame = true;
        }
    }

    /** Thread de rendu : envoie la dernière image à la carte graphique. */
    private void upload() {
        long now = System.currentTimeMillis();
        int[] px;
        int w, h;
        synchronized (lock) {
            if (!dirty || pw == 0) return;
            dirty = false;
            w = pw; h = ph;
            px = pixels;
            if (popup != null && popW > 0) {
                // Liste déroulante (<select>) : peinte à part par Chromium, posée sur la page.
                px = pixels.clone();
                int ox = (int) Math.round(popup.x * scale), oy = (int) Math.round(popup.y * scale);
                for (int y = 0; y < popH; y++) {
                    int ty = oy + y;
                    if (ty < 0 || ty >= h) continue;
                    for (int x = 0; x < popW; x++) {
                        int tx = ox + x;
                        if (tx >= 0 && tx < w) px[ty * w + tx] = popupPx[y * popW + x];
                    }
                }
            }
            try {
                if (tex == null || tex.width() != w || tex.height() != h) {
                    GpuTex n = new GpuTex(PhoneMod.id("web_" + num + "_" + (++gen)), w, h);
                    n.uploadArgb(px, true);
                    if (tex != null) RETIRED.add(new Object[]{tex, now + 1000});
                    tex = n;
                } else tex.uploadArgb(px, true);
            } catch (Exception e) {
                PhoneMod.LOG.debug("Image web non affichée : {}", e.toString());
            }
        }
    }

    /** Thread de rendu, à chaque image : met à jour les textures de toutes les vues. */
    public static void flushAll() {
        long now = System.currentTimeMillis();
        RETIRED.removeIf(r -> { if ((long) r[1] > now) return false; ((GpuTex) r[0]).close(); return true; });
        WebView[] all;
        synchronized (ALL) { all = ALL.toArray(new WebView[0]); }
        for (WebView v : all) v.upload();
    }

    /** Texture de la page (null tant qu'aucune image n'est arrivée). */
    public Identifier texture() { return tex == null ? null : tex.id(); }
    public int textureWidth() { return tex == null ? 0 : tex.width(); }
    public int textureHeight() { return tex == null ? 0 : tex.height(); }
    public boolean hasFrame() { return hasFrame && tex != null; }

    /** Nouvelle taille de la vue (points). */
    public void resize(int w, int h) { browser.resize(css(w), css(h)); }
    private static int css(double pts) { return Math.max(1, (int) Math.round(pts / ZOOM)); }
    public int width() { return browser.viewWidth(); }
    public int height() { return browser.viewHeight(); }

    // ---- Navigation -------------------------------------------------------------------------------------

    public String url() { return url; }
    public String title() { return title; }
    public boolean loading() { return loading; }
    public boolean canGoBack() { return canBack; }
    public boolean canGoForward() { return canForward; }
    public boolean fullscreen() { return fullscreen; }
    public String loadError() { return loadError; }
    /** Avancement estimé du chargement (0..1) pour la barre de progression. */
    public double loadProgress() {
        if (!loading) return 1;
        double t = (System.currentTimeMillis() - loadStart) / 1000.0;
        return 0.1 + 0.8 * (1 - Math.exp(-t / 1.6));
    }

    public void load(String u) { loadError = null; browser.loadURL(u); }
    public void back() { browser.goBack(); }
    public void forward() { browser.goForward(); }
    public void reload() { browser.reload(); }
    public void stop() { browser.stopLoad(); }

    /** Le champ actif de la page attend du texte (le clavier va à la page). */
    public boolean editing() { return editable; }

    // ---- Entrées ----------------------------------------------------------------------------------------

    private void setupDevtools() {
        try {
            devtools = browser.getDevToolsClient();
            cdp("Emulation.setTouchEmulationEnabled", "{\"enabled\":true,\"maxTouchPoints\":1}");
            cdp("Emulation.setEmitTouchEventsForMouse", "{\"enabled\":true,\"configuration\":\"mobile\"}");
            // Micro des pages = micro du téléphone (voir WebMic), dans chaque nouveau document et dans l'actuel.
            cdp("Page.enable", "{}");
            cdp("Page.addScriptToEvaluateOnNewDocument", "{\"source\":" + json(WebMic.JS) + "}")
                    .whenComplete((r, e) -> PhoneMod.LOG.debug("Micro web : injection {} {}", r, e == null ? "" : e.toString()));
            run(WebMic.JS);
        } catch (Throwable t) {
            PhoneMod.LOG.warn("Tactile web indisponible : {}", t.toString());
        }
    }

    private CompletableFuture<String> cdp(String method, String params) {
        CefDevToolsClient d = devtools;
        if (d == null || d.isClosed()) return CompletableFuture.completedFuture(null);
        try { return d.executeDevToolsMethod(method, params); }
        catch (Throwable t) { return CompletableFuture.completedFuture(null); }
    }

    /** Doigt posé / déplacé / levé (points, dans la vue). */
    public void touch(String type, double x, double y) {
        String pts = type.equals("touchEnd") || type.equals("touchCancel") ? "[]"
                : "[{\"x\":" + fmt(x / ZOOM / pageZoom) + ",\"y\":" + fmt(y / ZOOM / pageZoom) + ",\"radiusX\":4,\"radiusY\":4,\"force\":1,\"id\":1}]";
        cdp("Input.dispatchTouchEvent", "{\"type\":\"" + type + "\",\"touchPoints\":" + pts + "}");
        if (type.equals("touchEnd")) pollEditable(150);
    }

    /** Molette (points ; dy > 0 = descendre dans la page). */
    public void wheel(double x, double y, double dy) {
        cdp("Input.dispatchMouseEvent", "{\"type\":\"mouseWheel\",\"x\":" + fmt(x / ZOOM / pageZoom) + ",\"y\":" + fmt(y / ZOOM / pageZoom) + ",\"deltaX\":0,\"deltaY\":" + fmt(dy / ZOOM / pageZoom) + "}");
    }

    /** Texte tapé au clavier ou collé. */
    public void insertText(String s) {
        if (s == null || s.isEmpty()) return;
        cdp("Input.insertText", "{\"text\":" + json(s) + "}");
    }

    /** Touche spéciale (code Windows VK, nom DOM). modifiers : 1 Alt, 2 Ctrl, 4 Meta, 8 Maj. */
    public void key(int vk, String key, String code, int modifiers, String commands) {
        String base = "\"windowsVirtualKeyCode\":" + vk + ",\"nativeVirtualKeyCode\":" + vk + ",\"key\":" + json(key)
                + ",\"code\":" + json(code) + ",\"modifiers\":" + modifiers;
        String t = vk == 13 ? "\r" : key.length() == 1 && (modifiers & 6) == 0 ? key : "";
        String text = t.isEmpty() ? "" : ",\"text\":" + json(t) + ",\"unmodifiedText\":" + json(t);
        String cmd = commands != null ? ",\"commands\":[" + json(commands) + "]" : "";
        cdp("Input.dispatchKeyEvent", "{\"type\":\"" + (text.isEmpty() ? "rawKeyDown" : "keyDown") + "\"," + base + text + cmd + "}");
        cdp("Input.dispatchKeyEvent", "{\"type\":\"keyUp\"," + base + "}");
        pollEditable(120);
    }

    /** Exécute du JavaScript dans la page ; le résultat (JSON) arrive plus tard. */
    public CompletableFuture<String> eval(String js) {
        return cdp("Runtime.evaluate", "{\"expression\":" + json(js) + ",\"returnByValue\":true}").thenApply(r -> {
            if (r == null) return null;
            try {
                JsonObject o = JsonParser.parseString(r).getAsJsonObject().getAsJsonObject("result");
                return o != null && o.has("value") ? o.get("value").toString() : null;
            } catch (Exception e) { return null; }
        });
    }

    /** Exécute du JavaScript sans attendre de résultat. */
    public void run(String js) { browser.executeJavaScript(js, url, 0); }

    private static final String EDITABLE_JS = "(()=>{let e=document.activeElement;while(e&&e.shadowRoot&&e.shadowRoot.activeElement)e=e.shadowRoot.activeElement;"
            + "return !!e&&(e.isContentEditable||e.tagName==='TEXTAREA'||(e.tagName==='INPUT'&&!/^(button|checkbox|radio|submit|range|color|file|image|reset|hidden)$/i.test(e.type||'')))})()";

    private long lastPoll;

    /** Vérifie (un peu plus tard) si un champ de la page a le focus. */
    public void pollEditable(long delayMs) {
        CompletableFuture.delayedExecutor(delayMs, java.util.concurrent.TimeUnit.MILLISECONDS).execute(() ->
                eval(EDITABLE_JS).thenAccept(v -> editable = "true".equals(v)));
    }

    /** Appelé régulièrement par l'app (20 / s) : suit le focus des champs de la page. */
    public void tick() {
        long now = System.currentTimeMillis();
        if (now - lastPoll > 400) { lastPoll = now; pollEditable(0); applyZoom(); }
    }

    /** Thème clair / sombre annoncé aux sites (prefers-color-scheme). */
    public void colorScheme(boolean dark) {
        cdp("Emulation.setEmulatedMedia", "{\"features\":[{\"name\":\"prefers-color-scheme\",\"value\":\"" + (dark ? "dark" : "light") + "\"}]}");
    }

    /** Ôte le focus du champ de la page (Échap). */
    public void blur() { run("document.activeElement&&document.activeElement.blur&&document.activeElement.blur()"); editable = false; }

    private void afterLoad() { pollEditable(200); run(WebMic.JS); applyZoom(); }

    /** Zoom réglé par le joueur (Réglages > Zoom des pages web) ; Chromium le retient par site, on le réimpose. */
    public static final int[] ZOOMS = {50, 67, 75, 80, 90, 100, 110, 125, 150};

    private void applyZoom() {
        int pct = fr.zeffut.mcphone.client.data.PhoneData.get().settings.webZoom;
        if (pct < 25 || pct > 300) pct = 100;
        double lvl = Math.log(pct / 100.0) / Math.log(1.2);
        String host = hostOf(url);
        if (lvl == zoomApplied && host.equals(zoomHost)) return;
        zoomApplied = lvl;
        pageZoom = pct / 100.0;
        zoomHost = host;
        try { browser.setZoomLevel(lvl); } catch (Throwable ignored) { }
    }

    private static String hostOf(String u) {
        try { String h = java.net.URI.create(u).getHost(); return h == null ? "" : h; } catch (Exception e) { return ""; }
    }

    /** Une des pages ouvertes écoute le micro du téléphone. */
    public static boolean anyMic() {
        synchronized (ALL) { for (WebView v : ALL) if (v.mic.active()) return true; }
        return false;
    }

    /** Une page écoute le micro du téléphone en ce moment. */
    public boolean micActive() { return mic.active(); }

    /** Vue affichée ou non : cadence réduite en arrière-plan, et sons/vidéos en pause. */
    public void setVisible(boolean on) {
        visible = on;
        browser.setWindowlessFrameRate(on ? 30 : 1);
        if (!on) { run("document.querySelectorAll('video,audio').forEach(m=>{try{m.pause()}catch(e){}})"); mic.release(); }
        else browser.repaint();
    }

    public void close() {
        if (closed) return;
        closed = true;
        synchronized (ALL) { ALL.remove(this); }
        mic.stop();
        try { if (devtools != null) devtools.close(); } catch (Throwable ignored) { }
        browser.close(true);
        client.dispose();
        if (tex != null) RETIRED.add(new Object[]{tex, System.currentTimeMillis() + 1000});
    }

    private static String fmt(double d) { return String.format(java.util.Locale.ROOT, "%.1f", d); }

    static String json(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> { if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
            }
        }
        return b.append('"').toString();
    }
}
