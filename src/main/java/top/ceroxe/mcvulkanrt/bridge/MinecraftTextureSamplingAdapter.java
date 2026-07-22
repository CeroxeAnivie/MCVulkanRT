package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.TextureFilteringMethod;
import top.ceroxe.mcvulkanrt.renderer.api.TextureSamplingState;

import java.util.Objects;

/** Maps Minecraft's video option into the renderer's engine-independent frame contract. */
public final class MinecraftTextureSamplingAdapter {
    private MinecraftTextureSamplingAdapter() {
    }

    public static TextureSamplingState adapt(TextureFilteringMethod method, int maxAnisotropy) {
        return switch (Objects.requireNonNull(method, "method")) {
            case NONE -> TextureSamplingState.pixelStable();
            case RGSS -> TextureSamplingState.rotatedGridSupersampling();
            case ANISOTROPIC -> TextureSamplingState.anisotropic(maxAnisotropy);
        };
    }
}
