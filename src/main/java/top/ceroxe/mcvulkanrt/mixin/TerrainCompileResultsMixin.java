package top.ceroxe.mcvulkanrt.mixin;

import java.util.List;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.CompiledTerrain;
import top.ceroxe.mcvulkanrt.bridge.OpticalFallbackMesh;
import top.ceroxe.mcvulkanrt.bridge.OpticalMediumMesh;
import top.ceroxe.mcvulkanrt.bridge.TerrainCompileSnapshot;

@Mixin(SectionCompiler.Results.class)
abstract class TerrainCompileResultsMixin implements TerrainCompileSnapshot, OpticalFallbackMesh.Owner,top.ceroxe.mcvulkanrt.bridge.LiquidMesh.Owner {
    @Unique private OpticalFallbackMesh mcvulkanrt$opticalFallback = OpticalFallbackMesh.EMPTY;
    @Override public OpticalFallbackMesh mcvulkanrt$opticalFallback() { return mcvulkanrt$opticalFallback; }
    @Override public void mcvulkanrt$opticalFallback(OpticalFallbackMesh mesh) { mcvulkanrt$opticalFallback = mesh; }
    @Unique private top.ceroxe.mcvulkanrt.bridge.LiquidMesh mcvulkanrt$liquid=top.ceroxe.mcvulkanrt.bridge.LiquidMesh.EMPTY;
    @Override public top.ceroxe.mcvulkanrt.bridge.LiquidMesh mcvulkanrt$liquid(){return mcvulkanrt$liquid;}
    @Override public void mcvulkanrt$liquid(top.ceroxe.mcvulkanrt.bridge.LiquidMesh mesh){mcvulkanrt$liquid=mesh;}
    @Unique private CompiledTerrain.Snapshot mcvulkanrt$terrain;
    @Override public void mcvulkanrt$prepareTerrain(List<OpticalMediumMesh> opticalMedia){
        if(mcvulkanrt$terrain==null)mcvulkanrt$terrain=CompiledTerrain.capture((SectionCompiler.Results)(Object)this,opticalMedia);
    }
    @Override public CompiledTerrain mcvulkanrt$takeTerrain(){
        // Custom compile paths may construct Results without invoking SectionCompiler.
        if(mcvulkanrt$terrain==null)mcvulkanrt$terrain=CompiledTerrain.capture((SectionCompiler.Results)(Object)this);
        var result=mcvulkanrt$terrain;mcvulkanrt$terrain=null;return result;
    }
    @Override public void mcvulkanrt$reuseLayers(CompiledTerrain previous){
        if(mcvulkanrt$terrain!=null)mcvulkanrt$terrain=mcvulkanrt$terrain.sharingUnchangedLayers(previous);
    }
    @Inject(method="release",at=@At("HEAD"))
    private void releaseTerrain(CallbackInfo ci){mcvulkanrt$terrain=null;mcvulkanrt$liquid=top.ceroxe.mcvulkanrt.bridge.LiquidMesh.EMPTY;mcvulkanrt$opticalFallback=OpticalFallbackMesh.EMPTY;}
}
