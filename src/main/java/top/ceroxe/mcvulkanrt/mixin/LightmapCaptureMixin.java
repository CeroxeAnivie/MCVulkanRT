package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.MinecraftLighting;

@Mixin(LightmapRenderStateExtractor.class)
abstract class LightmapCaptureMixin {
    @Inject(method = "extract", at = @At("RETURN"))
    private void capture(LightmapRenderState state, float partialTicks, CallbackInfo ci) {
        MinecraftLighting.capture(state);
    }
}
