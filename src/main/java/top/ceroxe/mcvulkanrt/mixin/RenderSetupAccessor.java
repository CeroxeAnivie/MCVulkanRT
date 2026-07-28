package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** Read-only G11 material facts; the returned map is inspected only on the render owner thread. */
@Mixin(RenderSetup.class)
public interface RenderSetupAccessor {
    @Accessor("pipeline")
    RenderPipeline mcvulkanrt$pipeline();

    @Accessor("textures")
    Map<String, Object> mcvulkanrt$textures();

    @Accessor("textureTransform")
    TextureTransform mcvulkanrt$textureTransform();

    @Accessor("useLightmap")
    boolean mcvulkanrt$useLightmap();

    @Accessor("useOverlay")
    boolean mcvulkanrt$useOverlay();
}
