package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.CompiledTerrain;
import top.ceroxe.mcvulkanrt.bridge.TerrainCompileSnapshot;

@Mixin(SectionCompiler.Results.class)
abstract class TerrainCompileResultsMixin implements TerrainCompileSnapshot,top.ceroxe.mcvulkanrt.bridge.LiquidMesh.Owner {
    @Unique private top.ceroxe.mcvulkanrt.bridge.LiquidMesh mcvulkanrt$liquid=top.ceroxe.mcvulkanrt.bridge.LiquidMesh.EMPTY;
    @Override public top.ceroxe.mcvulkanrt.bridge.LiquidMesh mcvulkanrt$liquid(){return mcvulkanrt$liquid;}
    @Override public void mcvulkanrt$liquid(top.ceroxe.mcvulkanrt.bridge.LiquidMesh mesh){mcvulkanrt$liquid=mesh;}
    @Unique private CompiledTerrain mcvulkanrt$terrain;
    @Override public void mcvulkanrt$prepareTerrain(){
        if(mcvulkanrt$terrain==null)mcvulkanrt$terrain=CompiledTerrain.capture((SectionCompiler.Results)(Object)this);
    }
    @Override public CompiledTerrain mcvulkanrt$takeTerrain(){
        // Custom compile paths may construct Results without invoking SectionCompiler.
        if(mcvulkanrt$terrain==null)mcvulkanrt$prepareTerrain();
        var result=mcvulkanrt$terrain;mcvulkanrt$terrain=null;return result;
    }
    @Inject(method="release",at=@At("HEAD"))
    private void releaseTerrain(CallbackInfo ci){mcvulkanrt$terrain=null;mcvulkanrt$liquid=top.ceroxe.mcvulkanrt.bridge.LiquidMesh.EMPTY;}
}
