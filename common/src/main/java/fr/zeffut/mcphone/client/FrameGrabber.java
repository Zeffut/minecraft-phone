package fr.zeffut.mcphone.client;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTexture;
import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

/**
 * Capture l'image du jeu (le monde, avant que la main / le téléphone et l'interface soient dessinés).
 * Sert au viseur et aux photos de l'appareil photo, et à l'image envoyée pendant un FaceTime.
 */
public final class FrameGrabber {
    /** Rapport largeur / hauteur de l'écran du téléphone (portrait). */
    public static final double PORTRAIT = 280.0 / 597.0;

    private static volatile BufferedImage preview;
    private static long previewWanted;
    private static boolean previewInFlight;
    private static long lastPreview;
    private static int previewHeight = 300;
    private static Consumer<BufferedImage> photoRequest;
    private static long streamWanted;
    private static int streamHeight = 288;
    private static Consumer<BufferedImage> streamConsumer;
    private static boolean streamInFlight;
    private static long lastStream;

    /** Flux d'images (FaceTime) : à appeler régulièrement tant qu'on en veut. */
    public static void wantStream(int height, Consumer<BufferedImage> consumer) {
        streamWanted = System.currentTimeMillis();
        streamHeight = height;
        streamConsumer = consumer;
    }

    private FrameGrabber() {}

    /** À appeler à chaque image tant qu'on veut un aperçu en direct (cadré en portrait). */
    public static void wantPreview(int height) {
        previewWanted = System.currentTimeMillis();
        previewHeight = height;
    }

    public static BufferedImage preview() { return preview; }

    /** Demande une capture pleine résolution (paysage, image entière) ; callback sur le thread de rendu. */
    public static void takePhoto(Consumer<BufferedImage> callback) { photoRequest = callback; }

    /** Photo + profondeur (mode Portrait). depth = distance en blocs par pixel de l'image, ou null si indisponible. */
    public interface DepthPhoto { void accept(BufferedImage img, float[] depth); }
    private static DepthPhoto depthRequest;
    private static boolean depthFailed;

    public static void takePhotoWithDepth(DepthPhoto callback) { depthRequest = callback; }

    private static Consumer<BufferedImage> sliceRequest;
    private static double sliceFrac;
    private static int sliceHeight;

    /** Bande verticale centrale de l'image (fraction de la largeur), hauteur ramenée à height pixels (panorama). */
    public static void grabSlice(double widthFrac, int height, Consumer<BufferedImage> callback) {
        sliceFrac = widthFrac; sliceHeight = height; sliceRequest = callback;
    }

    /** Appelé par le rendu de la main, juste après le dessin du monde. */
    public static void onWorldRendered() {
        try {
            Minecraft mc = Minecraft.getInstance();
            RenderTarget target = mc.gameRenderer.mainRenderTarget();
            LiveView.onWorldRendered(target);
            if (photoRequest != null) {
                Consumer<BufferedImage> cb = photoRequest;
                photoRequest = null;
                capture(target, 0, 0, target.width, target.height, Math.max(target.width, target.height), cb);
            }
            if (depthRequest != null) {
                DepthPhoto cb = depthRequest;
                depthRequest = null;
                captureWithDepth(mc, target, cb);
            }
            if (sliceRequest != null) {
                Consumer<BufferedImage> cb = sliceRequest;
                sliceRequest = null;
                int w = Math.max(1, (int) Math.round(target.width * sliceFrac));
                // Pleine hauteur, sans réduction (une réduction arrondirait la largeur des bandes fines).
                capture(target, (target.width - w) / 2, 0, w, target.height, Math.max(w, target.height), cb);
            }
            long now = System.currentTimeMillis();
            if (now - previewWanted < 500 && !previewInFlight && now - lastPreview > 30) {
                lastPreview = now;
                previewInFlight = true;
                int h = target.height;
                int w = Math.min(target.width, (int) (h * PORTRAIT));
                int x = (target.width - w) / 2;
                capture(target, x, 0, w, h, previewHeight, img -> { preview = img; previewInFlight = false; });
            }
            if (now - streamWanted < 500 && !streamInFlight && now - lastStream > 120 && streamConsumer != null) {
                lastStream = now;
                streamInFlight = true;
                int h = target.height;
                int w = Math.min(target.width, (int) (h * PORTRAIT));
                int x = (target.width - w) / 2;
                Consumer<BufferedImage> c = streamConsumer;
                capture(target, x, 0, w, h, streamHeight, img -> { streamInFlight = false; c.accept(img); });
            }
        } catch (Exception e) {
            previewInFlight = false;
            streamInFlight = false;
            PhoneMod.LOG.debug("Capture d'image impossible", e);
        }
    }

    private static void captureWithDepth(Minecraft mc, RenderTarget target, DepthPhoto cb) {
        int maxSide = Math.max(target.width, target.height);
        GpuTexture depth = target.getDepthTexture();
        if (depthFailed || depth == null) {
            capture(target, 0, 0, target.width, target.height, maxSide, img -> cb.accept(img, null));
            return;
        }
        float far = Math.max(mc.options.getEffectiveRenderDistance() * 64f, 256f), near = 0.05f;
        boolean zeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
        BufferedImage[] color = new BufferedImage[1];
        float[][] dep = new float[1][];
        int[] left = {2};
        Runnable done = () -> { if (--left[0] == 0) cb.accept(color[0], color[0] == null ? null : resample(dep[0], target.width, target.height, color[0])); };
        capture(target, 0, 0, target.width, target.height, maxSide, img -> { color[0] = img; done.run(); });
        try {
            int w = target.width, h = target.height;
            String fmt = depth.getFormat().name();
            int px = depth.getFormat().blockSize();
            GpuBuffer buffer = RenderSystem.getDevice().createBuffer(() -> "mcphone depth", GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, (long) w * h * px);
            RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(depth, buffer, 0L, () -> {
                try (GpuBufferSlice.MappedView view = buffer.map(true, false)) {
                    ByteBuffer data = view.data().order(java.nio.ByteOrder.nativeOrder());
                    float[] out = new float[w * h];
                    for (int y = 0; y < h; y++) {
                        int row = (h - 1 - y) * w; // GL : lignes de bas en haut
                        for (int x = 0; x < w; x++) {
                            int o = (x + row) * px;
                            double d;
                            if (fmt.startsWith("D32_FLOAT")) d = data.getFloat(o);
                            else if (fmt.startsWith("D24")) d = (data.getInt(o) >>> 8) / 16777215.0;
                            else if (fmt.startsWith("D16")) d = (data.getShort(o) & 0xFFFF) / 65535.0;
                            else throw new IllegalStateException(fmt);
                            double z = zeroToOne ? near * far / (far - d * (far - near))
                                    : 2 * near * far / (far + near - (2 * d - 1) * (far - near));
                            out[y * w + x] = (float) Math.min(far, Math.max(near, z));
                        }
                    }
                    dep[0] = out;
                } catch (Exception e) {
                    depthFailed = true;
                    PhoneMod.LOG.warn("Profondeur indisponible pour le mode Portrait", e);
                } finally {
                    buffer.close();
                }
                done.run();
            }, 0, 0, 0, w, h);
        } catch (Throwable t) {
            depthFailed = true;
            PhoneMod.LOG.warn("Profondeur indisponible pour le mode Portrait", t);
            done.run();
        }
    }

    /** Ramène la carte de profondeur (w x h, ordre écran) à la taille de l'image. */
    private static float[] resample(float[] d, int w, int h, BufferedImage img) {
        if (d == null) return null;
        int ow = img.getWidth(), oh = img.getHeight();
        if (ow == w && oh == h) return d;
        float[] out = new float[ow * oh];
        for (int y = 0; y < oh; y++) {
            int sy = Math.min(h - 1, (int) ((y + 0.5) * h / oh));
            for (int x = 0; x < ow; x++) out[y * ow + x] = d[sy * w + Math.min(w - 1, (int) ((x + 0.5) * w / ow))];
        }
        return out;
    }

    static void captureTexture(GpuTexture tex, int w, int h, Consumer<BufferedImage> cb) {
        captureTex(tex, 0, 0, w, h, 400, cb);
    }

    /**
     * Copie une zone de l'image (coordonnées GL, origine en bas à gauche pour y) vers une BufferedImage
     * dont le plus grand côté fait au plus maxSide pixels.
     */
    private static void capture(RenderTarget target, int x, int y, int w, int h, int maxSide, Consumer<BufferedImage> cb) {
        captureTex(target.getColorTexture(), x, y, w, h, maxSide, cb);
    }

    private static void captureTex(GpuTexture tex, int x, int y, int w, int h, int maxSide, Consumer<BufferedImage> cb) {
        if (tex == null || w <= 0 || h <= 0) { cb.accept(null); return; }
        int px = tex.getFormat().blockSize();
        GpuBuffer buffer = RenderSystem.getDevice().createBuffer(() -> "mcphone capture", GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, (long) w * h * px);
        CommandEncoder enc = RenderSystem.getDevice().createCommandEncoder();
        enc.copyTextureToBuffer(tex, buffer, 0L, () -> {
            BufferedImage out = null;
            try (GpuBufferSlice.MappedView view = buffer.map(true, false)) {
                ByteBuffer data = view.data();
                double s = Math.min(1.0, (double) maxSide / Math.max(w, h));
                int ow = Math.max(1, (int) (w * s)), oh = Math.max(1, (int) (h * s));
                out = new BufferedImage(ow, oh, BufferedImage.TYPE_INT_RGB);
                int[] dst = ((java.awt.image.DataBufferInt) out.getRaster().getDataBuffer()).getData();
                for (int oy = 0; oy < oh; oy++) {
                    int sy = h - 1 - (int) ((oy + 0.5) / s); // GL : lignes de bas en haut
                    if (sy < 0) sy = 0;
                    for (int ox = 0; ox < ow; ox++) {
                        int sx = Math.min(w - 1, (int) ((ox + 0.5) / s));
                        int p = data.getInt((sx + sy * w) * px);
                        dst[oy * ow + ox] = ((p & 0xFF) << 16) | (p & 0xFF00) | ((p >> 16) & 0xFF);
                    }
                }
            } catch (Exception e) {
                PhoneMod.LOG.debug("Lecture de capture impossible", e);
            } finally {
                buffer.close();
            }
            cb.accept(out);
        }, 0, x, y, w, h);
    }
}
