package org.cef.browser;

import org.cef.CefBrowserSettings;
import org.cef.CefClient;
import org.cef.callback.CefDragData;
import org.cef.handler.CefRenderHandler;
import org.cef.handler.CefScreenInfo;

import java.awt.Canvas;
import java.awt.Component;
import java.awt.Point;
import java.awt.Rectangle;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Navigateur Chromium « hors écran » du téléphone : aucune fenêtre, aucun OpenGL. Chromium dessine la page dans
 * un tampon (BGRA) qui nous est passé à chaque image ({@link Painter}) ; le mod l'envoie à la carte graphique.
 * Dans le paquet org.cef.browser pour accéder aux méthodes protégées de JCEF (création, redimensionnement).
 */
public class McPhoneBrowser extends CefBrowser_N implements CefRenderHandler {
    /** Reçoit chaque image peinte par Chromium (thread de Chromium : copier, ne rien garder). */
    public interface Painter { void paint(ByteBuffer bgra, int w, int h, boolean popup, Rectangle popupRect); }

    private static Component dummy;
    private volatile int w, h;
    private final double scale;
    private final Painter painter;
    private final CopyOnWriteArrayList<Consumer<CefPaintEvent>> listeners = new CopyOnWriteArrayList<>();
    private volatile Rectangle popupRect = new Rectangle();
    private volatile boolean popupShown;

    /** w, h : taille de la vue en points (pixels CSS) ; scale : pixels par point. */
    public McPhoneBrowser(CefClient client, String url, int w, int h, double scale, int frameRate, Painter painter) {
        super(client, url, null, null, null, settings(frameRate));
        this.w = w;
        this.h = h;
        this.scale = scale;
        this.painter = painter;
    }

    private static CefBrowserSettings settings(int fps) {
        CefBrowserSettings s = new CefBrowserSettings();
        s.windowless_frame_rate = fps;
        return s;
    }

    private static synchronized Component dummy() {
        if (dummy == null) dummy = new Canvas();
        return dummy;
    }

    @Override public void createImmediately() { createBrowser(getClient(), 0, getUrl(), true, false, null, getRequestContext()); }
    @Override public Component getUIComponent() { return dummy(); }
    @Override public CefRenderHandler getRenderHandler() { return this; }
    @Override protected CefBrowser_N createDevToolsBrowser(CefClient c, String u, CefRequestContext r, CefBrowser_N p, Point i) { return null; }

    /** Nouvelle taille de la vue (points). */
    public void resize(int w, int h) {
        if (w == this.w && h == this.h) return;
        this.w = w;
        this.h = h;
        wasResized(w, h);
    }

    public int viewWidth() { return w; }
    public int viewHeight() { return h; }

    /** Redemande une image complète. */
    public void repaint() { invalidate(); }

    // ---- CefRenderHandler -----------------------------------------------------------------------

    @Override public Rectangle getViewRect(CefBrowser b) { return new Rectangle(0, 0, w, h); }

    @Override public boolean getScreenInfo(CefBrowser b, CefScreenInfo si) {
        Rectangle r = new Rectangle(0, 0, w, h);
        si.Set(scale, 32, 8, false, r, r);
        return true;
    }

    @Override public Point getScreenPoint(CefBrowser b, Point p) { return new Point(p); }
    @Override public void onPopupShow(CefBrowser b, boolean show) { popupShown = show; if (!show) invalidate(); }
    @Override public void onPopupSize(CefBrowser b, Rectangle r) { popupRect = r; }

    @Override public void onPaint(CefBrowser b, boolean popup, Rectangle[] dirty, ByteBuffer buf, int width, int height) {
        try {
            painter.paint(buf, width, height, popup, popupShown ? popupRect : null);
            if (!listeners.isEmpty()) {
                CefPaintEvent ev = new CefPaintEvent(b, popup, dirty, buf, width, height);
                for (Consumer<CefPaintEvent> l : listeners) l.accept(ev);
            }
        } catch (Throwable t) {
            // Jamais d'exception vers Chromium (elle ferait planter le thread natif).
        }
    }

    @Override public void addOnPaintListener(Consumer<CefPaintEvent> l) { listeners.add(l); }
    @Override public void setOnPaintListener(Consumer<CefPaintEvent> l) { listeners.clear(); listeners.add(l); }
    @Override public void removeOnPaintListener(Consumer<CefPaintEvent> l) { listeners.remove(l); }
    @Override public boolean onCursorChange(CefBrowser b, int c) { return true; }
    @Override public boolean startDragging(CefBrowser b, CefDragData d, int m, int x, int y) { return false; }
    @Override public void updateDragCursor(CefBrowser b, int op) {}
    @Override public CompletableFuture<java.awt.image.BufferedImage> createScreenshot(boolean nativeRes) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException());
    }
}
