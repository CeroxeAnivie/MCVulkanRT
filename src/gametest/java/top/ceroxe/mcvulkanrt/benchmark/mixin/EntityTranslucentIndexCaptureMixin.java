package top.ceroxe.mcvulkanrt.benchmark.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.EntityTranslucentSortingGameTest;
import top.ceroxe.mcvulkanrt.bridge.FeatureDraw;

@Mixin(StagedVertexBuffer.class)
abstract class EntityTranslucentIndexCaptureMixin {
    @WrapOperation(method = "uploadDrawsToBuffers", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/vertex/MeshData$SortState;writeSortedIndexBuffer(Ljava/nio/ByteBuffer;Lcom/mojang/blaze3d/vertex/VertexSorting;)V"))
    private void captureIndices(MeshData.SortState state, ByteBuffer target, VertexSorting sorting, Operation<Void> write,
                                @Local StagedVertexBuffer.Draw draw) {
        int firstByte = target.position();
        write.call(state, target, sorting);
        EntityTranslucentSortingGameTest.capture(((FeatureDraw) draw).mcvulkanrt$renderType(), target, firstByte);
    }
}
