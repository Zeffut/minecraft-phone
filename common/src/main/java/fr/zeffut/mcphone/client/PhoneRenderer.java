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

    static float screenZ() { return DEPTH / 2f + SCREEN_LIFT * 2f; }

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
        poseStack.rotateDegrees(Axis.YP, lerp(ROT_Y, FOCUS_ROT_Y, f) + PhoneMotion.yawOffset * m);
        poseStack.rotateDegrees(Axis.XP, lerp(ROT_X, FOCUS_ROT_X, f) + hidden * HIDDEN_ROT_X + PhoneMotion.pitchOffset * m);
        poseStack.rotateDegrees(Axis.ZP, lerp(ROT_Z, FOCUS_ROT_Z, f) + hidden * HIDDEN_ROT_Z + PhoneMotion.rollOffset * m);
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
        final float z = DEPTH / 2f + SCREEN_LIFT; // entre la façade du téléphone et l'écran (sinon scintillement)
        final float sx = (r[2] - r[0]) / fr.zeffut.mcphone.client.ui.Ui.W, sy = (r[3] - r[1]) / fr.zeffut.mcphone.client.ui.Ui.H;
        final int full = LightCoordsUtil.FULL_BRIGHT;
        for (fr.zeffut.mcphone.client.ui.PhoneOS.Hole h : holes) {
            double[] lr = h.rect();
            if (h.texture().equals(LiveView.ID) && !LiveView.ready()) continue;
            final float x0 = r[0] + (float) lr[0] * sx, x1 = r[0] + (float) (lr[0] + lr[2]) * sx;
            final float y0 = r[1] + (float) lr[1] * sy, y1 = r[1] + (float) (lr[1] + lr[3]) * sy;
            // Image du jeu : première ligne en bas (convention OpenGL), d'où v inversé.
            final float u0 = (float) lr[4], u1 = (float) lr[6];
            final float v0 = h.flipV() ? 1f - (float) lr[5] : (float) lr[5], v1 = h.flipV() ? 1f - (float) lr[7] : (float) lr[7];
            if (h.flipV()) {
                // Viseur : rendu opaque (avant les couches translucides) ; l'écran percé se superpose par-dessus.
                collector.submitCustomGeometry(poseStack, RenderTypes.entitySolid(h.texture()), (pose, buf) -> {
                    vertex(buf, pose, x0, y0, z, u0, v0, full, 0, 0, 1);
                    vertex(buf, pose, x0, y1, z, u0, v1, full, 0, 0, 1);
                    vertex(buf, pose, x1, y1, z, u1, v1, full, 0, 0, 1);
                    vertex(buf, pose, x1, y0, z, u1, v0, full, 0, 0, 1);
                });
            } else {
                // Vidéo reçue : rendu « texte » comme l'écran (pas d'ombrage, vraies couleurs), dessiné avant lui.
                collector.submitCustomGeometry(poseStack, RenderTypes.text(h.texture()), (pose, buf) -> {
                    buf.addVertex(pose, x0, y0, z).setColor(-1).setUv(u0, v0).setLight(full);
                    buf.addVertex(pose, x0, y1, z).setColor(-1).setUv(u0, v1).setLight(full);
                    buf.addVertex(pose, x1, y1, z).setColor(-1).setUv(u1, v1).setLight(full);
                    buf.addVertex(pose, x1, y0, z).setColor(-1).setUv(u1, v0).setLight(full);
                });
            }
        }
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
        poseStack.rotate(q);
        poseStack.rotateDegrees(Axis.YP, ARM_ROLL);
        poseStack.scale(ARM_SCALE, ARM_SCALE, ARM_SCALE);
        // Le bout de la main (modèle « large ») est à (-6, 12, 0) px du centre du modèle.
        poseStack.translate(6f / 16f, -12f / 16f, 0f);
        renderer.renderRightHand(poseStack, collector, light, skin, player.isModelPartShown(PlayerModelPart.RIGHT_SLEEVE));
        poseStack.popPose();
    }
}
