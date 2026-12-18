package fr.zeffut.mcphone.client;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import fr.zeffut.mcphone.mixin.GameRendererAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
//#if MC>=26.3
import net.minecraft.client.renderer.state.level.PlayerRenderState;
//#else
//$$ import org.joml.Matrix4fc;
//#endif

/**
 * Téléphone « au-dessus de tout » : le jeu dessine la main avant l'interface (titres, barre d'action,
 * tchat, barre de boss, HUD des autres mods…), qui passait donc devant le téléphone.
 *
 * Quand le téléphone est sorti (et qu'aucun autre écran n'est ouvert), on le retire du rendu normal de la main
 * et on relance ce rendu une seconde fois juste après l'interface, avec les mêmes réglages (projection,
 * lumière, brouillard, lightmap) et un tampon de profondeur vidé : le téléphone recouvre alors tout.
 * La main secondaire et le reste restent dessinés au moment habituel.
 *
 * Avec un pack de shaders Iris, la main passe par le pipeline d'Iris : on garde alors le rendu habituel.
 */
public final class PhoneLayer {
    private static boolean deferThisFrame, latePass;
    private static CameraRenderState camera;
    //#if MC>=26.3
    private static PlayerRenderState player;
    //#else
    //$$ private static float partialTicks;
    //$$ private static Matrix4fc modelView;
    //#endif
    private static GpuTextureView depth;
    private static GpuBufferSlice projection, fog, lights;
    private static ProjectionType projectionType;

    private PhoneLayer() {}

    /** Vrai pendant le second rendu de la main (après l'interface) : on n'y dessine que le téléphone. */
    public static boolean inLatePass() { return latePass; }

    /** Vrai si le téléphone de cette image est dessiné après l'interface (donc pas dans le rendu normal). */
    public static boolean deferred() { return deferThisFrame; }

    private static boolean wanted() {
        if (!PhoneState.isVisible() && !PhoneState.isOpen()) return false;
        if (irisShaders()) return false;
        Screen screen = Minecraft.getInstance().gui.screen();
        return screen == null || screen instanceof PhoneScreen;
    }

    /** Début du rendu normal de la main : on note tout ce qu'il faudra pour le refaire après l'interface. */
    //#if MC>=26.3
    public static void capture(CameraRenderState cameraState, PlayerRenderState playerState, GpuTextureView depthView) {
        camera = cameraState;
        player = playerState;
    //#else
    //$$ public static void capture(CameraRenderState cameraState, float a, Matrix4fc modelViewMatrix) {
    //$$     camera = cameraState;
    //$$     partialTicks = a;
    //$$     modelView = modelViewMatrix;
    //$$     GpuTextureView depthView = Minecraft.getInstance().gameRenderer.mainRenderTarget().getDepthTextureView();
    //#endif
        depth = depthView;
        projection = RenderSystem.getProjectionMatrixBuffer();
        projectionType = RenderSystem.getProjectionType();
        fog = RenderSystem.getShaderFog();
        lights = RenderSystem.getShaderLights();
        deferThisFrame = projection != null && depthView != null && wanted();
    }

    /** Juste après le dessin de l'interface : redessine le téléphone par-dessus. */
    public static void renderLate(GameRenderer renderer) {
        if (!deferThisFrame) return;
        deferThisFrame = false;
        if (!PhoneState.isVisible()) return;
        GameRendererAccessor acc = (GameRendererAccessor) renderer;
        GpuBufferSlice guiProjection = RenderSystem.getProjectionMatrixBuffer();
        ProjectionType guiType = RenderSystem.getProjectionType();
        GpuBufferSlice guiFog = RenderSystem.getShaderFog();
        GpuBufferSlice guiLights = RenderSystem.getShaderLights();
        boolean uiLightmap = acc.mcphone$useUiLightmap();
        latePass = true;
        try {
            //#if MC>=26.2
            RenderSystem.getDevice().createCommandEncoder().clearDepthTexture(depth.texture(), 0.0);
            //#else
            //$$ RenderSystem.getDevice().createCommandEncoder().clearDepthTexture(depth.texture(), 1.0);
            //#endif
            RenderSystem.setProjectionMatrix(projection, projectionType);
            if (fog != null) RenderSystem.setShaderFog(fog);
            if (lights != null) RenderSystem.setShaderLights(lights);
            acc.mcphone$setUseUiLightmap(false);
            //#if MC>=26.3
            acc.mcphone$renderItemInHand(camera, player, depth);
            //#else
            //$$ acc.mcphone$renderItemInHand(camera, partialTicks, modelView);
            //#if MC<26.2
            //$$ // 26.1 : la main est seulement « soumise » ; on vide la file tout de suite.
            //$$ renderer.getFeatureRenderDispatcher().renderAllFeatures();
            //$$ Minecraft.getInstance().renderBuffers().bufferSource().endBatch();
            //#endif
            //#endif
        } catch (Throwable t) {
            fr.zeffut.mcphone.PhoneMod.LOG.warn("Téléphone au-dessus de l'interface : échec, rendu habituel", t);
            broken = true;
        } finally {
            latePass = false;
            acc.mcphone$setUseUiLightmap(uiLightmap);
            if (guiProjection != null) RenderSystem.setProjectionMatrix(guiProjection, guiType);
            if (guiFog != null) RenderSystem.setShaderFog(guiFog);
            if (guiLights != null) RenderSystem.setShaderLights(guiLights);
        }
    }

    private static boolean broken;
    private static java.lang.reflect.Method irisInUse;
    private static Object irisApi;
    private static boolean irisChecked;

    private static boolean irisShaders() {
        if (broken) return true;
        if (!irisChecked) {
            irisChecked = true;
            try {
                Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                irisApi = api.getMethod("getInstance").invoke(null);
                irisInUse = api.getMethod("isShaderPackInUse");
            } catch (Throwable ignored) {
                irisApi = null;
            }
        }
        if (irisApi == null) return false;
        try {
            return (Boolean) irisInUse.invoke(irisApi);
        } catch (Throwable t) {
            return false;
        }
    }
}
