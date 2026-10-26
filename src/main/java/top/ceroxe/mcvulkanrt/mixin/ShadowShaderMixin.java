package top.ceroxe.mcvulkanrt.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.renderer.ShadowShaders;

@Mixin(targets = "top.ceroxe.rt.renderer.rt.pipeline.RtShaderModuleCompiler", remap = false)
abstract class ShadowShaderMixin {
    @Inject(method = "readBinaryResource", at = @At("HEAD"), cancellable = true, remap = false)
    private static void shadowShaders(String path, CallbackInfoReturnable<byte[]> result) {
        byte[] replacement = ShadowShaders.replacement(path);
        if (replacement != null) result.setReturnValue(replacement);
    }
}
