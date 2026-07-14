package top.ceroxe.mcvulkanrt.mixin.accessor;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Opens Minecraft's compile scheduler without taking ownership of its raster
 * frame graph. RT consumes the resulting immutable regions before their GL
 * upload path, so this is a source-production boundary rather than a fallback.
 */
@Mixin(value = LevelRenderer.class, remap = false)
public interface LevelRendererCompileAccessor {
    @Invoker("compileSections")
    void mcvulkanrt$compileSections(CameraRenderState cameraState);
}
