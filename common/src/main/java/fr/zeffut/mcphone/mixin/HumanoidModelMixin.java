package fr.zeffut.mcphone.mixin;

import fr.zeffut.mcphone.client.render.PhoneHolder;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Pose « regarde son téléphone » : bras levé devant la poitrine, tête un peu baissée. */
@Mixin(HumanoidModel.class)
public abstract class HumanoidModelMixin {
    @Shadow @Final public ModelPart head;
    @Shadow @Final public ModelPart rightArm;
    @Shadow @Final public ModelPart leftArm;

    @Inject(method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/HumanoidRenderState;)V", at = @At("TAIL"))
    private void mcphone$phonePose(HumanoidRenderState state, CallbackInfo ci) {
        if (!(state instanceof PhoneHolder h)) return;
        float p = h.mcphone$phone();
        if (p <= 0f || state.isFallFlying || state.swimAmount > 0.1f) return;
        float t = p * p * (3f - 2f * p);
        boolean right = state.mainArm == HumanoidArm.RIGHT;
        ModelPart arm = right ? rightArm : leftArm;
        if (h.mcphone$own() && fr.zeffut.mcphone.client.Selfie.active()) {
            // Selfie : bras tendu vers la caméra, un peu levé.
            float s = fr.zeffut.mcphone.client.Selfie.amount();
            arm.xRot = Mth.lerp(s, arm.xRot, -1.75f);
            arm.yRot = Mth.lerp(s, arm.yRot, right ? 0.25f : -0.25f);
            arm.zRot = 0f;
            return;
        }
        float look = Math.clamp(head.xRot, -0.6f, 0.9f);
        arm.xRot = Mth.lerp(t, arm.xRot, -1.05f + look * 0.35f + (state.isCrouching ? 0.25f : 0f));
        arm.yRot = Mth.lerp(t, arm.yRot, (right ? -0.42f : 0.42f) + head.yRot * 0.3f);
        arm.zRot = Mth.lerp(t, arm.zRot, 0f);
        // Regard un peu vers l'écran, sans forcer.
        head.xRot = Mth.lerp(t * 0.5f, head.xRot, Math.max(head.xRot, 0.35f));
    }
}
