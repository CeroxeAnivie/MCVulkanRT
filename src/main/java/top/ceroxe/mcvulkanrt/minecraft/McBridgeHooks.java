package top.ceroxe.mcvulkanrt.minecraft;

import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainMembershipDelta;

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

    private static McBridgeRuntime initializeOnCurrentThread() {
        synchronized (McBridgeHooks.class) {
            if (runtime == null) {
                runtime = new McBridgeRuntime(Thread.currentThread());
            }
            return runtime;
        }
    }
}
