package fr.zeffut.mcphone.mixin;

import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.Projection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(GameRenderer.class)
public interface GameRendererAccessor {
    /** Projection utilisée pour dessiner la main (et donc le téléphone). */
    @Accessor("hudProjection")
    Projection mcphone$hudProjection();
}
