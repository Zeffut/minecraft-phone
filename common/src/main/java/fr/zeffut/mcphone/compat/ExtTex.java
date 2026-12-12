package fr.zeffut.mcphone.compat;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
//#if MC>=26.4
//$$ import net.minecraft.client.renderer.texture.ExternalTextureProvider;
//$$ import net.minecraft.client.renderer.texture.TextureResources;
//#else
import net.minecraft.client.renderer.texture.AbstractTexture;
//#endif

/**
 * Texture de la carte graphique créée par le mod (copiée directement sur le GPU), enregistrée sous un
 * identifiant pour être dessinée comme une texture normale. Cache les différences d'API entre versions.
 */
public final class ExtTex {
    private final Identifier id;
    private GpuTexture texture;
    private int width, height;
    //#if MC>=26.4
    //$$ private TextureResources res;
    //#else
    private Holder holder;

    private static final class Holder extends AbstractTexture {
        Holder(GpuTexture t) {
            texture = t;
            textureView = RenderSystem.getDevice().createTextureView(t);
            sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        }
    }
    //#endif

    public ExtTex(Identifier id) { this.id = id; }

    public GpuTexture texture() { return texture; }
    public int width() { return width; }
    public int height() { return height; }

    /** (Re)crée la texture si la taille ou le format change (thread de rendu). */
    public void ensure(com.mojang.renderpearl.api.textures.GpuTexture like, int w, int h) {
        if (texture != null && w == width && h == height) return;
        release();
        var device = RenderSystem.getDevice();
        texture = device.createTexture(() -> id.toString(),
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_TEXTURE_BINDING, like.getFormat(), w, h, 1, 1);
        width = w;
        height = h;
        //#if MC>=26.4
        //$$ res = new TextureResources(texture, device.createTextureView(texture), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
        //$$ Minecraft.getInstance().getTextureManager().registerProvider(id, new ExternalTextureProvider(res));
        //#else
        holder = new Holder(texture);
        Minecraft.getInstance().getTextureManager().register(id, holder);
        //#endif
    }

    public void release() {
        if (texture == null) return;
        Minecraft.getInstance().getTextureManager().release(id);
        //#if MC>=26.4
        //$$ res.close();
        //$$ res = null;
        //#else
        holder = null;
        //#endif
        texture = null;
    }
}
