package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.terrain.TerrainTranslucency;

@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$ResortTransparencyTask")
abstract class TerrainResortTaskMixin {
    @WrapOperation(method = "doTask", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;isDifferentPointOfView(Lnet/minecraft/client/renderer/chunk/TranslucencyPointOfView;)Z"))
    private boolean allowCameraResort(CompiledSectionMesh mesh, TranslucencyPointOfView pointOfView,
            Operation<Boolean> different, @Local VertexSorting sorting) {
        var geometry = TerrainTranslucency.of(mesh.getTransparencyState());
        return different.call(mesh, pointOfView) || (geometry != null
                && sorting instanceof TerrainTranslucency.Camera camera && geometry.needsUpload(camera));
    }

    @WrapOperation(method = "doTask", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;addSectionBuffersToUberBuffer(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;Ljava/nio/ByteBuffer;Ljava/nio/ByteBuffer;)Z"))
    private boolean trackStagedOrder(RenderSection section, ChunkSectionLayer layer, CompiledSectionMesh mesh,
            ByteBuffer vertices, ByteBuffer indices, Operation<Boolean> stage, @Local VertexSorting sorting) {
        boolean staged = stage.call(section, layer, mesh, vertices, indices);
        if (staged && sorting instanceof TerrainTranslucency.Camera camera) {
            var geometry = TerrainTranslucency.of(mesh.getTransparencyState());
            if (geometry != null) geometry.uploaded(camera);
        }
        return staged;
    }
}
