package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererQueryPort.ForegroundReuseCoverage;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundAdmissionFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Sole owner of drained chunk facts before Minecraft produces immutable section sources.
 *
 * <p>A drained chunk is not a renderer scene payload. It can only reuse an already complete source,
 * retain producer-owned section refresh tickets, or retire a superseded visibility ticket. The old
 * bridge created empty {@code ChunkSnapshot} batches here, obscuring that this boundary performs
 * admission rather than publication.</p>
 */
final class MinecraftChunkSourceAdmissionOwner<T> {
    private final MinecraftSourceAdmissionOwner<T> sourceAdmission;
    private final MinecraftChunkIngressOwner<T> ingress;
    private final TerrainBridgeDiagnostics diagnostics;
    private final Function<Set<SectionKey>, ForegroundReuseCoverage> reuseCoverage;

    MinecraftChunkSourceAdmissionOwner(
            MinecraftSourceAdmissionOwner<T> sourceAdmission,
            MinecraftChunkIngressOwner<T> ingress,
            TerrainBridgeDiagnostics diagnostics,
            Function<Set<SectionKey>, ForegroundReuseCoverage> reuseCoverage
    ) {
        this.sourceAdmission = Objects.requireNonNull(sourceAdmission, "sourceAdmission");
        this.ingress = Objects.requireNonNull(ingress, "ingress");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.reuseCoverage = Objects.requireNonNull(reuseCoverage, "reuseCoverage");
    }

    BatchResult admit(
            List<PendingChunk<T>> pendingChunks,
            ExtractionTarget extractionTarget,
            boolean bootstrapPending
    ) {
        List<PendingChunk<T>> pending = List.copyOf(Objects.requireNonNull(pendingChunks, "pendingChunks"));
        ExtractionTarget target = Objects.requireNonNull(extractionTarget, "extractionTarget");
        if (RtTakeoverTimeline.edgeLoggingEnabled()) diagnostics.addChunkIndexLookups(pending.size());

        int reusedSections = 0;
        int refreshTickets = 0;
        int awaitingSources = 0;
        int retiredVisibilityTickets = 0;
        int backgroundInvalidations = 0;
        for (PendingChunk<T> chunk : pending) {
            diagnostics.recordSmokePendingChunkSource(chunk.sourceFlags());
            Set<SectionKey> requested = target.sectionsByChunk().getOrDefault(chunk.key(), Set.of());
            if (requested.isEmpty()) {
                if (MinecraftChunkAdmissionOwner.shouldCarryForegroundChunkInvalidationToBackground(
                        chunk.requiresSourceRefresh())) {
                    ingress.markBackgroundInvalidation(chunk.key(), true);
                    backgroundInvalidations++;
                } else {
                    RtForegroundAdmissionFlightRecorder.recordChunk(
                            chunk.key(),
                            "foregroundChunkTicketRetired",
                            "reason=targetSuperseded, sourceFlags="
                                    + PendingChunk.sourceFlagsAsLogFragment(chunk.sourceFlags())
                    );
                    if (RtTakeoverTimeline.edgeLoggingEnabled()) diagnostics.recordSupersededVisibilityTicket();
                    retiredVisibilityTickets++;
                }
                continue;
            }

            if (RtTakeoverTimeline.edgeLoggingEnabled()) diagnostics.addRequestedSections(requested.size());
            ForegroundReuseCoverage coverage = Objects.requireNonNull(
                    reuseCoverage.apply(requested), "foreground reuse coverage"
            );
            if (!chunk.requiresSourceRefresh() && coverage.reusable()) {
                diagnostics.recordSmokeForegroundResidentReuse(requested.size());
                RtForegroundAdmissionFlightRecorder.recordChunk(
                        chunk.key(),
                        "foregroundSectionReuse",
                        "requestedSections=" + requested.size() + ", coverage=" + coverage
                );
                reusedSections += requested.size();
                continue;
            }

            if (chunk.requiresSourceRefresh()) {
                for (SectionKey key : requested) {
                    sourceAdmission.pendingRefreshes().enqueue(
                            key,
                            chunk.value(),
                            key.y(),
                            SceneUpdateBatch.sourceFlagsForChunkStreaming()
                    );
                    refreshTickets++;
                }
            }

            int ownedSources = 0;
            for (SectionKey key : requested) {
                if (sourceAdmission.asyncPipeline().hasCurrentSource(key)) ownedSources++;
            }
            String action = ownedSources == requested.size() ? "awaitWorker" : "yieldToLevelExtractor";
            RtForegroundAdmissionFlightRecorder.recordChunk(
                    chunk.key(),
                    "foregroundSectionAwaitLevelExtractorSource",
                    "requestedSections=" + requested.size()
                            + ", ownedSources=" + ownedSources
                            + ", phase=" + (bootstrapPending ? "bootstrap" : "active")
                            + ", action=" + action
            );
            if (ownedSources != requested.size() && RtTakeoverTimeline.edgeLoggingEnabled()) {
                diagnostics.recordYieldedToLevelExtractor();
            }
            awaitingSources++;
        }
        return new BatchResult(
                pending.size(),
                reusedSections,
                refreshTickets,
                awaitingSources,
                retiredVisibilityTickets,
                backgroundInvalidations
        );
    }

    record BatchResult(
            int drainedChunks,
            int reusedSections,
            int refreshTickets,
            int awaitingSources,
            int retiredVisibilityTickets,
            int backgroundInvalidations
    ) {
        BatchResult {
            if (drainedChunks < 0 || reusedSections < 0 || refreshTickets < 0 || awaitingSources < 0
                    || retiredVisibilityTickets < 0 || backgroundInvalidations < 0
                    || awaitingSources + retiredVisibilityTickets + backgroundInvalidations > drainedChunks) {
                throw new IllegalArgumentException("chunk source-admission counters are inconsistent");
            }
        }
    }
}
