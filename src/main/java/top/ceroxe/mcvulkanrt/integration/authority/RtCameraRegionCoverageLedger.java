package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;

import java.util.function.LongPredicate;

/**
 * Exact Provider-accepted proof for camera-core Sections whose compiled geometry is empty.
 *
 * <p>A non-air Minecraft Section can legitimately emit no triangles after face occlusion. Such a
 * Section has no mesh identity to retain, but its exact authority generation still needs a
 * terminal G8 acceptance proof; otherwise the camera correctness probe rebuilds it forever. The
 * ledger retains only keys in the current fixed camera core and prunes on camera-section changes,
 * so empty geometry cannot turn into an unbounded world-history cache.</p>
 */
final class RtCameraRegionCoverageLedger {
    private static final long NO_GENERATION = Long.MIN_VALUE;

    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Coverage>
            acceptedEmptyGenerations = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>(128);
    private long acceptances;
    private long invalidations;

    RtCameraRegionCoverageLedger() {
    }

    boolean covers(long sectionKey, RtSectionRegionState state) {
        Coverage coverage = acceptedEmptyGenerations.get(sectionKey);
        return coverage != null && coverage.matches(state);
    }

    void acceptedEmpty(RtSnapshotTaskStamp stamp) {
        acceptedEmptyGenerations.put(stamp.key(), new Coverage(stamp));
        acceptances++;
    }

    void acceptedMesh(long sectionKey) {
        if (acceptedEmptyGenerations.remove(sectionKey) != null) invalidations++;
    }

    void retain(LongPredicate retainedKey) {
        var iterator = acceptedEmptyGenerations.keySet().iterator();
        while (iterator.hasNext()) {
            if (!retainedKey.test(iterator.nextLong())) {
                iterator.remove();
                invalidations++;
            }
        }
    }

    int size() {
        return acceptedEmptyGenerations.size();
    }

    long acceptances() {
        return acceptances;
    }

    long invalidations() {
        return invalidations;
    }

    void clear() {
        invalidations += acceptedEmptyGenerations.size();
        acceptedEmptyGenerations.clear();
    }

    private static final class Coverage {
        private final long levelEpoch;
        private final long recordGeneration;
        private final long chunkGeneration;
        private final long geometryInputRevision;
        private final long shadingInputRevision;
        private final long lightRevision;
        private final long biomeTintRevision;

        private Coverage(RtSnapshotTaskStamp stamp) {
            RtDependencyStamp dependency = stamp.dependencyStamp();
            levelEpoch = stamp.levelEpoch();
            recordGeneration = stamp.recordGeneration();
            chunkGeneration = stamp.ownerGeneration();
            geometryInputRevision = dependency.centerGeometryRevision();
            shadingInputRevision = dependency.centerShadingRevision();
            lightRevision = dependency.centerLightRevision();
            biomeTintRevision = dependency.centerBiomeRevision();
        }

        private boolean matches(RtSectionRegionState state) {
            return levelEpoch == state.levelEpoch && recordGeneration == state.recordGeneration
                    && chunkGeneration == state.chunkGeneration
                    && geometryInputRevision == state.geometryInputRevision
                    && shadingInputRevision == state.shadingInputRevision
                    && lightRevision == state.lightRevision
                    && biomeTintRevision == state.biomeTintRevision;
        }
    }
}
