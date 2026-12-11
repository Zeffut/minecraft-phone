package fr.zeffut.mcphone.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import fr.zeffut.mcphone.client.PhoneMotion;
import fr.zeffut.mcphone.client.PhoneRenderer;
import fr.zeffut.mcphone.client.PhoneState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Remplace les mains vanilla par le téléphone en première personne.
 * Pendant la transition, les mains vanilla descendent hors de l'écran pendant que le téléphone monte.
 */
@Mixin(FirstPersonHandsAndItemsRenderer.class)
public abstract class FirstPersonHandsMixin {
    @Inject(method = "submitHandsWithItems", at = @At("HEAD"), cancellable = true)
    private void mcphone$renderPhone(float frameInterp, PoseStack poseStack, SubmitNodeCollector collector,
                                     PlayerRenderState playerState, FirstPersonHandsAndItemsRenderState state, CallbackInfo ci) {
        fr.zeffut.mcphone.client.FrameGrabber.onWorldRendered();
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) return;
        float dt = PhoneState.advanceFrame();
        PhoneMotion.update(player, frameInterp, dt);
        if (!PhoneState.isVisible()) return;

        int light = playerState.avatarRenderState != null ? playerState.avatarRenderState.lightCoords : 0xF000F0;
        PhoneRenderer.render(frameInterp, poseStack, collector, player, light);

        float down = PhoneState.handsDown();
        if (down >= 1f) {
            ci.cancel(); // mains vanilla complètement rangées
        } else {
            // Les mains vanilla glissent vers le bas (la pile est dépilée par GameRenderer).
            poseStack.translate(0f, -down * 0.75f, down * 0.05f);
        }
    }
}
