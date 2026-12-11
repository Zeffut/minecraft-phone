package fr.zeffut.mcphone.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import fr.zeffut.mcphone.client.Selfie;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Selfie : la caméra se place à bout de bras devant le joueur, un peu sur le côté du téléphone. */
@Mixin(Camera.class)
public abstract class CameraMixin {
    @ModifyArg(method = "alignWithEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;getMaxZoom(F)F"), index = 0)
    private float mcphone$selfieDistance(float dist) {
        if (!Selfie.active()) return dist;
        return dist + (1.45f - dist) * Selfie.amount();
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
}
