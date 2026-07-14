package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

/**
 * Observes vanilla's background section compiler before it releases MeshData.
 * The hook is deliberately read-only: it establishes the exact 26.2 vertex
 * contract before the RT bridge can replace voxel rescans with compiled data.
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
        SectionCompiler.Results results = compiler.compile(sectionPos, region, vertexSorting, builders);
        RenderObservationHooks.compiledSectionMeshProduced(sectionPos, region, results);
        return results;
    }
}
