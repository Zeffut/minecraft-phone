package fr.zeffut.mcphone.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Hud.class)
public interface HudInvoker {
    @Invoker("extractCameraOverlays") void mcphone$cameraOverlays(GuiGraphicsExtractor g, DeltaTracker d);
    @Invoker("extractBossOverlay") void mcphone$boss(GuiGraphicsExtractor g, DeltaTracker d);
    @Invoker("extractSleepOverlay") void mcphone$sleep(GuiGraphicsExtractor g, DeltaTracker d);
    @Invoker("extractOverlayMessage") void mcphone$overlayMessage(GuiGraphicsExtractor g, DeltaTracker d);
    @Invoker("extractTitle") void mcphone$title(GuiGraphicsExtractor g, DeltaTracker d);
    @Invoker("extractChat") void mcphone$chat(GuiGraphicsExtractor g, DeltaTracker d);
    @Invoker("extractTabList") void mcphone$tabList(GuiGraphicsExtractor g, DeltaTracker d);
    @Invoker("extractSubtitleOverlay") void mcphone$subtitles(GuiGraphicsExtractor g, boolean defer);
}
