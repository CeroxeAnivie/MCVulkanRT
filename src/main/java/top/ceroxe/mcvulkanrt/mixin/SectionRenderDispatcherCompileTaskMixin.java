package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.bridge.LiveVanillaSectionTraceCapture;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceRecorder;

/**
 * Observes Minecraft's authoritative section compiler boundary.
 *
 * <p>The bridge must never synthesize a reduced compiler result after RT
 * takeover. {@code SectionCompiler.compile} owns visibility, rendered-layer,
 * translucent-sort and block-entity semantics; replacing it with a metadata
 * scan creates a second incompatible world state. This redirect calls the
 * original compiler exactly once and observes that exact result before the
 * original CompileTask consumes or closes transient mesh data.</p>
 */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$CompileTask", remap = false)
public abstract class SectionRenderDispatcherCompileTaskMixin {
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
        boolean captureOwners = SectionRenderTraceRecorder.enabled();
        if (captureOwners) {
            LiveVanillaSectionTraceCapture.begin(key);
        }
        try {
            SectionCompiler.Results results = compiler.compile(sectionPos, region, vertexSorting, builders);
            if (captureOwners) {
                LiveVanillaSectionTraceCapture.finish(key, results);
            }
            SectionRenderTrace liveTrace = captureOwners
                    ? LiveVanillaSectionTraceCapture.consume(key, results)
                    : null;
            RenderObservationHooks.compiledSectionMeshProduced(sectionPos, region, results, liveTrace);
            return results;
        } catch (Throwable failure) {
            LiveVanillaSectionTraceCapture.abort();
            throw failure;
        }
    }

}
