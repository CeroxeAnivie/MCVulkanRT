package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.opengl.GlProgram;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import top.ceroxe.mcvulkanrt.bridge.PrecompiledComposite;

@Mixin(GlProgram.class)
abstract class PrecompiledProgramMixin {
    // SPIR-V uses explicit locations. Names are not a portable GL binary ABI.
    @Redirect(method="setupBindGroupLayouts",at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/opengl/GlStateManager;_glGetUniformLocation(ILjava/lang/CharSequence;)I"))
    private int explicitLocation(int program,CharSequence name) {
        if(((GlProgram)(Object)this).getDebugLabel().equals("mcvulkanrt:pipeline/native_lighting"))
            return PrecompiledComposite.samplerLocation(name.toString());
        return com.mojang.blaze3d.opengl.GlStateManager._glGetUniformLocation(program,name);
    }
}
