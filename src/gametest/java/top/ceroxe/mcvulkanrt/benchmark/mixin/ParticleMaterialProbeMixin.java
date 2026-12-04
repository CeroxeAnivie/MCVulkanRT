package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.VisibleTextureAnimationsGameTest;
import top.ceroxe.mcvulkanrt.bridge.AtlasFeature;
import top.ceroxe.mcvulkanrt.bridge.AtlasReader;
import top.ceroxe.mcvulkanrt.bridge.FeatureGeometry;
import top.ceroxe.mcvulkanrt.bridge.FeatureVertices;

@Mixin(AtlasReader.class)
abstract class ParticleMaterialProbeMixin {
    @Inject(method="feature",at=@At("RETURN"),remap=false)
    private void observeParticleMaterial(FeatureVertices vertices, FeatureGeometry.Material material,
            CallbackInfoReturnable<AtlasFeature> result){
        if(TextureAtlas.LOCATION_PARTICLES.equals(material.texture()) && result.getReturnValue().tiles().length>0
                && material.surface().cutoff()==.1f)VisibleTextureAnimationsGameTest.particleMaterialObserved();
    }
}
