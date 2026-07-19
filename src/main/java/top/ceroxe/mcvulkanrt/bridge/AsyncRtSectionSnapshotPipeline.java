package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.SectionLifecycleFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.RtSectionGeometryParityRecorder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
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
    private static final int WORKERS = 2;
    /*
     * A queued job owns an immutable section source, not a small key. Two
     * workers need only a short prefetch runway; further source production must
     * remain with the producer until renderer backlog drains.
     */
    private static final int MAX_QUEUED_JOBS = WORKERS * 8;

    private final ChunkSectionExtractor extractor;
    private final ThreadPoolExecutor workers;
    private final ConcurrentHashMap<SectionKey, Long> latestVersion = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<SectionKey, Integer> latestSourceFlags = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<SectionKey, Long> latestMutationGeneration = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<SectionKey, CompletedSnapshot> completed = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<SectionKey, FailedSource> failed = new ConcurrentHashMap<>();
    private final AtomicLong versions = new AtomicLong();
    private final AtomicLong submitted = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong workerCompleted = new AtomicLong();
    private final AtomicLong superseded = new AtomicLong();
    private final AtomicLong cancelledOutsideTarget = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong sourceAdmissionNanos = new AtomicLong();
    private final AtomicLong workerNanos = new AtomicLong();
    private final Object targetPublicationLock = new Object();
    private PackedSectionMembership reconciledTarget = PackedSectionMembership.empty();

    AsyncRtSectionSnapshotPipeline(ChunkSectionExtractor extractor) {
        this.extractor = extractor;
        workers = new ThreadPoolExecutor(
                WORKERS,
                WORKERS,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(MAX_QUEUED_JOBS),
                new SnapshotWorkerFactory(),
                new ThreadPoolExecutor.AbortPolicy()
        );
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
                    key, -1L, mutationGeneration, AdmissionOutcome.INVALID_SOURCE, workers.getQueue().size()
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
                            workers.getQueue().size()
                    );
                }
                if (mutationSource) {
                    /*
                     * A stale queued source must not consume the capacity needed
                     * by the newer content generation for the same stable slot.
                     */
                    workers.getQueue().removeIf(runnable ->
                            runnable instanceof SnapshotTask task && task.key.equals(key));
                }
                if (workers.getQueue().remainingCapacity() == 0) {
                    rejected.incrementAndGet();
                    return new SourceAdmission(
                            key,
                            -1L,
                            mutationGeneration,
                            AdmissionOutcome.REJECTED_CAPACITY,
                            workers.getQueue().size()
                    );
                }
                long version = versions.incrementAndGet();
                /* A newer immutable source owns the stable key immediately. */
                completed.remove(key);
                failed.remove(key);
                latestVersion.put(key, version);
                latestSourceFlags.put(key, sourceFlags);
                if (mutationSource) {
                    latestMutationGeneration.put(key, mutationGeneration);
                } else {
                    latestMutationGeneration.remove(key);
                }
                try {
                    workers.execute(new SnapshotTask(region, key, version, sourceFlags, mutationGeneration));
                    submitted.incrementAndGet();
                    return new SourceAdmission(
                            key,
                            version,
                            mutationGeneration,
                            AdmissionOutcome.ACCEPTED,
                            workers.getQueue().size()
                    );
                } catch (RuntimeException rejectedExecution) {
                    latestVersion.remove(key, version);
                    latestSourceFlags.remove(key, sourceFlags);
                    latestMutationGeneration.remove(key, mutationGeneration);
                    rejected.incrementAndGet();
                    return new SourceAdmission(
                            key,
                            version,
                            mutationGeneration,
                            AdmissionOutcome.REJECTED_EXECUTOR,
                            workers.getQueue().size()
                    );
                }
            }
        } finally {
            sourceAdmissionNanos.addAndGet(System.nanoTime() - admissionStart);
        }
    }

    /** A current worker or completed source owns this key until it is drained or superseded. */
    boolean hasCurrentSource(SectionKey key) {
        return key != null && latestVersion.containsKey(key);
    }

    /** Whether the current worker generation proves ownership of this exact mutation fact. */
    boolean currentSourceCoversMutation(SectionKey key, long mutationGeneration) {
        if (key == null || mutationGeneration <= 0L) {
            return false;
        }
        return latestVersion.containsKey(key)
                && latestMutationGeneration.getOrDefault(key, 0L) >= mutationGeneration;
    }

    long currentMutationGeneration(SectionKey key) {
        return key == null ? 0L : latestMutationGeneration.getOrDefault(key, 0L);
    }

    int availableAdmissionSlots() {
        return workers.getQueue().remainingCapacity();
    }

    /**
     * Drops source objects belonging to a superseded RT generation.
     *
     * <p>Running jobs are invalidated through {@code latestVersion}; queued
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
            latestVersion.entrySet().removeIf(entry -> {
                if (retained.contains(entry.getKey())) {
                    return false;
                }
                if ((latestSourceFlags.getOrDefault(entry.getKey(), 0)
                        & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0) {
                    return false;
                }
                cancelledOutsideTarget.incrementAndGet();
                latestSourceFlags.remove(entry.getKey());
                latestMutationGeneration.remove(entry.getKey());
                return true;
            });
            workers.getQueue().removeIf(runnable ->
                    runnable instanceof SnapshotTask task
                            && !retained.contains(task.key)
                            && (task.sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) == 0);
            completed.entrySet().removeIf(entry ->
                    !retained.contains(entry.getKey())
                            && (entry.getValue().sourceFlags() & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) == 0);
            failed.entrySet().removeIf(entry ->
                    !retained.contains(entry.getKey())
                            && (entry.getValue().sourceFlags()
                            & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) == 0);
            reconciledTarget = retained;
            return true;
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
            if (candidate == null || latestVersion.getOrDefault(key, -1L) != candidate.version()) {
                continue;
            }
            if (completed.remove(key, candidate)) {
                latestVersion.remove(key, candidate.version());
                latestSourceFlags.remove(key, candidate.sourceFlags());
                latestMutationGeneration.remove(key, candidate.mutationGeneration());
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
            sourceFlags.put(snapshot.key(), snapshot.sourceFlags());
            mutationGenerations.put(snapshot.key(), snapshot.mutationGeneration());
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
            if ((candidate.sourceFlags() & requiredSourceFlags) == 0
                    || latestVersion.getOrDefault(key, -1L) != candidate.version()) {
                continue;
            }
            if (completed.remove(key, candidate)) {
                latestVersion.remove(key, candidate.version());
                latestSourceFlags.remove(key, candidate.sourceFlags());
                latestMutationGeneration.remove(key, candidate.mutationGeneration());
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
            sourceFlags.put(snapshot.key(), snapshot.sourceFlags());
            mutationGenerations.put(snapshot.key(), snapshot.mutationGeneration());
        }
        return new CompletedSnapshotBatch(result, sourceFlags, mutationGenerations);
    }

    /** Worker failures return their exact producer generation to the render-thread owner. */
    FailedSourceBatch drainFailuresForTarget(Set<SectionKey> target) {
        if (failed.isEmpty()) {
            return FailedSourceBatch.empty();
        }
        Set<SectionKey> retained = target == null ? Set.of() : target;
        LinkedHashMap<SectionKey, FailedSource> result = new LinkedHashMap<>();
        for (Map.Entry<SectionKey, FailedSource> entry : failed.entrySet()) {
            SectionKey key = entry.getKey();
            FailedSource failure = entry.getValue();
            long currentVersion = latestVersion.getOrDefault(key, -1L);
            if (currentVersion != failure.version()) {
                failed.remove(key, failure);
                continue;
            }
            boolean mutationSource = (failure.sourceFlags() & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0;
            if (!mutationSource && !retained.contains(key)) {
                continue;
            }
            if (failed.remove(key, failure)) {
                latestVersion.remove(key, failure.version());
                latestSourceFlags.remove(key);
                latestMutationGeneration.remove(key);
                result.put(key, failure);
            }
        }
        return result.isEmpty() ? FailedSourceBatch.empty() : new FailedSourceBatch(result);
    }

    void reset() {
        synchronized (targetPublicationLock) {
            workers.getQueue().clear();
            latestVersion.clear();
            latestSourceFlags.clear();
            latestMutationGeneration.clear();
            completed.clear();
            failed.clear();
            reconciledTarget = PackedSectionMembership.empty();
        }
        /* Keep versions monotonic so a worker from the old world cannot collide with a new admission. */
    }

    String exchangeTelemetry() {
        return "asyncFallbackSnapshot{queued=" + workers.getQueue().size()
                + ", completedPending=" + completed.size()
                + ", submitted=" + submitted.getAndSet(0L)
                + ", rejected=" + rejected.getAndSet(0L)
                + ", workerCompleted=" + workerCompleted.getAndSet(0L)
                + ", superseded=" + superseded.getAndSet(0L)
                + ", cancelledOutsideTarget=" + cancelledOutsideTarget.getAndSet(0L)
                + ", failures=" + failures.getAndSet(0L)
                + ", sourceAdmissionMicros=" + sourceAdmissionNanos.getAndSet(0L) / 1_000L
                + ", workerMicros=" + workerNanos.getAndSet(0L) / 1_000L + '}';
    }

    private void extract(
            BlockAndTintGetter region,
            SectionKey key,
            long version,
            int sourceFlags,
            long mutationGeneration
    ) {
        long start = System.nanoTime();
        try {
            SectionVoxelSnapshot snapshot = extractor.extractCompiledSection(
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
                    workers.getQueue().size(), snapshot.primitivePayloadBytes()
            );
            long currentVersion;
            synchronized (targetPublicationLock) {
                currentVersion = latestVersion.getOrDefault(key, -1L);
                if (currentVersion == version) {
                    completed.merge(
                            key,
                            new CompletedSnapshot(key, version, snapshot, sourceFlags, mutationGeneration),
                            (left, right) -> left.version() >= right.version() ? left : right
                    );
                }
            }
            if (currentVersion != version) {
                SectionLifecycleFlightRecorder.record(
                        SectionLifecycleFlightRecorder.STAGE_SOURCE_REJECTED,
                        SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                        SectionLifecycleFlightRecorder.OUTCOME_STALE,
                        snapshot, version,
                        mutationGeneration > 0L ? mutationGeneration : -1L,
                        currentVersion,
                        sourceFlags, workers.getQueue().size(), 0L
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
                if (latestVersion.getOrDefault(key, -1L) == version) {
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

    private record CompletedSnapshot(
            SectionKey key,
            long version,
            SectionVoxelSnapshot snapshot,
            int sourceFlags,
            long mutationGeneration
    ) {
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

    private final class SnapshotTask implements Runnable {
        private final BlockAndTintGetter region;
        private final SectionKey key;
        private final long version;
        private final int sourceFlags;
        private final long mutationGeneration;

        private SnapshotTask(
                BlockAndTintGetter region,
                SectionKey key,
                long version,
                int sourceFlags,
                long mutationGeneration
        ) {
            this.region = region;
            this.key = key;
            this.version = version;
            this.sourceFlags = sourceFlags;
            this.mutationGeneration = mutationGeneration;
        }

        @Override
        public void run() {
            extract(region, key, version, sourceFlags, mutationGeneration);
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
        private final AtomicLong sequence = new AtomicLong();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "MCVulkanRT-Snapshot-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
