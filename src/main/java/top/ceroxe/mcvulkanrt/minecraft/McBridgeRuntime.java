package top.ceroxe.mcvulkanrt.minecraft;

import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainMembershipDelta;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainMembershipReducer;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldLedger;

import java.util.Objects;

/** Small owner-thread composition root for bridge facts; it contains no extraction or rendering. */
final class McBridgeRuntime {
    private final McWorldLedger worldLedger;
    private Object levelIdentity;

    McBridgeRuntime(Thread ownerThread) {
        worldLedger = new McWorldLedger(Objects.requireNonNull(ownerThread, "ownerThread"));
    }

    void onLevelChanged(Object nextLevelIdentity) {
        if (levelIdentity == nextLevelIdentity) {
            return;
        }
        levelIdentity = nextLevelIdentity;
        if (nextLevelIdentity == null) {
            worldLedger.detachWorld();
        } else {
            worldLedger.attachWorld();
        }
    }

    void onResourceReloadCompleted() {
        if (levelIdentity != null) {
            worldLedger.resourceReloadCompleted();
        }
    }

    void onTerrainMembership(McTerrainMembershipDelta delta) {
        if (levelIdentity == null) {
            throw new IllegalStateException("terrain membership arrived without an attached ClientLevel");
        }
        McTerrainMembershipReducer.apply(delta, worldLedger);
    }
}
