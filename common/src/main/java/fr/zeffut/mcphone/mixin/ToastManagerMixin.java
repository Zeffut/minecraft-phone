package fr.zeffut.mcphone.mixin;

import net.minecraft.client.gui.components.toasts.ToastManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fenêtre de progression de la mise à jour du mod, dessinée avec les toasts : par-dessus le jeu et les menus. */
@Mixin(ToastManager.class)
public abstract class ToastManagerMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V", at = @At("TAIL"), require = 0)
    private void mcphone$updateToast(net.minecraft.client.gui.GuiGraphicsExtractor graphics, CallbackInfo ci) {
        fr.zeffut.mcphone.client.UpdateToast.render(graphics);
    }
}
