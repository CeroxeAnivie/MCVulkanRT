package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.rendertype.RenderType;

/** Metadata travels with the native draw, never with a borrowed vertex buffer. */
public interface FeatureDraw {
    void mcvulkanrt$renderType(RenderType type);
    RenderType mcvulkanrt$renderType();
}
