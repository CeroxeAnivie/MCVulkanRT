package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;

@Mixin(targets = "com.mojang.blaze3d.vulkan.VulkanDevice")
abstract class PrecompiledVulkanShaderMixin {
    @Inject(method = "compileShader", at = @At("HEAD"), cancellable = true)
    private void mcvulkanrt$loadPackagedShader(@Coerce Object rawKey, ShaderSource source,
                                               CallbackInfoReturnable<IntermediaryShaderModule> result) {
        var key = (VulkanShaderCompilationKeyAccess)rawKey;
        if (!PrecompiledDisplayShaders.owns(key.mcvulkanrt$id())) return;
        var spirv = PrecompiledDisplayShaders.loadVulkan(key.mcvulkanrt$id(), key.mcvulkanrt$type(), key.mcvulkanrt$defines());
        try {
            result.setReturnValue(IntermediaryShaderModule.createFromSpirv(
                    key.mcvulkanrt$id().toDebugFileName(), spirv));
        } catch (com.mojang.blaze3d.vulkan.glsl.ShaderCompileException failure) {
            throw new IllegalStateException("Invalid packaged Vulkan shader " + key.mcvulkanrt$id(), failure);
        } finally {
            MemoryUtil.memFree(spirv);
        }
    }
}
