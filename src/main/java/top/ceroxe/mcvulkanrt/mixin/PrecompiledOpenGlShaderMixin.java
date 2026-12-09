package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.opengl.GlShaderModule;
import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.shaders.WorldFogPrograms;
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
    @ModifyExpressionValue(method="compileProgram", at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/pipeline/RenderPipeline;getVertexShader()Lnet/minecraft/resources/Identifier;",ordinal=0))
    private Identifier mcvulkanrt$fogVertex(Identifier original,@Local(argsOnly=true) RenderPipeline pipeline,
            @Local(argsOnly=true) ShaderSource source,@Share("worldFog") LocalRef<Identifier> pair) {
        pair.set(WorldFogPrograms.select(pipeline,source));
        return pair.get()==null ? original : pair.get();
    }

    @ModifyExpressionValue(method="compileProgram", at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/pipeline/RenderPipeline;getFragmentShader()Lnet/minecraft/resources/Identifier;",ordinal=0))
    private Identifier mcvulkanrt$fogFragment(Identifier original,@Share("worldFog") LocalRef<Identifier> pair) {
        return pair.get()==null ? original : pair.get();
    }

    @Inject(method = "compileShader", at = @At("HEAD"), cancellable = true)
    private void mcvulkanrt$loadPackagedShader(@Coerce Object rawKey, ShaderSource source,
                                               CallbackInfoReturnable<GlShaderModule> result) {
        var key = (GlShaderCompilationKeyAccess)rawKey;
        if (!PrecompiledDisplayShaders.owns(key.mcvulkanrt$id())) return;
        result.setReturnValue(PrecompiledDisplayShaders.loadOpenGl(
                key.mcvulkanrt$id(), key.mcvulkanrt$type(), key.mcvulkanrt$defines()));
    }

    @Redirect(method = "compileProgram", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/opengl/GlProgram;setupBindGroupLayouts(Ljava/util/List;)V"))
    private void mcvulkanrt$bindPackagedProgram(GlProgram program, List<BindGroupLayout> layouts,
                                                RenderPipeline pipeline, ShaderSource source,
                                                @Share("worldFog") LocalRef<Identifier> pair) {
        if (pair.get()!=null || (PrecompiledDisplayShaders.owns(pipeline.getVertexShader())
                && PrecompiledDisplayShaders.owns(pipeline.getFragmentShader()))) {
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
