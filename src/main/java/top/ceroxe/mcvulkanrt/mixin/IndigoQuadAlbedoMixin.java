package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.util.ARGB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo;

/** Quad-local sidecar: no per-quad allocation, no mutation of vanilla raster colors. */
@Mixin(targets = "net.fabricmc.fabric.impl.client.indigo.renderer.mesh.QuadViewImpl", remap = false)
abstract class IndigoQuadAlbedoMixin implements TerrainAlbedo.Quad {
    @Shadow public abstract int color(int vertexIndex);
    @Unique private int mcvulkanrt$c0, mcvulkanrt$c1, mcvulkanrt$c2, mcvulkanrt$c3;
    @Unique private boolean mcvulkanrt$colors;

    @Override public void mcvulkanrt$saveColors() {
        mcvulkanrt$c0 = color(0); mcvulkanrt$c1 = color(1);
        mcvulkanrt$c2 = color(2); mcvulkanrt$c3 = color(3);
        mcvulkanrt$colors = true;
    }
    @Override public void mcvulkanrt$tintColors(int argb) {
        mcvulkanrt$c0 = ARGB.multiply(mcvulkanrt$c0, argb);
        mcvulkanrt$c1 = ARGB.multiply(mcvulkanrt$c1, argb);
        mcvulkanrt$c2 = ARGB.multiply(mcvulkanrt$c2, argb);
        mcvulkanrt$c3 = ARGB.multiply(mcvulkanrt$c3, argb);
    }
    @Inject(method = "buffer(ILcom/mojang/blaze3d/vertex/VertexConsumer;)V", at = @At("HEAD"))
    private void attachToNativeBuffer(int overlay, VertexConsumer consumer, CallbackInfo ci) {
        if (mcvulkanrt$colors && consumer instanceof TerrainAlbedo.Buffer buffer)
            buffer.mcvulkanrt$captureAlbedo(mcvulkanrt$c0, mcvulkanrt$c1, mcvulkanrt$c2, mcvulkanrt$c3);
        mcvulkanrt$colors = false;
    }
}
