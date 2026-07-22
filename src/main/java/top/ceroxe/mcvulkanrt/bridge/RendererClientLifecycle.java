package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.multiplayer.ClientLevel;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.renderer.presentation.wsi.VulkanSurfaceFrameTransaction;
import top.ceroxe.mcvulkanrt.renderer.api.SubmissionRejectedException;

import java.util.Objects;

/** Single client/world lifecycle boundary for bridge-owned renderer staging state. */
public final class RendererClientLifecycle {
    private static MinecraftBridge installedBridge;

    private RendererClientLifecycle() {
    }

    /** Installs the composition-root bridge before any world hooks are allowed to reset it. */
    public static synchronized void install(MinecraftBridge bridge) {
        MinecraftBridge checked = Objects.requireNonNull(bridge, "bridge");
        if (installedBridge != null && installedBridge != checked) {
            throw new IllegalStateException("a different Minecraft bridge is already installed");
        }
        installedBridge = checked;
    }

    public static void resetWorld(ClientLevel level) {
        CompactSectionRenderRegion.worldChanged(Objects.requireNonNull(level, "level"));
        VanillaMaterialExtractor.resetWorldCaches();
        MinecraftBridge bridge;
        synchronized (RendererClientLifecycle.class) {
            bridge = installedBridge;
        }
        if (bridge != null) {
            bridge.resetRendererSceneIfOpened();
        }
    }

    public static void resetClient() {
        CompactSectionRenderRegion.clientLevelCleared();
        VanillaMaterialExtractor.resetClientCaches();
        VulkanSurfaceFrameTransaction.resetClientLifecycle();
        MinecraftBridge bridge;
        synchronized (RendererClientLifecycle.class) {
            bridge = installedBridge;
            installedBridge = null;
        }
        if (bridge != null) {
            bridge.closeRenderer();
        }
    }

    /**
     * Publishes the immutable scene facts collected for the current render-thread boundary.
     * Capacity backpressure is deliberately non-fatal: the accumulator retains the exact batch,
     * so the next LevelRenderer frame can retry without losing a section or material update.
     */
    public static synchronized boolean publishPendingScene() {
        if (installedBridge == null) {
            return false;
        }
        try {
            // -1 is the explicit no-provider/no-publication sentinel. Do not report a successful
            // frame publication when the client has not produced any scene facts yet.
            return installedBridge.publishPendingScene() >= 0L;
        } catch (SubmissionRejectedException backpressure) {
            return false;
        }
    }
}
