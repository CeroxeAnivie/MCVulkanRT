package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.SectionLifecycleFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.work.BoundedPriorityBlockingQueue;
import top.ceroxe.mcvulkanrt.renderer.orchestration.work.SectionWorkLane;
import top.ceroxe.mcvulkanrt.renderer.orchestration.work.SectionWorkTicket;
import top.ceroxe.mcvulkanrt.renderer.scene.RtSectionGeometryParityRecorder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Persistent immutable-source lane for ACTIVE RT fallback extraction.
 *
 * <p>Vanilla-visible sections arrive as Minecraft's immutable compile region.
 * RT-only coverage arrives as a renderer-owned compact block-state source.
 * Both implement {@link BlockAndTintGetter}, so the worker translation owns one
 * narrow immutable input contract without coupling queue lifetime to the
 * producer's concrete region representation.</p>
 */
final class AsyncRtSectionSnapshotPipeline {
    /*
     * Exact visible-source capture gates every downstream CPU mesh, BLAS, TLAS
     * and presentation update. Two workers left hundreds of camera-local
     * sections unadmitted while the GPU was idle, so this lane must match the
     * established terrain mesher parallelism rather than behave as a tiny
     * prefetch queue.
     */
    private static final int FOREGROUND_WORKERS = 8;
    private static final int INTERACTIVE_WORKERS = 1;
    /*
     * A queued job owns an immutable section source, not a small key. Two
     * workers need a bounded runway large enough to cover one meaningful
     * foreground publication. Further source production remains with the
     * producer until renderer backlog drains.
     */
    private static final int MAX_FOREGROUND_QUEUED_JOBS = FOREGROUND_WORKERS * 8;
    private static final int MAX_INTERACTIVE_QUEUED_JOBS = INTERACTIVE_WORKERS * 8;

    private final SourceExtractor extractor;
    private final ThreadPoolExecutor foregroundWorkers;
    private final ThreadPoolExecutor interactiveWorkers;
    private final ConcurrentHashMap<SectionKey, SectionWorkTicket> latestTickets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<SectionKey, CompletedSnapshot> completed = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<SectionKey, FailedSource> failed = new ConcurrentHashMap<>();
    private final AtomicLong versions = new AtomicLong();
    private final AtomicLong submitted = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong workerCompleted = new AtomicLong();
    private final AtomicLong superseded = new AtomicLong();
    private final AtomicLong cancelledOutsideTarget = new AtomicLong();
    private final AtomicLong interactiveAdmissions = new AtomicLong();
    private final AtomicLong foregroundAdmissions = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong sourceAdmissionNanos = new AtomicLong();
    private final AtomicLong workerNanos = new AtomicLong();
    private final Object targetPublicationLock = new Object();
    private PackedSectionMembership reconciledTarget = PackedSectionMembership.empty();

    AsyncRtSectionSnapshotPipeline(ChunkSectionExtractor extractor) {
        this(Objects.requireNonNull(extractor, "extractor")::extractCompiledSection);
    }

    /** Test seam for proving lifecycle races without constructing a Minecraft world. */
    AsyncRtSectionSnapshotPipeline(SourceExtractor extractor) {
        this.extractor = Objects.requireNonNull(extractor, "extractor");
        foregroundWorkers = createExecutor(
                FOREGROUND_WORKERS,
                MAX_FOREGROUND_QUEUED_JOBS,
                "MCVulkanRT-Snapshot-Foreground-"
        );
        interactiveWorkers = createExecutor(
                INTERACTIVE_WORKERS,
                MAX_INTERACTIVE_QUEUED_JOBS,
                "MCVulkanRT-Snapshot-Interactive-"
        );
    }

    /**
     * Invalidates every immutable source derived from the previous resource generation.
     *
     * <p>Ordinary terrain work may simply be rediscovered from resident chunk truth. Interactive
     * work is different: admission already consumed its pending mutation fact, so dropping its
     * worker ticket would lose an authoritative block edit. Such tickets are converted into a new
     * terminal recovery generation. A worker still executing the old ticket can finish privately,
     * but identity comparison prevents it from publishing across the resource boundary.</p>
     */
    ResourceInvalidation invalidateResourceGeneration() {
        synchronized (targetPublicationLock) {
            int queued = totalQueuedJobs();
            int completedPayloads = completed.size();
            List<SectionWorkTicket> mutationRecoveries = new ArrayList<>();
            for (SectionWorkTicket ticket : latestTickets.values()) {
                if ((ticket.sourceFlags() & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0) {
                    mutationRecoveries.add(ticket);
                }
            }

            foregroundWorkers.getQueue().clear();
            interactiveWorkers.getQueue().clear();
            latestTickets.clear();
            completed.clear();
            failed.clear();

            for (SectionWorkTicket previous : mutationRecoveries) {
                long recoveryVersion = versions.incrementAndGet();
                SectionWorkTicket recovery = new SectionWorkTicket(
                        previous.key(),
                        recoveryVersion,
                        previous.producerGeneration(),
                        previous.sourceFlags(),
                        SectionWorkLane.INTERACTIVE
                );
                latestTickets.put(recovery.key(), recovery);
                failed.put(
                        recovery.key(),
                        new FailedSource(
                                recoveryVersion,
                                recovery.sourceFlags(),
                                recovery.producerGeneration()
                        )
                );
            }
            return new ResourceInvalidation(
                    queued,
                    completedPayloads,
                    mutationRecoveries.size(),
                    latestTickets.size()
            );
        }
    }

    private static ThreadPoolExecutor createExecutor(int workers, int queueCapacity, String threadPrefix) {
        BoundedPriorityBlockingQueue<Runnable> queue = new BoundedPriorityBlockingQueue<>(
                queueCapacity,
                (left, right) -> ((SnapshotTask) left).ticket.compareTo(((SnapshotTask) right).ticket)
        );
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                workers,
                workers,
                0L,
                TimeUnit.MILLISECONDS,
                queue,
                new SnapshotWorkerFactory(threadPrefix),
                new ThreadPoolExecutor.AbortPolicy()
        );
        executor.prestartAllCoreThreads();
        return executor;
    }

    /**
     * Transfers one immutable source into the renderer-owned worker queue. The
     * caller owns capture and validation; this method remains O(1) and never
     * traverses ClientLevel.
     */
    SourceAdmission submitExistingRegion(SectionKey key, BlockAndTintGetter region) {
        return submitExistingRegion(
                key,
                region,
                SceneUpdateBatch.sourceFlagsForChunkStreaming()
        );
    }

    SourceAdmission submitExistingRegion(SectionKey key, BlockAndTintGetter region, int sourceFlags) {
        return submitExistingRegion(key, region, sourceFlags, 0L);
    }

    SourceAdmission submitExistingRegion(
            SectionKey key,
            BlockAndTintGetter region,
            int sourceFlags,
            long mutationGeneration
    ) {
        if (key == null || region == null) {
            return new SourceAdmission(
                    key, -1L, mutationGeneration, AdmissionOutcome.INVALID_SOURCE, totalQueuedJobs()
            );
        }
        if (sourceFlags == 0) {
            throw new IllegalArgumentException("immutable section source flags must not be empty");
        }
        boolean mutationSource = (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0;
        if (mutationSource != (mutationGeneration > 0L)) {
            throw new IllegalArgumentException(
                    "block-mutation source flags and mutation generation must be published together"
            );
        }
        long admissionStart = System.nanoTime();
        try {
            synchronized (targetPublicationLock) {
                if (!reconciledTarget.contains(key)) {
                    rejected.incrementAndGet();
                    return new SourceAdmission(
                            key,
                            -1L,
                            mutationGeneration,
                            AdmissionOutcome.REJECTED_TARGET_CHANGE,
                            totalQueuedJobs()
                    );
                }
                /*
                 * One stable section slot owns at most one queued generation. A running generation
                 * cannot be interrupted safely, but replacing latestTickets makes its completion
                 * stale while the new immutable source is scheduled immediately.
                 */
                removeQueuedGeneration(key);
                SectionWorkLane lane = SectionWorkLane.fromSourceFlags(sourceFlags, true);
                if (!reserveAdmissionFor(lane)) {
                    rejected.incrementAndGet();
                    return new SourceAdmission(
                            key,
                            -1L,
                            mutationGeneration,
                            AdmissionOutcome.REJECTED_CAPACITY,
                            totalQueuedJobs()
                    );
                }
                long version = versions.incrementAndGet();
                SectionWorkTicket ticket = new SectionWorkTicket(
                        key,
                        version,
                        mutationGeneration,
                        sourceFlags,
                        lane
                );
                /* A newer immutable ticket owns the stable key atomically. */
                completed.remove(key);
                failed.remove(key);
                latestTickets.put(key, ticket);
                try {
                    executorFor(lane).execute(new SnapshotTask(this, region, ticket));
                    submitted.incrementAndGet();
                    if (lane == SectionWorkLane.INTERACTIVE) {
                        interactiveAdmissions.incrementAndGet();
                    } else {
                        foregroundAdmissions.incrementAndGet();
                    }
                    return new SourceAdmission(
                            key,
                            version,
                            mutationGeneration,
                            AdmissionOutcome.ACCEPTED,
                            totalQueuedJobs()
                    );
                } catch (RejectedExecutionException rejectedExecution) {
                    latestTickets.remove(key, ticket);
                    rejected.incrementAndGet();
                    return new SourceAdmission(
                            key,
                            version,
                            mutationGeneration,
                            AdmissionOutcome.REJECTED_EXECUTOR,
                            totalQueuedJobs()
                    );
                }
            }
        } finally {
            sourceAdmissionNanos.addAndGet(System.nanoTime() - admissionStart);
        }
    }

    /**
     * Enforces physical lane isolation before a large immutable source enters a worker queue.
     *
     * <p>Queue reservation alone cannot protect latency once every shared worker is executing a
     * streaming region. A dedicated interactive worker is the execution boundary: block mutation
     * never waits behind foreground work, while each lane retains its own bounded priority queue.</p>
     */
    private boolean reserveAdmissionFor(SectionWorkLane lane) {
        return executorFor(lane).getQueue().remainingCapacity() > 0;
    }

    private boolean removeQueuedGeneration(SectionKey key) {
        for (ThreadPoolExecutor executor : List.of(interactiveWorkers, foregroundWorkers)) {
            for (Runnable runnable : executor.getQueue()) {
                if (runnable instanceof SnapshotTask task
                        && task.ticket.key().equals(key)
                        && executor.getQueue().remove(task)) {
                    latestTickets.remove(key, task.ticket);
                    return true;
                }
            }
        }
        return false;
    }

    /** A current worker or completed source owns this key until it is drained or superseded. */
    boolean hasCurrentSource(SectionKey key) {
        return key != null && latestTickets.containsKey(key);
    }

    /** Whether the current worker generation proves ownership of this exact mutation fact. */
    boolean currentSourceCoversMutation(SectionKey key, long mutationGeneration) {
        if (key == null || mutationGeneration <= 0L) {
            return false;
        }
        SectionWorkTicket ticket = latestTickets.get(key);
        return ticket != null
                && ticket.lane() == SectionWorkLane.INTERACTIVE
                && ticket.producerGeneration() >= mutationGeneration;
    }

    long currentMutationGeneration(SectionKey key) {
        SectionWorkTicket ticket = key == null ? null : latestTickets.get(key);
        return ticket == null || ticket.lane() != SectionWorkLane.INTERACTIVE
                ? 0L
                : ticket.producerGeneration();
    }

    /** Capacity owned exclusively by block-mutation source extraction. */
    int availableInteractiveAdmissionSlots() {
        return interactiveWorkers.getQueue().remainingCapacity();
    }

    /** Capacity owned exclusively by foreground/streaming source extraction. */
    int availableForegroundAdmissionSlots() {
        return foregroundWorkers.getQueue().remainingCapacity();
    }

    /** Retained for diagnostic callers; admission code should select the lane-specific method. */
    int availableAdmissionSlots() {
        return availableForegroundAdmissionSlots();
    }

    /** Package-visible deterministic probe for lifecycle-race regression tests. */
    long supersededWorkerCompletions() {
        return superseded.get();
    }

    /**
     * Drops source objects belonging to a superseded RT generation.
     *
     * <p>Running jobs are invalidated through {@code latestTickets}; queued
     * jobs are removed eagerly so their immutable source becomes collectable
     * immediately. Completed dense snapshots are also generation-scoped and
     * must not survive solely because a later target never asks for them.</p>
     */
    boolean reconcileTarget(PackedSectionMembership target) {
        PackedSectionMembership retained = target == null ? PackedSectionMembership.empty() : target;
        synchronized (targetPublicationLock) {
            if (reconciledTarget == retained) {
                return false;
            }
            /* Invalidate running workers before removing terminal payloads. */
            latestTickets.entrySet().removeIf(entry -> {
                if (retained.contains(entry.getKey())) {
                    return false;
                }
                if (entry.getValue().lane() == SectionWorkLane.INTERACTIVE) {
                    return false;
                }
                cancelledOutsideTarget.incrementAndGet();
                return true;
            });
            foregroundWorkers.getQueue().removeIf(runnable ->
                    runnable instanceof SnapshotTask task
                            && !retained.contains(task.ticket.key())
                            && task.ticket.lane() != SectionWorkLane.INTERACTIVE);
            completed.entrySet().removeIf(entry ->
                    !retained.contains(entry.getKey())
                            && entry.getValue().ticket().lane() != SectionWorkLane.INTERACTIVE);
            failed.entrySet().removeIf(entry ->
                    !retained.contains(entry.getKey())
                            && (entry.getValue().sourceFlags()
                            & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) == 0);
            reconciledTarget = retained;
            return true;
        }
    }

    /**
     * Retires source-worker facts for cache-removed chunk columns. Frustum
     * reconciliation deliberately preserves interactive mutations; cache
     * retirement must not, because their immutable regions belong to the old
     * chunk generation.
     */
    int retireChunks(Set<top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey> chunkKeys) {
        java.util.Objects.requireNonNull(chunkKeys, "chunkKeys");
        if (chunkKeys.isEmpty()) {
            return 0;
        }
        synchronized (targetPublicationLock) {
            int before = latestTickets.size() + completed.size() + failed.size();
            latestTickets.entrySet().removeIf(entry -> chunkKeys.contains(entry.getKey().chunkKey()));
            completed.entrySet().removeIf(entry -> chunkKeys.contains(entry.getKey().chunkKey()));
            failed.entrySet().removeIf(entry -> chunkKeys.contains(entry.getKey().chunkKey()));
            for (ThreadPoolExecutor executor : List.of(interactiveWorkers, foregroundWorkers)) {
                executor.getQueue().removeIf(runnable -> runnable instanceof SnapshotTask task
                        && chunkKeys.contains(task.ticket.key().chunkKey()));
            }
            return before - (latestTickets.size() + completed.size() + failed.size());
        }
    }

    /**
     * Returns completed immutable work only for the current target. Results for
     * temporarily hidden sections deliberately remain owned by this pipeline.
     */
    CompletedSnapshotBatch drainForTarget(Set<SectionKey> target) {
        if (target == null || target.isEmpty() || completed.isEmpty()) {
            return CompletedSnapshotBatch.empty();
        }
        List<CompletedSnapshot> drained = new ArrayList<>();
        for (SectionKey key : target) {
            CompletedSnapshot candidate = completed.get(key);
            if (candidate == null || latestTickets.get(key) != candidate.ticket()) {
                continue;
            }
            if (completed.remove(key, candidate)) {
                latestTickets.remove(key, candidate.ticket());
                drained.add(candidate);
            }
        }
        if (drained.isEmpty()) {
            return CompletedSnapshotBatch.empty();
        }
        drained.sort(Comparator
                .comparingInt((CompletedSnapshot snapshot) -> snapshot.key().x())
                .thenComparingInt(snapshot -> snapshot.key().y())
                .thenComparingInt(snapshot -> snapshot.key().z()));
        Map<SectionKey, SectionVoxelSnapshot> result = new LinkedHashMap<>(drained.size());
        Map<SectionKey, Integer> sourceFlags = new LinkedHashMap<>(drained.size());
        Map<SectionKey, Long> mutationGenerations = new LinkedHashMap<>(drained.size());
        for (CompletedSnapshot snapshot : drained) {
            result.put(snapshot.key(), snapshot.snapshot());
            sourceFlags.put(snapshot.key(), snapshot.ticket().sourceFlags());
            mutationGenerations.put(snapshot.key(), snapshot.ticket().producerGeneration());
        }
        return new CompletedSnapshotBatch(result, sourceFlags, mutationGenerations);
    }

    /**
     * Drains terminal sources that carry an authoritative producer flag even when
     * the ordinary visual target no longer names their section.
     *
     * <p>Block edits are not a visibility publication.  Their immutable source is
     * accepted while Minecraft visits the section, then the coalesced dirty ticket
     * is consumed so the same edit cannot requeue forever.  If the camera target
     * moves before the worker finishes, a target-only drain leaves the completed
     * mutation in this pipeline and the RT scene keeps rendering stale geometry.
     * Draining by source flag preserves the UE5/GPUScene-style rule: producer
     * lifecycle facts publish through their own dirty lane, not through a later
     * visibility side effect.</p>
     */
    CompletedSnapshotBatch drainForSourceFlags(int requiredSourceFlags) {
        if (requiredSourceFlags == 0) {
            throw new IllegalArgumentException("required source flags must not be empty");
        }
        if (completed.isEmpty()) {
            return CompletedSnapshotBatch.empty();
        }
        List<CompletedSnapshot> drained = new ArrayList<>();
        for (Map.Entry<SectionKey, CompletedSnapshot> entry : completed.entrySet()) {
            CompletedSnapshot candidate = entry.getValue();
            SectionKey key = entry.getKey();
            if ((candidate.ticket().sourceFlags() & requiredSourceFlags) == 0
                    || latestTickets.get(key) != candidate.ticket()) {
                continue;
            }
            if (completed.remove(key, candidate)) {
                latestTickets.remove(key, candidate.ticket());
                drained.add(candidate);
            }
        }
        if (drained.isEmpty()) {
            return CompletedSnapshotBatch.empty();
        }
        drained.sort(Comparator
                .comparingInt((CompletedSnapshot snapshot) -> snapshot.key().x())
                .thenComparingInt(snapshot -> snapshot.key().y())
                .thenComparingInt(snapshot -> snapshot.key().z()));
        Map<SectionKey, SectionVoxelSnapshot> result = new LinkedHashMap<>(drained.size());
        Map<SectionKey, Integer> sourceFlags = new LinkedHashMap<>(drained.size());
        Map<SectionKey, Long> mutationGenerations = new LinkedHashMap<>(drained.size());
        for (CompletedSnapshot snapshot : drained) {
            result.put(snapshot.key(), snapshot.snapshot());
            sourceFlags.put(snapshot.key(), snapshot.ticket().sourceFlags());
            mutationGenerations.put(snapshot.key(), snapshot.ticket().producerGeneration());
        }
        return new CompletedSnapshotBatch(result, sourceFlags, mutationGenerations);
    }

    /**
     * Snapshots recoverable worker failures without retiring their ownership.
     * The render-thread recovery owner must acknowledge only facts it actually
     * requeued; otherwise a temporarily unavailable client chunk would silently
     * lose its mutation generation.
     */
    FailedSourceBatch snapshotFailuresForTarget(Set<SectionKey> target) {
        if (failed.isEmpty()) {
            return FailedSourceBatch.empty();
        }
        Set<SectionKey> retained = target == null ? Set.of() : target;
        LinkedHashMap<SectionKey, FailedSource> result = new LinkedHashMap<>();
        for (Map.Entry<SectionKey, FailedSource> entry : failed.entrySet()) {
            SectionKey key = entry.getKey();
            FailedSource failure = entry.getValue();
            SectionWorkTicket currentTicket = latestTickets.get(key);
            if (currentTicket == null || currentTicket.stageGeneration() != failure.version()) {
                failed.remove(key, failure);
                continue;
            }
            boolean mutationSource = (failure.sourceFlags() & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0;
            if (!mutationSource && !retained.contains(key)) {
                continue;
            }
            result.put(key, failure);
        }
        return result.isEmpty() ? FailedSourceBatch.empty() : new FailedSourceBatch(result);
    }

    /** Retires exactly the failures whose recovery handoff has completed. */
    void acknowledgeRecoveredFailures(FailedSourceBatch recovered) {
        Objects.requireNonNull(recovered, "recovered");
        for (Map.Entry<SectionKey, FailedSource> entry : recovered.failures().entrySet()) {
            SectionKey key = entry.getKey();
            FailedSource failure = entry.getValue();
            SectionWorkTicket currentTicket = latestTickets.get(key);
            if (currentTicket == null || currentTicket.stageGeneration() != failure.version()) {
                continue;
            }
            if (failed.remove(key, failure)) {
                latestTickets.remove(key, currentTicket);
            }
        }
    }

    void reset() {
        synchronized (targetPublicationLock) {
            foregroundWorkers.getQueue().clear();
            interactiveWorkers.getQueue().clear();
            latestTickets.clear();
            completed.clear();
            failed.clear();
            reconciledTarget = PackedSectionMembership.empty();
        }
        /* Keep versions monotonic so a worker from the old world cannot collide with a new admission. */
    }

    String exchangeTelemetry() {
        return "asyncFallbackSnapshot{queued=" + totalQueuedJobs()
                + ", interactiveQueued=" + queuedCount(SectionWorkLane.INTERACTIVE)
                + ", foregroundQueued=" + queuedCount(SectionWorkLane.FOREGROUND)
                + ", completedPending=" + completed.size()
                + ", submitted=" + submitted.getAndSet(0L)
                + ", rejected=" + rejected.getAndSet(0L)
                + ", workerCompleted=" + workerCompleted.getAndSet(0L)
                + ", superseded=" + superseded.getAndSet(0L)
                + ", cancelledOutsideTarget=" + cancelledOutsideTarget.getAndSet(0L)
                + ", interactiveAdmissions=" + interactiveAdmissions.getAndSet(0L)
                + ", foregroundAdmissions=" + foregroundAdmissions.getAndSet(0L)
                + ", laneIsolation=dedicatedExecutors"
                + ", failures=" + failures.getAndSet(0L)
                + ", sourceAdmissionMicros=" + sourceAdmissionNanos.getAndSet(0L) / 1_000L
                + ", workerMicros=" + workerNanos.getAndSet(0L) / 1_000L + '}';
    }

    private int queuedCount(SectionWorkLane lane) {
        return executorFor(lane).getQueue().size();
    }

    private ThreadPoolExecutor executorFor(SectionWorkLane lane) {
        return lane == SectionWorkLane.INTERACTIVE ? interactiveWorkers : foregroundWorkers;
    }

    private int totalQueuedJobs() {
        return Math.addExact(foregroundWorkers.getQueue().size(), interactiveWorkers.getQueue().size());
    }

    private void extract(
            BlockAndTintGetter region,
            SectionWorkTicket ticket
    ) {
        SectionKey key = ticket.key();
        long version = ticket.stageGeneration();
        int sourceFlags = ticket.sourceFlags();
        long mutationGeneration = ticket.producerGeneration();
        long start = System.nanoTime();
        try {
            SectionVoxelSnapshot snapshot = extractor.extract(
                    region,
                    SectionPos.of(key.x(), key.y(), key.z())
            );
            // The async Region path is the normal RT source lane during takeover.
            // Record it as the fallback-side payload so smoke can compare source
            // and generated mesh for the exact section that reaches the worker.
            RtSectionGeometryParityRecorder.recordFallbackSnapshot(snapshot);
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_SOURCE_CAPTURED,
                    SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    snapshot, version,
                    mutationGeneration > 0L ? mutationGeneration : -1L,
                    -1L, sourceFlags,
                    totalQueuedJobs(), snapshot.primitivePayloadBytes()
            );
            SectionWorkTicket currentTicket;
            synchronized (targetPublicationLock) {
                currentTicket = latestTickets.get(key);
                if (currentTicket == ticket) {
                    completed.merge(
                            key,
                            new CompletedSnapshot(ticket, snapshot),
                            (left, right) -> left.ticket().stageGeneration() >= right.ticket().stageGeneration()
                                    ? left
                                    : right
                    );
                }
            }
            if (currentTicket != ticket) {
                SectionLifecycleFlightRecorder.record(
                        SectionLifecycleFlightRecorder.STAGE_SOURCE_REJECTED,
                        SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                        SectionLifecycleFlightRecorder.OUTCOME_STALE,
                        snapshot, version,
                        mutationGeneration > 0L ? mutationGeneration : -1L,
                        currentTicket == null ? -1L : currentTicket.stageGeneration(),
                        sourceFlags, totalQueuedJobs(), 0L
                );
                superseded.incrementAndGet();
                return;
            }
            workerCompleted.incrementAndGet();
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_SOURCE_PUBLISHED,
                    SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    snapshot, version,
                    mutationGeneration > 0L ? mutationGeneration : -1L,
                    -1L, sourceFlags, completed.size(), 0L
            );
        } catch (RuntimeException | LinkageError failure) {
            failures.incrementAndGet();
            synchronized (targetPublicationLock) {
                if (latestTickets.get(key) == ticket) {
                    failed.put(key, new FailedSource(version, sourceFlags, mutationGeneration));
                }
            }
        } finally {
            workerNanos.addAndGet(System.nanoTime() - start);
        }
    }

    record CompletedSnapshotBatch(
            Map<SectionKey, SectionVoxelSnapshot> snapshots,
            Map<SectionKey, Integer> sourceFlags,
            Map<SectionKey, Long> mutationGenerations
    ) {
        CompletedSnapshotBatch(
                Map<SectionKey, SectionVoxelSnapshot> snapshots,
                Map<SectionKey, Integer> sourceFlags
        ) {
            this(snapshots, sourceFlags, zeroGenerationsFor(snapshots));
        }

        CompletedSnapshotBatch {
            snapshots = Map.copyOf(snapshots);
            sourceFlags = Map.copyOf(sourceFlags);
            mutationGenerations = Map.copyOf(mutationGenerations);
            if (!snapshots.keySet().equals(sourceFlags.keySet())
                    || !snapshots.keySet().equals(mutationGenerations.keySet())) {
                throw new IllegalArgumentException("snapshot, source-flag and mutation-generation keys must match");
            }
            for (Map.Entry<SectionKey, Long> entry : mutationGenerations.entrySet()) {
                long generation = entry.getValue();
                boolean mutationSource = (sourceFlags.get(entry.getKey())
                        & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0;
                if (generation < 0L || generation > 0L && !mutationSource) {
                    throw new IllegalArgumentException("invalid completed mutation generation for " + entry.getKey());
                }
            }
        }

        static CompletedSnapshotBatch empty() {
            return new CompletedSnapshotBatch(Map.of(), Map.of(), Map.of());
        }

        private static Map<SectionKey, Long> zeroGenerationsFor(
                Map<SectionKey, SectionVoxelSnapshot> snapshots
        ) {
            if (snapshots.isEmpty()) {
                return Map.of();
            }
            LinkedHashMap<SectionKey, Long> generations = new LinkedHashMap<>(snapshots.size());
            snapshots.keySet().forEach(key -> generations.put(key, 0L));
            return generations;
        }
    }

    private record CompletedSnapshot(SectionWorkTicket ticket, SectionVoxelSnapshot snapshot) {
        private CompletedSnapshot {
            ticket = java.util.Objects.requireNonNull(ticket, "ticket");
            snapshot = java.util.Objects.requireNonNull(snapshot, "snapshot");
            if (!ticket.key().equals(snapshot.key())) {
                throw new IllegalArgumentException("completed snapshot key must match its work ticket");
            }
        }

        SectionKey key() {
            return ticket.key();
        }
    }

    record FailedSource(long version, int sourceFlags, long mutationGeneration) {
        FailedSource {
            boolean mutationSource = (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0;
            if (version < 0L || sourceFlags == 0 || mutationSource != (mutationGeneration > 0L)) {
                throw new IllegalArgumentException("failed immutable source generation is inconsistent");
            }
        }
    }

    record FailedSourceBatch(Map<SectionKey, FailedSource> failures) {
        FailedSourceBatch {
            failures = Map.copyOf(java.util.Objects.requireNonNull(failures, "failures"));
        }

        static FailedSourceBatch empty() {
            return new FailedSourceBatch(Map.of());
        }
    }

    record ResourceInvalidation(
            int discardedQueuedTasks,
            int discardedCompletedPayloads,
            int preservedMutationGenerations,
            int recoveryTickets
    ) {
        ResourceInvalidation {
            if (discardedQueuedTasks < 0 || discardedCompletedPayloads < 0
                    || preservedMutationGenerations < 0 || recoveryTickets < 0
                    || preservedMutationGenerations != recoveryTickets) {
                throw new IllegalArgumentException("resource invalidation counters are inconsistent");
            }
        }
    }

    @FunctionalInterface
    interface SourceExtractor {
        SectionVoxelSnapshot extract(BlockAndTintGetter region, SectionPos sectionPos);
    }

    private static final class SnapshotTask implements Runnable {
        private final AsyncRtSectionSnapshotPipeline owner;
        private final BlockAndTintGetter region;
        private final SectionWorkTicket ticket;

        private SnapshotTask(
                AsyncRtSectionSnapshotPipeline owner,
                BlockAndTintGetter region,
                SectionWorkTicket ticket
        ) {
            this.owner = java.util.Objects.requireNonNull(owner, "owner");
            this.region = java.util.Objects.requireNonNull(region, "region");
            this.ticket = java.util.Objects.requireNonNull(ticket, "ticket");
        }

        @Override
        public void run() {
            owner.extract(region, ticket);
        }
    }

    enum AdmissionOutcome {
        ACCEPTED(SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED, false),
        REJECTED_CAPACITY(SectionLifecycleFlightRecorder.OUTCOME_RETRY_REQUIRED, true),
        REJECTED_EXECUTOR(SectionLifecycleFlightRecorder.OUTCOME_FAILED, true),
        REJECTED_TARGET_CHANGE(SectionLifecycleFlightRecorder.OUTCOME_RETRY_REQUIRED, true),
        INVALID_SOURCE(SectionLifecycleFlightRecorder.OUTCOME_FAILED, true);

        private final int jfrOutcome;
        private final boolean retryRequired;

        AdmissionOutcome(int jfrOutcome, boolean retryRequired) {
            this.jfrOutcome = jfrOutcome;
            this.retryRequired = retryRequired;
        }

        int jfrOutcome() {
            return jfrOutcome;
        }

        boolean retryRequired() {
            return retryRequired;
        }
    }

    /** One source admission, with no per-submit collection allocation. */
    record SourceAdmission(
            SectionKey key,
            long version,
            long mutationGeneration,
            AdmissionOutcome outcome,
            int queueDepth
    ) {
        SourceAdmission(SectionKey key, long version, AdmissionOutcome outcome, int queueDepth) {
            this(key, version, 0L, outcome, queueDepth);
        }

        SourceAdmission {
            outcome = java.util.Objects.requireNonNull(outcome, "outcome");
            if (version < -1L || mutationGeneration < 0L || queueDepth < 0) {
                throw new IllegalArgumentException("source admission version and queue depth are invalid");
            }
            if (outcome == AdmissionOutcome.ACCEPTED && (key == null || version < 0L)) {
                throw new IllegalArgumentException("accepted source admission requires a key and version");
            }
        }

        boolean accepted() {
            return outcome == AdmissionOutcome.ACCEPTED;
        }

        boolean retryRequired() {
            return outcome.retryRequired();
        }
    }


    private static final class SnapshotWorkerFactory implements ThreadFactory {
        private final String prefix;
        private final AtomicLong sequence = new AtomicLong();

        private SnapshotWorkerFactory(String prefix) {
            this.prefix = java.util.Objects.requireNonNull(prefix, "prefix");
        }

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, prefix + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
