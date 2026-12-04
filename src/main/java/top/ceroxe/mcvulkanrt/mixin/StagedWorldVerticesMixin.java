package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.bridge.FeatureDraw;
import top.ceroxe.mcvulkanrt.bridge.WorldFeatureUpload;
import top.ceroxe.mcvulkanrt.renderer.TranslucentQuadSorting;

@Mixin(StagedVertexBuffer.class)
abstract class StagedWorldVerticesMixin implements WorldFeatureUpload.Vertices {
    @Unique private final TranslucentQuadSorting mcvulkanrt$worldSortingDecoder = new TranslucentQuadSorting();
    @Unique private boolean mcvulkanrt$sortWorldTranslucency;

    @Override @Invoker("finishLastVertexBuilder") public abstract void mcvulkanrt$finishVertices();

    @Override public void mcvulkanrt$sortWorldTranslucency(boolean enabled) {
        mcvulkanrt$sortWorldTranslucency = enabled;
    }

    @WrapOperation(method = "uploadDrawsToBuffers", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/StagedVertexBuffer;decodeSortingPoints(Lnet/minecraft/client/renderer/StagedVertexBuffer$Draw;)Lcom/mojang/blaze3d/vertex/CompactVectorArray;"))
    private CompactVectorArray worldSortingPoints(StagedVertexBuffer.Draw draw, Operation<CompactVectorArray> original) {
        if (mcvulkanrt$sortWorldTranslucency) {
            var points = ((FeatureDraw) draw).mcvulkanrt$closestSortingPoints(mcvulkanrt$worldSortingDecoder);
            if (points != null) return points;
        }
        return original.call(draw);
    }
}
