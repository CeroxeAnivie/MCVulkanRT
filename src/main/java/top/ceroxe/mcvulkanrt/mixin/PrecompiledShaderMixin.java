package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.opengl.GlShaderModule;
import com.mojang.blaze3d.shaders.ShaderSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.PrecompiledComposite;

@Mixin(targets="com.mojang.blaze3d.opengl.GlDevice")
abstract class PrecompiledShaderMixin {
    // Return into MC's own shader cache, so reload/close retain its lifecycle.
    @Inject(method="compileShader",at=@At("HEAD"),cancellable=true)
    private void precompiled(@Coerce Object key,ShaderSource source,CallbackInfoReturnable<GlShaderModule> result) {
        var access=(GlShaderCompilationKeyAccess)key;
        if(!access.mcvulkanrt$id().getNamespace().equals("mcvulkanrt"))return;
        if(!access.mcvulkanrt$defines().isEmpty())
            throw new IllegalStateException("Precompiled composite does not accept runtime shader defines");
        result.setReturnValue(PrecompiledComposite.load(access.mcvulkanrt$id(),access.mcvulkanrt$type()));
    }
}
