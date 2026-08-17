package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.shaders.ShaderType;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Accesses the immutable key which Minecraft uses for its real GL shader cache. */
@Mixin(targets = "com.mojang.blaze3d.opengl.GlDevice$ShaderCompilationKey", remap = false)
public interface MCVulkanRTShaderCompilationKeyAccessor {
    @Accessor("id")
    Identifier mcvulkanrt$id();

    @Accessor("type")
    ShaderType mcvulkanrt$type();

    @Accessor("defines")
    ShaderDefines mcvulkanrt$defines();
}
