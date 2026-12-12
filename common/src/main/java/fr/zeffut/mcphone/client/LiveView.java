package fr.zeffut.mcphone.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTexture;
import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.compat.ExtTex;
import net.minecraft.resources.Identifier;

/**
 * Viseur en direct au FPS du jeu : à chaque image, l'image du monde est copiée sur la carte graphique
 * (sans passer par le processeur) dans une texture affichée sur l'écran du téléphone.
 */
public final class LiveView {
    public static final Identifier ID = PhoneMod.id("live_view");
    private static final ExtTex TEX = new ExtTex(ID);
    private static long wanted;
    private static boolean failed;

    private LiveView() {}

    /** À appeler tant qu'un aperçu en direct est affiché. */
    public static void want() { wanted = System.currentTimeMillis(); }

    /** Le viseur GPU est-il disponible (sinon : aperçu par capture, plus lent) ? */
    public static boolean ready() {
        return !failed && TEX.texture() != null;
    }

    public static boolean wanted() { return System.currentTimeMillis() - wanted < 400; }

    /** Largeur / hauteur de l'image du jeu. */
    public static double aspect() {
        return TEX.height() == 0 ? 16 / 9.0 : (double) TEX.width() / TEX.height();
    }

    /** Appelé après le dessin du monde, avant la main et l'interface. */
    static void onWorldRendered(RenderTarget target) {
        if (failed || !wanted()) return;
        try {
            GpuTexture src = target.getColorTexture();
            if (src == null) return;
            TEX.ensure(src, target.width, target.height);
            RenderSystem.getDevice().createCommandEncoder()
                    .copyTextureToTexture(src, TEX.texture(), 0, 0, 0, 0, 0, target.width, target.height);
        } catch (Throwable t) {
            failed = true;
            PhoneMod.LOG.warn("Viseur GPU indisponible, retour à la capture classique", t);
        }
    }

    /** Débogage : copie le contenu actuel du viseur dans une image. */
    public static void debugDump(java.util.function.Consumer<java.awt.image.BufferedImage> cb) {
        if (TEX.texture() == null) { cb.accept(null); return; }
        FrameGrabber.captureTexture(TEX.texture(), TEX.width(), TEX.height(), cb);
    }
}
