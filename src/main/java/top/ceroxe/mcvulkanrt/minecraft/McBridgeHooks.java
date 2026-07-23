package top.ceroxe.mcvulkanrt.minecraft;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainMembershipDelta;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncBatch;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McTerrainPipelineLimits;
import top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla.McTerrainSourceCaptureResult;

import java.util.Objects;

/** Stateless Mixin-facing delegation boundary. State lives only in {@link McBridgeRuntime}. */
public final class McBridgeHooks {
    private static volatile McBridgeRuntime runtime;

    private McBridgeHooks() {
    }

    public static void onLevelChanged(Object levelIdentity) {
        McBridgeRuntime current = runtime;
        if (current == null) {
            if (levelIdentity == null) {
                return;
            }
            current = initializeOnCurrentThread();
        }
        current.onLevelChanged(levelIdentity);
    }

    public static void onResourceReloadCompleted() {
        McBridgeRuntime current = runtime;
        if (current != null) {
            current.onResourceReloadCompleted();
        }
    }

    public static void onTerrainMembership(McTerrainMembershipDelta delta) {
        McBridgeRuntime current = runtime;
        if (current == null) {
            throw new IllegalStateException("Minecraft bridge runtime was not initialized by world lifecycle");
        }
        current.onTerrainMembership(Objects.requireNonNull(delta, "delta"));
    }

    public static McTerrainResyncBatch beginTerrainExtraction() {
        return requireRuntime().beginTerrainExtraction();
    }

    public static void onTerrainSourceCapture(McTerrainSourceCaptureResult capture) {
        requireRuntime().onTerrainSourceCapture(Objects.requireNonNull(capture, "capture"));
    }

    public static void close() {
        McBridgeRuntime current = runtime;
        if (current == null) {
            return;
        }
        current.close();
        synchronized (McBridgeHooks.class) {
            if (runtime == current) {
                runtime = null;
            }
        }
    }

    private static McBridgeRuntime requireRuntime() {
        McBridgeRuntime current = runtime;
        if (current == null) {
            throw new IllegalStateException("Minecraft bridge runtime was not initialized by world lifecycle");
        }
        return current;
    }

    private static McBridgeRuntime initializeOnCurrentThread() {
        synchronized (McBridgeHooks.class) {
            if (runtime == null) {
                runtime = new McBridgeRuntime(
                        Thread.currentThread(),
                        MCVulkanRT.sceneObservations()::onWorldPublication,
                        McTerrainPipelineLimits.productionDefaults()
                );
            }
            return runtime;
        }
    }
}
