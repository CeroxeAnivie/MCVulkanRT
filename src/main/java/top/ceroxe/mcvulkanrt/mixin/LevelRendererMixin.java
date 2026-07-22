package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.joml.Matrix4fc;
import org.joml.Matrix4fStack;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;
import net.minecraft.util.profiling.ProfilerFiller;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.MinecraftTextureSamplingAdapter;
import top.ceroxe.mcvulkanrt.bridge.RendererClientLifecycle;
import top.ceroxe.mcvulkanrt.bridge.VanillaFeatureSubmissionBoundary;
import top.ceroxe.mcvulkanrt.bridge.VanillaSubmitCaptureContext;
import top.ceroxe.mcvulkanrt.mixin.accessor.LevelRendererCompileAccessor;
import top.ceroxe.mcvulkanrt.renderer.LevelRendererStageTiming;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameEnvironment;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.MinecraftRenderFrameTiming;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtOwnedVanillaTailTelemetry;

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
        LevelRendererStageTiming.beginFrame(MinecraftRenderFrameTiming.currentFrameSequence());
        RenderObservationHooks.levelRendererStart(renderBlockOutline, shouldRenderSky);
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.OBS_SKY);
        RenderObservationHooks.skyRenderState(levelRenderState.skyRenderState);
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.OBS_ENVIRONMENT);
        RendererFrameEnvironment frameEnvironment = RenderObservationHooks.environmentRenderState(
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
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.OBS_FRAME_STATE);
        RenderTarget target = gameRenderer.mainRenderTarget();
        RenderObservationHooks.levelRendererFrameState(
                cameraRenderState,
                levelModelViewMatrix,
                target == null ? 0 : target.width,
                target == null ? 0 : target.height,
                frameEnvironment,
                renderBlockOutline,
                shouldRenderSky,
                MinecraftTextureSamplingAdapter.adapt(
                        optionsRenderState.textureFiltering,
                        optionsRenderState.maxAnisotropyValue
                )
        );
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.OBS_VISIBLE_SECTIONS);
        var visibleSections = ((LevelRenderer) (Object) this).visibleSections();
        RenderObservationHooks.visibleSections(visibleSections);
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.REPOSITION);
    }

    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;submitFeatures(Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;Z)V"), remap = false)
    private void mcvulkanrt$beforeSubmitFeatures(GraphicsResourceAllocator a, DeltaTracker b, boolean c, CameraRenderState d, Matrix4fc e, GpuBufferSlice f, Vector4f g, boolean h, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.SUBMIT_FEATURES);
    }

    @Inject(method = "submitFeatures", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$beforeSubmitEntities(LevelRenderState state, SubmitNodeCollector collector, boolean outline, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.SUBMIT_ENTITIES);
    }

    @Inject(
            method = "submitFeatures",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;submitBlockEntities(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V"),
            remap = false
    )
    private void mcvulkanrt$beforeSubmitBlockEntities(LevelRenderState state, SubmitNodeCollector collector, boolean outline, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.SUBMIT_BLOCK_ENTITIES);
    }

    @Inject(
            method = "submitFeatures",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;submitBlockDestroyAnimation(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V"),
            remap = false
    )
    private void mcvulkanrt$beforeSubmitDestroyAnimation(LevelRenderState state, SubmitNodeCollector collector, boolean outline, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.SUBMIT_DESTROY_ANIMATION);
        VanillaSubmitCaptureContext.captureBlockDecals(state.blockBreakingRenderStates);
    }

    @Inject(
            method = "submitFeatures",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/state/level/ParticlesRenderState;submit(Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"),
            remap = false
    )
    private void mcvulkanrt$beforeSubmitParticles(LevelRenderState state, SubmitNodeCollector collector, boolean outline, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.SUBMIT_PARTICLES);
    }

    @Inject(
            method = "submitFeatures",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;finalizeGizmoCollection()V"),
            remap = false
    )
    private void mcvulkanrt$beforeSubmitOutlineGizmos(LevelRenderState state, SubmitNodeCollector collector, boolean outline, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.SUBMIT_OUTLINE_GIZMOS);
    }

    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"), remap = false)
    private void mcvulkanrt$beforePrepareFeatures(GraphicsResourceAllocator a, DeltaTracker b, boolean c, CameraRenderState d, Matrix4fc e, GpuBufferSlice f, Vector4f g, boolean h, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.PREPARE_FEATURES);
    }

    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V", at = @At(value = "NEW", target = "com/mojang/blaze3d/framegraph/FrameGraphBuilder"), remap = false)
    private void mcvulkanrt$beforeFrameGraphSetup(GraphicsResourceAllocator a, DeltaTracker b, boolean c, CameraRenderState d, Matrix4fc e, GpuBufferSlice f, Vector4f g, boolean h, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.FRAME_GRAPH_ALLOC);
    }

    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;prepareChunkRenders(Lorg/joml/Matrix4fc;)Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;"), remap = false)
    private void mcvulkanrt$beforeChunkRenderPrepare(GraphicsResourceAllocator a, DeltaTracker b, boolean c, CameraRenderState d, Matrix4fc e, GpuBufferSlice f, Vector4f g, boolean h, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.CHUNK_RENDER_PREPARE);
    }

    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;addMainPass(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/util/profiling/ProfilerFiller;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;)V"), remap = false)
    private void mcvulkanrt$beforeFrameGraphPassSetup(GraphicsResourceAllocator a, DeltaTracker b, boolean c, CameraRenderState d, Matrix4fc e, GpuBufferSlice f, Vector4f g, boolean h, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.FRAME_GRAPH_PASS_SETUP);
    }

    @Inject(
            method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/LevelRenderer;submitFeatures(Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;Z)V",
                    shift = At.Shift.AFTER
            ),
            cancellable = true,
            locals = LocalCapture.CAPTURE_FAILHARD,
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
            CallbackInfo callbackInfo,
            float deltaPartialTick,
            ProfilerFiller profiler,
            Matrix4fStack modelViewStack
    ) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.POST_SUBMIT_RT);
        /*
         * Vanilla 26.2 materializes animated entity and block-entity models in
         * submitFeatures(), after extraction but before feature preparation,
         * vertex upload, frame-graph construction, or raster command recording.
         * Publish those facts before RT scheduling. Once a committed RT frame
         * owns presentation, the renderer-owned snapshot pipeline is the only
         * terrain source: vanilla compiler, upload, occlusion, and frame-graph
         * work would produce a discarded OpenGL world a second time.
         */
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.DYNAMIC_COLLECTION_END);
        RenderObservationHooks.dynamicFrameCollectionEnd();
        RendererClientLifecycle.applyCompletedResourceReloads();
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.PREPARE_RT_TERRAIN);
        RenderObservationHooks.prepareRtTerrainFrame(optionsRenderState.renderDistance);
        // Vanilla samples ChunkVisibility while constructing ChunkSectionInfo, after feature
        // submission and immediately before terrain preparation. RT takeover bypasses that call,
        // so this is the nearest surviving publication boundary in the same render invocation.
        RendererClientLifecycle.observeSectionVisibilities(
                ((LevelRenderer) (Object) this).visibleSections(),
                net.minecraft.util.Util.getMillis()
        );
        // CFR's submitFeatures/prepare terrain boundary is the sole scene publication point.
        // Hooks only accumulate immutable facts; this call assigns the next renderer revision.
        if (RendererClientLifecycle.publishPendingScene()) {
            RendererClientLifecycle.publishPendingFrame();
        }
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.TRY_RT_REPLACEMENT);
        RenderObservationHooks.WorldPassDecision worldPassDecision =
                RenderObservationHooks.decideWorldPassBeforeVanillaFrameGraph(gameRenderer.mainRenderTarget());
        if (!worldPassDecision.rtOwned()) {
            return;
        }

        /*
         * Minecraft's prepareFrame() is the raster ownership transfer: it sorts
         * every CPU submit phase, prepares feature renderers, and uploads the
         * shared vertex buffer. RT has already captured the authoritative model
         * facts at submitFeatures(), so performing that GPU-facing work merely
         * to close PreparedFrame recreates most of the discarded raster frame.
         * Drain the feature phase owners directly, then terminate the vanilla
         * world producer. The old implementation retained compileSections() as
         * an "observation" tail, but Minecraft's CompileTask writes every
         * completed section into UberGpuBuffer before uploadTerrainBuffersToGpu()
         * is reached. That made RT active frames pay the complete OpenGL terrain
         * compiler/upload cost even though the frame graph was already skipped.
         * RT owns its immutable section source through the renderer bridge's
         * bounded snapshot pipeline. The scheduler is still Minecraft's legal
         * producer of RenderSectionRegion data, so the compile pass remains the
         * bridge for new source snapshots. Once RT owns presentation, however,
         * vanilla's occlusion graph becomes a second visibility owner: fast camera
         * motion repeatedly schedules full graph rebuilds whose output is not the
         * RT presentation contract. Keeping visibility ownership inside the
         * renderer source/admission chain matches the UE-style GPUScene split:
         * one owner publishes scene membership, downstream systems consume that
         * publication instead of recomputing a discarded raster visibility graph.
         */
        boolean modelViewPopped = false;
        long ownedTailStartNanos = System.nanoTime();
        try {
            if (worldPassDecision.compileSections()) {
                ((LevelRendererCompileAccessor) (Object) this).mcvulkanrt$compileSections(cameraRenderState);
            }
            if (worldPassDecision.updateOcclusion()) {
                LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.OCCLUSION);
                ((LevelRenderer) (Object) this).sectionOcclusionGraph().update(
                        cameraRenderState,
                        optionsRenderState.fov,
                        levelRenderState.chunkLoadingRenderState
                );
            }
            RenderObservationHooks.pumpRtBootstrap();
            VanillaFeatureSubmissionBoundary.complete(true, submitNodeStorage);
            modelViewStack.popMatrix();
            modelViewPopped = true;
            LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.TAIL);
        } finally {
            RtOwnedVanillaTailTelemetry.record(
                    System.nanoTime() - ownedTailStartNanos,
                    worldPassDecision.compileSections(),
                    worldPassDecision.updateOcclusion(),
                    false
            );
            if (!modelViewPopped) {
                modelViewStack.popMatrix();
            }
            LevelRendererStageTiming.endFrame();
            callbackInfo.cancel();
        }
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

    /**
     * Minecraft 26.2 executes sky, terrain, features, weather and post-chain
     * rasterization inside this frame graph. Once RT owns a committed frame,
     * present before this call and skip only that duplicate world raster work;
     * the method then continues with vanilla compile/upload/occlusion work.
     */
    @Redirect(
            method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;execute(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder$Inspector;)V"
            ),
            remap = false
    )
    private void mcvulkanrt$executeVanillaWorldFrameGraphOrPresentRt(
            FrameGraphBuilder frameGraph,
            GraphicsResourceAllocator resourceAllocator,
            FrameGraphBuilder.Inspector inspector
    ) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.FRAME_GRAPH_EXECUTE);
        if (RenderObservationHooks.tryReplaceLevelRenderBeforeVanillaWorldFrameGraph(
                gameRenderer.mainRenderTarget()
        )) {
            LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.FRAME_GRAPH_CLEANUP);
            return;
        }
        RenderObservationHooks.vanillaWorldFrameGraphBegin();
        try {
            frameGraph.execute(resourceAllocator, inspector);
        } finally {
            RenderObservationHooks.vanillaWorldFrameGraphEnd();
            LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.FRAME_GRAPH_CLEANUP);
        }
    }

    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;close()V", shift = At.Shift.AFTER), remap = false)
    private void mcvulkanrt$beforeCompileSections(GraphicsResourceAllocator a, DeltaTracker b, boolean c, CameraRenderState d, Matrix4fc e, GpuBufferSlice f, Vector4f g, boolean h, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.COMPILE_SECTIONS);
    }

    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;compileSections(Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V", shift = At.Shift.AFTER), remap = false)
    private void mcvulkanrt$beforeTerrainUpload(GraphicsResourceAllocator a, DeltaTracker b, boolean c, CameraRenderState d, Matrix4fc e, GpuBufferSlice f, Vector4f g, boolean h, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.TERRAIN_UPLOAD);
    }

    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;uploadTerrainBuffersToGpu()V", shift = At.Shift.AFTER), remap = false)
    private void mcvulkanrt$beforeOcclusion(GraphicsResourceAllocator a, DeltaTracker b, boolean c, CameraRenderState d, Matrix4fc e, GpuBufferSlice f, Vector4f g, boolean h, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.OCCLUSION);
    }

    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SectionOcclusionGraph;update(Lnet/minecraft/client/renderer/state/level/CameraRenderState;ILnet/minecraft/client/renderer/state/level/ChunkLoadingRenderState;)V", shift = At.Shift.AFTER), remap = false)
    private void mcvulkanrt$beforeLevelTail(GraphicsResourceAllocator a, DeltaTracker b, boolean c, CameraRenderState d, Matrix4fc e, GpuBufferSlice f, Vector4f g, boolean h, CallbackInfo ci) {
        LevelRendererStageTiming.transition(LevelRendererStageTiming.Stage.TAIL);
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
        boolean rtOwnedWorldFrameGraph = RenderObservationHooks.consumeRtOwnedWorldFrameGraph();
        if (!rtOwnedWorldFrameGraph) {
            RenderObservationHooks.tryReplaceLevelRender(gameRenderer.mainRenderTarget());
        }
        RenderObservationHooks.levelRendererEnd(gameRenderer.mainRenderTarget(), !rtOwnedWorldFrameGraph);
        LevelRendererStageTiming.endFrame();
    }
}
