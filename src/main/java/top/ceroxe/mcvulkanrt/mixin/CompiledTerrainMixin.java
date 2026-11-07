package top.ceroxe.mcvulkanrt.mixin;

import java.util.EnumMap;
import java.util.Map;
import net.minecraft.client.renderer.chunk.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

@Mixin(CompiledSectionMesh.class)
abstract class CompiledTerrainMixin implements CompiledTerrain {
    @Unique private Map<ChunkSectionLayer, TerrainMesh> mcvulkanrt$meshes = Map.of();
    @Unique private boolean mcvulkanrt$complete;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void capture(TranslucencyPointOfView view, SectionCompiler.Results results, CallbackInfo ci) {
        try {
            var copies = new EnumMap<ChunkSectionLayer, TerrainMesh>(ChunkSectionLayer.class);
            results.renderedLayers.forEach((layer, mesh) -> {
                // Transparent color stays with MC. Its alpha/transmission still contributes
                // to RT shadows; MinecraftScene assigns it shadow-only lighting roles.
                copies.put(layer, TerrainMesh.copy(mesh, layer));
            });
            mcvulkanrt$meshes = Map.copyOf(copies);
            mcvulkanrt$complete = true;
        } catch (RuntimeException failure) { MCVulkanRTClient.LOG.warn("Unsupported compiled terrain; preserving original frame", failure); }
    }
    @Override public Map<ChunkSectionLayer, TerrainMesh> mcvulkanrt$meshes() { return mcvulkanrt$meshes; }
    @Override public void mcvulkanrt$retainMeshes(Map<ChunkSectionLayer, TerrainMesh> meshes) {
        mcvulkanrt$meshes=Map.copyOf(meshes);
    }
    @Override public boolean mcvulkanrt$complete() { return mcvulkanrt$complete; }
}
