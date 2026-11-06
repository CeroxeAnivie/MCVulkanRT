package top.ceroxe.mcvulkanrt.mixin;

import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import net.fabricmc.fabric.impl.client.indigo.renderer.mesh.MutableQuadViewImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo;

/** Fabric replaces SectionCompiler's vanilla tessellator. Borrow its final model colors/tint. */
@Mixin(targets = "net.fabricmc.fabric.impl.client.indigo.renderer.render.AltModelBlockRendererImpl", remap = false)
abstract class IndigoAlbedoMixin {
    @Shadow private int tintCacheValue;

    @Inject(method = "shadeQuad", at = @At("HEAD"))
    private void beforeShading(MutableQuadViewImpl quad, boolean ao, boolean emissive, boolean vanillaShade, CallbackInfo ci) {
        ((TerrainAlbedo.Quad)quad).mcvulkanrt$saveColors();
    }
    @Inject(method = "tintQuad", at = @At("RETURN"))
    private void afterNativeTint(MutableQuadView quad, CallbackInfo ci) {
        ((TerrainAlbedo.Quad)quad).mcvulkanrt$tintColors(quad.tintIndex() == -1 ? -1 : tintCacheValue);
    }
}
