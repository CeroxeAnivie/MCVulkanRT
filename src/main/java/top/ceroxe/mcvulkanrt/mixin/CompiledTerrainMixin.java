package top.ceroxe.mcvulkanrt.mixin;

import java.util.Map;
import net.minecraft.client.renderer.chunk.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.*;

@Mixin(CompiledSectionMesh.class)
abstract class CompiledTerrainMixin implements CompiledTerrain {
    @Unique private Map<ChunkSectionLayer, TerrainMesh> mcvulkanrt$meshes = Map.of();
    @Unique private boolean mcvulkanrt$complete;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void capture(TranslucencyPointOfView view, SectionCompiler.Results results, CallbackInfo ci) {
        var snapshot=(Object)results instanceof TerrainCompileSnapshot prepared
                ?prepared.mcvulkanrt$takeTerrain():CompiledTerrain.capture(results);
        mcvulkanrt$meshes=snapshot.mcvulkanrt$meshes();
        mcvulkanrt$complete=snapshot.mcvulkanrt$complete();
    }
    @Override public Map<ChunkSectionLayer, TerrainMesh> mcvulkanrt$meshes() { return mcvulkanrt$meshes; }
    @Override public boolean mcvulkanrt$complete() { return mcvulkanrt$complete; }
}
