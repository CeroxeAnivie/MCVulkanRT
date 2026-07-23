package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererQueryPort.ForegroundReuseCoverage;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundAdmissionFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Sole owner of foreground chunk admission and its coalescing decision.
 *
 * <p>Packet, frustum-discovery and resource-reload producers differ only in provenance. They must
 * not independently decide whether a stable chunk slot is reusable, pending, promoted or dirty.
 * This owner takes one immutable evidence snapshot and performs exactly one queue transition.</p>
 */
final class MinecraftChunkAdmissionOwner<T> {
    private final MinecraftChunkIngressOwner<T> ingress;
    private final TerrainBridgeDiagnostics diagnostics;
    private final TerrainIngressOwnership ownership;
    private final Function<ChunkKey, Set<SectionKey>> requestedSections;
    private final Function<Set<SectionKey>, ForegroundReuseCoverage> reuseCoverage;
    private final Consumer<ChunkKey> packetAdmission;

    MinecraftChunkAdmissionOwner(
            MinecraftChunkIngressOwner<T> ingress,
            TerrainBridgeDiagnostics diagnostics,
            TerrainIngressOwnership ownership,
            Function<ChunkKey, Set<SectionKey>> requestedSections,
            Function<Set<SectionKey>, ForegroundReuseCoverage> reuseCoverage,
            Consumer<ChunkKey> packetAdmission
    ) {
        this.ingress = Objects.requireNonNull(ingress, "ingress");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.ownership = Objects.requireNonNull(ownership, "ownership");
        this.requestedSections = Objects.requireNonNull(requestedSections, "requestedSections");
        this.reuseCoverage = Objects.requireNonNull(reuseCoverage, "reuseCoverage");
        this.packetAdmission = Objects.requireNonNull(packetAdmission, "packetAdmission");
    }

    AdmissionResult admit(ChunkKey chunkKey, T chunk, boolean contentChanged, int sourceFlags) {
        ChunkKey key = Objects.requireNonNull(chunkKey, "chunkKey");
        T value = Objects.requireNonNull(chunk, "chunk");
        if (sourceFlags == 0) throw new IllegalArgumentException("chunk admission requires source provenance");

        boolean alreadySnapshotted = ingress.isSnapshotted(key);
        Set<SectionKey> requested = Set.copyOf(requestedSections.apply(key));
        ForegroundReuseCoverage coverage = Objects.requireNonNull(
                reuseCoverage.apply(requested), "reuseCoverage"
        );
        boolean sourceStillResident = coverage.reusable();
        boolean residentPending = ingress.resident().contains(key);
        boolean backgroundInvalidated = ingress.consumeBackgroundInvalidation(key);
        boolean effectiveContentChanged = contentChanged || backgroundInvalidated;
        boolean foregroundPending = ingress.foreground().contains(key);

        diagnostics.recordSmokeForegroundAdmissionDecision(
                requested.size(), coverage, effectiveContentChanged,
                alreadySnapshotted, foregroundPending, residentPending
        );
        if (effectiveContentChanged && (sourceFlags & TerrainIngressSource.PACKET) != 0) {
            packetAdmission.accept(key);
        }

        if (shouldPromoteResidentSnapshotToForeground(alreadySnapshotted, residentPending)) {
            ingress.resident().discard(key);
            ingress.foreground().enqueue(key, value, effectiveContentChanged, sourceFlags);
            ownership.recordResidentPromotion();
            RtForegroundAdmissionFlightRecorder.recordChunk(
                    key, "foregroundChunkAdmission", "action=promoteResidentPending"
            );
            return new AdmissionResult(AdmissionAction.PROMOTED_RESIDENT, effectiveContentChanged, coverage);
        }

        if (!shouldEnqueueChunkSnapshot(
                alreadySnapshotted,
                sourceStillResident,
                foregroundPending,
                residentPending,
                effectiveContentChanged
        )) {
            diagnostics.recordSmokeForegroundAdmissionResult(
                    false, effectiveContentChanged, alreadySnapshotted,
                    coverage, foregroundPending || residentPending
            );
            if (alreadySnapshotted && sourceStillResident) ownership.recordSourceReuse();
            RtForegroundAdmissionFlightRecorder.recordChunk(
                    key,
                    "foregroundChunkAdmission",
                    "action=reuseOrAlreadyPending, alreadySnapshotted=" + alreadySnapshotted
                            + ", sourceStillResident=" + sourceStillResident
                            + ", coverage=" + coverage
                            + ", requestedSections=" + requested.size()
                            + ", foregroundPending=" + foregroundPending
                            + ", residentPending=" + residentPending
                            + ", contentChanged=" + effectiveContentChanged
            );
            return new AdmissionResult(AdmissionAction.REUSED_OR_PENDING, effectiveContentChanged, coverage);
        }

        ingress.resident().discard(key);
        ingress.foreground().enqueue(key, value, effectiveContentChanged, sourceFlags);
        diagnostics.recordSmokeForegroundAdmissionResult(
                true, effectiveContentChanged, alreadySnapshotted, coverage, false
        );
        RtForegroundAdmissionFlightRecorder.recordChunk(
                key,
                "foregroundChunkAdmission",
                "action=enqueue, alreadySnapshotted=" + alreadySnapshotted
                        + ", sourceStillResident=" + sourceStillResident
                        + ", coverage=" + coverage
                        + ", requestedSections=" + requested.size()
                        + ", residentPending=" + residentPending
                        + ", contentChanged=" + effectiveContentChanged
                        + ", pendingSources=" + PendingChunk.sourceFlagsAsLogFragment(sourceFlags)
        );
        if (effectiveContentChanged) ownership.recordContentAdmission();
        else if (alreadySnapshotted) ownership.recordReextractAfterEviction();
        else ownership.recordFirstAdmission();
        return new AdmissionResult(AdmissionAction.ENQUEUED, effectiveContentChanged, coverage);
    }

    static boolean shouldEnqueueChunkSnapshot(
            boolean alreadySnapshotted,
            boolean sourceStillResident,
            boolean foregroundPending,
            boolean residentPending,
            boolean contentChanged
    ) {
        return contentChanged || ((!alreadySnapshotted || !sourceStillResident)
                && !foregroundPending && !residentPending);
    }

    static boolean shouldEnqueueChunkSnapshot(
            boolean alreadySnapshotted,
            boolean foregroundPending,
            boolean residentPending,
            boolean contentChanged
    ) {
        return shouldEnqueueChunkSnapshot(
                alreadySnapshotted, true, foregroundPending, residentPending, contentChanged
        );
    }

    static boolean shouldPromoteResidentSnapshotToForeground(
            boolean alreadySnapshotted,
            boolean residentPending
    ) {
        return !alreadySnapshotted && residentPending;
    }

    static boolean shouldCarryForegroundChunkInvalidationToBackground(boolean requiresSourceRefresh) {
        return requiresSourceRefresh;
    }

    enum AdmissionAction {
        ENQUEUED,
        PROMOTED_RESIDENT,
        REUSED_OR_PENDING
    }

    record AdmissionResult(
            AdmissionAction action,
            boolean contentChanged,
            ForegroundReuseCoverage reuseCoverage
    ) {
        AdmissionResult {
            action = Objects.requireNonNull(action, "action");
            reuseCoverage = Objects.requireNonNull(reuseCoverage, "reuseCoverage");
        }
    }
}
