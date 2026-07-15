package top.ceroxe.mcvulkanrt.renderer.presentation;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Owns persistent RT section slots independently from Minecraft's raster frustum.
 *
 * <p>Minecraft's visible-section list is deliberately camera-direction
 * dependent.  It may discover a newly drawable section, but it has no authority
 * to retire a persistent RT slot.  Retirement belongs exclusively to the
 * direction-independent, client-cache-backed resident chunk window.  This is
 * the Minecraft equivalent of UE5 GPUScene persistent primitive ownership:
 * visibility is a consumer of slots, not the producer of their lifetime.</p>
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
            List<SectionKey> rasterVisibleSections,
            Set<SectionKey> residentSourceSections,
            Set<ChunkKey> observedResidentChunks,
            long observedResidentWindowRevision,
            long nowNanos
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(rasterVisibleSections, "rasterVisibleSections");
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
            return Decision.publish(canonical(rasterVisibleSections), true, "bootstrapOrInvalidFrame");
        }

        /*
         * The bridge publishes membership deltas. Re-copying and comparing the
         * full resident window for every frustum pass turned camera movement
         * into an allocation proportional to render distance. The revision is
         * the ownership event; the live view is only consumed on that event.
         */
        boolean ownerWindowChanged = residentWindowRevision != observedResidentWindowRevision;
        if (ownerWindowChanged) {
            residentChunks = observedResidentChunks;
            residentWindowRevision = observedResidentWindowRevision;
        }

        boolean retired = ownerWindowChanged && ownedSections.removeIf(
                sectionKey -> !residentChunks.contains(sectionKey.chunkKey())
        );
        boolean admitted = false;
        /*
         * Source-ready sections become persistent RT slots.  A source-missing
         * section in Minecraft's resident frustum must also enter the view
         * contract immediately: it is an explicit pending build, never an
         * absent world section. The successor completeness gate will reject a
         * frame until SceneDatabase/BLAS/TLAS coverage catches up.
         */
        for (SectionKey sectionKey : residentSourceSections) {
            SectionKey key = Objects.requireNonNull(sectionKey, "section key");
            if (residentChunks.contains(key.chunkKey())) {
                admitted |= ownedSections.add(key);
            }
        }
        for (SectionKey sectionKey : rasterVisibleSections) {
            SectionKey key = Objects.requireNonNull(sectionKey, "section key");
            if (residentChunks.contains(key.chunkKey())) {
                admitted |= ownedSections.add(key);
            }
        }
        if (!retired && !admitted) {
            return Decision.hold("frustumOnlyChange");
        }
        return Decision.publish(
                canonical(ownedSections),
                false,
                retired ? "residentWindowRetiredSlots" : "frustumDiscoveredResidentSlots"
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
