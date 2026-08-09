package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/**
 * Bounded owner-local view of the ordered G4 event FIFO.
 *
 * <p>The FIFO remains the source of truth and is still drained in sequence order. This ledger is
 * only an allocation-free admission index: a pending event blocks the exact Section/Chunk it can
 * mutate, while a global resource boundary blocks every Section. That distinction prevents an
 * unrelated cold-start event from starving the camera core without weakening stale validation.</p>
 */
final class RtPendingContentOwnerLedger {
    private static final long NO_OWNER = Long.MIN_VALUE;

    private final Long2IntOpenHashMap pendingSections = new Long2IntOpenHashMap(1 << 12);
    private final Long2IntOpenHashMap pendingChunks = new Long2IntOpenHashMap(1 << 12);
    private final Long2IntOpenHashMap pendingSectionLights = new Long2IntOpenHashMap(1 << 12);
    private int pendingGlobal;

    RtPendingContentOwnerLedger() {
        pendingSections.defaultReturnValue(0);
        pendingChunks.defaultReturnValue(0);
        pendingSectionLights.defaultReturnValue(0);
    }

    void offer(McAuthorityEventType type, long subject) {
        Owner owner = owner(type, subject);
        switch (owner.kind) {
            case SECTION -> increment(pendingSections, owner.key);
            case CHUNK -> increment(pendingChunks, owner.key);
            case GLOBAL -> pendingGlobal++;
            case NONE -> {
                // The caller only records events classified as G4 content. Keep this branch for
                // forward-compatible enum additions so an unknown event cannot corrupt counts.
            }
        }
    }

    void complete(McAuthorityEventType type, long subject) {
        Owner owner = owner(type, subject);
        switch (owner.kind) {
            case SECTION -> decrement(pendingSections, owner.key);
            case CHUNK -> decrement(pendingChunks, owner.key);
            case GLOBAL -> {
                if (pendingGlobal <= 0) {
                    throw new IllegalStateException("pending global content owner underflow");
                }
                pendingGlobal--;
            }
            case NONE -> {
                // See offer(...): unknown content is intentionally not made an implicit global
                // blocker because that would reintroduce the cold-start starvation this owner fixes.
            }
        }
    }

    void offerSectionLight(long sectionKey) {
        // RtContentDependencyTracker coalesces staged light dirties by Section key.
        pendingSectionLights.put(sectionKey, 1);
    }

    void completeSectionLight(long sectionKey) {
        if (pendingSectionLights.remove(sectionKey) == 0) {
            throw new IllegalStateException("pending Section-light owner underflow");
        }
    }

    boolean blocks(long sectionKey) {
        return pendingGlobal != 0
                || pendingSections.containsKey(sectionKey)
                || pendingSectionLights.containsKey(sectionKey)
                || pendingChunks.containsKey(ChunkPos.pack(
                        SectionPos.x(sectionKey), SectionPos.z(sectionKey)
                ));
    }

    void clear() {
        pendingSections.clear();
        pendingChunks.clear();
        pendingSectionLights.clear();
        pendingGlobal = 0;
    }

    private static void increment(Long2IntOpenHashMap counts, long key) {
        int current = counts.get(key);
        if (current == Integer.MAX_VALUE) {
            throw new IllegalStateException("pending content owner count overflow");
        }
        counts.put(key, current + 1);
    }

    private static void decrement(Long2IntOpenHashMap counts, long key) {
        int current = counts.get(key);
        if (current <= 0) {
            throw new IllegalStateException("pending content owner count underflow");
        }
        if (current == 1) counts.remove(key);
        else counts.put(key, current - 1);
    }

    private static Owner owner(McAuthorityEventType type, long subject) {
        return switch (type) {
            case BLOCK_STATE_CHANGED, BLOCK_ENTITY_ADDED, BLOCK_ENTITY_REMOVED,
                    BLOCK_ENTITY_CONTENT_CHANGED, SECTION_LIGHT_DIRTY -> new Owner(
                    OwnerKind.SECTION, sectionOwner(type, subject)
            );
            case CHUNK_PACKET_APPLIED, BIOME_DATA_REPLACED, FULL_CHUNK_LIGHT_QUEUED,
                    LIGHT_PACKET_QUEUED, LIGHT_DATA_APPLIED -> new Owner(OwnerKind.CHUNK, subject);
            case LIGHT_COMMIT_BOUNDARY, MODEL_RESOURCES_RELOADED, RENDER_CONFIG_INVALIDATED ->
                    new Owner(OwnerKind.GLOBAL, NO_OWNER);
            default -> new Owner(OwnerKind.NONE, NO_OWNER);
        };
    }

    private static long sectionOwner(McAuthorityEventType type, long subject) {
        if (type == McAuthorityEventType.SECTION_LIGHT_DIRTY) return subject;
        return SectionPos.asLong(
                SectionPos.blockToSectionCoord(BlockPos.getX(subject)),
                SectionPos.blockToSectionCoord(BlockPos.getY(subject)),
                SectionPos.blockToSectionCoord(BlockPos.getZ(subject))
        );
    }

    private enum OwnerKind { NONE, SECTION, CHUNK, GLOBAL }

    private record Owner(OwnerKind kind, long key) {
    }
}
