package top.ceroxe.mcvulkanrt.renderer.presentation;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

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

    private final LinkedHashSet<SectionKey> ownedSections = new LinkedHashSet<>();
    private Set<ChunkKey> residentChunks = Set.of();
    private long residentWindowRevision = Long.MIN_VALUE;

    public Decision observe(
            boolean replacementCommitted,
            RendererFrameState frameState,
            Collection<SectionKey> liveGeometrySections,
            Set<SectionKey> residentSourceSections,
            Set<ChunkKey> observedResidentChunks,
            long observedResidentWindowRevision,
            long nowNanos
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(liveGeometrySections, "liveGeometrySections");
        Objects.requireNonNull(residentSourceSections, "residentSourceSections");
        Objects.requireNonNull(observedResidentChunks, "observedResidentChunks");
        if (nowNanos < 0L) {
            throw new IllegalArgumentException("nowNanos must not be negative");
        }
        if (observedResidentWindowRevision < 0L) {
            throw new IllegalArgumentException("observedResidentWindowRevision must not be negative");
        }
        if (!replacementCommitted || !frameState.valid()) {
            reset();
            return Decision.publish(canonical(liveGeometrySections), true, "bootstrapOrInvalidFrame");
        }

        /*
         * The bridge publishes membership deltas. Re-copying and comparing the
         * full resident window for every frustum pass turned camera movement
         * into an allocation proportional to render distance. The revision is
         * the ownership event; the live view is only consumed on that event.
         */
        boolean terrainResidencyChanged = residentWindowRevision != observedResidentWindowRevision;
        if (!terrainResidencyChanged) {
            return Decision.hold("terrainResidencyUnchanged");
        }
        residentChunks = observedResidentChunks;
        residentWindowRevision = observedResidentWindowRevision;

        Set<SectionKey> liveGeometry = Set.copyOf(liveGeometrySections);
        boolean retiredByWindow = ownedSections.removeIf(
                sectionKey -> !residentChunks.contains(sectionKey.chunkKey())
        );
        boolean retiredByGeometry = ownedSections.removeIf(
                sectionKey -> residentChunks.contains(sectionKey.chunkKey())
                        && !liveGeometry.contains(sectionKey)
        );
        boolean admitted = false;
        boolean admittedPendingSource = false;
        /*
         * Live geometry becomes persistent immediately, even if its renderer
         * source is still pending. Conversely, a source cache entry has no
         * authority to resurrect geometry that current chunk state classifies
         * as air. The successor completeness gate rejects presentation until
         * every pending live slot reaches SceneDatabase/BLAS/TLAS coverage.
         */
        for (SectionKey sectionKey : liveGeometry) {
            SectionKey key = Objects.requireNonNull(sectionKey, "section key");
            if (residentChunks.contains(key.chunkKey())) {
                boolean added = ownedSections.add(key);
                admitted |= added;
                admittedPendingSource |= added && !residentSourceSections.contains(key);
            }
        }
        if (!retiredByWindow && !retiredByGeometry && !admitted) {
            return Decision.hold("terrainResidencyChangedWithoutCoverageDelta");
        }
        return Decision.publish(
                canonical(ownedSections),
                false,
                retiredByWindow
                        ? "residentWindowRetiredSlots"
                        : retiredByGeometry
                                ? "liveGeometryRetiredSlots"
                                : admittedPendingSource
                                        ? "liveGeometryAdmittedPendingSource"
                                        : "liveGeometryAdmittedReadySource"
        );
    }

    public void reset() {
        ownedSections.clear();
        residentChunks = Set.of();
        residentWindowRevision = Long.MIN_VALUE;
    }

    private static List<SectionKey> canonical(Iterable<SectionKey> keys) {
        List<SectionKey> result = new ArrayList<>();
        for (SectionKey key : keys) {
            result.add(Objects.requireNonNull(key, "section key"));
        }
        result.sort(SECTION_ORDER);
        return List.copyOf(result);
    }

    public record Decision(boolean publish, List<SectionKey> coverage, boolean resetGeneration, String reason) {
        public Decision {
            coverage = List.copyOf(Objects.requireNonNull(coverage, "coverage"));
            Objects.requireNonNull(reason, "reason");
            if (!publish && !coverage.isEmpty()) {
                throw new IllegalArgumentException("held decision must not allocate coverage");
            }
        }

        static Decision publish(List<SectionKey> coverage, boolean resetGeneration, String reason) {
            return new Decision(true, coverage, resetGeneration, reason);
        }

        static Decision hold(String reason) {
            return new Decision(false, List.of(), false, reason);
        }
    }
}
