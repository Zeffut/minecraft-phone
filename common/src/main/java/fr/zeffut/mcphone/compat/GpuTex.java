package fr.zeffut.mcphone.compat;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
//#if MC>=26.4
//$$ import com.mojang.renderpearl.api.GpuFormat;
//$$ import com.mojang.renderpearl.api.textures.GpuTexture;
//$$ import net.minecraft.client.renderer.texture.ExternalTextureProvider;
//$$ import net.minecraft.client.renderer.texture.TextureResources;
//#else
import net.minecraft.client.renderer.texture.DynamicTexture;
//#endif

/**
 * Texture remplie par le processeur (pixels RGBA en mémoire native) puis envoyée à la carte graphique,
 * enregistrée sous un identifiant. Cache les différences d'API entre les versions du jeu.
 */
public final class GpuTex {
    private final Identifier id;
    private final int width, height;
    //#if MC>=26.4
    //$$ private final NativeImage pixels;
    //$$ private final TextureResources res;
    //#else
    private final DynamicTexture tex;

    private static final class Dyn extends DynamicTexture {
        Dyn(Identifier id, int w, int h) {
            super(id::toString, w, h, true);
            sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        }
    }
    //#endif

    /** Crée la texture et l'enregistre sous {@code id} (filtrage linéaire, bords non répétés). */
    public GpuTex(Identifier id, int w, int h) {
        this.id = id;
        this.width = w;
        this.height = h;
        //#if MC>=26.4
        //$$ pixels = new NativeImage(w, h, true);
        //$$ var device = RenderSystem.getDevice();
        //$$ GpuTexture t = device.createTexture(id::toString, GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
        //$$         GpuFormat.RGBA8_UNORM, w, h, 1, 1);
        //$$ res = new TextureResources(t, device.createTextureView(t), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
        //$$ Minecraft.getInstance().getTextureManager().registerProvider(id, new ExternalTextureProvider(res));
        //#else
        tex = new Dyn(id, w, h);
        Minecraft.getInstance().getTextureManager().register(id, tex);
        //#endif
    }

    public Identifier id() { return id; }
    public int width() { return width; }
    public int height() { return height; }

    /** Adresse des pixels (4 octets par pixel : R, G, B, A), à remplir avant {@link #upload()}. */
    public long pixels() {
        //#if MC>=26.4
        //$$ return pixels.getPointer();
        //#else
        return tex.getPixels().getPointer();
        //#endif
    }

    /** Envoie les pixels à la carte graphique (thread de rendu). */
    public void upload() {
        //#if MC>=26.4
        //$$ pixels.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), res.texture());
        //#else
        tex.upload();
        //#endif
    }

    /** Tampon de conversion partagé par toutes les textures (une conversion à la fois). */
    private static int[] scratch = new int[0];
    /** uploadArgbIfChanged : les pixels en mémoire native sont ceux de la dernière image envoyée, à telle date. */
    private boolean sent;
    private long sentAt;

    /** Copie une image ARGB (BufferedImage TYPE_INT_ARGB/RGB) dans les pixels puis l'envoie à la carte graphique. */
    public void uploadArgb(int[] src, boolean opaque) {
        copy(src, opaque, false);
    }

    /**
     * Comme {@link #uploadArgb}, mais n'envoie rien si l'image est identique à la dernière envoyée (écran immobile) ;
     * la renvoie quand même au moins une fois par seconde, par sécurité. Retourne false si l'image n'a pas changé.
     */
    public boolean uploadArgbIfChanged(int[] src, boolean opaque) {
        return copy(src, opaque, true);
    }

    private boolean copy(int[] src, boolean opaque, boolean skipSame) {
        long now = System.nanoTime();
        boolean changed = true;
        synchronized (GpuTex.class) {
            int n = Math.min(src.length, width * height);
            if (scratch.length < n) scratch = new int[n];
            convert(src, scratch, n, opaque);
            java.nio.IntBuffer dst = org.lwjgl.system.MemoryUtil.memIntBuffer(pixels(), n);
            if (skipSame && sent && dst.mismatch(java.nio.IntBuffer.wrap(scratch, 0, n)) < 0) {
                changed = false;
                if (now - sentAt < 1_000_000_000L) return false;
            } else {
                dst.put(0, scratch, 0, n);
            }
        }
        upload();
        sent = true;
        sentAt = now;
        return changed;
    }

    /** ARGB -> octets R, G, B, A en mémoire (entier natif petit-boutiste 0xAABBGGRR). Boucle simple : vectorisée par la JVM. */
    private static void convert(int[] src, int[] out, int n, boolean opaque) {
        int a = opaque ? 0xFF000000 : 0;
        for (int i = 0; i < n; i++) {
            int p = src[i] | a;
            out[i] = (p & 0xFF00FF00) | ((p >> 16) & 0xFF) | ((p & 0xFF) << 16);
        }
    }

    /** Libère la texture (thread de rendu). */
    public void close() {
        Minecraft.getInstance().getTextureManager().release(id);
        //#if MC>=26.4
        //$$ res.close();
        //$$ pixels.close();
        //#endif
    }
}
