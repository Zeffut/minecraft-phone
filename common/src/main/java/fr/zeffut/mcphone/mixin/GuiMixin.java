package fr.zeffut.mcphone.mixin;

import fr.zeffut.mcphone.client.PhoneState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.minecraft.client.gui.Hud;

/**
 * Masque le viseur et le bas du HUD (barre d'objets, vie, faim, XP) quand le téléphone est en main,
 * comme prévu dans la DA « Verre ». Les noms couvrent le HUD vanilla (Fabric) et le HUD en couches de NeoForge ;
 * les méthodes absentes sur un loader sont simplement ignorées (require = 0).
 */
@Mixin(Hud.class)
public abstract class GuiMixin {
    private static final String G = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;";
    private static final String D = "Lnet/minecraft/client/DeltaTracker;";

    @Inject(method = {
            "extractCrosshair(" + G + D + ")V",
            "extractHotbarAndDecorations(" + G + D + ")V",
            "extractItemHotbar(" + G + D + ")V",
            "extractExperienceLevel(" + G + D + ")V",
            "extractContextualInfoBar(" + G + D + ")V",
            "extractContextualInfoBarBackground(" + G + D + ")V"
    }, at = @At("HEAD"), cancellable = true, require = 0)
    private void mcphone$hideWithDelta(@SuppressWarnings("unused") net.minecraft.client.gui.GuiGraphicsExtractor graphics,
                                       @SuppressWarnings("unused") net.minecraft.client.DeltaTracker deltaTracker, CallbackInfo ci) {
        if (PhoneState.hidesHud()) ci.cancel();
    }

    @org.spongepowered.asm.mixin.Shadow private boolean isHidden;

    /**
     * Téléphone en main : HUD minimal (style GTA). On ne garde que les éléments utiles en haut de l'écran
     * et le chat ; tout le reste (barres de vie, d'armure, hotbar… y compris celles ajoutées par d'autres mods,
     * qui passeraient devant le téléphone) est masqué.
     */
    @Inject(method = "extractRenderState(" + G + D + ")V", at = @At("HEAD"), cancellable = true, require = 0)
    private void mcphone$minimalHud(net.minecraft.client.gui.GuiGraphicsExtractor graphics, net.minecraft.client.DeltaTracker d, CallbackInfo ci) {
        if (!PhoneState.hidesHud() || isHidden) return;
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.gui.screen() instanceof net.minecraft.client.gui.screens.LevelLoadingScreen) return;
        mc.gameRenderer.gameRenderState().guiRenderState.isHudHidden = false;
        HudInvoker h = (HudInvoker) (Object) this;
        h.mcphone$cameraOverlays(graphics, d);
        graphics.nextStratum();
        h.mcphone$boss(graphics, d);
        h.mcphone$sleep(graphics, d);
        h.mcphone$overlayMessage(graphics, d);
        h.mcphone$title(graphics, d);
        h.mcphone$chat(graphics, d);
        h.mcphone$tabList(graphics, d);
        h.mcphone$subtitles(graphics, mc.gui.screen() == null || mc.gui.screen().isInGameUi());
        fr.zeffut.mcphone.client.Selfie.renderHud(graphics);
        fr.zeffut.mcphone.client.PhoneHud.render(graphics);
        ci.cancel();
    }

    @Inject(method = "extractRenderState(" + G + D + ")V", at = @At("TAIL"), require = 0)
    private void mcphone$notification(net.minecraft.client.gui.GuiGraphicsExtractor graphics,
                                      @SuppressWarnings("unused") net.minecraft.client.DeltaTracker deltaTracker, CallbackInfo ci) {
        fr.zeffut.mcphone.client.PhoneOverlay.render(graphics);
        fr.zeffut.mcphone.client.Selfie.renderHud(graphics);
        fr.zeffut.mcphone.client.PhoneHud.render(graphics);
    }

    @Inject(method = {
            "extractPlayerHealth(" + G + ")V",
            "extractHealthLevel(" + G + ")V",
            "extractArmorLevel(" + G + ")V",
            "extractFoodLevel(" + G + ")V",
            "extractAirLevel(" + G + ")V",
            "extractVehicleHealth(" + G + ")V",
            "extractSelectedItemName(" + G + ")V"
    }, at = @At("HEAD"), cancellable = true, require = 0)
    private void mcphone$hide(@SuppressWarnings("unused") net.minecraft.client.gui.GuiGraphicsExtractor graphics, CallbackInfo ci) {
        if (PhoneState.hidesHud()) ci.cancel();
    }
}
