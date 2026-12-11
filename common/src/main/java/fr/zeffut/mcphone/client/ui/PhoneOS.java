package fr.zeffut.mcphone.client.ui;

import com.mojang.blaze3d.platform.NativeImage;
import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.client.PhoneState;
import fr.zeffut.mcphone.client.apps.*;
import fr.zeffut.mcphone.client.data.PhoneData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import com.mojang.blaze3d.platform.InputConstants;
import org.lwjgl.system.MemoryUtil;

import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.time.LocalTime;
import java.util.*;
import java.util.List;

/**
 * « Système d'exploitation » du téléphone : écran d'accueil, apps, barre d'état, notifications.
 * Dessine l'écran en Java2D dans une image, envoyée chaque image (limitée en fréquence) dans une
 * texture dynamique plaquée sur l'écran du téléphone 3D.
 */
public final class PhoneOS {
    public static final int SCALE = 2;
    public static final Identifier TEXTURE_ID = PhoneMod.id("dynamic/phone_screen");
    /** Rayon des coins de l'écran (points). */
    public static final double CORNER = 40;

    private static PhoneOS instance;

    public final List<App> apps = new ArrayList<>();
    private final Map<String, App> byId = new HashMap<>();
    private final List<String> dock = List.of("phone", "messages", "camera", "music");
    private final List<String> grid = List.of("facetime", "contacts", "gallery", "social", "bank", "gps", "notes", "weather",
            "calculator", "settings");
    private final Map<String, Integer> badges = new HashMap<>();
    private final Map<String, Rectangle2D> iconRects = new HashMap<>();

    private App current;
    /** App qui se ferme (animation de retour à l'accueil). */
    private App closing;
    private double appAnim; // 0 = accueil, 1 = app ouverte
    private Rectangle2D animFrom = new Rectangle2D.Double(Ui.W / 2.0 - 26, Ui.H / 2.0 - 26, 52, 52);

    public TextField focus;
    private final Ctx ctx = new Ctx();
    private final Ctx homeCtx = new Ctx();
    private final Ctx callCtx = new Ctx();
    private boolean callShown;

    private BufferedImage image;
    private ScreenTexture texture;
    private long lastRender;
    private final long start = System.nanoTime();
    private double lastTime;

    // Pointeur
    private double downX, downY, lastX, lastY;
    private boolean down, dragging;
    private final List<double[]> ripples = new ArrayList<>(); // x, y, t0

    // Bannière de notification
    private record Banner(String app, String title, String body, double t0) {}
    private final Deque<Banner> banners = new ArrayDeque<>();

    private PhoneOS() {
        register(new PhoneApp("phone", "Téléphone", false));
        register(new MessagesApp());
        register(new CameraApp());
        register(new MusicApp());
        register(new PhoneApp("facetime", "FaceTime", true));
        register(new ContactsApp());
        register(new GalleryApp());
        register(new SocialApp());
        register(new BankApp());
        register(new GpsApp());
        register(new NotesApp());
        register(new WeatherApp());
        register(new CalculatorApp());
        register(new SettingsApp());
    }

    public static PhoneOS get() {
        if (instance == null) instance = new PhoneOS();
        return instance;
    }

    public void register(App app) {
        App old = byId.put(app.id, app);
        if (old != null) apps.remove(old);
        apps.add(app);
    }

    @SuppressWarnings("unchecked")
    public <T extends App> T app(String id) { return (T) byId.get(id); }

    public App current() { return current; }

    // ---- Navigation ---------------------------------------------------------------------------

    public void open(String id) {
        App app = byId.get(id);
        if (app == null || app == current) return;
        if (current != null) current.onClose();
        focus = null;
        Rectangle2D r = iconRects.get(id);
        animFrom = r != null ? r : new Rectangle2D.Double(Ui.W / 2.0 - 26, Ui.H / 2.0 - 26, 52, 52);
        current = app;
        closing = null;
        badges.remove(id);
        app.scroll.reset();
        app.onOpen();
    }

    public void home() {
        if (current == null) return;
        current.onClose();
        closing = current;
        Rectangle2D r = iconRects.get(current.id);
        if (r != null) animFrom = r;
        current = null;
        focus = null;
    }

    /** Retour (Échap) : champ de saisie, puis app, puis accueil. Retourne false si rien à faire. */
    public boolean back() {
        if (focus != null) { focus = null; return true; }
        if (current != null) {
            if (!current.back()) home();
            return true;
        }
        return false;
    }

    public void badge(String app, int delta) { badges.merge(app, delta, Integer::sum); }

    /** Notification : bannière en haut de l'écran du téléphone + son. */
    public void notify(String app, String title, String body) {
        if (!PhoneData.get().settings.notifications) return;
        if ((current == null || !current.id.equals(app)) && !app.equals("messages")) badge(app, 1);
        banners.addLast(new Banner(app, title, body, -1));
        while (banners.size() > 3) banners.removeFirst();
        playSound(SoundEvents.NOTE_BLOCK_CHIME.value(), 1.6f, 0.6f);
        fr.zeffut.mcphone.client.PhoneHud.notify(app, title, body);
    }

    public static void playSound(SoundEvent sound, float pitch, float volume) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, volume));
    }

    public void click() {
        if (PhoneData.get().settings.clickSounds) playSound(SoundEvents.UI_BUTTON_CLICK.value(), 1.8f, 0.12f);
    }

    // ---- Entrées --------------------------------------------------------------------------------

    public void pointerMove(double x, double y) {
        ctx.mouseX = x; ctx.mouseY = y;
        if (down) {
            double dy = y - lastY;
            if (!dragging && Math.hypot(x - downX, y - downY) > 5) dragging = true;
            if (dragging && current != null) current.scroll.dragBy(-dy);
        }
        lastX = x; lastY = y;
    }

    public void pointerLeave() { ctx.mouseX = Double.NaN; ctx.mouseY = Double.NaN; }

    public void pointerDown(double x, double y) {
        down = true; dragging = false;
        downX = lastX = x; downY = lastY = y;
    }

    public void pointerUp(double x, double y) {
        if (!down) return;
        down = false;
        if (dragging) return;
        ripples.add(new double[]{x, y, time()});
        // Bannière
        if (!banners.isEmpty() && y < 110 && banners.peekFirst().t0 >= 0) {
            Banner b = banners.removeFirst();
            click();
            open(b.app);
            return;
        }
        // Barre d'accueil (bas de l'écran) = retour à l'accueil
        if (current != null && y > Ui.H - 18 && Math.abs(x - Ui.W / 2.0) < 70) { click(); home(); return; }
        Runnable action = callShown ? callCtx.find(x, y) : (current != null && appAnim > 0.6 ? ctx : homeCtx).find(x, y);
        if (callShown) { if (action != null) { click(); action.run(); } return; }
        if (current != null && focus != null && action == null) focus = null;
        if (action != null) {
            click();
            action.run();
        }
    }

    public void scroll(double amount) {
        if (current != null) current.onScroll(-amount * 40);
    }

    public boolean keyPressed(int key, int mods) {
        if (callShown) {
            fr.zeffut.mcphone.client.net.Calls c = fr.zeffut.mcphone.client.net.Calls.get();
            if (key == InputConstants.KEY_RETURN && c.state() == fr.zeffut.mcphone.client.net.Calls.State.INCOMING) { c.answer(); return true; }
            return false;
        }
        if (focus != null && focus.keyPressed(key, mods)) return true;
        if (current != null && current.keyPressed(key, mods)) return true;
        if (key == InputConstants.KEY_ESCAPE || key == InputConstants.KEY_BACKSPACE && focus == null) return back();
        return false;
    }

    public boolean charTyped(char c) {
        if (focus != null) return focus.charTyped(c);
        if (current != null) return current.charTyped(c);
        return false;
    }

    // ---- Tick -------------------------------------------------------------------------------------

    public void tick() {
        fr.zeffut.mcphone.client.net.Calls.get().tick();
        for (App a : apps) {
            try { a.tick(); } catch (Exception e) { PhoneMod.LOG.error("Erreur dans l'app {}", a.id, e); }
        }
        PhoneData.tick();
    }

    // ---- Rendu ----------------------------------------------------------------------------------

    public double time() { return (System.nanoTime() - start) / 1e9; }

    /** Identifiant de la texture de l'écran (créée au premier appel). */
    public Identifier texture() {
        if (texture == null) {
            image = new BufferedImage(Ui.W * SCALE, Ui.H * SCALE, BufferedImage.TYPE_INT_ARGB);
            texture = new ScreenTexture(Ui.W * SCALE, Ui.H * SCALE);
            Minecraft.getInstance().getTextureManager().register(TEXTURE_ID, texture);
            renderNow();
        }
        return TEXTURE_ID;
    }

    /** Appelé à chaque image de rendu du téléphone : redessine l'écran si nécessaire. */
    public void frame() {
        texture();
        long now = System.nanoTime();
        boolean live = current != null && (current.id.equals("camera") || CallScreen.visible());
        long interval = live ? 16_000_000L : PhoneState.isFocused() ? 33_000_000L : 66_000_000L;
        if (now - lastRender < interval) return;
        lastRender = now;
        renderNow();
    }

    private void renderNow() {
        double t = time();
        double dt = Math.min(0.1, Math.max(0, t - lastTime));
        lastTime = t;
        ctx.time = homeCtx.time = t;
        ctx.interactive = PhoneState.isFocused();

        // Animation d'ouverture / fermeture
        double target = current != null ? 1 : 0;
        appAnim += (target - appAnim) * Math.min(1, dt * 11);
        if (Math.abs(target - appAnim) < 0.004) { appAnim = target; if (target == 0) closing = null; }
        if (current != null) current.scroll.update(dt);

        Graphics2D g = image.createGraphics();
        try {
            g.setComposite(AlphaComposite.Src);
            g.setColor(new Color(0, 0, 0, 0));
            g.fillRect(0, 0, image.getWidth(), image.getHeight());
            g.setComposite(AlphaComposite.SrcOver);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g.scale(SCALE, SCALE);
            g.clip(new RoundRectangle2D.Double(0, 0, Ui.W, Ui.H, CORNER * 2, CORNER * 2));

            homeCtx.begin(g);
            renderHome(g, homeCtx);

            App shown = current != null ? current : closing;
            if (shown != null && appAnim > 0.001) {
                drawApp(g, shown, appAnim);
            }
            boolean light = shown != null && appAnim > 0.5 ? shown.lightStatusBar() : Wallpapers.isDark();
            callShown = CallScreen.visible();
            if (callShown) {
                callCtx.time = t;
                callCtx.begin(g);
                CallScreen.render(g, callCtx);
                light = true;
            }
            renderStatusBar(g, light ? Color.WHITE : new Color(0x1C1C1E));
            renderHomeIndicator(g, light ? Color.WHITE : new Color(0x1C1C1E));
            renderBanner(g, t);
            renderRipples(g, t);
        } catch (Exception e) {
            PhoneMod.LOG.error("Erreur de rendu de l'écran du téléphone", e);
        } finally {
            g.dispose();
        }
        texture.upload(image);
    }

    private void drawApp(Graphics2D g, App app, double p) {
        AffineTransform old = g.getTransform();
        Shape oldClip = g.getClip();
        Composite oldComp = g.getComposite();
        double e = 1 - Math.pow(1 - p, 3);
        // Le cadre de l'app grandit depuis l'icône jusqu'à l'écran entier.
        double x = lerp(animFrom.getX(), 0, e), y = lerp(animFrom.getY(), 0, e);
        double w = lerp(animFrom.getWidth(), Ui.W, e), h = lerp(animFrom.getHeight(), Ui.H, e);
        double r = lerp(12, CORNER, e);
        g.clip(new RoundRectangle2D.Double(x, y, w, h, r * 2, r * 2));
        Ui.fill(g, app.background(), x, y, w, h, 0);
        g.translate(x, y);
        g.scale(w / Ui.W, h / Ui.H);
        if (p < 0.999) g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) Math.min(1, p * 1.6)));
        ctx.begin(g);
        try {
            app.render(g, ctx);
        } catch (Exception ex) {
            PhoneMod.LOG.error("Erreur de rendu de l'app {}", app.id, ex);
        }
        g.setComposite(oldComp);
        g.setTransform(old);
        g.setClip(oldClip);
    }

    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }

    // ---- Accueil --------------------------------------------------------------------------------

    private void renderHome(Graphics2D g, Ctx c) {
        Wallpapers.draw(g);
        boolean darkWall = Wallpapers.isDark();
        Color label = darkWall ? Color.WHITE : new Color(0x1C1C1E);

        // Widget GPS
        GpsApp gps = app("gps");
        Ui.fill(g, new Color(255, 255, 255, darkWall ? 46 : 184), 14, 50, 252, 76, 20);
        Ui.text(g, "GPS", 28, 70, Ui.font(600, 10), Ui.ACCENT);
        Color wt = darkWall ? Color.WHITE : new Color(0x1C1C1E);
        Ui.text(g, Ui.ellipsize(g, gps.placeName(), Ui.font(600, 17), 220), 28, 92, Ui.font(600, 17), wt);
        Ui.text(g, gps.coordsLine(), 28, 111, Ui.font(400, 11), darkWall ? new Color(0xDDDDE2) : new Color(0x3A3A3F));
        c.button(14, 50, 252, 76, () -> open("gps"));

        double cw = 252 / 4.0;
        for (int i = 0; i < grid.size(); i++) {
            String id = grid.get(i);
            App app = byId.get(id);
            double cx = 14 + cw * (i % 4) + cw / 2;
            double y = 142 + (i / 4) * 86;
            drawIcon(g, c, id, cx - 26, y, 52);
            Ui.text(g, app.name, cx, y + 66, Ui.font(400, 10.5f), label, Ui.Align.CENTER);
        }
        // Dock
        double dy = Ui.H - 20 - 72;
        Ui.fill(g, new Color(255, 255, 255, darkWall ? 50 : 140), 10, dy, 260, 72, 28);
        for (int i = 0; i < dock.size(); i++) {
            double cx = 10 + 260 / 4.0 * i + 260 / 8.0;
            drawIcon(g, c, dock.get(i), cx - 26, dy + 10, 52);
        }
    }

    private void drawIcon(Graphics2D g, Ctx c, String id, double x, double y, double s) {
        boolean hover = c.hover(x, y, s, s) && current == null;
        double grow = hover ? 2 : 0;
        Ui.drawImage(g, Ui.icon(id), x - grow, y - grow, s + grow * 2, s + grow * 2);
        iconRects.put(id, new Rectangle2D.Double(x, y, s, s));
        Integer b = id.equals("messages") ? Integer.valueOf(fr.zeffut.mcphone.client.net.Online.get().unreadTotal()) : badges.get(id);
        if (b != null && b > 0) {
            String txt = b > 99 ? "99+" : String.valueOf(b);
            double bw = Math.max(20, Ui.width(g, txt, Ui.font(600, 11)) + 10);
            Ui.fill(g, new Color(0xFF3B30), x + s - bw + 6, y - 6, bw, 20, 10);
            Ui.text(g, txt, x + s - bw / 2 + 6, y + 8, Ui.font(600, 11), Color.WHITE, Ui.Align.CENTER);
        }
        c.button(x, y, s, s, () -> open(id));
    }

    // ---- Chrome -----------------------------------------------------------------------------------

    public String clock() {
        if (PhoneData.get().settings.realTime || Minecraft.getInstance().level == null) {
            LocalTime t = LocalTime.now();
            return String.format("%d:%02d", t.getHour(), t.getMinute());
        }
        return clockGame();
    }

    /** Heure du jeu (0 tick = 6:00). */
    public String clockGame() {
        if (Minecraft.getInstance().level == null) return "--:--";
        long dt = Math.floorMod(Minecraft.getInstance().level.getOverworldClockTime(), 24000L);
        int h = (int) ((dt / 1000 + 6) % 24);
        int m = (int) (dt % 1000 * 60 / 1000);
        return String.format("%d:%02d", h, m);
    }

    private void renderStatusBar(Graphics2D g, Color c) {
        Ui.text(g, clock(), 44, 27, Ui.font(600, 13), c, Ui.Align.CENTER);
        // Dynamic Island
        Ui.fill(g, Color.BLACK, 100, 10, 80, 24, 12);
        // Réseau
        for (int i = 0; i < 4; i++) Ui.fill(g, c, 206 + i * 4.5, 22 - i * 2.4, 3, 4 + i * 2.4, 1);
        // Batterie
        Ui.stroke(g, Ui.alpha(c, 0.45), 228, 15, 23, 11, 3, 1f);
        Ui.fill(g, Ui.alpha(c, 0.45), 252, 18.5, 1.6, 4, 1);
        Ui.fill(g, c, 230, 17, 16 * Battery.level(), 7, 1.6);
    }

    private void renderHomeIndicator(Graphics2D g, Color c) {
        Ui.fill(g, c, Ui.W / 2.0 - 50, Ui.H - 9, 100, 4.5, 2.25);
    }

    private void renderBanner(Graphics2D g, double t) {
        Banner b = banners.peekFirst();
        if (b == null) return;
        if (b.t0 < 0) { banners.removeFirst(); b = new Banner(b.app, b.title, b.body, t); banners.addFirst(b); }
        double age = t - b.t0;
        if (age > 4.5) { banners.removeFirst(); return; }
        double in = Math.min(1, age / 0.35), out = Math.min(1, Math.max(0, (4.5 - age) / 0.35));
        double k = Math.min(in, out);
        double y = lerp(-80, 40, 1 - Math.pow(1 - k, 3));
        Color bg = Ui.dark() ? new Color(44, 44, 46, 245) : new Color(250, 250, 252, 245);
        Ui.fill(g, new Color(0, 0, 0, 40), 9, y + 2, 262, 66, 20);
        Ui.fill(g, bg, 8, y, 264, 64, 20);
        Ui.drawImage(g, Ui.icon(b.app), 18, y + 13, 38, 38);
        Ui.text(g, Ui.ellipsize(g, b.title, Ui.font(600, 13), 190), 66, y + 27, Ui.font(600, 13), Ui.text());
        Ui.text(g, Ui.ellipsize(g, b.body, Ui.font(400, 12), 190), 66, y + 45, Ui.font(400, 12), Ui.text2());
    }

    private void renderRipples(Graphics2D g, double t) {
        ripples.removeIf(r -> t - r[2] > 0.35);
        for (double[] r : ripples) {
            double k = (t - r[2]) / 0.35;
            Ui.circle(g, new Color(255, 255, 255, (int) (90 * (1 - k))), r[0], r[1], 6 + 22 * k);
        }
    }

    // ---- Texture --------------------------------------------------------------------------------

    /** Texture dynamique de l'écran : filtrage linéaire, bords non répétés. */
    static final class ScreenTexture extends DynamicTexture {
        ScreenTexture(int w, int h) {
            super(() -> "mcphone:phone_screen", w, h, true);
            this.sampler = com.mojang.blaze3d.systems.RenderSystem.getSamplerCache()
                    .getClampToEdge(com.mojang.renderpearl.api.textures.FilterMode.LINEAR);
        }

        void upload(BufferedImage img) {
            NativeImage px = getPixels();
            int[] src = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
            long ptr = px.getPointer();
            for (int i = 0; i < src.length; i++) {
                int p = src[i];
                // ARGB -> ABGR (octets R, G, B, A en mémoire)
                MemoryUtil.memPutInt(ptr + i * 4L, (p & 0xFF00FF00) | ((p >> 16) & 0xFF) | ((p & 0xFF) << 16));
            }
            upload();
        }
    }
}
