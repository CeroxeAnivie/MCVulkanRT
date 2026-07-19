package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.multiplayer.ClientLevel;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.renderer.presentation.wsi.VulkanSurfaceFrameTransaction;

import java.util.Objects;

/** Single client/world lifecycle boundary for bridge-owned renderer staging state. */
public final class RendererClientLifecycle {
    private RendererClientLifecycle() {
    }

    public static void resetWorld(ClientLevel level) {
        CompactSectionRenderRegion.worldChanged(Objects.requireNonNull(level, "level"));
        VanillaMaterialExtractor.resetWorldCaches();
    }

    public static void resetClient() {
        CompactSectionRenderRegion.clientLevelCleared();
        VanillaMaterialExtractor.resetClientCaches();
        VulkanSurfaceFrameTransaction.resetClientLifecycle();
    }
}
