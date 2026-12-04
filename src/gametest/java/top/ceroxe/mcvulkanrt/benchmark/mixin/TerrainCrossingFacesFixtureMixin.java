package top.ceroxe.mcvulkanrt.benchmark.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.TerrainTranslucentSortingGameTest;

@Mixin(SectionCompiler.class)
abstract class TerrainCrossingFacesFixtureMixin {
    @WrapOperation(method = "compile", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/vertex/BufferBuilder;build()Lcom/mojang/blaze3d/vertex/MeshData;"))
    private MeshData insertCrossingFaces(BufferBuilder buffer, Operation<MeshData> build,
            @Local(argsOnly = true) SectionPos section, @Local ChunkSectionLayer layer) {
        if (layer == ChunkSectionLayer.TRANSLUCENT) TerrainTranslucentSortingGameTest.addCrossingFaces(section, buffer);
        return build.call(buffer);
    }
}
