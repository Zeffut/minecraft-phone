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
    //#if MC>=26.4
    //$$ private static final String D = ""; // 26.4 : plus de DeltaTracker dans le HUD
    //#else
    private static final String D = "Lnet/minecraft/client/DeltaTracker;";
    //#endif

    @Inject(method = {
            "extractCrosshair(" + G + D + ")V",
            "extractHotbarAndDecorations(" + G + D + ")V",
            "extractItemHotbar(" + G + D + ")V",
            "extractExperienceLevel(" + G + D + ")V",
            "extractContextualInfoBar(" + G + D + ")V",
            "extractContextualInfoBarBackground(" + G + D + ")V"
    }, at = @At("HEAD"), cancellable = true, require = 0)
    private void mcphone$hideWithDelta(CallbackInfo ci) {
        if (PhoneState.hidesHud()) ci.cancel();
    }

    // (Le « HUD minimal » qui masquait tout le HUD, y compris les icônes de Simple Voice Chat, a été retiré :
    //  le téléphone est maintenant placé au-dessus des barres, on ne masque plus que les éléments vanilla du bas.)

    @Inject(method = "extractRenderState(" + G + D + ")V", at = @At("TAIL"), require = 0)
    //#if MC>=26.4
    //$$ private void mcphone$notification(net.minecraft.client.gui.GuiGraphicsExtractor graphics, CallbackInfo ci) {
    //#else
    private void mcphone$notification(net.minecraft.client.gui.GuiGraphicsExtractor graphics,
                                      @SuppressWarnings("unused") net.minecraft.client.DeltaTracker deltaTracker, CallbackInfo ci) {
    //#endif
        fr.zeffut.mcphone.client.Selfie.renderHud(graphics);
        fr.zeffut.mcphone.client.PhoneOverlay.render(graphics);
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
    private void mcphone$hide(CallbackInfo ci) {
        if (PhoneState.hidesHud()) ci.cancel();
    }
}
