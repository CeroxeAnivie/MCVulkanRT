package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

@Mixin(value = Lightmap.class, remap = false)
public abstract class LightmapMixin {
    @Inject(
            method = "render(Lnet/minecraft/client/renderer/state/LightmapRenderState;)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$beforeLightmapRender(LightmapRenderState state, CallbackInfo callbackInfo) {
        if (state != null && state.needsUpdate) {
            RenderObservationHooks.lightmapRenderState(state);
        }
    }
}
