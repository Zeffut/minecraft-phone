package fr.zeffut.mcphone.mixin;

import fr.zeffut.mcphone.client.FrameGrabber;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Image du monde juste avant la main et l'interface (aussi en vue à la 3e personne, pour les selfies). */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Inject(method = "renderItemInHand", at = @At("HEAD"))
    private void mcphone$worldRendered(CallbackInfo ci) {
        FrameGrabber.onWorldRendered();
    }
}
