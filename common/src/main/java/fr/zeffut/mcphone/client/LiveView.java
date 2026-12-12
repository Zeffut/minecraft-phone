package fr.zeffut.mcphone.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;

/**
 * Viseur en direct au FPS du jeu : à chaque image, l'image du monde est copiée sur la carte graphique
 * (sans passer par le processeur) dans une texture affichée sur l'écran du téléphone.
 */
public final class LiveView extends AbstractTexture {
    public static final Identifier ID = PhoneMod.id("live_view");
    private static LiveView instance;
    private static long wanted;
    private static boolean failed;
    private int width, height;

    private LiveView() {
        sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
    }

    /** À appeler tant qu'un aperçu en direct est affiché. */
    public static void want() { wanted = System.currentTimeMillis(); }

    /** Le viseur GPU est-il disponible (sinon : aperçu par capture, plus lent) ? */
    public static boolean ready() {
        return !failed && instance != null && instance.texture != null;
    }

    public static boolean wanted() { return System.currentTimeMillis() - wanted < 400; }

    /** Largeur / hauteur de l'image du jeu. */
    public static double aspect() {
        return instance == null || instance.height == 0 ? 16 / 9.0 : (double) instance.width / instance.height;
    }

    /** Appelé après le dessin du monde, avant la main et l'interface. */
    static void onWorldRendered(RenderTarget target) {
        if (failed || !wanted()) return;
        try {
            GpuTexture src = target.getColorTexture();
            if (src == null) return;
            if (instance == null) {
                instance = new LiveView();
                Minecraft.getInstance().getTextureManager().register(ID, instance);
            }
            instance.ensure(src, target.width, target.height);
            RenderSystem.getDevice().createCommandEncoder()
                    .copyTextureToTexture(src, instance.texture, 0, 0, 0, 0, 0, target.width, target.height);
        } catch (Throwable t) {
            failed = true;
            PhoneMod.LOG.warn("Viseur GPU indisponible, retour à la capture classique", t);
        }
    }

    /** Débogage : copie le contenu actuel du viseur dans une image. */
    public static void debugDump(java.util.function.Consumer<java.awt.image.BufferedImage> cb) {
        if (instance == null || instance.texture == null) { cb.accept(null); return; }
        FrameGrabber.captureTexture(instance.texture, instance.width, instance.height, cb);
    }

    private void ensure(GpuTexture src, int w, int h) {
        if (texture != null && w == width && h == height) return;
        releaseTextures();
        var device = RenderSystem.getDevice();
        texture = device.createTexture(() -> "mcphone live view",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_TEXTURE_BINDING, src.getFormat(), w, h, 1, 1);
        textureView = device.createTextureView(texture);
        width = w;
        height = h;
    }
}
