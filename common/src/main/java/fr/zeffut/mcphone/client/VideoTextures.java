package fr.zeffut.mcphone.client;

import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.compat.GpuTex;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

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
    private static final Map<Integer, GpuTex> TEX = new HashMap<>();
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
        GpuTex t = TEX.get(slot);
        return t == null ? PhoneMod.id("video_" + slot) : t.id();
    }

    /** Taille de l'image affichée pour ce participant, ou null s'il n'y en a pas encore. */
    public static int[] size(int slot) {
        GpuTex t = TEX.get(slot);
        return t == null ? null : new int[]{t.width(), t.height()};
    }

    /** Thread de rendu : envoie les nouvelles images à la carte graphique. */
    public static void flush() {
        if (clear) {
            clear = false;
            for (GpuTex t : TEX.values()) t.close();
            TEX.clear();
        }
        long now = System.currentTimeMillis();
        RETIRED.removeIf(r -> { if ((long) r[1] > now) return false; ((GpuTex) r[0]).close(); return true; });
        if (PENDING.isEmpty()) return;
        for (Integer slot : PENDING.keySet().toArray(new Integer[0])) {
            BufferedImage img = PENDING.remove(slot);
            if (img == null) continue;
            try {
                GpuTex t = TEX.get(slot);
                int[] px = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
                if (t == null || t.width() != img.getWidth() || t.height() != img.getHeight()) {
                    // Nouvelle taille : la nouvelle texture est remplie avant de remplacer l'ancienne (pas de clignotement).
                    GpuTex n = new GpuTex(PhoneMod.id("video_" + slot + "_" + (++generation)), img.getWidth(), img.getHeight());
                    n.uploadArgb(px, true);
                    TEX.put(slot, n);
                    if (t != null) RETIRED.add(new Object[]{t, System.currentTimeMillis() + 1000}); // l'écran peut encore la montrer un instant
                    continue;
                }
                t.uploadArgb(px, true);
            } catch (Exception e) {
                PhoneMod.LOG.debug("Image vidéo non affichée : {}", e.toString());
            }
        }
    }
}
