package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import com.mojang.blaze3d.textures.GpuSampler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;

@Mixin(ChunkSectionsToRender.class)
abstract class TerrainPassMixin {
    @Inject(method = "renderGroup", at = @At("RETURN"))
    private void after(ChunkSectionLayerGroup group, GpuSampler sampler, CallbackInfo ci) {
        if (group == ChunkSectionLayerGroup.OPAQUE) TerrainBridge.afterOpaque();
    }
}
