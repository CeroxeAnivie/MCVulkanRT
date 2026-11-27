package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.shaders.ShaderType;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "com.mojang.blaze3d.vulkan.VulkanDevice$ShaderCompilationKey")
public interface VulkanShaderCompilationKeyAccess {
    @Accessor("id") Identifier mcvulkanrt$id();
    @Accessor("type") ShaderType mcvulkanrt$type();
    @Accessor("defines") ShaderDefines mcvulkanrt$defines();
}
