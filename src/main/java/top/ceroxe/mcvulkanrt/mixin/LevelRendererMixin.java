package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.SubmitNodeStorage;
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
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.VanillaFeatureSubmissionBoundary;
import net.minecraft.util.profiling.Profiler;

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

    @Shadow
    @Final
    private SubmitNodeStorage submitNodeStorage;

    @Shadow
    @Final
    private SectionOcclusionGraph sectionOcclusionGraph;

    @Redirect(
            method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            at = @At(value = "INVOKE", target = "Ljava/lang/Runnable;run()V"),
            remap = false
    )
    private void mcvulkanrt$deferVanillaPlayerSectionReadyUntilRtPresentation(Runnable callback) {
        RenderObservationHooks.runVanillaPlayerCompiledSectionCallback(callback);
    }

    @Inject(
            method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            at = @At("HEAD"),
            cancellable = true,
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
            cancellable = true,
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
         * Cancelling at render HEAD skipped that authoritative CPU boundary, so
         * MODEL facts alternated between present and absent and forced BLAS/TLAS
         * rebuilds every frame. Publishing after the original call mirrors UE5
         * GPUScene: current scene-proxy data exists before GPU pass selection.
         */
        RenderObservationHooks.dynamicFrameCollectionEnd();
        RenderObservationHooks.prepareRtTerrainFrame(optionsRenderState.renderDistance);
        RenderTarget target = gameRenderer.mainRenderTarget();
        if (!VanillaFeatureSubmissionBoundary.complete(
                RenderObservationHooks.tryReplaceLevelRender(target),
                submitNodeStorage
        )) {
            return;
        }

        sectionOcclusionGraph.update(
                cameraRenderState,
                optionsRenderState.fov,
                levelRenderState.chunkLoadingRenderState
        );

        /*
         * Cancellation occurs after vanilla pushed its model-view matrix and
         * profiler section. No GPU-facing resource exists yet, but those two CPU
         * scopes must be closed explicitly because the original epilogue will not
         * execute. Keeping this adjacent to the exact injection boundary makes
         * ownership auditable if Mojang changes render ordering in a later jar.
         */
        RenderSystem.getModelViewStack().popMatrix();
        Profiler.get().pop();
        callbackInfo.cancel();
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
        RenderObservationHooks.levelRendererEnd(gameRenderer.mainRenderTarget());
    }
}
