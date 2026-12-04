package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.terrain.TerrainTranslucency;

@Mixin(MeshData.class)
abstract class TerrainMeshSortingMixin implements TerrainTranslucency.Owner {
    @Unique private @Nullable TerrainTranslucency mcvulkanrt$preparedSort;

    @Override public @Nullable TerrainTranslucency mcvulkanrt$translucency() { return mcvulkanrt$preparedSort; }
    @Override public void mcvulkanrt$translucency(TerrainTranslucency geometry) { mcvulkanrt$preparedSort = geometry; }

    @WrapOperation(method = "sortQuads", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/vertex/MeshData$SortState;buildSortedIndexBuffer(Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;Lcom/mojang/blaze3d/vertex/VertexSorting;)Lcom/mojang/blaze3d/vertex/ByteBufferBuilder$Result;"))
    private @Nullable ByteBufferBuilder.Result captureTerrain(MeshData.SortState state, ByteBufferBuilder target,
            VertexSorting sorting, Operation<ByteBufferBuilder.Result> build) {
        TerrainTranslucency geometry = null;
        if (sorting instanceof TerrainTranslucency.Camera) {
            geometry = mcvulkanrt$preparedSort;
            if (geometry == null) geometry = TerrainTranslucency.capture((MeshData)(Object)this);
            if (geometry != null) ((TerrainTranslucency.Owner)(Object)state).mcvulkanrt$translucency(geometry);
        }
        var result = build.call(state, target, sorting);
        if (result != null && geometry != null) geometry.uploaded((TerrainTranslucency.Camera)sorting);
        return result;
    }
}
