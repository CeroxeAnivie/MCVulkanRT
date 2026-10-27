package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.NativeLightmap;

@Mixin(Lightmap.class)
abstract class LightmapMixin {
    @Inject(method="render",at=@At("HEAD"))
    private void captureOriginalLightmap(LightmapRenderState state,CallbackInfo ci) {NativeLightmap.capture(state);}
}
