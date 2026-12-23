package fr.zeffut.mcphone.client.ui;
import static fr.zeffut.mcphone.client.ui.I18n.tr;

import com.mojang.blaze3d.platform.NativeImage;
import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.client.PhoneState;
import fr.zeffut.mcphone.client.apps.*;
import fr.zeffut.mcphone.client.data.PhoneData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import com.mojang.blaze3d.platform.InputConstants;
import org.lwjgl.system.MemoryUtil;

import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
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
    /** Découpe de l'écran (coins arrondis), en points. */
    private static final Shape SCREEN_CLIP = new RoundRectangle2D.Double(0, 0, Ui.W, Ui.H, CORNER * 2, CORNER * 2);

    private static PhoneOS instance;

    public final List<App> apps = new ArrayList<>();
    private final Map<String, App> byId = new HashMap<>();
    private final List<String> dock = List.of("phone", "messages", "camera", "music");
    private static final List<String> DEFAULT_GRID = List.of("facetime", "contacts", "gallery", "bank", "gps", "notes", "weather",
            "calculator", "voicememos", "compass", "browser", "youtube", "chatgpt", "settings");
    private final List<String> grid = new ArrayList<>(DEFAULT_GRID);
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
    private final Ctx switcherCtx = new Ctx();
    private final Ctx notifCtx = new Ctx();
    private final Ctx ctrlCtx = new Ctx();
    private final Ctx menuCtx = new Ctx();
    private final Ctx scratch = new Ctx();
    private boolean callShown;
    /** Appel réduit : on utilise le téléphone normalement, l'île (pastille verte) ramène à l'appel. */
    private boolean callMinimized;

    /** Réduit l'écran d'appel (appel en cours ou sortant), comme le geste d'accueil sur iPhone. */
    public void minimizeCall() {
        var st = fr.zeffut.mcphone.client.net.Calls.get().state();
        if (st == fr.zeffut.mcphone.client.net.Calls.State.ACTIVE || st == fr.zeffut.mcphone.client.net.Calls.State.OUTGOING) {
            callMinimized = true;
            haptic();
        }
    }

    /** Revient à l'écran d'appel. */
    public void restoreCall() { callMinimized = false; }

    /** Un appel tourne en arrière-plan (écran d'appel réduit). */
    public boolean callInBackground() { return callMinimized && fr.zeffut.mcphone.client.net.Calls.get().active(); }

    private void updateCallMinimized() {
        var c = fr.zeffut.mcphone.client.net.Calls.get();
        if (!callMinimized) return;
        if (c.state() == fr.zeffut.mcphone.client.net.Calls.State.INCOMING || c.recording()) callMinimized = false; // nouvel appel : plein écran
        else if (!c.active()) { callMinimized = false; c.dismissEnd(); } // fin d'appel pendant qu'on était ailleurs
    }

    private BufferedImage image;
    private fr.zeffut.mcphone.compat.GpuTex texture;
    /** Nombre d'images de l'écran identiques à la précédente d'affilée (0 dès que l'écran change ou qu'on le touche). */
    private int sameFrames;
    private long lastRender;
    private final long start = System.nanoTime();
    private double lastTime;

    // ---- Pointeur et gestes ------------------------------------------------------------------------
    private enum Gesture { NONE, PENDING, SCROLL, HOME_BAR, BACK, NOTIF, CONTROL, PANEL_CLOSE, PAGES, SWITCHER_PAN, CARD, SLIDER, ICON_DRAG, APP_DRAG, PRESS }
    private Ctx.Press pressed;

    private Gesture gesture = Gesture.NONE;
    private double downX, downY, lastX, lastY, downT, lastMoveT, velX, velY;
    private boolean down, longFired;
    private final List<double[]> ripples = new ArrayList<>(); // x, y, t0

    // Barre d'accueil (glisser vers le haut)
    private double barDX, barDY, barStillSince;
    private boolean barArmed;
    // Retour (glisser depuis le bord gauche)
    private double backDX;
    // Pages de l'écran d'accueil : 0 = widgets, 1 = accueil, 2 = bibliothèque d'apps
    private int page = 1;
    private double pageOffset = 1, pageDrag;
    // Centres de notifications / de contrôle
    private double notifAnim, notifTarget, ctrlAnim, ctrlTarget;
    private int slider;
    // Multitâche
    private static final double CARD_W = 176, CARD_H = CARD_W * Ui.H / Ui.W, CARD_STEP = 196;
    private final List<String> recents = new ArrayList<>();
    private double switcherAnim, switcherTarget, switcherPos, switcherPanStart;
    private int cardIdx = -1;
    private double cardDY;
    // Appui long sur une icône
    private String menuApp;
    private Rectangle2D menuRect;
    private double menuAnim;
    private boolean jiggle;
    private String dragIcon;
    private double dragIconX, dragIconY;
    // Petit message temporaire
    private String toast;
    private double toastT;

    // Bannière de notification
    private record Banner(String app, String title, String body, double t0, Runnable onTap) {}
    private final Deque<Banner> banners = new ArrayDeque<>();

    private PhoneOS() {
        register(new PhoneApp("phone", I18n.N_("Téléphone"), false));
        register(new MessagesApp());
        register(new CameraApp());
        register(new MusicApp());
        register(new PhoneApp("facetime", I18n.N_("Appel vidéo"), true));
        register(new ContactsApp());
        register(new GalleryApp());
        register(new BankApp());
        register(new GpsApp());
        register(new NotesApp());
        register(new WeatherApp());
        register(new CalculatorApp());
        register(new VoiceMemosApp());
        register(new CompassApp());
        register(new SettingsApp());
        register(new BrowserApp());
        register(new YouTubeApp());
        register(new ChatGptApp());
        List<String> saved = PhoneData.get().settings.homeOrder;
        if (saved != null) { saved = new ArrayList<>(saved); saved.remove("social"); } // Blocstagram supprimé (0.14.1)
        if (saved != null) {
            // Ordre choisi par le joueur ; les apps arrivées depuis (Dictaphone, Boussole, Navigateur…) se rangent avant Réglages.
            saved.retainAll(DEFAULT_GRID);
            if (new HashSet<>(saved).size() == saved.size() && !saved.isEmpty()) {
                for (String id : DEFAULT_GRID) {
                    if (saved.contains(id)) continue;
                    int at = saved.indexOf("settings");
                    saved.add(at < 0 ? saved.size() : at, id);
                }
                grid.clear();
                grid.addAll(saved);
            }
        }
    }

    /** L'OS s'il existe déjà (sans le créer). */
    public static PhoneOS peek() { return instance; }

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

    /** Copie de l'image de l'écran (tests : captures en pleine résolution). */
    public BufferedImage snapshot() {
        if (image == null) return null;
        BufferedImage c = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        c.getGraphics().drawImage(image, 0, 0, null);
        return c;
    }

    /** État des surcouches (tests). */
    public String overlayState() {
        if (menuApp != null) return "menu";
        if (ctrlTarget > 0) return "control";
        if (notifTarget > 0) return "notif";
        if (switcherTarget > 0) return "switcher";
        return "page" + page;
    }

    // ---- Navigation ---------------------------------------------------------------------------

    public void open(String id) { open(id, null); }

    private void open(String id, Rectangle2D from) {
        App app = byId.get(id);
        if (app == null || app == current) return;
        if (current != null) current.onClose();
        focus = null;
        menuApp = null;
        switcherTarget = 0;
        switcherAnim = 0;
        Rectangle2D r = from != null ? from : iconRects.get(id);
        animFrom = r != null ? r : new Rectangle2D.Double(Ui.W / 2.0 - 26, Ui.H / 2.0 - 26, 52, 52);
        if (from != null) appAnim = 0.35;
        current = app;
        closing = null;
        badges.remove(id);
        recents.remove(id);
        recents.add(0, id);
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

    /** Retour (Échap) : menus et panneaux, champ de saisie, puis app, puis accueil. Retourne false si rien à faire. */
    public boolean back() {
        if (menuApp != null) { menuApp = null; return true; }
        if (notifTarget > 0 || ctrlTarget > 0) { closePanels(); return true; }
        if (switcherTarget > 0) { switcherTarget = 0; return true; }
        if (jiggle) { setJiggle(false); return true; }
        if (focus != null) { focus = null; return true; }
        if (current != null) {
            if (!current.back()) home();
            return true;
        }
        if (page != 1) { page = 1; return true; }
        return false;
    }

    void closePanels() { notifTarget = 0; ctrlTarget = 0; }

    public void badge(String app, int delta) { badges.merge(app, delta, Integer::sum); }

    /** Notification : bannière en haut de l'écran du téléphone + son. */
    public void notify(String app, String title, String body) { notify(app, title, body, null); }

    /** Notification dont la bannière, touchée, ouvre l'app puis lance {@code onTap} (ex. la bonne conversation). */
    public void notify(String app, String title, String body, Runnable onTap) {
        if (!PhoneData.get().settings.notifications) return;
        if ((current == null || !current.id.equals(app)) && !app.equals("messages")) badge(app, 1);
        NotificationCenter.add(app, title, body);
        if (PhoneData.get().settings.dnd) return; // Ne pas déranger : ni bannière ni son
        banners.addLast(new Banner(app, title, body, -1, onTap));
        while (banners.size() > 3) banners.removeFirst();
        if (app.equals("messages")) fr.zeffut.mcphone.client.Tones.play(fr.zeffut.mcphone.client.Tones.messageTone(), 1f);
        else playSound(SoundEvents.NOTE_BLOCK_CHIME.value(), 1.6f, 0.6f);
        fr.zeffut.mcphone.client.PhoneHud.notify(app, title, body);
    }

    /** Petit message en bas de l'écran pendant 2 secondes. */
    public void toast(String text) { toast = text; toastT = time(); }

    /** Efface bannières et toast affichés (tests visuels). */
    public void clearNotices() { banners.clear(); toast = null; fr.zeffut.mcphone.client.net.Online.get().error(null); }

    public static void playSound(SoundEvent sound, float pitch, float volume) {
        //#if MC>=26.4
        //$$ Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(net.minecraft.core.Holder.direct(sound), pitch, volume));
        //#else
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, volume));
        //#endif
    }

    public void click() {
        if (PhoneData.get().settings.clickSounds) playSound(SoundEvents.UI_BUTTON_CLICK.value(), 1.8f, 0.12f);
    }

    /** Petit « retour haptique » sonore (appui long, multitâche). */
    private void haptic() {
        if (PhoneData.get().settings.clickSounds) playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.9f, 0.18f);
    }

    private void openSwitcher() {
        if (current != null) {
            current.onClose();
            closing = null;
            current = null;
            appAnim = 0;
            focus = null;
        }
        switcherTarget = 1;
        switcherPos = 0;
        cardIdx = -1;
        haptic();
    }

    private void setJiggle(boolean on) {
        jiggle = on;
        dragIcon = null;
        if (!on) {
            PhoneData.get().settings.homeOrder = new ArrayList<>(grid);
            PhoneData.save();
        }
    }

    // ---- Entrées --------------------------------------------------------------------------------

    public void pointerMove(double x, double y) {
        sameFrames = 0;
        ctx.mouseX = x; ctx.mouseY = y;
        homeCtx.mouseX = x; homeCtx.mouseY = y;
        double t = time();
        double dt = Math.max(0.004, t - lastMoveT);
        if (down) {
            velX = velX * 0.5 + (x - lastX) / dt * 0.5;
            velY = velY * 0.5 + (y - lastY) / dt * 0.5;
            double tx = x - downX, ty = y - downY;
            if (gesture == Gesture.PENDING && Math.hypot(tx, ty) > 6) decide(tx, ty);
            switch (gesture) {
                case SCROLL -> { if (current != null) current.scroll.dragBy(-(y - lastY)); }
                case HOME_BAR -> {
                    barDX = tx;
                    barDY = Math.max(0, -ty);
                    if (Math.hypot(velX, velY) > 90) barStillSince = t;
                    if (!barArmed && barDY > 55 && t - barStillSince > 0.22) { barArmed = true; haptic(); }
                }
                case BACK -> backDX = Math.max(0, tx);
                case NOTIF -> notifAnim = clamp01(ty / 360);
                case CONTROL -> ctrlAnim = clamp01(ty / 300);
                case PANEL_CLOSE -> {
                    if (notifTarget > 0) notifAnim = clamp01(1 + ty / 360);
                    if (ctrlTarget > 0) ctrlAnim = clamp01(1 + ty / 300);
                }
                case PAGES -> pageDrag = (page == 0 && tx > 0) || (page == 2 && tx < 0) ? tx * 0.3 : tx;
                case SWITCHER_PAN -> switcherPos = Math.max(-0.3, Math.min(Math.max(0, recents.size() - 1) + 0.3, switcherPanStart + tx / CARD_STEP));
                case CARD -> cardDY = Math.min(0, ty);
                case SLIDER -> ControlCenter.setSlider(slider, y);
                case ICON_DRAG -> { dragIconX = x; dragIconY = y; reorderTo(x, y); }
                case APP_DRAG -> { if (current != null) current.drag(tx, ty); }
                case PRESS -> { if (pressed != null) pressed.move(x, y); }
                default -> { }
            }
        }
        lastMoveT = t;
        lastX = x; lastY = y;
    }

    /** Premier mouvement franc : on décide de quel geste il s'agit selon l'endroit et la direction. */
    private void decide(double tx, double ty) {
        boolean vertical = Math.abs(ty) > Math.abs(tx);
        if (callShown && vertical && ty < 0 && downY > Ui.H - 70) { minimizeCall(); gesture = Gesture.NONE; return; }
        if (menuApp != null || callShown) { gesture = Gesture.NONE; return; }
        if (notifTarget > 0 || ctrlTarget > 0) { gesture = vertical && ty < 0 ? Gesture.PANEL_CLOSE : Gesture.NONE; return; }
        if (switcherTarget > 0) {
            if (vertical && ty < 0) {
                cardIdx = cardAt(downX, downY);
                gesture = cardIdx >= 0 ? Gesture.CARD : Gesture.NONE;
            } else if (!vertical) {
                switcherPanStart = switcherPos;
                gesture = Gesture.SWITCHER_PAN;
            } else gesture = Gesture.NONE;
            return;
        }
        if (downY > Ui.H - 28 && ty < 0) { gesture = Gesture.HOME_BAR; barStillSince = time(); barArmed = false; return; }
        if (current != null && downX < 22 && tx > 0 && !vertical) { gesture = Gesture.BACK; return; }
        if (downY < 46 && ty > 0) { gesture = downX < Ui.W * 0.55 ? Gesture.NOTIF : Gesture.CONTROL; return; }
        if (current != null && appAnim > 0.6 && current.dragStart(downX, downY, !vertical)) { gesture = Gesture.APP_DRAG; return; }
        if (current != null) { gesture = vertical ? Gesture.SCROLL : Gesture.NONE; return; }
        if (!jiggle && appAnim < 0.05) { gesture = vertical ? Gesture.NONE : Gesture.PAGES; return; }
        gesture = Gesture.NONE;
    }

    public void pointerLeave() { sameFrames = 0; ctx.mouseX = Double.NaN; ctx.mouseY = Double.NaN; homeCtx.mouseX = Double.NaN; homeCtx.mouseY = Double.NaN; }

    public void pointerDown(double x, double y) {
        sameFrames = 0;
        down = true;
        longFired = false;
        downX = lastX = x; downY = lastY = y;
        downT = lastMoveT = time();
        velX = velY = 0;
        gesture = Gesture.PENDING;
        if (ctrlTarget > 0 && ctrlAnim > 0.9) {
            int s = ControlCenter.sliderAt(x, y);
            if (s != 0) { slider = s; gesture = Gesture.SLIDER; ControlCenter.setSlider(s, y); return; }
        }
        if (current != null && appAnim > 0.6 && menuApp == null && notifTarget == 0 && ctrlTarget == 0 && switcherTarget == 0 && !callShown) {
            Ctx.Press p = ctx.findPress(x, y);
            if (p != null) { gesture = Gesture.PRESS; pressed = p; p.down(x, y); return; }
        }
        if (jiggle && current == null && notifTarget == 0 && ctrlTarget == 0 && page == 1) {
            String id = iconAt(x, y);
            if (id != null && grid.contains(id)) { gesture = Gesture.ICON_DRAG; dragIcon = id; dragIconX = x; dragIconY = y; }
        }
    }

    public void pointerUp(double x, double y) {
        sameFrames = 0;
        if (!down) return;
        down = false;
        Gesture g = gesture;
        gesture = Gesture.NONE;
        if (longFired) return;
        if (time() - lastMoveT > 0.1) { velX = 0; velY = 0; } // doigt arrêté avant de lâcher : pas d'élan
        switch (g) {
            case HOME_BAR -> endHomeBar();
            case BACK -> {
                if (backDX > 90 || velX > 600) { click(); back(); backDX = 0; }
            }
            case NOTIF -> notifTarget = notifAnim > 0.3 || velY > 500 ? 1 : 0;
            case CONTROL -> ctrlTarget = ctrlAnim > 0.3 || velY > 500 ? 1 : 0;
            case PANEL_CLOSE -> {
                if (notifTarget > 0) notifTarget = notifAnim < 0.75 || velY < -500 ? 0 : 1;
                if (ctrlTarget > 0) ctrlTarget = ctrlAnim < 0.75 || velY < -500 ? 0 : 1;
            }
            case PAGES -> {
                int old = page;
                if (pageDrag < -60 || velX < -500) page = Math.min(2, page + 1);
                else if (pageDrag > 60 || velX > 500) page = Math.max(0, page - 1);
                pageOffset -= pageDrag / Ui.W;
                pageDrag = 0;
                if (page != old) click();
            }
            case SCROLL -> { if (current != null) current.scroll.fling(-velY); }
            case SWITCHER_PAN -> switcherPos = Math.max(0, Math.min(Math.max(0, recents.size() - 1), Math.round(switcherPos + velX / CARD_STEP * 0.12)));
            case CARD -> {
                if ((cardDY < -110 || velY < -700) && cardIdx >= 0 && cardIdx < recents.size()) {
                    recents.remove(cardIdx);
                    switcherPos = Math.max(0, Math.min(switcherPos, recents.size() - 1));
                    haptic();
                }
                cardIdx = -1;
                cardDY = 0;
            }
            case SLIDER -> ControlCenter.sliderReleased(slider);
            case APP_DRAG -> { if (current != null) current.dragEnd(velX, velY); }
            case PRESS -> { Ctx.Press p = pressed; pressed = null; if (p != null) p.up(x, y, false); }
            case ICON_DRAG -> {
                if (Math.hypot(x - downX, y - downY) < 6) setJiggle(true); // simple clic : rien
                dragIcon = null;
            }
            case PENDING -> tap(x, y);
            default -> { }
        }
    }

    private void endHomeBar() {
        if (barArmed) {
            openSwitcher();
        } else if (current != null && (barDY > 60 || velY < -500)) {
            // L'app rétrécit vers son icône depuis la taille de la carte.
            double k = cardScale();
            double e = Math.max(0, Math.min(1, (Ui.W * k - 52) / (Ui.W - 52)));
            appAnim = 1 - Math.cbrt(1 - e);
            click();
            home();
            barDX = barDY = 0;
        } else if (current == null) {
            if (jiggle) setJiggle(false);
            else if (page != 1) page = 1;
        }
        barArmed = false;
    }

    private void tap(double x, double y) {
        ripples.add(new double[]{x, y, time()});
        if (menuApp != null) {
            Runnable a = menuCtx.find(x, y);
            menuApp = null;
            if (a != null) { click(); a.run(); }
            return;
        }
        if (ctrlTarget > 0) { run(ctrlCtx.find(x, y)); return; }
        if (notifTarget > 0) { run(notifCtx.find(x, y)); return; }
        if (switcherTarget > 0) {
            Runnable a = switcherCtx.find(x, y);
            if (a != null) a.run(); else switcherTarget = 0;
            return;
        }
        // Île (pastille verte) = retour à l'appel en cours
        if (callInBackground() && y < 42 && x > 70 && x < 210) { click(); callMinimized = false; return; }
        if (callShown && y > Ui.H - 22 && Math.abs(x - Ui.W / 2.0) < 70) { minimizeCall(); return; }
        // Bannière
        if (!banners.isEmpty() && y < 110 && banners.peekFirst().t0 >= 0) {
            Banner b = banners.removeFirst();
            click();
            open(b.app);
            if (b.onTap != null) b.onTap.run();
            return;
        }
        // Barre d'accueil (bas de l'écran) = retour à l'accueil
        if (current != null && y > Ui.H - 18 && Math.abs(x - Ui.W / 2.0) < 70) { click(); home(); return; }
        Runnable action = callShown ? callCtx.find(x, y) : (current != null && appAnim > 0.6 ? ctx : homeCtx).find(x, y);
        if (callShown) { run(action); return; }
        if (current != null && focus != null && action == null) focus = null;
        run(action);
    }

    private void run(Runnable action) {
        if (action != null) {
            click();
            action.run();
        }
    }

    /** Appui long : maintenu ~0,5 s sans bouger. */
    private void checkLongPress(double t) {
        if (!down || longFired || gesture != Gesture.PENDING || t - downT < 0.5) return;
        if (menuApp != null || notifTarget > 0 || ctrlTarget > 0 || switcherTarget > 0 || callShown) return;
        Runnable a = current != null ? (appAnim > 0.6 ? ctx.findLong(downX, downY) : null) : homeCtx.findLong(downX, downY);
        if (a != null) {
            longFired = true;
            haptic();
            a.run();
        }
    }

    public void scroll(double amount) {
        sameFrames = 0;
        if (switcherTarget > 0) { switcherPos = Math.max(0, Math.min(Math.max(0, recents.size() - 1), Math.round(switcherPos - Math.signum(amount)))); return; }
        if (current != null) current.onScroll(-amount * 40);
        else if (amount != 0 && notifTarget == 0 && ctrlTarget == 0) page = Math.max(0, Math.min(2, page + (amount < 0 ? 1 : -1)));
    }

    public boolean keyPressed(int key, int mods) {
        sameFrames = 0;
        if (callShown) {
            fr.zeffut.mcphone.client.net.Calls c = fr.zeffut.mcphone.client.net.Calls.get();
            if (key == InputConstants.KEY_RETURN && c.state() == fr.zeffut.mcphone.client.net.Calls.State.INCOMING) { c.answer(); return true; }
            if (key == InputConstants.KEY_ESCAPE && c.state() != fr.zeffut.mcphone.client.net.Calls.State.INCOMING && c.endReason() == null) { minimizeCall(); return callMinimized; }
            return false;
        }
        if (focus != null && focus.keyPressed(key, mods)) return true;
        if (current != null && current.keyPressed(key, mods)) return true;
        if (key == InputConstants.KEY_ESCAPE || key == InputConstants.KEY_BACKSPACE && focus == null) return back();
        return false;
    }

    /** Le clavier sert à écrire (champ du téléphone ou de l'app) : pas de raccourcis du jeu. */
    public boolean typing() { return focus != null || current != null && current.typing(); }

    public boolean charTyped(char c) {
        sameFrames = 0;
        if (focus != null) return focus.charTyped(c);
        if (current != null) return current.charTyped(c);
        return false;
    }

    private static double clamp01(double v) { return Math.max(0, Math.min(1, v)); }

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
            texture = new fr.zeffut.mcphone.compat.GpuTex(TEXTURE_ID, Ui.W * SCALE, Ui.H * SCALE);
            renderNow();
        }
        return TEXTURE_ID;
    }

    /**
     * Charge ce dont l'accueil a besoin, hors du thread de rendu : polices, fond d'écran, icônes, traductions.
     * Dessine aussi quelques images jetables, pour que Java charge et compile son moteur de dessin et de texte ici
     * plutôt que pendant l'animation de la première ouverture. Ne touche pas à l'état du téléphone.
     */
    public void preload() {
        List<App> apps = List.copyOf(this.apps);
        BufferedImage tmp = new BufferedImage(Ui.W * SCALE, Ui.H * SCALE, BufferedImage.TYPE_INT_ARGB);
        for (int i = 0; i < PRELOAD_FRAMES; i++) {
            Graphics2D g = tmp.createGraphics();
            try {
                setup(g, true);
                if (i == 0) Wallpapers.draw(g);
                Ui.fill(g, new Color(255, 255, 255, 140), 10, 500, 260, 72, 28);
                Ui.stroke(g, Color.WHITE, 228, 15, 23, 11, 3, 1f);
                Ui.circle(g, Color.WHITE, 140, 490, 3);
                for (App a : apps) {
                    Ui.drawImage(g, Ui.icon(a.id), 14, 142, 52, 52);
                    Ui.text(g, a.label(), 140, 208, Ui.font(400, 10.5f), Color.WHITE, Ui.Align.CENTER);
                }
                Ui.text(g, "0123456789:", 44, 27, Ui.font(600, 13), Color.WHITE);
                Ui.text(g, tr("GPS"), 28, 70, Ui.font(600, 10), Color.WHITE);
                Ui.text(g, "0123456789", 28, 92, Ui.font(700, 17), Color.WHITE);
            } finally {
                g.dispose();
            }
        }
    }

    /** Assez pour que Java compile le code de dessin ; moins d'une seconde en arrière-plan. */
    private static final int PRELOAD_FRAMES = 25;

    /** Appelé à chaque image de rendu du téléphone : redessine l'écran si nécessaire. */
    public void frame() {
        texture();
        long now = System.nanoTime();
        boolean live = current != null && current.id.equals("camera") || CallScreen.visible();
        boolean animating = down || gesture != Gesture.NONE || Math.abs(switcherAnim - switcherTarget) > 0.002
                || Math.abs(notifAnim - notifTarget) > 0.002 || Math.abs(ctrlAnim - ctrlTarget) > 0.002
                || Math.abs(pageOffset - page) > 0.002 || barDY > 0.5 || backDX > 0.5 || jiggle
                || current != null && current.animating();
        fr.zeffut.mcphone.client.VideoTextures.flush();
        try { fr.zeffut.mcphone.client.web.WebView.flushAll(); } catch (Throwable ignored) { } // sans le moteur web : rien à faire
        long interval = animating && PhoneState.isFocused() ? 16_000_000L : live ? 33_000_000L : PhoneState.isFocused() ? 33_000_000L : 66_000_000L;
        // Écran immobile (les dernières images étaient identiques) : on le redessine deux fois moins souvent.
        // Un changement s'affiche au plus une image plus tard, puis la cadence normale reprend aussitôt.
        if (!animating && sameFrames >= 2) interval *= 2;
        if (now - lastRender < interval) return;
        lastRender = now;
        renderNow();
    }

    private void animate(double dt) {
        double target = current != null ? 1 : 0;
        appAnim += (target - appAnim) * Math.min(1, dt * 11);
        if (Math.abs(target - appAnim) < 0.004) { appAnim = target; if (target == 0) closing = null; }
        if (current != null) current.scroll.update(dt);
        double k = Math.min(1, dt * 12);
        if (gesture != Gesture.NOTIF && gesture != Gesture.PANEL_CLOSE) notifAnim += (notifTarget - notifAnim) * k;
        if (gesture != Gesture.CONTROL && gesture != Gesture.PANEL_CLOSE) ctrlAnim += (ctrlTarget - ctrlAnim) * k;
        switcherAnim += (switcherTarget - switcherAnim) * k;
        if (gesture != Gesture.PAGES) pageOffset += (page - pageOffset) * Math.min(1, dt * 10);
        if (gesture != Gesture.HOME_BAR) { barDX *= Math.exp(-dt * 14); barDY *= Math.exp(-dt * 14); if (barDY < 0.5) barDY = 0; }
        if (gesture != Gesture.BACK) { backDX *= Math.exp(-dt * 14); if (backDX < 0.5) backDX = 0; }
        if (gesture != Gesture.CARD) cardDY *= Math.exp(-dt * 14);
        menuAnim += ((menuApp != null ? 1 : 0) - menuAnim) * Math.min(1, dt * 16);
    }

    /**
     * Zone de l'écran (en points, après transformations) où une image est affichée par la carte graphique
     * sous l'écran « percé » : viseur en direct (image du jeu) ou vidéo reçue en FaceTime.
     * rect = x, y, w, h, u0, v0, u1, v1 ; flipV : image du jeu (première ligne en bas) ;
     * round = cadre arrondi propre à l'image (x, y, w, h, rayon, en points d'écran) ou null.
     */
    public record Hole(Identifier texture, double[] rect, boolean flipV, double[] round) {}

    /** Trous de l'image affichée (remplis par l'app pendant son dessin). */
    public volatile List<Hole> holes = List.of();
    private List<Hole> nextHoles = new ArrayList<>();

    /**
     * Demande le viseur en direct dans un rectangle de l'app (repère courant de {@code g}). Le rectangle
     * est « percé » dans l'image de l'écran, et l'image du jeu est dessinée dessous par la carte graphique.
     */
    public boolean live(Graphics2D g, double x, double y, double w, double h) { return live(g, x, y, w, h, 0); }

    /** Idem, avec des coins arrondis (rayon en points de l'app). */
    public boolean live(Graphics2D g, double x, double y, double w, double h, double radius) {
        fr.zeffut.mcphone.client.LiveView.want();
        if (!fr.zeffut.mcphone.client.LiveView.ready()) return false;
        return hole(g, fr.zeffut.mcphone.client.LiveView.ID, fr.zeffut.mcphone.client.LiveView.aspect(), x, y, w, h, true, radius);
    }

    /** Vidéo reçue d'un participant (texture GPU), recadrée pour remplir le rectangle ; false si pas encore d'image. */
    public boolean video(Graphics2D g, int slot, double x, double y, double w, double h) {
        int[] sz = fr.zeffut.mcphone.client.VideoTextures.size(slot);
        if (sz == null) return false;
        return hole(g, fr.zeffut.mcphone.client.VideoTextures.id(slot), sz[0] / (double) Math.max(1, sz[1]), x, y, w, h, false, 0);
    }

    /** Texture GPU quelconque (ex. page web), recadrée pour remplir le rectangle. */
    public boolean texture(Graphics2D g, Identifier tex, double aspect, double x, double y, double w, double h) {
        return hole(g, tex, aspect, x, y, w, h, false, 0);
    }

    private boolean hole(Graphics2D g, Identifier tex, double a, double x, double y, double w, double h, boolean flipV, double radius) {
        java.awt.geom.Rectangle2D px = g.getTransform().createTransformedShape(new java.awt.geom.Rectangle2D.Double(x, y, w, h)).getBounds2D();
        // L'image est dessinée à l'échelle SCALE : on revient en points d'écran.
        java.awt.geom.Rectangle2D r = new java.awt.geom.Rectangle2D.Double(px.getX() / SCALE, px.getY() / SCALE, px.getWidth() / SCALE, px.getHeight() / SCALE);
        Composite old = g.getComposite();
        g.setComposite(AlphaComposite.Clear);
        g.fill(radius > 0 ? new RoundRectangle2D.Double(x, y, w, h, radius * 2, radius * 2) : new java.awt.geom.Rectangle2D.Double(x, y, w, h));
        g.setComposite(old);
        // Recadrage « cover » : on garde le centre de l'image.
        double ra = r.getWidth() / Math.max(1e-6, r.getHeight());
        double u0 = 0, u1 = 1, v0 = 0, v1 = 1;
        if (ra < a) { double k = ra / a; u0 = (1 - k) / 2; u1 = 1 - u0; }
        else { double k = a / ra; v0 = (1 - k) / 2; v1 = 1 - v0; }
        // Ce qui dépasse du cadre visible (ex. carte du multitâche arrondie) est rogné.
        java.awt.geom.Rectangle2D vis = r.createIntersection(new java.awt.geom.Rectangle2D.Double(0, 0, Ui.W, Ui.H));
        if (vis.isEmpty()) return true;
        double fu = (u1 - u0) / r.getWidth(), fv = (v1 - v0) / r.getHeight();
        nextHoles.add(new Hole(tex, new double[]{vis.getX(), vis.getY(), vis.getWidth(), vis.getHeight(),
                u0 + (vis.getX() - r.getX()) * fu, v0 + (vis.getY() - r.getY()) * fv,
                u0 + (vis.getMaxX() - r.getX()) * fu, v0 + (vis.getMaxY() - r.getY()) * fv}, flipV,
                radius > 0 ? new double[]{r.getX(), r.getY(), r.getWidth(), r.getHeight(), radius * r.getWidth() / Math.max(1e-6, w)} : null));
        return true;
    }

    private void renderNow() {
        nextHoles = new ArrayList<>();
        double t = time();
        double dt = Math.min(0.1, Math.max(0, t - lastTime));
        lastTime = t;
        ctx.time = homeCtx.time = t;
        ctx.interactive = PhoneState.isFocused();
        animate(dt);
        checkLongPress(t);
        // Doigt immobile sur la barre d'accueil après l'avoir remontée : on « arme » le multitâche.
        if (gesture == Gesture.HOME_BAR && !barArmed && barDY > 55 && t - Math.max(lastMoveT, barStillSince) > 0.22) { barArmed = true; haptic(); }

        boolean card = current != null && gesture == Gesture.HOME_BAR || current != null && barDY > 0.5;
        // L'accueil n'est dessiné que s'il peut se voir : une app ouverte en plein écran, opaque et immobile
        // le recouvre entièrement (même découpe aux coins arrondis), le dessiner serait du travail perdu.
        boolean drawHome = !appCoversHome(card);
        Graphics2D g = image.createGraphics();
        try {
            int[] wall = drawHome ? wallpaperLayer() : null;
            if (wall != null) {
                // Effacement + fond d'écran en une copie : l'image du fond déjà dessinée (et découpée) est recopiée.
                int[] px = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
                System.arraycopy(wall, 0, px, 0, px.length);
                setup(g, false);
            } else {
                setup(g, true);
            }

            homeCtx.begin(g);
            if (drawHome) renderHome(g, homeCtx, wall == null);

            App shown = current != null ? current : closing;
            boolean light;
            if (card) {
                renderAppCard(g, current);
                ctx.begin(g);
                light = Wallpapers.isDark();
            } else {
                if (shown != null && appAnim > 0.001) drawApp(g, shown, appAnim);
                light = shown != null && appAnim > 0.5 ? shown.lightStatusBar() : Wallpapers.isDark();
            }
            if (switcherAnim > 0.003) {
                switcherCtx.begin(g);
                renderSwitcher(g, switcherCtx, switcherAnim);
                light = true;
            }
            updateCallMinimized();
            callShown = CallScreen.visible() && !callMinimized;
            if (callShown) {
                callCtx.time = t;
                callCtx.begin(g);
                CallScreen.render(g, callCtx);
                light = true;
            }
            if (menuAnim > 0.003 && menuApp != null) {
                menuCtx.begin(g);
                renderMenu(g, menuCtx, menuAnim);
            }
            if (notifAnim > 0.003) {
                notifCtx.begin(g);
                NotificationCenter.render(g, notifCtx, this, notifAnim);
                if (notifAnim > 0.5) light = true;
            }
            if (ctrlAnim > 0.003) {
                ctrlCtx.begin(g);
                ControlCenter.render(g, ctrlCtx, this, ctrlAnim);
                if (ctrlAnim > 0.5) light = true;
            }
            renderStatusBar(g, light ? Color.WHITE : new Color(0x1C1C1E));
            if (notifAnim < 0.5 && switcherAnim < 0.5) renderHomeIndicator(g, light ? Color.WHITE : new Color(0x1C1C1E));
            renderBanner(g, t);
            renderToast(g, t);
            renderRipples(g, t);
        } catch (Exception e) {
            PhoneMod.LOG.error("Erreur de rendu de l'écran du téléphone", e);
        } finally {
            g.dispose();
        }
        // Les images dessinées sous l'écran (vidéo, viseur) sont découpées selon les coins arrondis par
        // PhoneRenderer.roundedStrips : les coins restent transparents, comme sur l'accueil.
        boolean changed = texture.uploadArgbIfChanged(((DataBufferInt) image.getRaster().getDataBuffer()).getData(), false);
        sameFrames = changed ? 0 : sameFrames + 1;
        holes = nextHoles;
    }

    /** Prépare le dessin de l'écran : effacement (si demandé), qualité, échelle et coins arrondis. */
    private static void setup(Graphics2D g, boolean clear) {
        if (clear) {
            g.setComposite(AlphaComposite.Src);
            g.setColor(new Color(0, 0, 0, 0));
            g.fillRect(0, 0, Ui.W * SCALE, Ui.H * SCALE);
            g.setComposite(AlphaComposite.SrcOver);
        }
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.scale(SCALE, SCALE);
        g.clip(SCREEN_CLIP);
    }

    /** Fond d'écran de l'accueil déjà dessiné sur une image effacée, comme au début de chaque image de l'écran. */
    private BufferedImage wallLayer, wallSrc;
    private boolean wallDark;

    private int[] wallpaperLayer() {
        BufferedImage src = Wallpapers.current();
        boolean dark = Ui.dark();
        if (wallLayer == null || wallSrc != src || wallDark != dark) {
            if (wallLayer == null) wallLayer = new BufferedImage(Ui.W * SCALE, Ui.H * SCALE, BufferedImage.TYPE_INT_ARGB);
            Graphics2D c = wallLayer.createGraphics();
            try {
                setup(c, true);
                Wallpapers.draw(c);
            } finally {
                c.dispose();
            }
            wallSrc = src;
            wallDark = dark;
        }
        return ((DataBufferInt) wallLayer.getRaster().getDataBuffer()).getData();
    }

    /** L'app ouverte recouvre-t-elle tout l'écran d'accueil (ouverte, immobile, fond opaque, sans geste en cours) ? */
    private boolean appCoversHome(boolean card) {
        return !card && current != null && appAnim >= 1 && backDX <= 0.5 && current.background().getAlpha() == 255;
    }

    private void drawApp(Graphics2D g, App app, double p) {
        double e = 1 - Math.pow(1 - p, 3);
        // Le cadre de l'app grandit depuis l'icône jusqu'à l'écran entier.
        double x = lerp(animFrom.getX(), 0, e), y = lerp(animFrom.getY(), 0, e);
        double w = lerp(animFrom.getWidth(), Ui.W, e), h = lerp(animFrom.getHeight(), Ui.H, e);
        double r = lerp(12, CORNER, e);
        if (backDX > 0.5 && app == current) {
            // Geste retour : l'app glisse vers la droite, l'accueil apparaît dessous.
            Ui.fill(g, new Color(0, 0, 0, (int) (90 * (1 - backDX / Ui.W))), 0, 0, Ui.W, Ui.H, 0);
            for (int i = 0; i < 8; i++) Ui.fill(g, new Color(0, 0, 0, 10), backDX - i * 1.5, 0, i * 1.5, Ui.H, 0);
            x += backDX;
        }
        fullScreenClip = true; // appelé depuis renderNow : la découpe courante est celle de l'écran
        try {
            drawAppFrame(g, app, x, y, w, h, r, p < 0.999 ? Math.min(1, p * 1.6) : 1, ctx);
        } finally {
            fullScreenClip = false;
        }
    }

    /** La découpe courante du dessin est exactement celle de l'écran (coins arrondis). */
    private boolean fullScreenClip;

    /** Dessine une app dans un cadre arrondi (mise à l'échelle). */
    private void drawAppFrame(Graphics2D g, App app, double x, double y, double w, double h, double r, double alpha, Ctx c) {
        AffineTransform old = g.getTransform();
        Shape oldClip = g.getClip();
        Composite oldComp = g.getComposite();
        // App en plein écran : son cadre est exactement la découpe de l'écran, déjà en place (pas de recoupe).
        if (!(fullScreenClip && x == 0 && y == 0 && w == Ui.W && h == Ui.H && r == CORNER))
            g.clip(new RoundRectangle2D.Double(x, y, w, h, r * 2, r * 2));
        Ui.fill(g, app.background(), x, y, w, h, 0);
        g.translate(x, y);
        g.scale(w / Ui.W, h / Ui.H);
        if (alpha < 0.999) g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) alpha));
        c.begin(g);
        try {
            app.render(g, c);
        } catch (Exception ex) {
            PhoneMod.LOG.error("Erreur de rendu de l'app {}", app.id, ex);
        }
        g.setComposite(oldComp);
        g.setTransform(old);
        g.setClip(oldClip);
    }

    private double cardScale() { return Math.max(0.42, 1 - barDY / 620); }

    /** Pendant le glisser depuis la barre d'accueil : l'app devient une carte qui suit le doigt. */
    private void renderAppCard(Graphics2D g, App app) {
        double k = cardScale();
        double w = Ui.W * k, h = Ui.H * k;
        double x = (Ui.W - w) / 2 + barDX * 0.8;
        double y = Ui.H - barDY * 0.9 - h;
        Ui.fill(g, new Color(0, 0, 0, (int) (70 * (1 - k))), 0, 0, Ui.W, Ui.H, 0);
        Ui.fill(g, new Color(0, 0, 0, 50), x + 2, y + 4, w, h, CORNER);
        drawAppFrame(g, app, x, y, w, h, CORNER, 1, scratch);
        if (barArmed) Ui.stroke(g, new Color(255, 255, 255, 120), x, y, w, h, CORNER, 1.5f);
    }

    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }

    // ---- Multitâche -------------------------------------------------------------------------------

    private int cardAt(double x, double y) {
        for (int i = 0; i < recents.size(); i++) {
            double cx = Ui.W / 2.0 + (switcherPos - i) * CARD_STEP;
            double cy = Ui.H / 2.0 + 12;
            if (Math.abs(x - cx) < CARD_W / 2 && Math.abs(y - cy) < CARD_H / 2) return i;
        }
        return -1;
    }

    private void renderSwitcher(Graphics2D g, Ctx c, double anim) {
        double e = 1 - Math.pow(1 - anim, 3);
        Ui.fill(g, new Color(18, 18, 22, (int) (215 * e)), 0, 0, Ui.W, Ui.H, 0);
        c.button(0, 0, Ui.W, Ui.H, () -> switcherTarget = 0);
        if (recents.isEmpty()) {
            Ui.text(g, tr("Aucune app récente"), Ui.W / 2.0, Ui.H / 2.0, Ui.font(600, 15), Ui.alpha(Color.WHITE, e), Ui.Align.CENTER);
            return;
        }
        // Des plus anciennes (à gauche) à la plus récente, pour que la plus récente soit dessinée au-dessus.
        for (int i = recents.size() - 1; i >= 0; i--) {
            String id = recents.get(i);
            App app = byId.get(id);
            if (app == null) continue;
            double cx = Ui.W / 2.0 + (switcherPos - i) * CARD_STEP;
            if (cx < -CARD_W || cx > Ui.W + CARD_W) continue;
            double cy = Ui.H / 2.0 + 12 + (i == cardIdx ? cardDY : 0);
            // Entrée : les cartes partent de la taille de l'écran.
            double w = lerp(Ui.W, CARD_W, e), h = lerp(Ui.H, CARD_H, e);
            double x = lerp(Ui.W / 2.0 + (switcherPos - i) * Ui.W, cx, e) - w / 2, y = lerp(Ui.H / 2.0, cy, e) - h / 2;
            Ui.fill(g, new Color(0, 0, 0, 70), x + 2, y + 5, w, h, 24);
            drawAppFrame(g, app, x, y, w, h, lerp(CORNER, 24, e), 1, scratch);
            Ui.drawImage(g, Ui.icon(id), x + 4, y - 30, 22, 22);
            Ui.text(g, app.label(), x + 32, y - 14, Ui.font(600, 12), Ui.alpha(Color.WHITE, e));
            Rectangle2D r = new Rectangle2D.Double(x, y, w, h);
            c.button(x, y - 34, w, h + 34, () -> { click(); open(id, r); });
        }
    }

    // ---- Menu d'appui long ------------------------------------------------------------------------

    private void openMenu(String id) {
        if (jiggle) return;
        menuApp = id;
        menuRect = iconRects.get(id);
        menuAnim = 0;
    }

    private void renderMenu(Graphics2D g, Ctx c, double anim) {
        App app = byId.get(menuApp);
        if (app == null || menuRect == null) return;
        double e = 1 - Math.pow(1 - anim, 3);
        Ui.fill(g, new Color(0, 0, 0, (int) (110 * e)), 0, 0, Ui.W, Ui.H, 0);
        c.button(0, 0, Ui.W, Ui.H, () -> menuApp = null);
        double s = 52 * (1 + 0.12 * e);
        double ix = menuRect.getCenterX() - s / 2, iy = menuRect.getCenterY() - s / 2;
        Ui.drawImage(g, Ui.icon(menuApp), ix, iy, s, s);

        List<App.Shortcut> items = new ArrayList<>(app.shortcuts());
        items.add(0, new App.Shortcut(tr("Ouvrir"), "arrow", () -> open(app.id)));
        if (grid.contains(app.id)) items.add(new App.Shortcut(tr("Modifier l'écran d'accueil"), "grid", () -> setJiggle(true)));
        double mw = 214, rowH = 40, mh = items.size() * rowH;
        boolean below = iy + s + 10 + mh < Ui.H - 30;
        double mx = Math.max(10, Math.min(Ui.W - 10 - mw, menuRect.getCenterX() - mw / 2));
        double my = below ? iy + s + 10 : iy - 10 - mh;
        Composite old = g.getComposite();
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) e));
        Color bg = Ui.dark() ? new Color(44, 44, 46, 245) : new Color(248, 248, 250, 245);
        Ui.fill(g, new Color(0, 0, 0, 40), mx + 1, my + 3, mw, mh, 14);
        Ui.fill(g, bg, mx, my, mw, mh, 14);
        for (int i = 0; i < items.size(); i++) {
            App.Shortcut it = items.get(i);
            double ry = my + i * rowH;
            if (i > 0) Ui.fill(g, Ui.separator(), mx, ry, mw, 0.6, 0);
            Ui.text(g, it.label(), mx + 14, ry + 25, Ui.font(400, 13), Ui.text());
            Ui.glyph(g, it.glyph(), Ui.text(), mx + mw - 32, ry + 11, 18);
            c.button(mx, ry, mw, rowH, it.action());
        }
        g.setComposite(old);
    }

    // ---- Accueil --------------------------------------------------------------------------------

    /** wallpaper = false : le fond d'écran est déjà dans l'image (copie de {@link #wallpaperLayer()}). */
    private void renderHome(Graphics2D g, Ctx c, boolean wallpaper) {
        if (wallpaper) Wallpapers.draw(g);
        // La police de secours (chinois, japonais…) dépend de la langue : noms à recalculer si elle change.
        String lang = I18n.code();
        if (!lang.equals(labelLang)) { gridLabels.clear(); libraryLabels.clear(); labelLang = lang; }
        boolean darkWall = Wallpapers.isDark();
        Color label = darkWall ? Color.WHITE : new Color(0x1C1C1E);
        double off = pageOffset - pageDrag / Ui.W;
        for (int p = 0; p < 3; p++) {
            double dx = (p - off) * Ui.W;
            if (Math.abs(dx) >= Ui.W) continue;
            AffineTransform old = g.getTransform();
            g.translate(dx, 0);
            switch (p) {
                case 0 -> renderWidgets(g, c, darkWall);
                case 1 -> renderMainPage(g, c, darkWall, label);
                default -> renderLibrary(g, c, darkWall, label);
            }
            g.setTransform(old);
        }
        // Points de page
        double dy = Ui.H - 20 - 72;
        for (int p = 0; p < 3; p++) {
            boolean on = Math.round(off) == p;
            Ui.circle(g, darkWall ? new Color(255, 255, 255, on ? 230 : 110) : new Color(0, 0, 0, on ? 170 : 70), Ui.W / 2.0 + (p - 1) * 12, dy - 12, 3);
        }
        // Dock (fixe)
        Ui.fill(g, new Color(255, 255, 255, darkWall ? 50 : 140), 10, dy, 260, 72, 28);
        for (int i = 0; i < dock.size(); i++) {
            double cx = 10 + 260 / 4.0 * i + 260 / 8.0;
            drawIcon(g, c, dock.get(i), cx - 26, dy + 10, 52, 0);
        }
        if (jiggle) {
            Ui.fill(g, new Color(255, 255, 255, 210), Ui.W - 64, 44, 50, 26, 13);
            Ui.text(g, tr("OK"), Ui.W - 39, 62, Ui.font(700, 13), new Color(0x1C1C1E), Ui.Align.CENTER);
            c.button(Ui.W - 70, 38, 62, 38, () -> setJiggle(false));
        }
    }

    private void renderMainPage(Graphics2D g, Ctx c, boolean darkWall, Color label) {
        // Widget GPS
        GpsApp gps = app("gps");
        Ui.fill(g, new Color(255, 255, 255, darkWall ? 46 : 184), 14, 50, 252, 76, 20);
        Ui.text(g, tr("GPS"), 28, 70, Ui.font(600, 10), Ui.ACCENT);
        Color wt = darkWall ? Color.WHITE : new Color(0x1C1C1E);
        Ui.text(g, Ui.ellipsize(g, gps.placeName(), Ui.font(600, 17), 220), 28, 92, Ui.font(600, 17), wt);
        Ui.text(g, gps.coordsLine(), 28, 111, Ui.font(400, 11), darkWall ? new Color(0xDDDDE2) : new Color(0x3A3A3F));
        if (!jiggle) c.button(14, 50, 252, 76, () -> open("gps"));

        double cw = 252 / 4.0;
        for (int i = 0; i < grid.size(); i++) {
            String id = grid.get(i);
            App app = byId.get(id);
            double cx = 14 + cw * (i % 4) + cw / 2;
            double y = 142 + (i / 4) * 86;
            if (id.equals(dragIcon)) continue;
            double rot = jiggle ? Math.sin(time() * 18 + i * 1.7) * 0.035 : 0;
            drawIcon(g, c, id, cx - 26, y, 52, rot);
            { LabelFit lb = labelFit(gridLabels, g, app.label(), 10.5f, 60); Ui.text(g, lb.text(), cx, y + 66, lb.font(), label, Ui.Align.CENTER); }
        }
        if (dragIcon != null) {
            Ui.drawImage(g, Ui.icon(dragIcon), dragIconX - 30, dragIconY - 30, 60, 60);
        }
    }

    /** Nom d'app sous une icône : police réduite pour tenir, sinon coupé avec « … » (calculé une fois par nom). */
    private record LabelFit(String text, java.awt.Font font) {}
    private final Map<String, LabelFit> gridLabels = new HashMap<>(), libraryLabels = new HashMap<>();
    private String labelLang;

    private static LabelFit labelFit(Map<String, LabelFit> cache, Graphics2D g, String label, float size, double maxW) {
        LabelFit f = cache.get(label);
        if (f == null) {
            if (cache.size() > 256) cache.clear();
            java.awt.Font lf = Ui.fit(g, label, 400, size, 8.5f, maxW);
            f = new LabelFit(Ui.ellipsize(g, label, lf, maxW), lf);
            cache.put(label, f);
        }
        return f;
    }

    private void renderWidgets(Graphics2D g, Ctx c, boolean darkWall) {
        Color glass = new Color(255, 255, 255, darkWall ? 46 : 184);
        Color fg = darkWall ? Color.WHITE : new Color(0x1C1C1E);
        Color fg2 = darkWall ? new Color(0xDDDDE2) : new Color(0x3A3A3F);
        String date = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern(I18n.tr("EEEE d MMMM"), I18n.locale()));
        Ui.text(g, Character.toUpperCase(date.charAt(0)) + date.substring(1), 18, 70, Ui.font(600, 14), fg2);
        Ui.text(g, clock(), 18, 112, Ui.font(700, 42), fg);

        // Musique (large)
        MusicApp music = app("music");
        double y = 132;
        Ui.fill(g, glass, 14, y, 252, 92, 20);
        Ui.drawImage(g, Ui.icon("music"), 28, y + 16, 34, 34);
        String title = music.nowPlaying();
        Ui.text(g, Ui.ellipsize(g, title == null ? tr("Aucune lecture") : title, Ui.font(600, 15), 150), 74, y + 32, Ui.font(600, 15), fg);
        Ui.text(g, music.isPlaying() ? tr("En lecture") : tr("Musique"), 74, y + 49, Ui.font(400, 11), fg2);
        c.button(14, y, 160, 92, () -> open("music"));
        Ui.glyph(g, music.isPlaying() ? "pause" : "play", fg, 190, y + 56, 22);
        c.button(180, y + 46, 40, 40, music::toggle);
        Ui.glyph(g, "next", fg, 228, y + 56, 22);
        c.button(220, y + 46, 40, 40, () -> music.next(1));

        // Banque + Messages (petits)
        y += 104;
        fr.zeffut.mcphone.client.net.Online on = fr.zeffut.mcphone.client.net.Online.get();
        Ui.fill(g, new Color(0x1E8E3E), 14, y, 120, 120, 20);
        Ui.text(g, tr("MineBanque"), 28, y + 26, Ui.font(600, 11), new Color(255, 255, 255, 210));
        Ui.text(g, on.me != null ? BankApp.money(on.balance) : "—", 28, y + 70, Ui.font(700, 18), Color.WHITE);
        Ui.text(g, on.me != null ? on.me.number() : tr("Hors ligne"), 28, y + 98, Ui.font(400, 10), new Color(255, 255, 255, 190));
        c.button(14, y, 120, 120, () -> open("bank"));

        int unread = on.unreadTotal();
        Ui.fill(g, glass, 146, y, 120, 120, 20);
        Ui.drawImage(g, Ui.icon("messages"), 160, y + 14, 30, 30);
        Ui.text(g, String.valueOf(unread), 160, y + 86, Ui.font(700, 30), fg);
        Ui.text(g, unread > 1 ? tr("non lus") : tr("non lu"), 160, y + 104, Ui.font(400, 11), fg2);
        c.button(146, y, 120, 120, () -> open("messages"));

        // Météo / heure du jeu
        y += 132;
        Ui.fill(g, new Color(0x3A7BD5), 14, y, 252, 60, 20);
        Ui.drawImage(g, Ui.icon("weather"), 26, y + 13, 34, 34);
        Ui.text(g, tr("Heure du jeu %s", clockGame()), 72, y + 28, Ui.font(600, 14), Color.WHITE);
        Ui.text(g, weatherLine(), 72, y + 45, Ui.font(400, 11), new Color(255, 255, 255, 210));
        c.button(14, y, 252, 60, () -> open("weather"));
    }

    private static String weatherLine() {
        var level = Minecraft.getInstance().level;
        if (level == null) return "—";
        if (level.isThundering()) return tr("Orage");
        if (level.isRaining()) return tr("Pluie");
        return tr("Ciel dégagé");
    }

    private void renderLibrary(Graphics2D g, Ctx c, boolean darkWall, Color label) {
        Ui.fill(g, new Color(255, 255, 255, darkWall ? 40 : 150), 14, 50, 252, 34, 17);
        Ui.text(g, tr("Bibliothèque d'apps"), Ui.W / 2.0, 72, Ui.font(600, 13), label, Ui.Align.CENTER);
        List<App> sorted = new ArrayList<>(apps);
        sorted.sort(Comparator.comparing(a -> a.label().toLowerCase(I18n.locale())));
        double cw = 252 / 4.0;
        for (int i = 0; i < sorted.size(); i++) {
            App app = sorted.get(i);
            double cx = 14 + cw * (i % 4) + cw / 2;
            double y = 100 + (i / 4) * 80;
            Ui.drawImageCached(g, Ui.icon(app.id), cx - 23, y, 46, 46);
            { LabelFit lb = labelFit(libraryLabels, g, app.label(), 10, 58); Ui.text(g, lb.text(), cx, y + 60, lb.font(), label, Ui.Align.CENTER); }
            c.button(cx - 26, y - 2, 52, 52, () -> open(app.id));
        }
    }

    private String iconAt(double x, double y) {
        for (var e : iconRects.entrySet()) if (e.getValue().contains(x, y) && grid.contains(e.getKey())) return e.getKey();
        return null;
    }

    /** Mode édition : déplace l'icône tirée vers la case la plus proche. */
    private void reorderTo(double x, double y) {
        if (dragIcon == null) return;
        double cw = 252 / 4.0;
        int col = (int) Math.max(0, Math.min(3, Math.floor((x - 14) / cw)));
        int row = (int) Math.max(0, Math.floor((y - 142) / 86));
        int idx = Math.min(grid.size() - 1, row * 4 + col);
        int cur = grid.indexOf(dragIcon);
        if (cur >= 0 && idx != cur) {
            grid.remove(cur);
            grid.add(idx, dragIcon);
        }
    }

    private void drawIcon(Graphics2D g, Ctx c, String id, double x, double y, double s, double rot) {
        boolean hover = c.hover(x, y, s, s) && current == null && !jiggle;
        double grow = hover ? 2 : 0;
        AffineTransform old = g.getTransform();
        if (rot != 0) g.rotate(rot, x + s / 2, y + s / 2);
        Ui.drawImageCached(g, Ui.icon(id), x - grow, y - grow, s + grow * 2, s + grow * 2);
        g.setTransform(old);
        // Les rectangles servent aux animations et à l'édition : seulement pour la page d'accueil visible.
        if (Math.abs(pageOffset - 1) < 0.5) {
            Point2D p = old.transform(new Point2D.Double(x, y), null);
            iconRects.put(id, new Rectangle2D.Double(p.getX() / SCALE, p.getY() / SCALE, s, s));
        }
        Integer b = id.equals("messages") ? Integer.valueOf(fr.zeffut.mcphone.client.net.Online.get().unreadTotal()) : badges.get(id);
        if (b != null && b > 0 && !jiggle) {
            String txt = b > 99 ? "99+" : String.valueOf(b);
            double bw = Math.max(20, Ui.width(g, txt, Ui.font(600, 11)) + 10);
            Ui.fill(g, new Color(0xFF3B30), x + s - bw + 6, y - 6, bw, 20, 10);
            Ui.text(g, txt, x + s - bw / 2 + 6, y + 8, Ui.font(600, 11), Color.WHITE, Ui.Align.CENTER);
        }
        if (jiggle) return;
        c.button(x, y, s, s, () -> open(id));
        c.longPress(x, y, s, s, () -> openMenu(id));
    }

    private void renderToast(Graphics2D g, double t) {
        if (toast == null) return;
        double age = t - toastT;
        if (age > 2) { toast = null; return; }
        double a = Math.min(1, Math.min(age, 2 - age) / 0.2);
        double w = Ui.width(g, toast, Ui.font(600, 12)) + 30;
        Ui.fill(g, new Color(30, 30, 32, (int) (225 * a)), (Ui.W - w) / 2, Ui.H - 120, w, 32, 16);
        Ui.text(g, toast, Ui.W / 2.0, Ui.H - 99, Ui.font(600, 12), Ui.alpha(Color.WHITE, a), Ui.Align.CENTER);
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
        // Dynamic Island (élargie avec une pastille verte quand un appel tourne en arrière-plan)
        if (callInBackground()) {
            var c2 = fr.zeffut.mcphone.client.net.Calls.get();
            Ui.fill(g, Color.BLACK, 84, 10, 112, 24, 12);
            Ui.glyph(g, c2.video() ? "video" : "call", Ui.GREEN, 94, 15, 14);
            String d = c2.state() == fr.zeffut.mcphone.client.net.Calls.State.ACTIVE
                    ? String.format("%d:%02d", c2.seconds() / 60, c2.seconds() % 60) : "···";
            Ui.text(g, d, 186, 27, Ui.font(600, 12), Ui.GREEN, Ui.Align.RIGHT);
        } else {
            Ui.fill(g, Color.BLACK, 100, 10, 80, 24, 12);
            // Pastille orange : une page web écoute le micro du téléphone.
            boolean mic = false;
            try { mic = fr.zeffut.mcphone.client.web.WebView.anyMic(); } catch (Throwable ignored) { }
            if (mic) Ui.fill(g, new Color(0xFF9F0A), 166, 19, 6, 6, 3);
        }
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
        if (b.t0 < 0) { banners.removeFirst(); b = new Banner(b.app, b.title, b.body, t, b.onTap); banners.addFirst(b); }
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
}
