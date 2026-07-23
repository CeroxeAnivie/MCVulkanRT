package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Fixed-memory owner of recovery requests that must re-enter Vanilla's dirty-source pipeline.
 *
 * <p>Exact section requests coalesce with cause masks. If the bounded map fills, it escalates once
 * to {@code LevelExtractor.allChanged()} semantics and drops redundant coordinates. Recovery thus
 * remains rooted in Minecraft's source authority without allowing an unbounded debug queue.</p>
 */
public final class McTerrainResyncOwner {
    private final Thread ownerThread;
    private final int exactCapacity;
    private final Map<SectionKey, Integer> exact = new LinkedHashMap<>();
    private boolean fullResync;
    private int fullResyncCauseMask;

    public McTerrainResyncOwner(Thread ownerThread, int exactCapacity) {
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        if (exactCapacity <= 0) {
            throw new IllegalArgumentException("exact resync capacity must be positive");
        }
        this.exactCapacity = exactCapacity;
    }

    public McTerrainResyncOffer request(SectionKey section, McTerrainResyncCause cause) {
        requireOwnerThread();
        SectionKey checkedSection = Objects.requireNonNull(section, "section");
        int causeBit = Objects.requireNonNull(cause, "cause").bit();
        if (fullResync) {
            fullResyncCauseMask |= causeBit;
            return McTerrainResyncOffer.FULL_RESYNC_REQUIRED;
        }
        Integer previous = exact.get(checkedSection);
        if (previous != null) {
            exact.put(checkedSection, previous | causeBit);
            return McTerrainResyncOffer.COALESCED;
        }
        if (exact.size() == exactCapacity) {
            fullResyncCauseMask = causeBit;
            for (int retainedCauseMask : exact.values()) {
                fullResyncCauseMask |= retainedCauseMask;
            }
            exact.clear();
            fullResync = true;
            return McTerrainResyncOffer.FULL_RESYNC_REQUIRED;
        }
        exact.put(checkedSection, causeBit);
        return McTerrainResyncOffer.TRACKED;
    }

    /**
     * Escalates immediately when exact coordinates were already lost by a bounded transport.
     * Existing exact causes are folded into the full-resync evidence before coordinates clear.
     */
    public McTerrainResyncOffer requestFull(McTerrainResyncCause cause) {
        requireOwnerThread();
        int causeBit = Objects.requireNonNull(cause, "cause").bit();
        if (!fullResync) {
            for (int retainedCauseMask : exact.values()) {
                fullResyncCauseMask |= retainedCauseMask;
            }
            exact.clear();
            fullResync = true;
        }
        fullResyncCauseMask |= causeBit;
        return McTerrainResyncOffer.FULL_RESYNC_REQUIRED;
    }

    public McTerrainResyncBatch drain() {
        requireOwnerThread();
        McTerrainResyncBatch batch = new McTerrainResyncBatch(fullResync, fullResyncCauseMask, exact);
        fullResync = false;
        fullResyncCauseMask = 0;
        exact.clear();
        return batch;
    }

    private void requireOwnerThread() {
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("terrain resync owner accessed from non-owner thread");
        }
    }
}
