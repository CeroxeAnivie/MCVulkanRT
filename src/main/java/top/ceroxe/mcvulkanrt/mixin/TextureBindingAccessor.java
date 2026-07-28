package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.resources.Identifier;
import com.mojang.blaze3d.textures.GpuSampler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.function.Supplier;

/** The nested vanilla record is package-private, so the accessor targets it by binary name. */
@Mixin(targets = "net.minecraft.client.renderer.rendertype.RenderSetup$TextureBinding")
public interface TextureBindingAccessor {
    @Accessor("location")
    Identifier mcvulkanrt$location();

    @Accessor("sampler")
    Supplier<GpuSampler> mcvulkanrt$sampler();
}
