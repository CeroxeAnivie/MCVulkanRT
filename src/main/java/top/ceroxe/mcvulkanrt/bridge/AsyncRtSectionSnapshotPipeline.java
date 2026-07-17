package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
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
 * <p>{@code LevelExtractor} already creates the same immutable 3x3x3
 * {@link RenderSectionRegion} that vanilla's {@code CompileTask} consumes.
 * This lane receives that existing source and performs only voxel/material/tint
 * extraction on bounded workers. Recreating a second region from a
 * {@code ClientLevel} would duplicate SectionCopy allocations on Minecraft's
 * render thread, which is neither a safe fallback nor a useful correctness
 * boundary.</p>
 */
final class AsyncRtSectionSnapshotPipeline {
    private static final int WORKERS = 2;
    /*
     * A queued job owns a 3x3x3 RenderSectionRegion, not a small key. Keeping
     * hundreds of jobs therefore retains thousands of copied paletted
     * sections. Two workers need only a short prefetch runway; further source
     * production must remain with Minecraft until renderer backlog drains.
     */
    private static final int MAX_QUEUED_JOBS = WORKERS * 8;

    private final ChunkSectionExtractor extractor;
    private final ThreadPoolExecutor workers;
    private final ConcurrentHashMap<SectionKey, Long> latestVersion = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<SectionKey, CompletedSnapshot> completed = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<SectionKey, Long> failed = new ConcurrentHashMap<>();
    private final AtomicLong versions = new AtomicLong();
    private final AtomicLong submitted = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong workerCompleted = new AtomicLong();
    private final AtomicLong superseded = new AtomicLong();
    private final AtomicLong cancelledOutsideTarget = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong sourceAdmissionNanos = new AtomicLong();
    private final AtomicLong workerNanos = new AtomicLong();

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
     * Transfers one immutable LevelExtractor source into the renderer-owned
     * worker queue. The caller has already paid vanilla's mandatory source-copy
     * cost; this method must remain O(1) and must not inspect ClientLevel.
     */
    SourceAdmission submitExistingRegion(SectionKey key, RenderSectionRegion region) {
        return submitExistingRegion(
                key,
                region,
                SceneUpdateBatch.sourceFlagsForChunkStreaming()
        );
    }

    SourceAdmission submitExistingRegion(SectionKey key, RenderSectionRegion region, int sourceFlags) {
        if (key == null || region == null) {
            return new SourceAdmission(key, -1L, AdmissionOutcome.INVALID_SOURCE, workers.getQueue().size());
        }
        if (sourceFlags == 0) {
            throw new IllegalArgumentException("immutable section source flags must not be empty");
        }
        long admissionStart = System.nanoTime();
        try {
            if (workers.getQueue().remainingCapacity() == 0) {
                rejected.incrementAndGet();
                return new SourceAdmission(
                        key,
                        -1L,
                        AdmissionOutcome.REJECTED_CAPACITY,
                        workers.getQueue().size()
                );
            }
            long version = versions.incrementAndGet();
            latestVersion.put(key, version);
            try {
                workers.execute(new SnapshotTask(region, key, version, sourceFlags));
                submitted.incrementAndGet();
                return new SourceAdmission(
                        key,
                        version,
                        AdmissionOutcome.ACCEPTED,
                        workers.getQueue().size()
                );
            } catch (RuntimeException rejectedExecution) {
                latestVersion.remove(key, version);
                rejected.incrementAndGet();
                return new SourceAdmission(
                        key,
                        version,
                        AdmissionOutcome.REJECTED_EXECUTOR,
                        workers.getQueue().size()
                );
            }
        } finally {
            sourceAdmissionNanos.addAndGet(System.nanoTime() - admissionStart);
        }
    }

    /** A current worker or completed source owns this key until it is drained or superseded. */
    boolean hasCurrentSource(SectionKey key) {
        return key != null && latestVersion.containsKey(key);
    }

    int availableAdmissionSlots() {
        return workers.getQueue().remainingCapacity();
    }

    /**
     * Drops source objects belonging to a superseded RT generation.
     *
     * <p>Running jobs are invalidated through {@code latestVersion}; queued
     * jobs are removed eagerly so their 27-section region becomes collectable
     * immediately. Completed dense snapshots are also generation-scoped and
     * must not survive solely because a later target never asks for them.</p>
     */
    void reconcileTarget(Set<SectionKey> target) {
        Set<SectionKey> retained = target == null ? Set.of() : Set.copyOf(target);
        workers.getQueue().removeIf(runnable -> {
            if (!(runnable instanceof SnapshotTask task) || retained.contains(task.key)) {
                return false;
            }
            latestVersion.remove(task.key, task.version);
            cancelledOutsideTarget.incrementAndGet();
            return true;
        });
        completed.keySet().removeIf(key -> !retained.contains(key));
        failed.keySet().removeIf(key -> !retained.contains(key));
        latestVersion.entrySet().removeIf(entry -> {
            if (retained.contains(entry.getKey())) {
                return false;
            }
            cancelledOutsideTarget.incrementAndGet();
            return true;
        });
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
        for (CompletedSnapshot snapshot : drained) {
            result.put(snapshot.key(), snapshot.snapshot());
            sourceFlags.put(snapshot.key(), snapshot.sourceFlags());
        }
        return new CompletedSnapshotBatch(result, sourceFlags);
    }

    /** Worker failures retain their key until the render thread performs the safe fallback. */
    Set<SectionKey> drainFailuresForTarget(Set<SectionKey> target) {
        if (target == null || target.isEmpty() || failed.isEmpty()) {
            return Set.of();
        }
        java.util.LinkedHashSet<SectionKey> result = new java.util.LinkedHashSet<>();
        for (SectionKey key : target) {
            Long version = failed.get(key);
            if (version != null && latestVersion.getOrDefault(key, -1L) == version && failed.remove(key, version)) {
                latestVersion.remove(key, version);
                result.add(key);
            }
        }
        return Set.copyOf(result);
    }

    void reset() {
        workers.getQueue().clear();
        latestVersion.clear();
        completed.clear();
        failed.clear();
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

    private void extract(RenderSectionRegion region, SectionKey key, long version, int sourceFlags) {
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
                    snapshot, version, -1L, -1L, sourceFlags,
                    workers.getQueue().size(), snapshot.primitivePayloadBytes()
            );
            if (latestVersion.getOrDefault(key, -1L) != version) {
                SectionLifecycleFlightRecorder.record(
                        SectionLifecycleFlightRecorder.STAGE_SOURCE_REJECTED,
                        SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                        SectionLifecycleFlightRecorder.OUTCOME_STALE,
                        snapshot, version, -1L, latestVersion.getOrDefault(key, -1L),
                        sourceFlags, workers.getQueue().size(), 0L
                );
                superseded.incrementAndGet();
                return;
            }
            completed.merge(
                    key,
                    new CompletedSnapshot(key, version, snapshot, sourceFlags),
                    (left, right) -> left.version() >= right.version() ? left : right
            );
            workerCompleted.incrementAndGet();
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_SOURCE_PUBLISHED,
                    SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    snapshot, version, -1L, -1L, sourceFlags, completed.size(), 0L
            );
        } catch (RuntimeException | LinkageError failure) {
            failures.incrementAndGet();
            if (latestVersion.getOrDefault(key, -1L) == version) {
                failed.put(key, version);
            }
        } finally {
            workerNanos.addAndGet(System.nanoTime() - start);
        }
    }

    record CompletedSnapshotBatch(
            Map<SectionKey, SectionVoxelSnapshot> snapshots,
            Map<SectionKey, Integer> sourceFlags
    ) {
        CompletedSnapshotBatch {
            snapshots = Map.copyOf(snapshots);
            sourceFlags = Map.copyOf(sourceFlags);
            if (!snapshots.keySet().equals(sourceFlags.keySet())) {
                throw new IllegalArgumentException("snapshot and source-flag keys must match");
            }
        }

        static CompletedSnapshotBatch empty() {
            return new CompletedSnapshotBatch(Map.of(), Map.of());
        }
    }

    private record CompletedSnapshot(
            SectionKey key,
            long version,
            SectionVoxelSnapshot snapshot,
            int sourceFlags
    ) {
    }

    private final class SnapshotTask implements Runnable {
        private final RenderSectionRegion region;
        private final SectionKey key;
        private final long version;
        private final int sourceFlags;

        private SnapshotTask(RenderSectionRegion region, SectionKey key, long version, int sourceFlags) {
            this.region = region;
            this.key = key;
            this.version = version;
            this.sourceFlags = sourceFlags;
        }

        @Override
        public void run() {
            extract(region, key, version, sourceFlags);
        }
    }

    enum AdmissionOutcome {
        ACCEPTED(SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED, false),
        REJECTED_CAPACITY(SectionLifecycleFlightRecorder.OUTCOME_RETRY_REQUIRED, true),
        REJECTED_EXECUTOR(SectionLifecycleFlightRecorder.OUTCOME_FAILED, true),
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
    record SourceAdmission(SectionKey key, long version, AdmissionOutcome outcome, int queueDepth) {
        SourceAdmission {
            outcome = java.util.Objects.requireNonNull(outcome, "outcome");
            if (version < -1L || queueDepth < 0) {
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
