package top.ceroxe.mcvulkanrt.minecraft.world;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Coalesces facts relative to one publication-batch starting state.
 *
 * <p>This reducer is intentionally separate from {@link McWorldLedger}: the ledger owns live world
 * identity, while this type owns only net-delta algebra and stale accepted-payload retirement.</p>
 */
final class McWorldPendingBatch {
    private long firstSequence;
    private long lastSequence;
    private boolean worldReset;
    private boolean resourceReloaded;
    private final Map<ChunkKey, MembershipDelta> chunkMembership = new LinkedHashMap<>();
    private final Map<SectionKey, MutableDelta> sectionDeltas = new LinkedHashMap<>();
    private final Set<Long> discardedCompileRequests = new LinkedHashSet<>();

    void markWorldReset() {
        worldReset = true;
    }

    void markResourceReloaded() {
        resourceReloaded = true;
    }

    void include(long sequence) {
        if (firstSequence == 0L) {
            firstSequence = sequence;
        }
        lastSequence = sequence;
    }

    boolean isEmpty() {
        return firstSequence == 0L;
    }

    void recordChunkMembership(ChunkKey key, boolean before, boolean after) {
        chunkMembership.compute(key, (ignored, existing) -> {
            MembershipDelta delta = existing == null
                    ? new MembershipDelta(before, after)
                    : existing.withAfter(after);
            return delta.before == delta.after ? null : delta;
        });
    }

    void recordEntered(McSectionRevision after, int reasonMask) {
        sectionDeltas.compute(after.sectionKey(), (ignored, existing) -> {
            if (existing == null) {
                return MutableDelta.entered(after, reasonMask);
            }
            existing.after = after;
            existing.reasonMask |= reasonMask;
            return existing;
        });
    }

    void recordRetired(McSectionRevision before, int reasonMask) {
        MutableDelta existing = sectionDeltas.get(before.sectionKey());
        if (existing == null) {
            sectionDeltas.put(before.sectionKey(), MutableDelta.retired(before, reasonMask));
            return;
        }
        discardAccepted(existing, McSectionDependency.ALL);
        existing.after = null;
        existing.reasonMask |= reasonMask;
        if (existing.before == null) {
            // The section entered and retired before this batch became externally visible.
            sectionDeltas.remove(before.sectionKey());
        }
    }

    void recordChanged(McSectionRevision before, McSectionRevision after, int reasonMask) {
        sectionDeltas.compute(after.sectionKey(), (ignored, existing) -> {
            if (existing == null) {
                return MutableDelta.changed(before, after, reasonMask);
            }
            discardAccepted(existing, changedDependencies(existing.after, after));
            existing.after = after;
            existing.reasonMask |= reasonMask;
            return existing;
        });
    }

    void recordAccepted(
            McSectionRevision current,
            int reasonMask,
            McCompileLane lane,
            long requestSequence
    ) {
        sectionDeltas.compute(current.sectionKey(), (ignored, existing) -> {
            MutableDelta delta = existing == null
                    ? MutableDelta.changed(current, current, reasonMask)
                    : existing;
            delta.after = current;
            delta.reasonMask |= reasonMask;
            delta.acceptedCompileRequests.put(lane, requestSequence);
            return delta;
        });
    }

    void recordResourceReload(
            int reasonMask,
            long worldEpoch,
            Iterable<McMutableSection> liveSections
    ) {
        for (McMutableSection section : liveSections) {
            McSectionRevision revision = section.snapshot(worldEpoch);
            sectionDeltas.compute(revision.sectionKey(), (ignored, existing) -> {
                MutableDelta delta = existing == null
                        ? MutableDelta.changed(revision, revision, reasonMask)
                        : existing;
                discardAccepted(delta, McSectionDependency.MATERIAL.bit());
                delta.reasonMask |= reasonMask;
                return delta;
            });
        }
    }

    McWorldChangeSet freeze(
            long leaseId,
            McWorldVersion version,
            Set<ChunkKey> residentChunks,
            Set<SectionKey> residentSections
    ) {
        ArrayList<McWorldChangeSet.SectionDelta> deltas = new ArrayList<>(sectionDeltas.size());
        for (Map.Entry<SectionKey, MutableDelta> entry : sectionDeltas.entrySet()) {
            MutableDelta delta = entry.getValue();
            deltas.add(new McWorldChangeSet.SectionDelta(
                    entry.getKey(),
                    delta.before,
                    delta.after,
                    delta.reasonMask,
                    delta.before == null,
                    delta.after == null,
                    delta.acceptedCompileRequests
            ));
        }
        Set<ChunkKey> enteredChunks = new LinkedHashSet<>();
        Set<ChunkKey> retiredChunks = new LinkedHashSet<>();
        for (Map.Entry<ChunkKey, MembershipDelta> entry : chunkMembership.entrySet()) {
            if (entry.getValue().after) {
                enteredChunks.add(entry.getKey());
            } else {
                retiredChunks.add(entry.getKey());
            }
        }
        return new McWorldChangeSet(
                leaseId,
                version,
                firstSequence,
                lastSequence,
                worldReset,
                resourceReloaded,
                residentChunks,
                residentSections,
                enteredChunks,
                retiredChunks,
                discardedCompileRequests,
                deltas
        );
    }

    private void discardAccepted(MutableDelta delta, int invalidatedDependencies) {
        if (invalidatedDependencies == 0 || delta.acceptedCompileRequests.isEmpty()) {
            return;
        }
        var iterator = delta.acceptedCompileRequests.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<McCompileLane, Long> entry = iterator.next();
            if ((entry.getKey().dependencyMask() & invalidatedDependencies) == 0) {
                continue;
            }
            discardedCompileRequests.add(entry.getValue());
            iterator.remove();
        }
    }

    private static int changedDependencies(McSectionRevision before, McSectionRevision after) {
        if (before == null) {
            return 0;
        }
        int changed = 0;
        if (before.sourceRevision() != after.sourceRevision()) {
            changed |= McSectionDependency.SOURCE.bit();
        }
        if (before.materialRevision() != after.materialRevision()) {
            changed |= McSectionDependency.MATERIAL.bit();
        }
        if (before.lightRevision() != after.lightRevision()) {
            changed |= McSectionDependency.LIGHTING.bit();
        }
        return changed;
    }

    private static final class MutableDelta {
        private McSectionRevision before;
        private McSectionRevision after;
        private int reasonMask;
        private final EnumMap<McCompileLane, Long> acceptedCompileRequests =
                new EnumMap<>(McCompileLane.class);

        private static MutableDelta entered(McSectionRevision after, int reasonMask) {
            MutableDelta delta = new MutableDelta();
            delta.after = after;
            delta.reasonMask = reasonMask;
            return delta;
        }

        private static MutableDelta retired(McSectionRevision before, int reasonMask) {
            MutableDelta delta = new MutableDelta();
            delta.before = before;
            delta.reasonMask = reasonMask;
            return delta;
        }

        private static MutableDelta changed(
                McSectionRevision before,
                McSectionRevision after,
                int reasonMask
        ) {
            MutableDelta delta = new MutableDelta();
            delta.before = before;
            delta.after = after;
            delta.reasonMask = reasonMask;
            return delta;
        }
    }

    private record MembershipDelta(boolean before, boolean after) {
        private MembershipDelta withAfter(boolean nextAfter) {
            return new MembershipDelta(before, nextAfter);
        }
    }
}
