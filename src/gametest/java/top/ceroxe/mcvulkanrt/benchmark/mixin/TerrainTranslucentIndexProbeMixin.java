package top.ceroxe.mcvulkanrt.benchmark.mixin;

import java.nio.ByteBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.TerrainTranslucentSortingGameTest;

@Mixin(RenderSection.class)
abstract class TerrainTranslucentIndexProbeMixin {
    @Inject(method = "addSectionBuffersToUberBuffer", at = @At("RETURN"))
    private void recordStagedOrder(ChunkSectionLayer layer, CompiledSectionMesh mesh, ByteBuffer vertices,
            ByteBuffer indices, CallbackInfoReturnable<Boolean> callback) {
        if (layer == ChunkSectionLayer.TRANSLUCENT && indices != null && callback.getReturnValueZ()) {
            TerrainTranslucentSortingGameTest.capture(((RenderSection)(Object)this).getRenderOrigin(), mesh, indices, vertices != null);
        }
    }
}
