package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.LiveVanillaSectionTraceCapture;
import top.ceroxe.mcvulkanrt.bridge.RendererClientLifecycle;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceRecorder;

/**
 * Preserves Minecraft's section scheduling and visibility metadata while
 * removing discarded raster tessellation after RT owns presentation.
 *
 * <p>Before takeover, vanilla compilation remains byte-for-byte authoritative.
 * After takeover, the RT bridge still needs the immutable region, occlusion
 * visibility, and block-entity discovery, but no code consumes the generated
 * raster {@code MeshData}. Building and uploading those buffers only to close
 * them immediately was the dominant sampled CPU hotspot.</p>
 */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$CompileTask", remap = false)
public abstract class SectionRenderDispatcherCompileTaskMixin {
    @Unique
    private RendererClientLifecycle.SectionCompilation mcvulkanrt$sectionCompilation;
    @Unique
    private SectionRenderTrace mcvulkanrt$compiledTrace;

    @Redirect(
            method = "doTask",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/chunk/SectionCompiler;compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;"
            ),
            remap = false
    )
    private SectionCompiler.Results mcvulkanrt$observeCompiledSection(
            SectionCompiler compiler,
            SectionPos sectionPos,
            RenderSectionRegion region,
            VertexSorting vertexSorting,
            SectionBufferBuilderPack builders
    ) {
        SectionKey key = new SectionKey(sectionPos.x(), sectionPos.y(), sectionPos.z());
        mcvulkanrt$sectionCompilation = RendererClientLifecycle.beginSectionCompilation(
                sectionPos.x(), sectionPos.y(), sectionPos.z()
        );
        boolean captureOwners = mcvulkanrt$sectionCompilation != null
                || SectionRenderTraceRecorder.enabled();
        if (captureOwners) {
            LiveVanillaSectionTraceCapture.begin(key);
        }
        try {
            SectionCompiler.Results results = RenderObservationHooks.renderReplacementOwnsWorldTail()
                    && !captureOwners
                    ? mcvulkanrt$compileRtOwnedMetadata(sectionPos, region)
                    : compiler.compile(sectionPos, region, vertexSorting, builders);
            if (captureOwners) {
                LiveVanillaSectionTraceCapture.finish(key, results);
            }
            SectionRenderTrace liveTrace = captureOwners
                    ? LiveVanillaSectionTraceCapture.consume(key, results)
                    : null;
            if (mcvulkanrt$sectionCompilation != null) {
                mcvulkanrt$compiledTrace = liveTrace;
            }
            RenderObservationHooks.compiledSectionMeshProduced(sectionPos, region, results, liveTrace);
            return results;
        } catch (Throwable failure) {
            mcvulkanrt$sectionCompilation = null;
            mcvulkanrt$compiledTrace = null;
            LiveVanillaSectionTraceCapture.abort();
            throw failure;
        }
    }

    /**
     * CFR shows that cancellation remains possible while layer buffers are uploaded after
     * SectionCompiler returns. Publishing here, at the enclosing task's final result, prevents a
     * cancelled mesh generation from becoming renderer-visible.
     */
    @Inject(method = "doTask", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$commitSuccessfulCompiledSection(
            SectionBufferBuilderPack builders,
            CallbackInfoReturnable<
                    SectionRenderDispatcher.RenderSection.SectionTask.SectionTaskResult
                    > callbackInfo
    ) {
        RendererClientLifecycle.SectionCompilation compilation = mcvulkanrt$sectionCompilation;
        SectionRenderTrace trace = mcvulkanrt$compiledTrace;
        mcvulkanrt$sectionCompilation = null;
        mcvulkanrt$compiledTrace = null;
        if (compilation != null
                && trace != null
                && callbackInfo.getReturnValue()
                == SectionRenderDispatcher.RenderSection.SectionTask.SectionTaskResult.SUCCESSFUL) {
            RendererClientLifecycle.completeSectionCompilation(compilation, trace);
        }
    }

    /**
     * Builds only the Minecraft metadata consumed after RT takeover.
     *
     * <p>The scan deliberately mirrors the non-raster part of 26.2's
     * {@code SectionCompiler.compile}: solid-render blocks feed {@link VisGraph}
     * and block entities remain discoverable by the next feature submission.
     * Returning an empty rendered-layer map makes the original CompileTask take
     * its normal successful empty-mesh branch, so task completion, mesh epoch,
     * and occlusion graph ownership remain vanilla-controlled.</p>
     */
    private static SectionCompiler.Results mcvulkanrt$compileRtOwnedMetadata(
            SectionPos sectionPos,
            RenderSectionRegion region
    ) {
        SectionCompiler.Results results = new SectionCompiler.Results();
        VisGraph visibility = new VisGraph();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int minX = sectionPos.minBlockX();
        int minY = sectionPos.minBlockY();
        int minZ = sectionPos.minBlockZ();
        for (int localY = 0; localY < 16; localY++) {
            for (int localZ = 0; localZ < 16; localZ++) {
                for (int localX = 0; localX < 16; localX++) {
                    cursor.set(minX + localX, minY + localY, minZ + localZ);
                    BlockState blockState = region.getBlockState(cursor);
                    if (blockState.isAir()) {
                        continue;
                    }
                    if (blockState.isSolidRender()) {
                        visibility.setOpaque(cursor);
                    }
                    if (blockState.hasBlockEntity()) {
                        BlockEntity blockEntity = region.getBlockEntity(cursor);
                        if (blockEntity != null) {
                            results.blockEntities.add(blockEntity);
                        }
                    }
                }
            }
        }
        results.visibilitySet = visibility.resolve();
        return results;
    }
}
