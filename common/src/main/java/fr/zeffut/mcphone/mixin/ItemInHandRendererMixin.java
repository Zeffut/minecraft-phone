package fr.zeffut.mcphone.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import fr.zeffut.mcphone.client.PhoneMotion;
import fr.zeffut.mcphone.client.PhoneRenderer;
import fr.zeffut.mcphone.client.PhoneState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Remplace les mains vanilla par le téléphone en première personne.
 * Pendant la transition, les mains vanilla descendent hors de l'écran pendant que le téléphone monte.
 */
@Mixin(ItemInHandRenderer.class)
public abstract class ItemInHandRendererMixin {
    @Shadow @Final private Minecraft minecraft;

    @Inject(method = "renderHandsWithItems", at = @At("HEAD"), cancellable = true)
    private void mcphone$renderPhone(float frameInterp, PoseStack poseStack, SubmitNodeCollector collector,
                                     LocalPlayer player, int lightCoords, CallbackInfo ci) {
        fr.zeffut.mcphone.client.FrameGrabber.onWorldRendered();
        float dt = PhoneState.advanceFrame();
        PhoneMotion.update(player, frameInterp, dt);
        if (!PhoneState.isVisible()) return;

        PhoneRenderer.render(frameInterp, poseStack, collector, player, lightCoords);

        float down = PhoneState.handsDown();
        if (down >= 1f) {
            // Mains vanilla complètement rangées : on termine le rendu nous-mêmes.
            this.minecraft.gameRenderer.getFeatureRenderDispatcher().renderAllFeatures();
            this.minecraft.renderBuffers().bufferSource().endBatch();
            ci.cancel();
        } else {
            // Les mains vanilla glissent vers le bas (la pile est dépilée par GameRenderer).
            poseStack.translate(0f, -down * 0.75f, down * 0.05f);
        }
    }
}
