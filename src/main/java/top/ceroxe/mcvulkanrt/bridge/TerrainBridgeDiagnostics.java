package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererQueryPort.ForegroundReuseCoverage;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** Owns bounded terrain-ingress smoke evidence; never participates in admission decisions. */
final class TerrainBridgeDiagnostics {
    private static final int MAX_ACTIVE_FALLBACK_AWAITING_COMPILED_SOURCES = 8_192;

    private final Supplier<String> asyncTelemetry;
    private final Supplier<AdmissionTotals> admissionTotals;
    private final ConcurrentHashMap<SectionKey, Long> activeFallbackAwaitingCompiledSource =
            new ConcurrentHashMap<>();
    private static final int MAX_REJECTED_VISIBLE_KEYS = 8_192;
    private final ConcurrentHashMap<SectionKey, Long> rejectedVisibleFrameSequences =
            new ConcurrentHashMap<>();
    private final AtomicLong packetIngresses = new AtomicLong();
    private final AtomicLong foregroundFreshPacketAdmissions = new AtomicLong();
    private final AtomicLong foregroundDuplicatePacketAdmissions = new AtomicLong();
    private final AtomicLong foregroundMissingPacketAdmissions = new AtomicLong();
    private final AtomicLong admissionDecisions = new AtomicLong();
    private final AtomicLong admissionRequestedSections = new AtomicLong();
    private final AtomicLong admissionEmptyTickets = new AtomicLong();
    private final AtomicLong admissionContentChanged = new AtomicLong();
    private final AtomicLong admissionAlreadySnapshotted = new AtomicLong();
    private final AtomicLong admissionForegroundPending = new AtomicLong();
    private final AtomicLong admissionResidentPending = new AtomicLong();
    private final AtomicLong admissionResidentSourceCoverage = new AtomicLong();
    private final AtomicLong admissionRetainedOutputCoverage = new AtomicLong();
    private final AtomicLong admissionNoCoverage = new AtomicLong();
    private final AtomicLong admissionEnqueuedContent = new AtomicLong();
    private final AtomicLong admissionEnqueuedFirst = new AtomicLong();
    private final AtomicLong admissionEnqueuedCoverageMissing = new AtomicLong();
    private final AtomicLong admissionSkippedCoverageReuse = new AtomicLong();
    private final AtomicLong admissionSkippedPending = new AtomicLong();
    private final AtomicLong compiledSnapshotProduced = new AtomicLong();
    private final AtomicLong compiledSnapshotPublished = new AtomicLong();
    private final AtomicLong compiledSnapshotPreflightRejected = new AtomicLong();
    private final AtomicLong compiledSnapshotRejectedEmptyTicket = new AtomicLong();
    private final AtomicLong compiledSnapshotRejectedVisible = new AtomicLong();
    private final AtomicLong compiledSnapshotRejectedResident = new AtomicLong();
    private final AtomicLong compiledSnapshotRejectedOutsideRtRange = new AtomicLong();
    private final AtomicLong compiledSnapshotRejectedMaxChebyshevDistance = new AtomicLong();
    private final AtomicLong compiledSnapshotRejected = new AtomicLong();
    private final AtomicLong compiledSnapshotGenerationChanged = new AtomicLong();
    private final AtomicLong compiledSnapshotFailures = new AtomicLong();
    private final AtomicLong compiledSnapshotNanos = new AtomicLong();
    private final AtomicLong compiledSnapshotPayloadBytes = new AtomicLong();
    private final AtomicLong activeFallbackAwaiting = new AtomicLong();
    private final AtomicLong activeFallbackMatched = new AtomicLong();
    private final AtomicLong activeFallbackLatencyNanos = new AtomicLong();
    private final AtomicLong activeFallbackMaxLatencyNanos = new AtomicLong();

    private long windowStartNanos;
    private long flushes;
    private long pendingAtStart;
    private long drainedChunks;
    private long requestedSections;
    private long extractedChunks;
    private long chunkIndexLookups;
    private long fallbackSections;
    private long fallbackResidentSourceHits;
    private long fallbackResidentSourceMisses;
    private long bootstrapFallbackSections;
    private long activeFallbackSections;
    private long contentRefreshFallbackSections;
    private long visibilityFallbackSections;
    private long fallbackInboxPayloadSections;
    private long residentReuseSections;
    private long estimatedBlockVisits;
    private long compiledInboxDrainCalls;
    private long compiledInboxTargetSections;
    private long compiledInboxHits;
    private long compiledInboxMisses;
    private int compiledInboxStalePending;
    private int compiledInboxPending;
    private long extractionNanos;
    private long selectionNanos;
    private long publishNanos;
    private long previouslyWorkerRejectedSections;
    private long maxWorkerRejectionAgeFrames;
    private long flushNanos;
    private long pendingPacketSources;
    private long pendingFrustumSources;
    private long pendingDeferredSources;
    private long pendingUnknownSources;
    private long timeDeferrals;
    private long countDeferrals;
    private long yieldedToLevelExtractor;
    private long supersededVisibilityTickets;
    private int pendingAfter;
    private long lastForegroundFirstAdmissions;
    private long lastForegroundContentAdmissions;
    private long lastForegroundReextractAfterEviction;
    private long lastForegroundSourceReuses;
    private long lastForegroundResidentPromotions;

    TerrainBridgeDiagnostics(Supplier<String> asyncTelemetry, Supplier<AdmissionTotals> admissionTotals) {
        this.asyncTelemetry = Objects.requireNonNull(asyncTelemetry, "asyncTelemetry");
        this.admissionTotals = Objects.requireNonNull(admissionTotals, "admissionTotals");
    }

    /**
     * Aggregates the renderer-owned extraction transaction once per smoke
     * second.  This intentionally reports the budget decision and extracted
     * payload separately: a queued chunk is not evidence that its sections
     * reached the scene database.
     */
    void recordSmokeForegroundChunkFlush(
            long startedNanos,
            int pendingBefore,
            int drainedChunkCount,
            int maxChunks,
            int targetSections,
            boolean deadlineReached,
            boolean countBudgetReached,
            int remainingChunks
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long now = System.nanoTime();
        if (windowStartNanos == 0L) {
            windowStartNanos = now;
        }
        flushes++;
        pendingAtStart += pendingBefore;
        drainedChunks += drainedChunkCount;
        flushNanos += now - startedNanos;
        pendingAfter = remainingChunks;
        if (deadlineReached) {
            timeDeferrals++;
        } else if (countBudgetReached && remainingChunks > 0) {
            countDeferrals++;
        }
        if (now - windowStartNanos < 1_000_000_000L) {
            return;
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "foregroundChunkExtraction",
                "windowMs=" + (now - windowStartNanos) / 1_000_000L
                        + ", flushes=" + flushes
                        + ", pendingAtStart=" + pendingAtStart
                        + ", drainedChunks=" + drainedChunks
                        + ", requestedSections=" + requestedSections
                        + ", extractedChunks=" + extractedChunks
                        + ", chunkIndexLookups=" + chunkIndexLookups
                        + ", fallbackSections=" + fallbackSections
                        + ", fallbackResidentSource={hits=" + fallbackResidentSourceHits
                        + ", misses=" + fallbackResidentSourceMisses + "}"
                        + ", fallbackCause={bootstrap=" + bootstrapFallbackSections
                        + ", active=" + activeFallbackSections
                        + ", contentRefresh=" + contentRefreshFallbackSections
                        + ", visibility=" + visibilityFallbackSections
                        + ", inboxPayload=" + fallbackInboxPayloadSections + "}"
                        + ", residentReuseSections=" + residentReuseSections
                        + ", estimatedBlockVisits=" + estimatedBlockVisits
                        + ", extractionMicros=" + extractionNanos / 1_000L
                        + ", selectionMicros=" + selectionNanos / 1_000L
                        + ", publishMicros=" + publishNanos / 1_000L
                        + ", fallbackAfterWorkerReject=" + previouslyWorkerRejectedSections
                        + ", maxWorkerRejectAgeFrames=" + maxWorkerRejectionAgeFrames
                        + ", flushMicros=" + flushNanos / 1_000L
                        + ", compiledInboxDrainCalls=" + compiledInboxDrainCalls
                        + ", compiledInboxTargetSections=" + compiledInboxTargetSections
                        + ", compiledInboxHits=" + compiledInboxHits
                        + ", compiledInboxMisses=" + compiledInboxMisses
                        + ", compiledInboxStalePending=" + compiledInboxStalePending
                        + ", compiledInboxPending=" + compiledInboxPending
                        /* Atomically exchange worker counters so this line is one exact smoke-second ledger. */
                        + ", workerSnapshotsProduced=" + compiledSnapshotProduced.getAndSet(0L)
                        + ", workerSnapshotsPublished=" + compiledSnapshotPublished.getAndSet(0L)
                        + ", workerSnapshotsPreflightRejected=" + compiledSnapshotPreflightRejected.getAndSet(0L)
                        + ", workerPreflightReasons={emptyTicket="
                        + compiledSnapshotRejectedEmptyTicket.getAndSet(0L)
                        + ", visible=" + compiledSnapshotRejectedVisible.getAndSet(0L)
                        + ", resident=" + compiledSnapshotRejectedResident.getAndSet(0L)
                        + ", outsideRtRange=" + compiledSnapshotRejectedOutsideRtRange.getAndSet(0L)
                        + ", maxChunkChebyshev=" + compiledSnapshotRejectedMaxChebyshevDistance.getAndSet(0L)
                        + "}"
                        + ", workerSnapshotsRejected=" + compiledSnapshotRejected.getAndSet(0L)
                        + ", workerSnapshotTicketChanges=" + compiledSnapshotGenerationChanged.getAndSet(0L)
                        + ", workerSnapshotFailures=" + compiledSnapshotFailures.getAndSet(0L)
                        + ", workerSnapshotMicros=" + compiledSnapshotNanos.getAndSet(0L) / 1_000L
                        + ", workerSnapshotPayloadBytes=" + compiledSnapshotPayloadBytes.getAndSet(0L)
                        + ", activeFallbackToCompiled={awaited="
                        + activeFallbackAwaiting.getAndSet(0L)
                        + ", matched=" + activeFallbackMatched.getAndSet(0L)
                        + ", latencyMicros=" + activeFallbackLatencyNanos.getAndSet(0L) / 1_000L
                        + ", maxLatencyMicros=" + activeFallbackMaxLatencyNanos.getAndSet(0L) / 1_000L
                        + ", stillAwaiting=" + activeFallbackAwaitingCompiledSource.size() + "}"
                        + ", " + asyncTelemetry.get()
                        + ", packetGenerations={ingress=" + packetIngresses.getAndSet(0L)
                        + ", foregroundFresh=" + foregroundFreshPacketAdmissions.getAndSet(0L)
                        + ", foregroundDuplicate=" + foregroundDuplicatePacketAdmissions.getAndSet(0L)
                        + ", foregroundMissing=" + foregroundMissingPacketAdmissions.getAndSet(0L) + "}"
                        + ", admissionDecision={chunks=" + admissionDecisions.getAndSet(0L)
                        + ", requestedSections=" + admissionRequestedSections.getAndSet(0L)
                        + ", emptyTickets=" + admissionEmptyTickets.getAndSet(0L)
                        + ", contentChanged=" + admissionContentChanged.getAndSet(0L)
                        + ", alreadySnapshotted=" + admissionAlreadySnapshotted.getAndSet(0L)
                        + ", foregroundPending=" + admissionForegroundPending.getAndSet(0L)
                        + ", residentPending=" + admissionResidentPending.getAndSet(0L)
                        + ", coverage={source=" + admissionResidentSourceCoverage.getAndSet(0L)
                        + ", output=" + admissionRetainedOutputCoverage.getAndSet(0L)
                        + ", none=" + admissionNoCoverage.getAndSet(0L) + "}"
                        + ", result={enqueueContent=" + admissionEnqueuedContent.getAndSet(0L)
                        + ", enqueueFirst=" + admissionEnqueuedFirst.getAndSet(0L)
                        + ", enqueueCoverageMissing=" + admissionEnqueuedCoverageMissing.getAndSet(0L)
                        + ", reuse=" + admissionSkippedCoverageReuse.getAndSet(0L)
                        + ", pending=" + admissionSkippedPending.getAndSet(0L) + "}}"
                        + ", admissions=" + foregroundAdmissionDelta()
                        + ", timeDeferrals=" + timeDeferrals
                        + ", countDeferrals=" + countDeferrals
                        + ", yieldedToLevelExtractor=" + yieldedToLevelExtractor
                        + ", supersededVisibilityTickets=" + supersededVisibilityTickets
                        + ", pendingAfter=" + pendingAfter
                        + ", pendingSources=" + pendingSourcesAsLogFragment()
                        + ", lastMaxChunks=" + maxChunks
                        + ", lastTargetSections=" + targetSections
        );
        windowStartNanos = now;
        flushes = 0L;
        pendingAtStart = 0L;
        drainedChunks = 0L;
        requestedSections = 0L;
        extractedChunks = 0L;
        chunkIndexLookups = 0L;
        fallbackSections = 0L;
        fallbackResidentSourceHits = 0L;
        fallbackResidentSourceMisses = 0L;
        bootstrapFallbackSections = 0L;
        activeFallbackSections = 0L;
        contentRefreshFallbackSections = 0L;
        visibilityFallbackSections = 0L;
        fallbackInboxPayloadSections = 0L;
        residentReuseSections = 0L;
        estimatedBlockVisits = 0L;
        compiledInboxDrainCalls = 0L;
        compiledInboxTargetSections = 0L;
        compiledInboxHits = 0L;
        compiledInboxMisses = 0L;
        compiledInboxStalePending = 0;
        compiledInboxPending = 0;
        extractionNanos = 0L;
        selectionNanos = 0L;
        publishNanos = 0L;
        previouslyWorkerRejectedSections = 0L;
        maxWorkerRejectionAgeFrames = 0L;
        flushNanos = 0L;
        pendingPacketSources = 0L;
        pendingFrustumSources = 0L;
        pendingDeferredSources = 0L;
        pendingUnknownSources = 0L;
        timeDeferrals = 0L;
        countDeferrals = 0L;
        yieldedToLevelExtractor = 0L;
        supersededVisibilityTickets = 0L;
    }

    void recordSmokeForegroundExtraction(int requestedSections, long extractionNanos) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        requestedSections += requestedSections;
        extractedChunks++;
        fallbackSections += requestedSections;
        estimatedBlockVisits +=
                (long) requestedSections * SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        extractionNanos += extractionNanos;
    }

    void recordSmokePendingChunkSource(int sourceFlags) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        if ((sourceFlags & TerrainIngressSource.PACKET) != 0) {
            pendingPacketSources++;
        }
        if ((sourceFlags & TerrainIngressSource.FRUSTUM_DISCOVERY) != 0) {
            pendingFrustumSources++;
        }
        if ((sourceFlags & TerrainIngressSource.DEFERRED_PACKET) != 0) {
            pendingDeferredSources++;
        }
        if ((sourceFlags & TerrainIngressSource.UNKNOWN) != 0) {
            pendingUnknownSources++;
        }
    }

    String pendingSourcesAsLogFragment() {
        return "{packet=" + pendingPacketSources
                + ",frustum=" + pendingFrustumSources
                + ",deferred=" + pendingDeferredSources
                + ",unknown=" + pendingUnknownSources + "}";
    }

    void recordSmokeForegroundAdmissionDecision(
            int requestedSections,
            ForegroundReuseCoverage coverage,
            boolean contentChanged,
            boolean alreadySnapshotted,
            boolean foregroundPending,
            boolean residentPending
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        admissionDecisions.incrementAndGet();
        admissionRequestedSections.addAndGet(requestedSections);
        if (requestedSections == 0) {
            admissionEmptyTickets.incrementAndGet();
        }
        if (contentChanged) {
            admissionContentChanged.incrementAndGet();
        }
        if (alreadySnapshotted) {
            admissionAlreadySnapshotted.incrementAndGet();
        }
        if (foregroundPending) {
            admissionForegroundPending.incrementAndGet();
        }
        if (residentPending) {
            admissionResidentPending.incrementAndGet();
        }
        switch (coverage) {
            case RESIDENT_SOURCE -> admissionResidentSourceCoverage.incrementAndGet();
            case RETAINED_RENDERER_OUTPUT -> admissionRetainedOutputCoverage.incrementAndGet();
            case NONE -> admissionNoCoverage.incrementAndGet();
        }
    }

    void recordSmokeForegroundAdmissionResult(
            boolean enqueued,
            boolean contentChanged,
            boolean alreadySnapshotted,
            ForegroundReuseCoverage coverage,
            boolean pending
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        if (enqueued) {
            if (contentChanged) {
                admissionEnqueuedContent.incrementAndGet();
            } else if (!alreadySnapshotted) {
                admissionEnqueuedFirst.incrementAndGet();
            } else if (!coverage.reusable()) {
                admissionEnqueuedCoverageMissing.incrementAndGet();
            }
            return;
        }
        if (pending) {
            admissionSkippedPending.incrementAndGet();
        } else if (coverage.reusable()) {
            admissionSkippedCoverageReuse.incrementAndGet();
        }
    }

    void recordSmokeForegroundResidentReuse(int sections) {
        if (RtTakeoverTimeline.edgeLoggingEnabled()) {
            residentReuseSections += sections;
        }
    }

    /** Records only bounded smoke causality dimensions for a synchronous voxel fallback. */
    void recordSmokeForegroundFallbackCause(
            boolean bootstrapPending,
            boolean requiresSourceRefresh,
            boolean inboxPayloadExists
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        if (bootstrapPending) {
            bootstrapFallbackSections++;
        } else {
            activeFallbackSections++;
        }
        if (requiresSourceRefresh) {
            contentRefreshFallbackSections++;
        } else {
            visibilityFallbackSections++;
        }
        if (inboxPayloadExists) {
            fallbackInboxPayloadSections++;
        }
    }

    void recordActiveFallbackAwaitingCompiledSource(
            SectionKey key,
            boolean bootstrapPending,
            boolean inboxPayloadExists
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled() || bootstrapPending || inboxPayloadExists) {
            return;
        }
        if (activeFallbackAwaitingCompiledSource.size()
                >= MAX_ACTIVE_FALLBACK_AWAITING_COMPILED_SOURCES) {
            return;
        }
        if (activeFallbackAwaitingCompiledSource.putIfAbsent(key, System.nanoTime()) == null) {
            activeFallbackAwaiting.incrementAndGet();
        }
    }

    void recordActiveFallbackCompiledSourceArrival(SectionKey key) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        Long fallbackStartNanos = activeFallbackAwaitingCompiledSource.remove(key);
        if (fallbackStartNanos == null) {
            return;
        }
        long latencyNanos = Math.max(0L, System.nanoTime() - fallbackStartNanos);
        activeFallbackMatched.incrementAndGet();
        activeFallbackLatencyNanos.addAndGet(latencyNanos);
        activeFallbackMaxLatencyNanos.accumulateAndGet(latencyNanos, Math::max);
    }

    /**
     * Proves whether Minecraft's worker-produced section path actually supplies
     * immutable RT payloads before the render thread falls back to voxel
     * extraction. Counts are aggregated with the foreground transaction so the
     * diagnostic path never emits per-section log traffic.
     */
    void recordSmokeCompiledInboxDrain(
            int targetSections,
            int hits,
            int stalePending,
            int pendingAfter
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        compiledInboxDrainCalls++;
        compiledInboxTargetSections += targetSections;
        compiledInboxHits += hits;
        compiledInboxMisses += Math.max(0, targetSections - hits);
        compiledInboxStalePending = Math.max(compiledInboxStalePending, stalePending);
        compiledInboxPending = pendingAfter;
    }


    void addSelectionNanos(long nanos) { if (RtTakeoverTimeline.edgeLoggingEnabled()) selectionNanos += Math.max(0L, nanos); }
    void addPublishNanos(long nanos) { if (RtTakeoverTimeline.edgeLoggingEnabled()) publishNanos += Math.max(0L, nanos); }
    void addChunkIndexLookups(int count) { if (RtTakeoverTimeline.edgeLoggingEnabled()) chunkIndexLookups += Math.max(0, count); }
    void addRequestedSections(int count) { if (RtTakeoverTimeline.edgeLoggingEnabled()) requestedSections += Math.max(0, count); }
    void recordYieldedToLevelExtractor() { if (RtTakeoverTimeline.edgeLoggingEnabled()) yieldedToLevelExtractor++; }
    void recordSupersededVisibilityTicket() { if (RtTakeoverTimeline.edgeLoggingEnabled()) supersededVisibilityTickets++; }

    void recordPacketIngress() { if (RtTakeoverTimeline.edgeLoggingEnabled()) packetIngresses.incrementAndGet(); }
    void recordPacketAdmission(PacketAdmissionKind kind) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) return;
        switch (kind) {
            case FRESH -> foregroundFreshPacketAdmissions.incrementAndGet();
            case DUPLICATE -> foregroundDuplicatePacketAdmissions.incrementAndGet();
            case MISSING -> foregroundMissingPacketAdmissions.incrementAndGet();
        }
    }

    void recordCompiledSnapshot(boolean ticketChanged, boolean published, long elapsedNanos, long payloadBytes) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) return;
        if (ticketChanged) compiledSnapshotGenerationChanged.incrementAndGet();
        compiledSnapshotProduced.incrementAndGet();
        (published ? compiledSnapshotPublished : compiledSnapshotRejected).incrementAndGet();
        compiledSnapshotNanos.addAndGet(Math.max(0L, elapsedNanos));
        compiledSnapshotPayloadBytes.addAndGet(Math.max(0L, payloadBytes));
    }

    long recordCompiledSnapshotFailure() {
        return compiledSnapshotFailures.incrementAndGet();
    }

    void recordCompiledPreflightRejected() {
        if (RtTakeoverTimeline.edgeLoggingEnabled()) compiledSnapshotPreflightRejected.incrementAndGet();
    }

    void recordCompiledPreflightRejection(
            CompiledPreflightRejection rejection,
            SectionKey key,
            long frameSequence,
            int distance
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) return;
        switch (Objects.requireNonNull(rejection, "rejection")) {
            case EMPTY_TICKET -> compiledSnapshotRejectedEmptyTicket.incrementAndGet();
            case VISIBLE -> {
                compiledSnapshotRejectedVisible.incrementAndGet();
                if (rejectedVisibleFrameSequences.size() < MAX_REJECTED_VISIBLE_KEYS) {
                    rejectedVisibleFrameSequences.putIfAbsent(key, Math.max(0L, frameSequence));
                }
            }
            case RESIDENT -> compiledSnapshotRejectedResident.incrementAndGet();
            case OUTSIDE_RT_RANGE -> compiledSnapshotRejectedOutsideRtRange.incrementAndGet();
            case MAX_CHUNK_CHEBYSHEV ->
                    compiledSnapshotRejectedMaxChebyshevDistance.accumulateAndGet(Math.max(0, distance), Math::max);
        }
    }

    WorkerSnapshot workerSnapshot() {
        return new WorkerSnapshot(
                compiledSnapshotProduced.get(),
                compiledSnapshotPublished.get(),
                compiledSnapshotRejected.get(),
                compiledSnapshotFailures.get(),
                compiledSnapshotNanos.get(),
                compiledSnapshotPayloadBytes.get()
        );
    }

    enum CompiledPreflightRejection {
        EMPTY_TICKET,
        VISIBLE,
        RESIDENT,
        OUTSIDE_RT_RANGE,
        MAX_CHUNK_CHEBYSHEV
    }

    record WorkerSnapshot(long produced, long published, long rejected, long failures, long nanos, long payloadBytes) {
    }

    private String foregroundAdmissionDelta() {
        AdmissionTotals totals = admissionTotals.get();
        String delta = "{first=" + Math.max(0L, totals.first() - lastForegroundFirstAdmissions)
                + ", content=" + Math.max(0L, totals.content() - lastForegroundContentAdmissions)
                + ", afterEviction="
                + Math.max(0L, totals.afterEviction() - lastForegroundReextractAfterEviction)
                + ", reuse=" + Math.max(0L, totals.reuse() - lastForegroundSourceReuses)
                + ", residentPromotion="
                + Math.max(0L, totals.residentPromotion() - lastForegroundResidentPromotions) + "}";
        lastForegroundFirstAdmissions = totals.first();
        lastForegroundContentAdmissions = totals.content();
        lastForegroundReextractAfterEviction = totals.afterEviction();
        lastForegroundSourceReuses = totals.reuse();
        lastForegroundResidentPromotions = totals.residentPromotion();
        return delta;
    }

    record AdmissionTotals(long first, long content, long afterEviction, long reuse, long residentPromotion) {
        AdmissionTotals {
            if (first < 0L || content < 0L || afterEviction < 0L || reuse < 0L || residentPromotion < 0L) {
                throw new IllegalArgumentException("admission totals must be non-negative");
            }
        }
    }

    void reset() {
        activeFallbackAwaitingCompiledSource.clear();
        rejectedVisibleFrameSequences.clear();
        for (AtomicLong counter : new AtomicLong[]{packetIngresses, foregroundFreshPacketAdmissions,
                foregroundDuplicatePacketAdmissions, foregroundMissingPacketAdmissions, admissionDecisions,
                admissionRequestedSections, admissionEmptyTickets, admissionContentChanged,
                admissionAlreadySnapshotted, admissionForegroundPending, admissionResidentPending,
                admissionResidentSourceCoverage, admissionRetainedOutputCoverage, admissionNoCoverage,
                admissionEnqueuedContent, admissionEnqueuedFirst, admissionEnqueuedCoverageMissing,
                admissionSkippedCoverageReuse, admissionSkippedPending, compiledSnapshotProduced,
                compiledSnapshotPublished, compiledSnapshotPreflightRejected,
                compiledSnapshotRejectedEmptyTicket, compiledSnapshotRejectedVisible,
                compiledSnapshotRejectedResident, compiledSnapshotRejectedOutsideRtRange,
                compiledSnapshotRejectedMaxChebyshevDistance, compiledSnapshotRejected,
                compiledSnapshotGenerationChanged, compiledSnapshotFailures, compiledSnapshotNanos,
                compiledSnapshotPayloadBytes, activeFallbackAwaiting, activeFallbackMatched,
                activeFallbackLatencyNanos, activeFallbackMaxLatencyNanos}) counter.set(0L);
        windowStartNanos = flushes = pendingAtStart = drainedChunks = requestedSections = 0L;
        extractedChunks = chunkIndexLookups = fallbackSections = fallbackResidentSourceHits = 0L;
        fallbackResidentSourceMisses = bootstrapFallbackSections = activeFallbackSections = 0L;
        contentRefreshFallbackSections = visibilityFallbackSections = fallbackInboxPayloadSections = 0L;
        residentReuseSections = estimatedBlockVisits = compiledInboxDrainCalls = compiledInboxTargetSections = 0L;
        compiledInboxHits = compiledInboxMisses = extractionNanos = selectionNanos = publishNanos = 0L;
        previouslyWorkerRejectedSections = maxWorkerRejectionAgeFrames = flushNanos = 0L;
        pendingPacketSources = pendingFrustumSources = pendingDeferredSources = pendingUnknownSources = 0L;
        timeDeferrals = countDeferrals = yieldedToLevelExtractor = supersededVisibilityTickets = 0L;
        compiledInboxStalePending = compiledInboxPending = pendingAfter = 0;
    }
}
