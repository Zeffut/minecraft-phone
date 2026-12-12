package fr.zeffut.mcphone.mixin;

import fr.zeffut.mcphone.client.render.PhoneHolder;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(AvatarRenderState.class)
public class AvatarRenderStateMixin implements PhoneHolder {
    @Unique private float mcphone$phone;
    @Unique private boolean mcphone$own;

    @Override public float mcphone$phone() { return mcphone$phone; }

    @Override public void mcphone$setPhone(float value) { mcphone$phone = value; }

    @Override public boolean mcphone$own() { return mcphone$own; }

    @Override public void mcphone$setOwn(boolean value) { mcphone$own = value; }
}
