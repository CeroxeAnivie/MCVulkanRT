package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.terrain.TerrainTranslucency;

@Mixin(MeshData.SortState.class)
abstract class TerrainSortStateMixin implements TerrainTranslucency.Owner {
    @Unique private @Nullable TerrainTranslucency mcvulkanrt$translucency;

    @Override public @Nullable TerrainTranslucency mcvulkanrt$translucency() { return mcvulkanrt$translucency; }

    @Override public void mcvulkanrt$translucency(TerrainTranslucency geometry) { mcvulkanrt$translucency = geometry; }

    @WrapOperation(method = {"buildSortedIndexBuffer", "writeSortedIndexBuffer"}, at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/vertex/VertexSorting;sort(Lcom/mojang/blaze3d/vertex/CompactVectorArray;)[I"))
    private int[] sortTerrain(VertexSorting sorting, CompactVectorArray centroids, Operation<int[]> sort) {
        if (mcvulkanrt$translucency != null && sorting instanceof TerrainTranslucency.Camera camera) {
            return mcvulkanrt$translucency.sort(camera, centroids, centers -> sort.call(sorting, centers));
        }
        return sort.call(sorting, centroids);
    }
}
