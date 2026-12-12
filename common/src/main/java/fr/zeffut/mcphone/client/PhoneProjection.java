package fr.zeffut.mcphone.client;

import com.mojang.blaze3d.systems.RenderSystem;
import fr.zeffut.mcphone.client.ui.Ui;
import fr.zeffut.mcphone.mixin.GameRendererAccessor;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * Convertit la position de la souris (écran de jeu) en coordonnées sur l'écran du téléphone 3D.
 * La matrice complète (projection x vue x pose du téléphone) est capturée à chaque image de rendu ;
 * on lance un rayon depuis la souris et on l'intersecte avec le plan de l'écran.
 */
public final class PhoneProjection {
    private static final Matrix4f MVP = new Matrix4f();
    private static final Matrix4f INV = new Matrix4f();
    private static boolean valid;

    private PhoneProjection() {}

    /** Appelé pendant le rendu, avec la pose du repère local du téléphone. */
    public static void capture(Matrix4f pose) {
        Matrix4f proj = ((GameRendererAccessor) Minecraft.getInstance().gameRenderer).mcphone$hudProjection().getMatrix(new Matrix4f());
        MVP.set(proj).mul(new Matrix4f(RenderSystem.getModelViewStack())).mul(pose);
        MVP.invert(INV);
        valid = true;
    }

    /** Inverse : point de l'écran du téléphone -> position normalisée (0..1) dans la fenêtre. */
    public static double[] toWindow(double px, double py) {
        if (!valid) return null;
        float[] r = PhoneRenderer.screenRect();
        float lx = (float) (r[0] + (r[2] - r[0]) * px / Ui.W), ly = (float) (r[1] + (r[3] - r[1]) * py / Ui.H);
        Vector4f v = MVP.transform(new Vector4f(lx, ly, PhoneRenderer.screenZ(), 1f));
        return new double[]{(v.x / v.w + 1) / 2, (1 - v.y / v.w) / 2};
    }

    /**
     * @param nx position horizontale de la souris, 0 (gauche) .. 1 (droite)
     * @param ny position verticale, 0 (haut) .. 1 (bas)
     * @return {x, y} en points de l'écran du téléphone, ou null si hors du plan
     */
    public static double[] toScreen(double nx, double ny) {
        if (!valid) return null;
        float cx = (float) (nx * 2 - 1), cy = (float) (1 - ny * 2);
        Vector4f a = INV.transform(new Vector4f(cx, cy, 0.1f, 1f));
        Vector4f b = INV.transform(new Vector4f(cx, cy, 0.6f, 1f));
        a.div(a.w); b.div(b.w);
        float z = PhoneRenderer.screenZ();
        float dz = b.z - a.z;
        if (Math.abs(dz) < 1e-7f) return null;
        float t = (z - a.z) / dz;
        float lx = a.x + (b.x - a.x) * t, ly = a.y + (b.y - a.y) * t;
        // Repère local -> points de l'écran.
        float[] r = PhoneRenderer.screenRect(); // x0, y0 (haut gauche), x1, y1 (bas droite) en local
        double px = (lx - r[0]) / (r[2] - r[0]) * Ui.W;
        double py = (ly - r[1]) / (r[3] - r[1]) * Ui.H;
        return new double[]{px, py};
    }
}
