package fr.zeffut.mcphone.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Images reçues en FaceTime, une texture par participant : envoyées telles quelles à la carte graphique
 * (au lieu d'être redessinées en Java2D dans l'écran du téléphone à chaque image du jeu).
 */
public final class VideoTextures {
    private static final Map<Integer, BufferedImage> PENDING = new ConcurrentHashMap<>();
    private static final Map<Integer, Tex> TEX = new HashMap<>();
    private static volatile boolean clear;
    private static final java.util.List<Object[]> RETIRED = new java.util.ArrayList<>();

    private VideoTextures() {}

    /** Nouvelle image d'un participant (n'importe quel thread). */
    public static void submit(int slot, BufferedImage img) {
        if (img != null && img.getType() == BufferedImage.TYPE_INT_RGB) PENDING.put(slot, img);
    }

    /** Fin d'appel : libère les textures (au prochain rendu). */
    public static void clearAll() { PENDING.clear(); clear = true; }

    private static int generation;

    /** Texture actuelle de ce participant (une nouvelle à chaque changement de taille, sans trou d'affichage). */
    public static Identifier id(int slot) {
        Tex t = TEX.get(slot);
        return t == null ? PhoneMod.id("video_" + slot) : t.id;
    }

    /** Taille de l'image affichée pour ce participant, ou null s'il n'y en a pas encore. */
    public static int[] size(int slot) {
        Tex t = TEX.get(slot);
        return t == null ? null : new int[]{t.w, t.h};
    }

    /** Thread de rendu : envoie les nouvelles images à la carte graphique. */
    public static void flush() {
        var tm = Minecraft.getInstance().getTextureManager();
        if (clear) {
            clear = false;
            for (Tex t : TEX.values()) tm.release(t.id);
            TEX.clear();
        }
        long now = System.currentTimeMillis();
        RETIRED.removeIf(r -> { if ((long) r[1] > now) return false; tm.release((Identifier) r[0]); return true; });
        if (PENDING.isEmpty()) return;
        for (Integer slot : PENDING.keySet().toArray(new Integer[0])) {
            BufferedImage img = PENDING.remove(slot);
            if (img == null) continue;
            try {
                Tex t = TEX.get(slot);
                if (t == null || t.w != img.getWidth() || t.h != img.getHeight()) {
                    // Nouvelle taille : la nouvelle texture est remplie avant de remplacer l'ancienne (pas de clignotement).
                    Tex n = new Tex(img.getWidth(), img.getHeight(), PhoneMod.id("video_" + slot + "_" + (++generation)));
                    tm.register(n.id, n);
                    n.set(img);
                    TEX.put(slot, n);
                    if (t != null) RETIRED.add(new Object[]{t.id, System.currentTimeMillis() + 1000}); // l'écran peut encore la montrer un instant
                    continue;
                }
                t.set(img);
            } catch (Exception e) {
                PhoneMod.LOG.debug("Image vidéo non affichée : {}", e.toString());
            }
        }
    }

    static final class Tex extends DynamicTexture {
        final int w, h;
        final Identifier id;

        Tex(int w, int h, Identifier id) {
            super(() -> "mcphone video", w, h, false);
            this.w = w;
            this.h = h;
            this.id = id;
            this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        }

        void set(BufferedImage img) {
            NativeImage px = getPixels();
            int[] src = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
            long ptr = px.getPointer();
            for (int i = 0; i < src.length; i++) {
                int p = src[i];
                MemoryUtil.memPutInt(ptr + i * 4L, 0xFF000000 | ((p >> 16) & 0xFF) | (p & 0xFF00) | ((p & 0xFF) << 16));
            }
            upload();
        }
    }
}
