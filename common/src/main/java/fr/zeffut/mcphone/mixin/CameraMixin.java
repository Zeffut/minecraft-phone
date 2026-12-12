package fr.zeffut.mcphone.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import fr.zeffut.mcphone.client.CameraLens;
import fr.zeffut.mcphone.client.Selfie;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Selfie : la caméra se place à bout de bras devant le joueur (distance et angle réglables).
 * Appareil photo : zoom 0,5x / 1x / 2x… appliqué au champ de vision.
 */
@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow protected abstract void setRotation(float yRot, float xRot);
    @Shadow public abstract float xRot();
    @Shadow public abstract float yRot();

    @ModifyArg(method = "alignWithEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;getMaxZoom(F)F"), index = 0)
    private float mcphone$selfieDistance(float dist) {
        if (!Selfie.active()) return dist;
        float s = Selfie.amount();
        // Angle : la caméra tourne autour du joueur avant de reculer (plongée / contre-plongée).
        float angle = CameraLens.selfieAngle() * s;
        if (angle != 0f) setRotation(yRot(), Math.max(-89f, Math.min(89f, xRot() + angle)));
        return dist + (CameraLens.selfieDistance() - dist) * s;
    }

    @WrapOperation(method = "alignWithEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;move(FFF)V", ordinal = 0))
    private void mcphone$selfieOffset(Camera camera, float forwards, float up, float right, Operation<Void> original) {
        if (Selfie.active()) {
            float s = Selfie.amount();
            original.call(camera, forwards, up + 0.05f * s, right + 0.08f * s);
        } else {
            original.call(camera, forwards, up, right);
        }
    }

    @Inject(method = "calculateFov", at = @At("RETURN"), cancellable = true)
    private void mcphone$lensZoom(float partialTicks, CallbackInfoReturnable<Float> cir) {
        float fov = cir.getReturnValueF();
        float out = CameraLens.applyFov(fov);
        if (out != fov) cir.setReturnValue(out);
    }
}
