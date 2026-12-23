package fr.zeffut.mcphone.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import fr.zeffut.mcphone.client.PhoneMotion;
import fr.zeffut.mcphone.client.PhoneRenderer;
import fr.zeffut.mcphone.client.PhoneState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
//#if MC>=26.3
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
//#else
//$$ import net.minecraft.client.player.AbstractClientPlayer;
//$$ import net.minecraft.client.renderer.ItemInHandRenderer;
//#endif
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Remplace la main principale vanilla par le téléphone en première personne (la main secondaire reste).
 * Pendant la transition, les mains vanilla descendent hors de l'écran pendant que le téléphone monte.
 */
//#if MC>=26.3
@Mixin(FirstPersonHandsAndItemsRenderer.class)
//#else
//$$ @Mixin(ItemInHandRenderer.class)
//#endif
public abstract class FirstPersonHandsMixin {
    //#if MC>=26.3
    @Inject(method = "submitHandsWithItems", at = @At("HEAD"), cancellable = true)
    private void mcphone$renderPhone(float frameInterp, PoseStack poseStack, SubmitNodeCollector collector,
                                     PlayerRenderState playerState, FirstPersonHandsAndItemsRenderState state, CallbackInfo ci) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) return;
        int light = playerState.avatarRenderState != null ? playerState.avatarRenderState.lightCoords : 0xF000F0;
    //#elseif MC>=26.2
    //$$ @Inject(method = "submitHandsWithItems", at = @At("HEAD"), cancellable = true)
    //$$ private void mcphone$renderPhone(float frameInterp, PoseStack poseStack, SubmitNodeCollector collector,
    //$$                                  LocalPlayer player, int light, CallbackInfo ci) {
    //#else
    //$$ @Inject(method = "renderHandsWithItems", at = @At("HEAD"), cancellable = true)
    //$$ private void mcphone$renderPhone(float frameInterp, PoseStack poseStack, SubmitNodeCollector collector,
    //$$                                  LocalPlayer player, int light, CallbackInfo ci) {
    //#endif
        if (fr.zeffut.mcphone.client.PhoneLayer.inLatePass()) {
            // Second rendu, après l'interface : seulement le téléphone (le reste est déjà dessiné).
            if (PhoneState.isVisible()) PhoneRenderer.render(frameInterp, poseStack, collector, player, light);
            ci.cancel();
            return;
        }
        float dt = PhoneState.advanceFrame();
        PhoneMotion.update(player, frameInterp, dt);
        if (!PhoneState.isVisible()) {
            PhoneRenderer.warmUp(poseStack, collector, player, light);
            return;
        }
        if (fr.zeffut.mcphone.client.PhoneLayer.deferred()) return; // dessiné plus tard, par-dessus l'interface

        PhoneRenderer.render(frameInterp, poseStack, collector, player, light);

        // La main principale descend hors de l'écran ; la main secondaire (objet tenu à gauche) reste affichée.
    }

    //#if MC>=26.3
    @WrapOperation(method = "submitHandsWithItems", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/FirstPersonHandsAndItemsRenderer;submitArmWithItem(Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;FFLnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V"))
    private void mcphone$lowerMainHand(FirstPersonHandsAndItemsRenderer self, PlayerRenderState playerState, FirstPersonHandsAndItemsRenderState state,
                                       float partialTicks, float xRot, InteractionHand hand, float attack, ItemStack stack, float inverseArmHeight,
                                       PoseStack poseStack, SubmitNodeCollector collector, int light, Operation<Void> original) {
        Runnable call = () -> original.call(self, playerState, state, partialTicks, xRot, hand, attack, stack, inverseArmHeight, poseStack, collector, light);
    //#elseif MC>=26.2
    //$$ @WrapOperation(method = "submitHandsWithItems", at = @At(value = "INVOKE",
    //$$         target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;submitArmWithItem(Lnet/minecraft/client/player/AbstractClientPlayer;FFLnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V"))
    //$$ private void mcphone$lowerMainHand(ItemInHandRenderer self, AbstractClientPlayer player,
    //$$                                    float partialTicks, float xRot, InteractionHand hand, float attack, ItemStack stack, float inverseArmHeight,
    //$$                                    PoseStack poseStack, SubmitNodeCollector collector, int light, Operation<Void> original) {
    //$$     Runnable call = () -> original.call(self, player, partialTicks, xRot, hand, attack, stack, inverseArmHeight, poseStack, collector, light);
    //#else
    //$$ @WrapOperation(method = "renderHandsWithItems", at = @At(value = "INVOKE",
    //$$         target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;renderArmWithItem(Lnet/minecraft/client/player/AbstractClientPlayer;FFLnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V"))
    //$$ private void mcphone$lowerMainHand(ItemInHandRenderer self, AbstractClientPlayer player,
    //$$                                    float partialTicks, float xRot, InteractionHand hand, float attack, ItemStack stack, float inverseArmHeight,
    //$$                                    PoseStack poseStack, SubmitNodeCollector collector, int light, Operation<Void> original) {
    //$$     Runnable call = () -> original.call(self, player, partialTicks, xRot, hand, attack, stack, inverseArmHeight, poseStack, collector, light);
    //#endif
        // Spectateur : pas de bras vanilla, seulement le téléphone.
        if (PhoneState.isVisible() && Minecraft.getInstance().player != null && Minecraft.getInstance().player.isSpectator()) return;
        float down = PhoneState.isVisible() && hand == InteractionHand.MAIN_HAND ? PhoneState.handsDown() : 0f;
        if (down >= 1f) return; // main principale complètement rangée : le téléphone la remplace
        if (down <= 0f) {
            call.run();
            return;
        }
        poseStack.pushPose();
        poseStack.translate(0f, -down * 0.75f, down * 0.05f);
        call.run();
        poseStack.popPose();
    }
}
