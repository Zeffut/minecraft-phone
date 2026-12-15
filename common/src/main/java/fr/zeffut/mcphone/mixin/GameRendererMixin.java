package fr.zeffut.mcphone.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import fr.zeffut.mcphone.client.FrameGrabber;
import fr.zeffut.mcphone.client.PhoneState;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.level.GameType;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Image du monde juste avant la main et l'interface (aussi en vue à la 3e personne, pour les selfies). */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Inject(method = "renderItemInHand", at = @At("HEAD"))
    private void mcphone$worldRendered(CallbackInfo ci) {
        FrameGrabber.onWorldRendered();
    }

    /**
     * Mode spectateur : le jeu ne dessine pas la main en première personne. Quand le téléphone est sorti,
     * on laisse passer le rendu de la main pour qu'il s'affiche (les bras vanilla restent cachés, voir
     * FirstPersonHandsMixin).
     */
    @WrapOperation(method = "renderItemInHand", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;getPlayerMode()Lnet/minecraft/world/level/GameType;"))
    private GameType mcphone$phoneInSpectator(MultiPlayerGameMode gameMode, Operation<GameType> original) {
        GameType mode = original.call(gameMode);
        return mode == GameType.SPECTATOR && (PhoneState.isOpen() || PhoneState.isVisible()) ? GameType.SURVIVAL : mode;
    }
}
