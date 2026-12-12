package fr.zeffut.mcphone.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import fr.zeffut.mcphone.client.ChatPhoneInput;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Transmet la souris au téléphone tenu en main quand le chat est ouvert. */
@Mixin(MouseHandler.class)
public abstract class MouseHandlerMixin {
    @WrapOperation(method = "onButton", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/Screen;mouseClicked(Lnet/minecraft/client/input/MouseButtonEvent;Z)Z"))
    private boolean mcphone$click(Screen screen, MouseButtonEvent event, boolean doubleClick, Operation<Boolean> original) {
        if (ChatPhoneInput.click(screen, event.x(), event.y(), event.button())) return true;
        return original.call(screen, event, doubleClick);
    }

    @WrapOperation(method = "onButton", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/Screen;mouseReleased(Lnet/minecraft/client/input/MouseButtonEvent;)Z"))
    private boolean mcphone$release(Screen screen, MouseButtonEvent event, Operation<Boolean> original) {
        if (ChatPhoneInput.release(screen, event.x(), event.y())) return true;
        return original.call(screen, event);
    }

    @WrapOperation(method = "handleAccumulatedMovement", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/Screen;mouseMoved(DD)V"))
    private void mcphone$move(Screen screen, double x, double y, Operation<Void> original) {
        ChatPhoneInput.move(screen, x, y);
        original.call(screen, x, y);
    }

    @WrapOperation(method = "handleAccumulatedMovement", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/Screen;mouseDragged(Lnet/minecraft/client/input/MouseButtonEvent;DD)Z"))
    private boolean mcphone$drag(Screen screen, MouseButtonEvent event, double dx, double dy, Operation<Boolean> original) {
        if (ChatPhoneInput.drag(screen, event.x(), event.y())) return true;
        return original.call(screen, event, dx, dy);
    }

    @WrapOperation(method = "onScroll", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/Screen;mouseScrolled(DDDD)Z"))
    private boolean mcphone$scroll(Screen screen, double x, double y, double sx, double sy, Operation<Boolean> original) {
        if (ChatPhoneInput.scroll(screen, x, y, sy)) return true;
        return original.call(screen, x, y, sx, sy);
    }

    /** Selfie : la molette rapproche / éloigne la caméra au lieu de changer d'objet. */
    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void mcphone$selfieScroll(long handle, double xoffset, double yoffset, CallbackInfo ci) {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (fr.zeffut.mcphone.client.Selfie.active() && !fr.zeffut.mcphone.client.Selfie.inCall() && mc.gui.screen() == null
                && handle == mc.getWindow().handle() && yoffset != 0) {
            fr.zeffut.mcphone.client.CameraLens.nudgeSelfieDistance(Math.signum(yoffset));
            ci.cancel();
        }
    }
}
