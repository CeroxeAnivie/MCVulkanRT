package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.FeatureGeometry;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;

@Mixin(FeatureRenderDispatcher.PreparedFrame.class)
abstract class WorldSolidMixin {
    @Inject(method = "executeTranslucentAfterTerrain", at = @At("RETURN"))
    private void afterWorldSolids(CallbackInfo ci) {
        if (FeatureGeometry.worldFrame()) TerrainBridge.afterOpaque();
    }
}
