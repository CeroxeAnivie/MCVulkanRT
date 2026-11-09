package top.ceroxe.mcvulkanrt.mixin;

import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.renderer.CertifiedAssetMap;

/** Reuse only an immutable snapshot certified by the exact active map owner. */
@Mixin(targets="top.ceroxe.rt.renderer.backend.vulkan.VulkanSceneAcceleration$PendingGeneration",remap=false)
abstract class RendererPendingAssetsMixin {
    @Redirect(method="<init>",at=@At(value="INVOKE",target="Ljava/util/Map;copyOf(Ljava/util/Map;)Ljava/util/Map;"),require=4)
    private Map<?,?> mcvulkanrt$freezeOnce(Map<?,?> source){
        return source instanceof CertifiedAssetMap<?,?> assets?assets.snapshot():Map.copyOf(source);
    }
}
