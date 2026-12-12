package fr.zeffut.mcphone.compat;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTexture;

/** Petites différences d'API de rendu entre les versions du jeu. */
public final class Gpu {
    private Gpu() {}

    /** Copie une texture dans un tampon, puis appelle {@code done} quand la copie est terminée. */
    public static void copyTextureToBuffer(GpuTexture tex, GpuBuffer buffer, Runnable done) {
        var enc = RenderSystem.getDevice().createCommandEncoder();
        //#if MC>=26.4
        //$$ enc.copyTextureToBuffer(tex, buffer, 0L, 0);
        //$$ RenderSystem.queueFencedTask(done);
        //#else
        enc.copyTextureToBuffer(tex, buffer, 0L, done, 0);
        //#endif
    }

    /** Variante pour une zone de la texture. */
    public static void copyTextureToBuffer(GpuTexture tex, GpuBuffer buffer, Runnable done, int x, int y, int w, int h) {
        var enc = RenderSystem.getDevice().createCommandEncoder();
        //#if MC>=26.4
        //$$ enc.copyTextureToBuffer(tex, buffer, 0L, 0, x, y, w, h);
        //$$ RenderSystem.queueFencedTask(done);
        //#else
        enc.copyTextureToBuffer(tex, buffer, 0L, done, 0, x, y, w, h);
        //#endif
    }
}
