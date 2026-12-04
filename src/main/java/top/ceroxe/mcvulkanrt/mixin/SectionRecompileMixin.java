package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.CompiledTerrain;
import top.ceroxe.mcvulkanrt.bridge.TerrainCompileSnapshot;
import top.ceroxe.mcvulkanrt.terrain.ChunkUpdateDeadline;

@Mixin(targets="net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$CompileTask")
abstract class SectionRecompileMixin {
    @Shadow @Final private RenderSection this$1;

    @Inject(method = "doTask", at = @At(value = "INVOKE", target = "Ljava/lang/Thread;onSpinWait()V"))
    private void reportStagingPressure(CallbackInfoReturnable<?> ci) {
        var deadline = ((ChunkUpdateDeadline.Task) this).mcvulkanrt$deadline();
        if (deadline != null) deadline.stagingFull();
    }

    @ModifyExpressionValue(method = "doTask", at = @At(value = "INVOKE", target = "Ljava/util/Map;isEmpty()Z"))
    private boolean deferEmptyMeshPublication(boolean empty, @Local CompiledSectionMesh mesh) {
        if (!empty) return false;
        var deadline = ((ChunkUpdateDeadline.Task) this).mcvulkanrt$deadline();
        if (deadline == null) return true;
        // An empty build goes through no upload callback in vanilla. Publish it at the same
        // render-thread boundary as uploaded meshes, since it frees the previous GPU slices.
        var section = (SectionBuildAccess) this$1;
        var task = (SectionTaskAccess) this;
        deadline.publishEmptyMeshAtDeadline(() -> {
            if (task.mcvulkanrt$cancelled().get()) mesh.close();
            else section.mcvulkanrt$releaseSectionMesh(section.mcvulkanrt$setSectionMesh(mesh));
        });
        return false;
    }

    @ModifyExpressionValue(method="doTask",at=@At(value="INVOKE",target="Lnet/minecraft/client/renderer/chunk/SectionCompiler;compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;"))
    private SectionCompiler.Results shareCompiledLayers(SectionCompiler.Results results){
        if(this$1.getSectionMesh() instanceof CompiledTerrain old)
            ((TerrainCompileSnapshot)(Object)results).mcvulkanrt$reuseLayers(old);
        return results;
    }
}
