package top.ceroxe.mcvulkanrt.renderer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.util.concurrent.atomic.AtomicReference;

/** Owns the renderer's Minecraft-native 32 chunk view-distance contract. */
public final class MinecraftRenderDistancePolicy {
    public static final int DEFAULT_RENDER_DISTANCE_CHUNKS = 32;

    private static final AtomicReference<Options> appliedOptions = new AtomicReference<>();

    private MinecraftRenderDistancePolicy() {
    }

    public static void applyDefault(Minecraft minecraft) {
        if (minecraft == null || minecraft.options == null) {
            return;
        }
        Options options = minecraft.options;
        if (options.renderDistance().get() == DEFAULT_RENDER_DISTANCE_CHUNKS) {
            appliedOptions.compareAndSet(null, options);
            return;
        }
        if (appliedOptions.get() == options) {
            return;
        }

        options.renderDistance().set(DEFAULT_RENDER_DISTANCE_CHUNKS);
        if (options.renderDistance().get() != DEFAULT_RENDER_DISTANCE_CHUNKS) {
            throw new IllegalStateException(
                    "Minecraft rejected the required 32 chunk RT render distance; current="
                            + options.renderDistance().get()
            );
        }
        options.save();
        if (minecraft.levelExtractor != null) {
            minecraft.levelExtractor.allChanged();
        }
        appliedOptions.set(options);
        MCVulkanRT.LOGGER.info(
                "applied Minecraft-native RT render distance: chunks={}",
                DEFAULT_RENDER_DISTANCE_CHUNKS
        );
    }

    static boolean shouldApply(int configuredRenderDistance) {
        return configuredRenderDistance != DEFAULT_RENDER_DISTANCE_CHUNKS;
    }
}
