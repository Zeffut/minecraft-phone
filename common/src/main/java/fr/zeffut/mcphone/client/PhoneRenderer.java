package fr.zeffut.mcphone.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.player.PlayerModelPart;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Dessine le téléphone tenu dans la main droite en première personne.
 *
 * Repère « vue » : x vers la droite, y vers le haut, -z devant la caméra (même repère que
 * {@code ItemInHandRenderer}). Le téléphone est un pavé aux coins arrondis, généré en code, texturé avec
 * l'atlas {@code textures/phone/phone.png} (face avant = écran + bordure, face arrière, tranche).
 */
public final class PhoneRenderer {
    public static final Identifier TEXTURE = PhoneMod.id("textures/phone/phone.png");
    private static final RenderType BODY = RenderTypes.entityCutout(TEXTURE);

    // ---- Dimensions du téléphone (unités de vue ≈ blocs) ------------------------------------
    public static final float HEIGHT = 0.40f;
    static final float WIDTH = HEIGHT * (480f / 992f);
    static final float DEPTH = 0.018f;
    static final float RADIUS = WIDTH * 0.17f;
    private static final int CORNER_SEGMENTS = 8;

    // ---- Atlas (1024 x 1024) ------------------------------------------------------------------
    private static final float ATLAS = 1024f;
    private static final float FRONT_U0 = 0, FRONT_V0 = 0, FRONT_U1 = 480, FRONT_V1 = 992;
    private static final float BACK_U0 = 512, BACK_V0 = 0, BACK_U1 = 992, BACK_V1 = 992;
    private static final float SIDE_U = 1008, SIDE_V = 8;

    // ---- Pose en main (position finale) -------------------------------------------------------
    static float POS_X = 0.27f, POS_Y = -0.035f, POS_Z = -0.52f; // assez haut pour rester au-dessus des barres du HUD (armure, faim) même avec des mods de HUD
    static float ROT_X = -4f, ROT_Y = -12f, ROT_Z = -6f;
    /** Pose « regarder de près » : au centre, plus près, bien face à la caméra. */
    static float FOCUS_X = 0.0f, FOCUS_Y = -0.015f, FOCUS_Z = -0.36f;
    static float FOCUS_ROT_X = 0f, FOCUS_ROT_Y = 0f, FOCUS_ROT_Z = 0f;
    /** Part des mouvements physiques conservée en mode « de près » (plus stable pour lire l'écran). */
    static float FOCUS_MOTION = 0.35f;

    /** Position de départ (sous l'écran) pour l'animation de sortie. */
    static float HIDDEN_DY = -0.62f, HIDDEN_DX = 0.10f, HIDDEN_ROT_X = 55f, HIDDEN_ROT_Z = -25f;

    // ---- Bras (repère local du téléphone) -------------------------------------------------
    static float ARM_SCALE = 0.85f;
    static Vector3f ARM_HAND = new Vector3f(0.045f, -0.185f, -0.17f);
    static Vector3f ARM_DIR = new Vector3f(0.45f, -0.80f, 0.40f); // de la main vers l'épaule
    static float ARM_ROLL = 200f;

    private static float[] outline;

    // ---- Écran (zone de l'atlas couverte par l'affichage dynamique) -----------------------------
    private static final float SCREEN_U0 = 14, SCREEN_V0 = 14, SCREEN_U1 = 466, SCREEN_V1 = 978;
    private static final float SCREEN_LIFT = 0.0006f;

    /** Rectangle de l'écran dans le repère local du téléphone : x0, y0 (haut gauche), x1, y1 (bas droite). */
    static float[] screenRect() {
        return new float[]{(SCREEN_U0 / FRONT_U1 - 0.5f) * WIDTH, (0.5f - SCREEN_V0 / FRONT_V1) * HEIGHT,
                (SCREEN_U1 / FRONT_U1 - 0.5f) * WIDTH, (0.5f - SCREEN_V1 / FRONT_V1) * HEIGHT};
    }

    static float screenZ() { return DEPTH / 2f + SCREEN_LIFT * 4f; }

    private PhoneRenderer() {}

    /** Rendu complet du téléphone et du bras pour l'image courante. */
    public static void render(float partialTick, PoseStack poseStack, SubmitNodeCollector collector,
                              LocalPlayer player, int light) {
        float up = PhoneState.phoneUp();
        if (up <= 0.001f && !PhoneState.isOpen()) return;
        float hidden = 1f - up;
        float f = PhoneState.focus();
        float m = lerp(1f, FOCUS_MOTION, f);
        // Petit arc pendant la transition : le téléphone remonte légèrement en venant au centre.
        float arc = (float) Math.sin(f * Math.PI) * 0.03f;

        fr.zeffut.mcphone.client.data.PhoneData.Settings cfg = fr.zeffut.mcphone.client.data.PhoneData.get().settings;
        poseStack.pushPose();
        // Pose tenue <-> pose « de près », + mouvement physique, interpolée depuis la position cachée.
        poseStack.translate(
                lerp(POS_X + cfg.handX, FOCUS_X, f) + hidden * HIDDEN_DX + PhoneMotion.xOffset * m,
                lerp(POS_Y + cfg.handY, FOCUS_Y, f) + arc + hidden * HIDDEN_DY + PhoneMotion.yOffset * m,
                lerp(POS_Z, FOCUS_Z, f) + PhoneMotion.zOffset * m);
        fr.zeffut.mcphone.compat.Pose.rot(poseStack, Axis.YP, lerp(ROT_Y, FOCUS_ROT_Y, f) + PhoneMotion.yawOffset * m);
        fr.zeffut.mcphone.compat.Pose.rot(poseStack, Axis.XP, lerp(ROT_X, FOCUS_ROT_X, f) + hidden * HIDDEN_ROT_X + PhoneMotion.pitchOffset * m);
        fr.zeffut.mcphone.compat.Pose.rot(poseStack, Axis.ZP, lerp(ROT_Z, FOCUS_ROT_Z, f) + hidden * HIDDEN_ROT_Z + PhoneMotion.rollOffset * m);
        // Réglages Mod Menu : taille et position en main (la vue « de près » reste au centre).
        float scale = lerp(cfg.handScale, 1f, f);
        if (scale != 1f) poseStack.scale(scale, scale, scale);

        submitPhone(poseStack, collector, light);
        submitScreen(poseStack, collector);
        PhoneProjection.capture(new org.joml.Matrix4f(poseStack.last().pose()));
        if (!player.isInvisible()) {
            submitArm(poseStack, collector, player, light);
        }
        poseStack.popPose();
    }

    private static boolean warmedUp;

    /**
     * Une seule fois, à l'arrivée dans un monde : dessine le téléphone derrière la caméra (donc invisible), pour que
     * la carte graphique prépare ses shaders à ce moment-là plutôt qu'à la première ouverture.
     */
    public static void warmUp(PoseStack poseStack, SubmitNodeCollector collector, LocalPlayer player, int light) {
        if (warmedUp || !Preload.done()) return;
        warmedUp = true;
        poseStack.pushPose();
        poseStack.translate(0f, 0f, 10f); // la caméra regarde vers -z
        submitPhone(poseStack, collector, light);
        submitScreen(poseStack, collector);
        if (!player.isInvisible()) submitArm(poseStack, collector, player, light);
        poseStack.popPose();
    }

    // ---- Téléphone ----------------------------------------------------------------------------

    private static float[] outline() {
        if (outline != null) return outline;
        float hw = WIDTH / 2f, hh = HEIGHT / 2f, r = RADIUS;
        float[][] centers = {{hw - r, hh - r}, {-hw + r, hh - r}, {-hw + r, -hh + r}, {hw - r, -hh + r}};
        float[] pts = new float[4 * (CORNER_SEGMENTS + 1) * 2];
        int i = 0;
        for (int c = 0; c < 4; c++) {
            for (int s = 0; s <= CORNER_SEGMENTS; s++) {
                double a = Math.PI / 2 * c + Math.PI / 2 * s / CORNER_SEGMENTS; // sens anti-horaire
                pts[i++] = centers[c][0] + (float) Math.cos(a) * r;
                pts[i++] = centers[c][1] + (float) Math.sin(a) * r;
            }
        }
        return outline = pts;
    }

    private static void submitPhone(PoseStack poseStack, SubmitNodeCollector collector, int light) {
        final float[] pts = outline();
        final int n = pts.length / 2;
        final float hd = DEPTH / 2f;
        final int screenLight = LightCoordsUtil.FULL_BRIGHT;
        collector.submitCustomGeometry(poseStack, BODY, (pose, buf) -> {
            // Face avant (écran) : éventail de quads dégénérés depuis le centre.
            for (int i = 0; i < n; i++) {
                int j = (i + 1) % n;
                float x0 = pts[i * 2], y0 = pts[i * 2 + 1], x1 = pts[j * 2], y1 = pts[j * 2 + 1];
                vFront(buf, pose, 0, 0, hd, screenLight);
                vFront(buf, pose, x0, y0, hd, screenLight);
                vFront(buf, pose, x1, y1, hd, screenLight);
                vFront(buf, pose, x1, y1, hd, screenLight);
            }
            // Face arrière.
            for (int i = 0; i < n; i++) {
                int j = (i + 1) % n;
                float x0 = pts[i * 2], y0 = pts[i * 2 + 1], x1 = pts[j * 2], y1 = pts[j * 2 + 1];
                vBack(buf, pose, 0, 0, -hd, light);
                vBack(buf, pose, x1, y1, -hd, light);
                vBack(buf, pose, x0, y0, -hd, light);
                vBack(buf, pose, x0, y0, -hd, light);
            }
            // Tranche.
            float su = SIDE_U / ATLAS, sv = SIDE_V / ATLAS;
            for (int i = 0; i < n; i++) {
                int j = (i + 1) % n;
                float x0 = pts[i * 2], y0 = pts[i * 2 + 1], x1 = pts[j * 2], y1 = pts[j * 2 + 1];
                float nx = y1 - y0, ny = -(x1 - x0);
                float len = (float) Math.sqrt(nx * nx + ny * ny);
                nx /= len; ny /= len;
                vertex(buf, pose, x0, y0, hd, su, sv, light, nx, ny, 0);
                vertex(buf, pose, x0, y0, -hd, su, sv, light, nx, ny, 0);
                vertex(buf, pose, x1, y1, -hd, su, sv, light, nx, ny, 0);
                vertex(buf, pose, x1, y1, hd, su, sv, light, nx, ny, 0);
            }
        });
    }

    /** Fond d'écran affiché sur le téléphone des autres joueurs (leur écran reste privé). */
    private static final Identifier OTHERS_SCREEN = PhoneMod.id("textures/phone/ui/wallpapers/0.png");

    /**
     * Téléphone tenu par un joueur vu en troisième personne (repère : main du joueur, écran vers +Z).
     * {@code own} : notre propre téléphone (vue F5), qui montre le vrai écran.
     */
    public static void submitHeld(PoseStack poseStack, SubmitNodeCollector collector, int light, boolean own) {
        submitPhone(poseStack, collector, light);
        Identifier tex;
        if (own) {
            fr.zeffut.mcphone.client.ui.PhoneOS os = fr.zeffut.mcphone.client.ui.PhoneOS.get();
            os.frame();
            tex = os.texture();
            submitHoles(poseStack, collector, os.holes);
        } else {
            tex = OTHERS_SCREEN;
        }
        submitScreen(poseStack, collector, tex);
    }

    private static void submitScreen(PoseStack poseStack, SubmitNodeCollector collector) {
        fr.zeffut.mcphone.client.ui.PhoneOS os = fr.zeffut.mcphone.client.ui.PhoneOS.get();
        os.frame();
        submitHoles(poseStack, collector, os.holes);
        submitScreen(poseStack, collector, os.texture());
    }

    /** Images affichées par la carte graphique (viseur en direct, vidéos FaceTime), sous l'écran percé à cet endroit. */
    private static void submitHoles(PoseStack poseStack, SubmitNodeCollector collector, java.util.List<fr.zeffut.mcphone.client.ui.PhoneOS.Hole> holes) {
        if (holes == null || holes.isEmpty()) return;
        final float[] r = screenRect();
        final float sx = (r[2] - r[0]) / fr.zeffut.mcphone.client.ui.Ui.W, sy = (r[3] - r[1]) / fr.zeffut.mcphone.client.ui.Ui.H;
        final int full = LightCoordsUtil.FULL_BRIGHT;
        int layer = 0;
        for (fr.zeffut.mcphone.client.ui.PhoneOS.Hole h : holes) {
            // Chaque image sur son propre plan, entre la façade et l'écran : en FaceTime, la vignette de notre
            // caméra recouvre la vidéo reçue ; au même plan, les deux scintillaient (z-fighting).
            final float z = DEPTH / 2f + SCREEN_LIFT * (1 + Math.min(layer++, 2));
            double[] lr = h.rect();
            if (h.texture().equals(LiveView.ID) && !LiveView.ready()) continue;
            // Découpe selon les coins arrondis de l'écran : sinon l'image (viseur plein écran, vidéo) dépasse
            // des arrondis du téléphone. Bandes horizontales en trapèzes, plus fines dans les coins.
            final java.util.List<double[]> quads = roundedStrips(lr[0], lr[1], lr[0] + lr[2], lr[1] + lr[3], h.round());
            if (quads.isEmpty()) continue;
            final double X0 = lr[0], Y0 = lr[1], W = Math.max(1e-6, lr[2]), H = Math.max(1e-6, lr[3]);
            final double U0 = lr[4], V0 = lr[5], U1 = lr[6], V1 = lr[7];
            final boolean flip = h.flipV();
            // Point (x, y) en points d'écran → sommet 3D + coordonnées de texture.
            interface Emit { void at(double x, double y); }
            java.util.function.BiFunction<PoseStack.Pose, VertexConsumer, Emit> mk = (pose, buf) -> (x, y) -> {
                float u = (float) (U0 + (x - X0) / W * (U1 - U0));
                float v = (float) (V0 + (y - Y0) / H * (V1 - V0));
                if (flip) v = 1f - v; // image du jeu : première ligne en bas (convention OpenGL)
                float px = r[0] + (float) x * sx, py = r[1] + (float) y * sy;
                if (flip) vertex(buf, pose, px, py, z, u, v, full, 0, 0, 1);
                else buf.addVertex(pose, px, py, z).setColor(-1).setUv(u, v).setLight(full);
            };
            RenderType type = flip
                    ? RenderTypes.entitySolid(h.texture()) // viseur : opaque, l'écran percé se superpose par-dessus
                    : RenderTypes.text(h.texture());      // vidéo reçue : vraies couleurs, dessinée avant l'écran
            collector.submitCustomGeometry(poseStack, type, (pose, buf) -> {
                Emit e = mk.apply(pose, buf);
                for (double[] q : quads) { // ya, xl(ya), xr(ya), yb, xl(yb), xr(yb)
                    e.at(q[1], q[0]);
                    e.at(q[4], q[3]);
                    e.at(q[5], q[3]);
                    e.at(q[2], q[0]);
                }
            });
        }
    }

    /**
     * Rectangle (points d'écran) découpé par le rectangle arrondi de l'écran (rayon PhoneOS.CORNER) :
     * liste de trapèzes {ya, gauche(ya), droite(ya), yb, gauche(yb), droite(yb)}. round : cadre arrondi
     * supplémentaire {x, y, w, h, rayon} ou null.
     */
    static java.util.List<double[]> roundedStrips(double x0, double y0, double x1, double y1, double[] round) {
        final double W = fr.zeffut.mcphone.client.ui.Ui.W, H = fr.zeffut.mcphone.client.ui.Ui.H, R = fr.zeffut.mcphone.client.ui.PhoneOS.CORNER;
        x0 = Math.max(0, x0); y0 = Math.max(0, y0); x1 = Math.min(W, x1); y1 = Math.min(H, y1);
        java.util.List<double[]> out = new java.util.ArrayList<>();
        if (x1 <= x0 || y1 <= y0) return out;
        java.util.TreeSet<Double> ys = new java.util.TreeSet<>();
        ys.add(y0); ys.add(y1);
        final int n = 16;
        for (int i = 0; i <= n; i++) { ys.add(R * i / n); ys.add(H - R * i / n); }
        if (round != null) for (int i = 0; i <= n; i++) { ys.add(round[1] + round[4] * i / n); ys.add(round[1] + round[3] - round[4] * i / n); }
        Double prev = null;
        for (double y : ys) {
            if (y < y0 || y > y1) continue;
            if (prev != null && y > prev) {
                double ya = prev, yb = y;
                double la = Math.max(x0, inset(ya, H, R)), ra = Math.min(x1, W - inset(ya, H, R));
                double lb = Math.max(x0, inset(yb, H, R)), rb = Math.min(x1, W - inset(yb, H, R));
                if (round != null) { // coins arrondis propres à l'image (vignette FaceTime)
                    double ia = inset(ya - round[1], round[3], round[4]), ib = inset(yb - round[1], round[3], round[4]);
                    la = Math.max(la, round[0] + ia); ra = Math.min(ra, round[0] + round[2] - ia);
                    lb = Math.max(lb, round[0] + ib); rb = Math.min(rb, round[0] + round[2] - ib);
                }
                if (ra > la || rb > lb) out.add(new double[]{ya, la, Math.max(la, ra), yb, lb, Math.max(lb, rb)});
            }
            prev = y;
        }
        return out;
    }

    /** Retrait horizontal du bord de l'écran à la hauteur y (0 hors des coins). */
    private static double inset(double y, double H, double R) {
        double d = y < R ? R - y : y > H - R ? y - (H - R) : 0;
        return d <= 0 ? 0 : R - Math.sqrt(Math.max(0, R * R - d * d));
    }

    private static void submitScreen(PoseStack poseStack, SubmitNodeCollector collector, Identifier tex) {
        // Rendu « texte » : pas d'ombrage, l'écran garde ses vraies couleurs (il éclaire, il n'est pas éclairé).
        // Ordre 1 : après les vidéos (ordre 0) qu'il recouvre en partie (dégradés, boutons).
        RenderType type = RenderTypes.text(tex);
        final float[] r = screenRect();
        final float z = screenZ();
        final int full = LightCoordsUtil.FULL_BRIGHT;
        collector.order(1).submitCustomGeometry(poseStack, type, (pose, buf) -> {
            buf.addVertex(pose, r[0], r[1], z).setColor(-1).setUv(0, 0).setLight(full);
            buf.addVertex(pose, r[0], r[3], z).setColor(-1).setUv(0, 1).setLight(full);
            buf.addVertex(pose, r[2], r[3], z).setColor(-1).setUv(1, 1).setLight(full);
            buf.addVertex(pose, r[2], r[1], z).setColor(-1).setUv(1, 0).setLight(full);
        });
    }

    private static void vFront(VertexConsumer buf, PoseStack.Pose pose, float x, float y, float z, int light) {
        float u = lerp(FRONT_U0, FRONT_U1, x / WIDTH + 0.5f) / ATLAS;
        float v = lerp(FRONT_V0, FRONT_V1, 0.5f - y / HEIGHT) / ATLAS;
        vertex(buf, pose, x, y, z, u, v, light, 0, 0, 1);
    }

    private static void vBack(VertexConsumer buf, PoseStack.Pose pose, float x, float y, float z, int light) {
        // Vue de dos, la gauche et la droite sont inversées.
        float u = lerp(BACK_U0, BACK_U1, 0.5f - x / WIDTH) / ATLAS;
        float v = lerp(BACK_V0, BACK_V1, 0.5f - y / HEIGHT) / ATLAS;
        vertex(buf, pose, x, y, z, u, v, light, 0, 0, -1);
    }

    private static void vertex(VertexConsumer buf, PoseStack.Pose pose, float x, float y, float z,
                               float u, float v, int light, float nx, float ny, float nz) {
        buf.addVertex(pose, x, y, z)
                .setColor(-1)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(light)
                .setNormal(pose, nx, ny, nz);
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    // ---- Bras ---------------------------------------------------------------------------------

    private static void submitArm(PoseStack poseStack, SubmitNodeCollector collector, AbstractClientPlayer player, int light) {
        Minecraft mc = Minecraft.getInstance();
        @SuppressWarnings("unchecked")
        AvatarRenderer<AbstractClientPlayer> renderer = (AvatarRenderer<AbstractClientPlayer>) mc.getEntityRenderDispatcher().getRenderer(player);
        Identifier skin = player.getSkin().body().texturePath();

        poseStack.pushPose();
        // La main est posée derrière le bas du téléphone.
        poseStack.translate(ARM_HAND.x, ARM_HAND.y, ARM_HAND.z);
        // Dans le modèle du joueur, l'axe +Y va de l'épaule vers la main : on l'aligne sur
        // la direction main -> épaule inversée.
        Vector3f shoulderToHand = new Vector3f(ARM_DIR).normalize().negate();
        Quaternionf q = new Quaternionf().rotationTo(0f, 1f, 0f, shoulderToHand.x, shoulderToHand.y, shoulderToHand.z);
        fr.zeffut.mcphone.compat.Pose.rot(poseStack, q);
        fr.zeffut.mcphone.compat.Pose.rot(poseStack, Axis.YP, ARM_ROLL);
        poseStack.scale(ARM_SCALE, ARM_SCALE, ARM_SCALE);
        // Le bout de la main (modèle « large ») est à (-6, 12, 0) px du centre du modèle.
        poseStack.translate(6f / 16f, -12f / 16f, 0f);
        //#if MC>=26.4
        //$$ renderer.submitRightHand(poseStack, collector, light, skin, player.isModelPartShown(PlayerModelPart.RIGHT_SLEEVE));
        //#else
        renderer.renderRightHand(poseStack, collector, light, skin, player.isModelPartShown(PlayerModelPart.RIGHT_SLEEVE));
        //#endif
        poseStack.popPose();
    }
}
