package fr.zeffut.mcphone.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import fr.zeffut.mcphone.client.PhoneRenderer;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.HumanoidArm;

/** Téléphone tenu en main, vu en troisième personne (les autres joueurs qui ont le mod, ou soi-même en F5). */
public class PhoneLayer extends RenderLayer<AvatarRenderState, PlayerModel> {
    /** Réglages de la pose dans la main (repère du bras après translateToHand). */
    public static float TX = 0.0f, TY = 0.60f, TZ = -0.15f;
    public static float RX = 68f, RY = 180f, RZ = 0f;
    public static float SCALE = 0.85f;

    public PhoneLayer(RenderLayerParent<AvatarRenderState, PlayerModel> parent) {
        super(parent);
    }

    @Override
    public void submit(PoseStack poseStack, SubmitNodeCollector collector, int light, AvatarRenderState state, float yRot, float xRot) {
        if (!(state instanceof PhoneHolder h)) return;
        float p = h.mcphone$phone();
        if (p <= 0.02f || state.isInvisible) return;
        // En selfie, le téléphone est la caméra : on ne le voit pas.
        if (h.mcphone$own() && fr.zeffut.mcphone.client.Selfie.active()) return;
        float s = easeOutBack(Math.min(1f, p * 1.4f));
        HumanoidArm arm = state.mainArm;
        poseStack.pushPose();
        getParentModel().translateToHand(state, arm, poseStack);
        boolean left = arm == HumanoidArm.LEFT;
        poseStack.translate(left ? -TX : TX, TY, TZ);
        fr.zeffut.mcphone.compat.Pose.rot(poseStack, Axis.YP, left ? -RY : RY);
        fr.zeffut.mcphone.compat.Pose.rot(poseStack, Axis.XP, RX);
        fr.zeffut.mcphone.compat.Pose.rot(poseStack, Axis.ZP, left ? -RZ : RZ);
        poseStack.scale(SCALE * s, SCALE * s, SCALE * s);
        // L'origine du téléphone est son centre : on le décale pour que la main le tienne par le bas.
        poseStack.translate(0, PhoneRenderer.HEIGHT * 0.22f, 0);
        PhoneRenderer.submitHeld(poseStack, collector, light, h.mcphone$own());
        poseStack.popPose();
    }

    private static float easeOutBack(float t) {
        float c1 = 1.4f, c3 = c1 + 1f;
        float u = t - 1f;
        return 1f + c3 * u * u * u + c1 * u * u;
    }
}
