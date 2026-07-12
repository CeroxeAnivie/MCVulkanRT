package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

@Mixin(value = LevelRenderer.class, remap = false)
public abstract class LevelRendererMixin {
    @Shadow
    @Final
    private GameRenderer gameRenderer;

    @Shadow
    @Final
    private LevelRenderState levelRenderState;

    @Shadow
    @Final
    private OptionsRenderState optionsRenderState;

    @Inject(
            method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$beforeRender(
            GraphicsResourceAllocator resourceAllocator,
            DeltaTracker deltaTracker,
            boolean renderBlockOutline,
            CameraRenderState cameraRenderState,
            Matrix4fc levelModelViewMatrix,
            GpuBufferSlice fogBuffer,
            Vector4f fogColor,
            boolean shouldRenderSky,
            CallbackInfo callbackInfo
    ) {
        RenderObservationHooks.levelRendererStart(renderBlockOutline, shouldRenderSky);
        RenderObservationHooks.skyRenderState(levelRenderState.skyRenderState);
        RenderObservationHooks.environmentRenderState(
                cameraRenderState,
                levelRenderState.weatherRenderState,
                levelRenderState.cloudColor,
                levelRenderState.cloudHeight,
                levelRenderState.gameTime,
                optionsRenderState.cloudStatus,
                optionsRenderState.cloudRange,
                deltaTracker.getGameTimeDeltaPartialTick(false),
                fogColor,
                shouldRenderSky
        );
        RenderTarget target = gameRenderer.mainRenderTarget();
        RenderObservationHooks.levelRendererFrameState(
                cameraRenderState,
                levelModelViewMatrix,
                target == null ? 0 : target.width,
                target == null ? 0 : target.height,
                renderBlockOutline,
                shouldRenderSky
        );
        RenderObservationHooks.visibleSections(((LevelRenderer) (Object) this).visibleSections());
    }

    @Inject(
            method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/LevelRenderer;submitFeatures(Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;Z)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterAuthoritativeFeatureSubmission(
            GraphicsResourceAllocator resourceAllocator,
            DeltaTracker deltaTracker,
            boolean renderBlockOutline,
            CameraRenderState cameraRenderState,
            Matrix4fc levelModelViewMatrix,
            GpuBufferSlice fogBuffer,
            Vector4f fogColor,
            boolean shouldRenderSky,
            CallbackInfo callbackInfo
    ) {
        /*
         * Vanilla 26.2 materializes animated entity and block-entity models in
         * submitFeatures(), after extraction but before feature preparation,
         * vertex upload, frame-graph construction, or raster command recording.
         * Publish those facts before RT scheduling, but leave the remaining
         * vanilla method intact: its tail compiles/uploads terrain, refreshes
         * occlusion, and releases LevelLoadTracker when the player section is
         * genuinely visible. RT must use that interval for parallel prewarm,
         * never convert it into an RT-owned loading wait.
         */
        RenderObservationHooks.dynamicFrameCollectionEnd();
        RenderObservationHooks.prepareRtTerrainFrame(optionsRenderState.renderDistance);
    }

    @Inject(
            method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/LevelRenderer;compileSections(Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void mcvulkanrt$afterVanillaSectionCompilation(
            GraphicsResourceAllocator resourceAllocator,
            DeltaTracker deltaTracker,
            boolean renderBlockOutline,
            CameraRenderState cameraRenderState,
            Matrix4fc levelModelViewMatrix,
            GpuBufferSlice fogBuffer,
            Vector4f fogColor,
            boolean shouldRenderSky,
            CallbackInfo callbackInfo
    ) {
        /* One bounded poll after vanilla submits section work; all later RT work stays asynchronous. */
        RenderObservationHooks.pumpRtBootstrap();
    }

    @Inject(
            method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/lang/Runnable;run()V"
            ),
            remap = false
    )
    private void mcvulkanrt$beforePlayerSectionReadyCallback(
            GraphicsResourceAllocator resourceAllocator,
            DeltaTracker deltaTracker,
            boolean renderBlockOutline,
            CameraRenderState cameraRenderState,
            Matrix4fc levelModelViewMatrix,
            GpuBufferSlice fogBuffer,
            Vector4f fogColor,
            boolean shouldRenderSky,
            CallbackInfo callbackInfo
    ) {
        RenderObservationHooks.takeoverLifecycleEdge("playerSectionReadyCallback");
    }

    @Inject(
            method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$afterRender(
            GraphicsResourceAllocator resourceAllocator,
            DeltaTracker deltaTracker,
            boolean renderBlockOutline,
            CameraRenderState cameraRenderState,
            Matrix4fc levelModelViewMatrix,
            GpuBufferSlice fogBuffer,
            Vector4f fogColor,
            boolean renderBlockEntities,
            CallbackInfo callbackInfo
    ) {
        RenderObservationHooks.dynamicFrameCollectionEnd();
        RenderObservationHooks.tryReplaceLevelRender(gameRenderer.mainRenderTarget());
        RenderObservationHooks.levelRendererEnd(gameRenderer.mainRenderTarget());
    }
}
