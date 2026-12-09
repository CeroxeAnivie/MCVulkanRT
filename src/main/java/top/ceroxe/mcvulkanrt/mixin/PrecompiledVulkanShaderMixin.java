package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.shaders.WorldFogPrograms;
import com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;

@Mixin(targets = "com.mojang.blaze3d.vulkan.VulkanDevice")
abstract class PrecompiledVulkanShaderMixin {
    @ModifyExpressionValue(method="compilePipeline", at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/pipeline/RenderPipeline;getVertexShader()Lnet/minecraft/resources/Identifier;",ordinal=0))
    private Identifier mcvulkanrt$fogVertex(Identifier original,@Local(argsOnly=true) RenderPipeline pipeline,
            @Local(argsOnly=true) ShaderSource source,@Share("worldFog") LocalRef<Identifier> pair) {
        pair.set(WorldFogPrograms.select(pipeline,source));
        return pair.get()==null ? original : pair.get();
    }

    @ModifyExpressionValue(method="compilePipeline", at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/pipeline/RenderPipeline;getFragmentShader()Lnet/minecraft/resources/Identifier;",ordinal=0))
    private Identifier mcvulkanrt$fogFragment(Identifier original,@Share("worldFog") LocalRef<Identifier> pair) {
        return pair.get()==null ? original : pair.get();
    }

    @Inject(method = "compileShader", at = @At("HEAD"), cancellable = true)
    private void mcvulkanrt$loadPackagedShader(@Coerce Object rawKey, ShaderSource source,
                                               CallbackInfoReturnable<IntermediaryShaderModule> result) {
        var key = (VulkanShaderCompilationKeyAccess)rawKey;
        if (!PrecompiledDisplayShaders.owns(key.mcvulkanrt$id())) return;
        result.setReturnValue(PrecompiledDisplayShaders.vulkanModule(key.mcvulkanrt$id(), key.mcvulkanrt$type(), key.mcvulkanrt$defines()));
    }
}
