package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Map;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;
import top.ceroxe.mcvulkanrt.bridge.TerrainCompileSnapshot;
import top.ceroxe.mcvulkanrt.bridge.SurfaceRoughness;
import top.ceroxe.mcvulkanrt.bridge.TerrainRoughness;

/** Vanilla and Fabric both obtain terrain writers here, before emitting vertices. */
@Mixin(SectionCompiler.class)
abstract class TerrainSectionCompilerMixin {
    @WrapOperation(method={"lambda$compile$0","lambda$compile$1"},at=@At(value="INVOKE",
        target="Lcom/mojang/blaze3d/vertex/BufferBuilder;putBlockBakedQuad(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;)V"))
    private void captureMaterial(BufferBuilder writer,float x,float y,float z,BakedQuad quad,QuadInstance instance,Operation<Void> put){
        if(SurfaceRoughness.ENABLED)((TerrainRoughness.Writer)writer).mcvulkanrt$roughnessQuad(quad.materialInfo().sprite());
        put.call(writer,x,y,z,quad,instance);
    }
    @Inject(method="compile",at=@At("HEAD"))
    private void beginLiquids(CallbackInfoReturnable<SectionCompiler.Results> result){
        top.ceroxe.mcvulkanrt.bridge.LiquidBoundaryCapture.begin();
    }
    @Inject(method="compile",at=@At("RETURN"))
    private void prepareTerrainSnapshot(CallbackInfoReturnable<SectionCompiler.Results> result){
        ((top.ceroxe.mcvulkanrt.bridge.LiquidMesh.Owner)(Object)result.getReturnValue()).mcvulkanrt$liquid(top.ceroxe.mcvulkanrt.bridge.LiquidBoundaryCapture.finish());
        ((TerrainCompileSnapshot)(Object)result.getReturnValue()).mcvulkanrt$prepareTerrain();
    }

    @Inject(method = "getOrBeginLayer", at = @At("RETURN"))
    private void captureOpaqueNormals(Map<ChunkSectionLayer, BufferBuilder> builders, SectionBufferBuilderPack buffers,
            ChunkSectionLayer layer, CallbackInfoReturnable<BufferBuilder> result) {
        if (!layer.translucent()) ((TerrainVertexFrames.Builder)result.getReturnValue()).mcvulkanrt$captureTerrainNormals();
    }
}
