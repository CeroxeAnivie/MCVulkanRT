package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import java.util.Map;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;
import top.ceroxe.mcvulkanrt.bridge.TerrainCompileSnapshot;

/** Vanilla and Fabric both obtain terrain writers here, before emitting vertices. */
@Mixin(SectionCompiler.class)
abstract class TerrainSectionCompilerMixin {
    @Inject(method="compile",at=@At("RETURN"))
    private void prepareTerrainSnapshot(CallbackInfoReturnable<SectionCompiler.Results> result){
        ((TerrainCompileSnapshot)(Object)result.getReturnValue()).mcvulkanrt$prepareTerrain();
    }

    @Inject(method = "getOrBeginLayer", at = @At("RETURN"))
    private void captureOpaqueNormals(Map<ChunkSectionLayer, BufferBuilder> builders, SectionBufferBuilderPack buffers,
            ChunkSectionLayer layer, CallbackInfoReturnable<BufferBuilder> result) {
        if (!layer.translucent()) ((TerrainVertexFrames.Builder)result.getReturnValue()).mcvulkanrt$captureTerrainNormals();
    }
}
