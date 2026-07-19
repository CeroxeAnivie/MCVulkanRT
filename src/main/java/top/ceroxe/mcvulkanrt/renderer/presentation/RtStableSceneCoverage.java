package top.ceroxe.mcvulkanrt.renderer.presentation;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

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
    private PackedSectionMembership ownedSections = PackedSectionMembership.empty();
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
            return Decision.publish(
                    canonicalExternalMembership(bootstrapGeometrySections),
                    true,
                    "bootstrapOrInvalidFrame"
            );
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

        PackedSectionMembership authoritativeMembership = terrainResidency.geometryMembership();
        if (!sequentialDelta) {
            boolean changed = !ownedSections.equals(authoritativeMembership);
            ownedSections = authoritativeMembership;
            return changed
                    ? Decision.publish(ownedSections, false, "terrainResidencyReconciled")
                    : Decision.hold("terrainResidencyReconciledWithoutCoverageDelta");
        }

        boolean retired = !terrainResidency.retiredSections().isEmpty();
        boolean admitted = !terrainResidency.enteredSections().isEmpty();
        /*
         * TerrainResidencySnapshot already coalesces the bridge's net entered
         * and retired membership. Replaying those deltas preserves persistent
         * ownership without reconstructing or probing the complete 32-chunk
         * geometry set on every publication. The full snapshot remains the
         * recovery authority above when a consumer skips a revision.
         */
        if (ownedSections.equals(authoritativeMembership)) {
            return Decision.hold("terrainResidencyChangedWithoutCoverageDelta");
        }
        ownedSections = authoritativeMembership;
        return Decision.publish(
                ownedSections,
                false,
                !retired && !admitted
                        ? "terrainResidencyReconciledUndeclaredDelta"
                        : retired && !terrainResidency.retiredChunks().isEmpty()
                        ? "residentWindowRetiredSlots"
                        : retired
                                ? "liveGeometryRetiredSlots"
                                : !enteredSectionSourcesComplete
                                        ? "liveGeometryAdmittedPendingSource"
                                        : "liveGeometryAdmittedReadySource"
        );
    }

    public void reset() {
        ownedSections = PackedSectionMembership.empty();
        residentWindowRevision = Long.MIN_VALUE;
    }

    private static PackedSectionMembership canonicalExternalMembership(Collection<SectionKey> keys) {
        if (keys instanceof PackedSectionMembership packed && packed.canonicalOrder()) {
            return packed;
        }
        /* copyOf rejects nulls and duplicate coordinates before canonical sorting. */
        return PackedSectionMembership.canonicalDistinct(PackedSectionMembership.copyOf(keys));
    }

    public static final class Decision {
        private final boolean publish;
        private final PackedSectionMembership membership;
        private final boolean resetGeneration;
        private final String reason;

        /**
         * The enclosing authority freezes coverage before publication. Retaining that immutable
         * list is intentional: copying it again made every real residency delta allocate two
         * full section-key arrays before the renderer could even consume the new generation.
         */
        private Decision(
                boolean publish,
                PackedSectionMembership frozenCoverage,
                boolean resetGeneration,
                String reason
        ) {
            this.publish = publish;
            this.membership = Objects.requireNonNull(frozenCoverage, "frozenCoverage");
            this.resetGeneration = resetGeneration;
            this.reason = Objects.requireNonNull(reason, "reason");
            if (!publish && !this.membership.isEmpty()) {
                throw new IllegalArgumentException("held decision must not allocate coverage membership");
            }
            if (publish) {
                if (!this.membership.canonicalOrder()) {
                    throw new IllegalArgumentException("coverage must use canonical section order");
                }
            }
        }

        static Decision publish(
                PackedSectionMembership coverage,
                boolean resetGeneration,
                String reason
        ) {
            return new Decision(true, coverage, resetGeneration, reason);
        }

        static Decision hold(String reason) {
            return new Decision(false, PackedSectionMembership.empty(), false, reason);
        }

        public boolean publish() {
            return publish;
        }

        public List<SectionKey> coverage() {
            return membership.orderedKeys();
        }

        public PackedSectionMembership membership() {
            return membership;
        }

        public boolean resetGeneration() {
            return resetGeneration;
        }

        public String reason() {
            return reason;
        }
    }

}
