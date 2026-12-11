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
