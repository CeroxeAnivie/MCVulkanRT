package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.opengl.GlShaderModule;
import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderSource;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlDevice")
abstract class PrecompiledOpenGlShaderMixin {
    @Inject(method = "compileShader", at = @At("HEAD"), cancellable = true)
    private void mcvulkanrt$loadPackagedShader(@Coerce Object rawKey, ShaderSource source,
                                               CallbackInfoReturnable<GlShaderModule> result) {
        var key = (GlShaderCompilationKeyAccess)rawKey;
        if (!PrecompiledDisplayShaders.owns(key.mcvulkanrt$id())) return;
        if (!key.mcvulkanrt$defines().isEmpty() && key.mcvulkanrt$id().getNamespace().equals("minecraft")) {
            throw new IllegalStateException("Built-in fullscreen shader does not accept mod defines");
        }
        result.setReturnValue(PrecompiledDisplayShaders.loadOpenGl(
                key.mcvulkanrt$id(), key.mcvulkanrt$type(), key.mcvulkanrt$defines()));
    }

    @Redirect(method = "compileProgram", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/opengl/GlProgram;setupBindGroupLayouts(Ljava/util/List;)V"))
    private void mcvulkanrt$bindPackagedProgram(GlProgram program, List<BindGroupLayout> layouts,
                                                RenderPipeline pipeline, ShaderSource source) {
        if (PrecompiledDisplayShaders.owns(pipeline.getVertexShader())
                && PrecompiledDisplayShaders.owns(pipeline.getFragmentShader())) {
            try {
                PrecompiledDisplayShaders.setupOpenGlBindings(program, layouts);
            } catch (RuntimeException | Error failure) {
                program.close();
                throw failure;
            }
        } else {
            program.setupBindGroupLayouts(layouts);
        }
    }
}
