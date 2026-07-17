package top.ceroxe.mcvulkanrt.renderer.presentation;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Owns persistent RT section slots independently from Minecraft's raster frustum.
 *
 * <p>Before takeover, Minecraft's raster-visible list is the bounded bootstrap
 * authority. After takeover, the bridge expands it into a direction-independent
 * live-geometry snapshot from the client-cache resident window. That snapshot
 * owns section lifetime; source readiness only decides whether an owned slot is
 * pending. This is the Minecraft equivalent of UE5 GPUScene persistent primitive
 * ownership: visibility prioritizes slots, while live scene data creates and
 * retires them.</p>
 */
public final class RtStableSceneCoverage {
    private static final Comparator<SectionKey> SECTION_ORDER = Comparator
            .comparingInt(SectionKey::x)
            .thenComparingInt(SectionKey::y)
            .thenComparingInt(SectionKey::z);

    private final TreeSet<SectionKey> ownedSections = new TreeSet<>(SECTION_ORDER);
    private long residentWindowRevision = Long.MIN_VALUE;

    public Decision observe(
            boolean replacementCommitted,
            RendererFrameState frameState,
            Collection<SectionKey> bootstrapGeometrySections,
            TerrainResidencySnapshot terrainResidency,
            boolean enteredSectionSourcesComplete,
            long nowNanos
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(bootstrapGeometrySections, "bootstrapGeometrySections");
        Objects.requireNonNull(terrainResidency, "terrainResidency");
        if (nowNanos < 0L) {
            throw new IllegalArgumentException("nowNanos must not be negative");
        }
        if (!replacementCommitted || !frameState.valid()) {
            reset();
            return Decision.publish(canonical(bootstrapGeometrySections), true, "bootstrapOrInvalidFrame");
        }

        /*
         * The bridge publishes membership deltas. Re-copying and comparing the
         * full resident window for every frustum pass turned camera movement
         * into an allocation proportional to render distance. The revision is
         * the ownership event; the live view is only consumed on that event.
         */
        long observedResidentWindowRevision = terrainResidency.revision();
        boolean terrainResidencyChanged = residentWindowRevision != observedResidentWindowRevision;
        if (!terrainResidencyChanged) {
            return Decision.hold("terrainResidencyUnchanged");
        }
        boolean sequentialDelta = residentWindowRevision != Long.MIN_VALUE
                && observedResidentWindowRevision == residentWindowRevision + 1L;
        residentWindowRevision = observedResidentWindowRevision;

        if (!sequentialDelta) {
            boolean changed = !sameMembership(ownedSections, terrainResidency.geometrySections());
            ownedSections.clear();
            ownedSections.addAll(terrainResidency.geometrySections());
            return changed
                    ? Decision.publish(snapshotOwnedSections(), false, "terrainResidencyReconciled")
                    : Decision.hold("terrainResidencyReconciledWithoutCoverageDelta");
        }

        boolean retired = ownedSections.removeAll(terrainResidency.retiredSections());
        boolean admitted = ownedSections.addAll(terrainResidency.enteredSections());
        /*
         * TerrainResidencySnapshot already coalesces the bridge's net entered
         * and retired membership. Replaying those deltas preserves persistent
         * ownership without reconstructing or probing the complete 32-chunk
         * geometry set on every publication. The full snapshot remains the
         * recovery authority above when a consumer skips a revision.
         */
        if (!retired && !admitted) {
            return Decision.hold("terrainResidencyChangedWithoutCoverageDelta");
        }
        return Decision.publish(
                snapshotOwnedSections(),
                false,
                retired && !terrainResidency.retiredChunks().isEmpty()
                        ? "residentWindowRetiredSlots"
                        : retired
                                ? "liveGeometryRetiredSlots"
                                : !enteredSectionSourcesComplete
                                        ? "liveGeometryAdmittedPendingSource"
                                        : "liveGeometryAdmittedReadySource"
        );
    }

    public void reset() {
        ownedSections.clear();
        residentWindowRevision = Long.MIN_VALUE;
    }

    private static boolean sameMembership(Set<SectionKey> left, Set<SectionKey> right) {
        return left.size() == right.size() && left.containsAll(right);
    }

    private List<SectionKey> snapshotOwnedSections() {
        return List.copyOf(ownedSections);
    }

    private static List<SectionKey> canonical(Iterable<SectionKey> keys) {
        List<SectionKey> result = new ArrayList<>();
        for (SectionKey key : keys) {
            result.add(Objects.requireNonNull(key, "section key"));
        }
        result.sort(SECTION_ORDER);
        return List.copyOf(result);
    }

    public static final class Decision {
        private final boolean publish;
        private final List<SectionKey> coverage;
        private final Set<SectionKey> membership;
        private final boolean resetGeneration;
        private final String reason;

        private Decision(boolean publish, List<SectionKey> coverage, boolean resetGeneration, String reason) {
            this.publish = publish;
            this.coverage = List.copyOf(Objects.requireNonNull(coverage, "coverage"));
            this.membership = this.coverage.isEmpty() ? Set.of() : new OrderedSectionMembership(this.coverage);
            this.resetGeneration = resetGeneration;
            this.reason = Objects.requireNonNull(reason, "reason");
            if (!publish && !this.coverage.isEmpty()) {
                throw new IllegalArgumentException("held decision must not allocate coverage membership");
            }
            if (publish) {
                for (int index = 1; index < this.coverage.size(); index++) {
                    if (SECTION_ORDER.compare(this.coverage.get(index - 1), this.coverage.get(index)) >= 0) {
                        throw new IllegalArgumentException("coverage must be strictly ordered without duplicates");
                    }
                }
            }
        }

        static Decision publish(List<SectionKey> coverage, boolean resetGeneration, String reason) {
            return new Decision(true, coverage, resetGeneration, reason);
        }

        static Decision hold(String reason) {
            return new Decision(false, List.of(), false, reason);
        }

        public boolean publish() {
            return publish;
        }

        public List<SectionKey> coverage() {
            return coverage;
        }

        public Set<SectionKey> membership() {
            return membership;
        }

        public boolean resetGeneration() {
            return resetGeneration;
        }

        public String reason() {
            return reason;
        }
    }

    /**
     * Immutable set view over canonical coverage with an unboxed containment index.
     *
     * <p>The epoch performs many membership probes. A binary-search-only view
     * moved cost from allocation to CPU, while {@code Set.copyOf} allocated an
     * object table and repeatedly invoked record equality. Minecraft's packed
     * section coordinate is the exact identity domain, so this index retains
     * expected O(1) probes without allocating another graph of SectionKey nodes.</p>
     */
    private static final class OrderedSectionMembership extends AbstractSet<SectionKey> {
        private final List<SectionKey> orderedKeys;
        private final LongOpenHashSet packedKeys;

        private OrderedSectionMembership(List<SectionKey> orderedKeys) {
            this.orderedKeys = orderedKeys;
            this.packedKeys = new LongOpenHashSet(orderedKeys.size());
            for (SectionKey key : orderedKeys) {
                packedKeys.add(SectionPos.asLong(key.x(), key.y(), key.z()));
            }
        }

        @Override
        public java.util.Iterator<SectionKey> iterator() {
            return orderedKeys.iterator();
        }

        @Override
        public int size() {
            return orderedKeys.size();
        }

        @Override
        public boolean contains(Object candidate) {
            if (!(candidate instanceof SectionKey key)) {
                return false;
            }
            return packedKeys.contains(SectionPos.asLong(key.x(), key.y(), key.z()));
        }
    }
}
