package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.QuadInstance;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo;

@Mixin(ModelBlockRenderer.class)
abstract class BlockTintCaptureMixin {
    @Shadow private int tintCacheValue;

    @Redirect(method = "putQuadWithTint", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/block/BlockQuadOutput;put(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;)V"))
    private void captureTint(BlockQuadOutput output, float x, float y, float z, BakedQuad quad, QuadInstance instance) {
        // getTintColor has already populated MC's cache; do not resolve biome/model colors again.
        Integer previous = TerrainAlbedo.enter(quad.materialInfo().isTinted() ? tintCacheValue : -1);
        try { output.put(x, y, z, quad, instance); }
        finally { TerrainAlbedo.exit(previous); }
    }
}
