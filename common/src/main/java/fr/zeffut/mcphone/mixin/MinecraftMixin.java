package fr.zeffut.mcphone.mixin;

import fr.zeffut.mcphone.client.PhoneState;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Téléphone en main = la main droite est occupée : pas d'attaque, de minage ni d'utilisation d'objet. */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void mcphone$noAttack(CallbackInfoReturnable<Boolean> cir) {
        if (fr.zeffut.mcphone.client.Selfie.active()) fr.zeffut.mcphone.client.Selfie.shoot();
        if (PhoneState.isOpen()) cir.setReturnValue(false);
    }

    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void mcphone$noMining(boolean down, CallbackInfo ci) {
        if (PhoneState.isOpen()) ci.cancel();
    }

    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void mcphone$noUse(CallbackInfo ci) {
        if (fr.zeffut.mcphone.client.Selfie.active()) {
            fr.zeffut.mcphone.client.Selfie.stop();
            ci.cancel();
            return;
        }
        if (PhoneState.isOpen()) {
            fr.zeffut.mcphone.client.PhoneKeys.onUsePressedWithPhone();
            ci.cancel();
        }
    }

    /** Fermeture du jeu : on arrête Chromium (sinon ses fils empêchent la machine Java de se terminer). */
    @Inject(method = "close", at = @At("HEAD"), require = 0)
    private void mcphone$stopWeb(CallbackInfo ci) {
        try { fr.zeffut.mcphone.client.web.WebEngine.shutdown(); } catch (Throwable ignored) { }
    }
}
