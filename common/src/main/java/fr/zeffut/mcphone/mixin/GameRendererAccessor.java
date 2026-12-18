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

    @Accessor("useUiLightmap")
    boolean mcphone$useUiLightmap();

    @Accessor("useUiLightmap")
    void mcphone$setUseUiLightmap(boolean value);

    /** Second rendu de la main, après l'interface (téléphone au-dessus de tout). */
    @org.spongepowered.asm.mixin.gen.Invoker("renderItemInHand")
    //#if MC>=26.3
    void mcphone$renderItemInHand(net.minecraft.client.renderer.state.level.CameraRenderState cameraState,
                                  net.minecraft.client.renderer.state.level.PlayerRenderState playerState,
                                  com.mojang.renderpearl.api.textures.GpuTextureView depthTextureView);
    //#else
    //$$ void mcphone$renderItemInHand(net.minecraft.client.renderer.state.level.CameraRenderState cameraState, float a, org.joml.Matrix4fc modelViewMatrix);
    //#endif
}
