package fr.zeffut.mcphone.mixin;

import fr.zeffut.mcphone.client.net.Presence;
import fr.zeffut.mcphone.client.render.PhoneHolder;
import fr.zeffut.mcphone.client.render.PhoneLayer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.HumanoidArm;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Ajoute le téléphone en main aux joueurs vus en troisième personne. */
@Mixin(AvatarRenderer.class)
public abstract class AvatarRendererMixin {
    @SuppressWarnings({"unchecked", "rawtypes"})
    @Inject(method = "<init>", at = @At("TAIL"))
    private void mcphone$addPhoneLayer(EntityRendererProvider.Context context, boolean slimSteve, CallbackInfo ci) {
        ((LivingEntityRendererInvoker) (Object) this).mcphone$addLayer(new PhoneLayer((AvatarRenderer) (Object) this));
    }

    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
            at = @At("TAIL"))
    private void mcphone$extractPhone(Avatar entity, AvatarRenderState state, float partialTicks, CallbackInfo ci) {
        float p = Presence.amount(entity.getUUID());
        PhoneHolder h = (PhoneHolder) state;
        h.mcphone$setPhone(p);
        Minecraft mc = Minecraft.getInstance();
        h.mcphone$setOwn(mc.player != null && mc.player.getUUID().equals(entity.getUUID()));
        if (p > 0.3f) {
            // La main qui tient le téléphone lâche l'objet tenu (comme en vue à la première personne).
            if (state.mainArm == HumanoidArm.RIGHT) state.rightHandItemState.clear();
            else state.leftHandItemState.clear();
        }
    }
}
