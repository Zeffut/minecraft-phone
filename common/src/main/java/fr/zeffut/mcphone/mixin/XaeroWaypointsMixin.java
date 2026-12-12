package fr.zeffut.mcphone.mixin;

import fr.zeffut.mcphone.client.PhoneState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Xaero's Minimap : les waypoints affichés dans le monde sont dessinés par-dessus tout, y compris le
 * téléphone en main. Ils sont masqués tant que le téléphone est sorti (comme la barre d'action et le viseur).
 * Sans Xaero's Minimap, ce mixin ne s'applique simplement pas.
 */
@Pseudo
@Mixin(targets = "xaero.hud.minimap.waypoint.render.world.WaypointWorldRenderer", remap = false)
public abstract class XaeroWaypointsMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void mcphone$hideWithPhone(CallbackInfoReturnable<Boolean> cir) {
        if (PhoneState.hidesHud()) cir.setReturnValue(false);
    }
}
