package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.QuadInstance;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.bridge.TerrainAlbedo;

@Mixin(SectionCompiler.class)
abstract class SectionAlbedoMixin {
    // Both native outputs: material-selected layer and force-opaque leaves. Pinned to MC 26.2.
    @Redirect(method = "*", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/vertex/BufferBuilder;putBlockBakedQuad(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;)V"), require = 2)
    private void capture(BufferBuilder buffer, float x, float y, float z, BakedQuad quad, QuadInstance instance) {
        ((TerrainAlbedo.Buffer)buffer).mcvulkanrt$captureAlbedo();
        buffer.putBlockBakedQuad(x, y, z, quad, instance);
    }
}
