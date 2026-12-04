package top.ceroxe.mcvulkanrt.mixin;

import java.util.Map;
import java.util.List;
import net.minecraft.client.renderer.chunk.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.*;

@Mixin(CompiledSectionMesh.class)
abstract class CompiledTerrainMixin implements CompiledTerrain, LiquidMesh.Owner, OpticalFallbackMesh.Owner,
        SectionDrawBindings.Owner, VisibleBlockAnimations.Mesh {
    @Unique private VisibleBlockAnimations.Usage mcvulkanrt$animationUsage;
    @Override public VisibleBlockAnimations.Usage mcvulkanrt$animationUsage() { return mcvulkanrt$animationUsage; }
    @Unique private SectionDrawBindings mcvulkanrt$drawBindings;
    @Override public SectionDrawBindings mcvulkanrt$drawBindings() { return mcvulkanrt$drawBindings; }
    @Override public void mcvulkanrt$drawBindings(SectionDrawBindings bindings) { mcvulkanrt$drawBindings = bindings; }
    @Unique private OpticalFallbackMesh mcvulkanrt$opticalFallback = OpticalFallbackMesh.EMPTY;
    @Override public OpticalFallbackMesh mcvulkanrt$opticalFallback() { return mcvulkanrt$opticalFallback; }
    @Unique private LiquidMesh mcvulkanrt$liquid=LiquidMesh.EMPTY;
    @Override public LiquidMesh mcvulkanrt$liquid(){return mcvulkanrt$liquid;}
    @Unique private Map<ChunkSectionLayer, TerrainMesh> mcvulkanrt$meshes = Map.of();
    @Unique private TerrainMesh[] mcvulkanrt$meshIndex = new TerrainMesh[CompiledTerrain.LAYER_COUNT];
    @Unique private boolean mcvulkanrt$complete;
    @Unique private List<OpticalMediumMesh> mcvulkanrt$opticalMedia=List.of();

    @Inject(method = "<init>", at = @At("RETURN"))
    private void capture(TranslucencyPointOfView view, SectionCompiler.Results results, CallbackInfo ci) {
        mcvulkanrt$animationUsage = VisibleBlockAnimations.capture(results.renderedLayers.values());
        mcvulkanrt$liquid=((LiquidMesh.Owner)(Object)results).mcvulkanrt$liquid();
        mcvulkanrt$opticalFallback=((OpticalFallbackMesh.Owner)(Object)results).mcvulkanrt$opticalFallback();
        var snapshot=(Object)results instanceof TerrainCompileSnapshot prepared
                ?prepared.mcvulkanrt$takeTerrain():CompiledTerrain.capture(results);
        mcvulkanrt$meshes=snapshot.mcvulkanrt$meshes();
        mcvulkanrt$meshIndex=snapshot.mcvulkanrt$meshIndex();
        mcvulkanrt$complete=snapshot.mcvulkanrt$complete();
        mcvulkanrt$opticalMedia=snapshot.mcvulkanrt$opticalMedia();
    }
    @Inject(method = "hasRenderableLayers", at = @At("RETURN"), cancellable = true)
    private void includeFallbackOnlySection(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> result) {
        if (!result.getReturnValueZ() && !mcvulkanrt$opticalFallback.isEmpty()) result.setReturnValue(true);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void closeFallback(CallbackInfo ci) { mcvulkanrt$opticalFallback = OpticalFallbackMesh.EMPTY; }
    @Override public Map<ChunkSectionLayer, TerrainMesh> mcvulkanrt$meshes() { return mcvulkanrt$meshes; }
    @Override public TerrainMesh[] mcvulkanrt$meshIndex() { return mcvulkanrt$meshIndex; }
    @Override public boolean mcvulkanrt$complete() { return mcvulkanrt$complete; }
    @Override public List<OpticalMediumMesh> mcvulkanrt$opticalMedia(){return mcvulkanrt$opticalMedia;}
}
