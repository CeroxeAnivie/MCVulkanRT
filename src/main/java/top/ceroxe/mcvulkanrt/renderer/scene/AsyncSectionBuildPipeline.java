package top.ceroxe.mcvulkanrt.renderer.scene;

import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Builds section CPU payloads away from the render frame.
 *
 * <p>The renderer thread owns cache mutation and Vulkan submission order. This
 * worker only transforms immutable {@link SectionVoxelSnapshot} instances into
 * immutable encoded/geometry/mesh payloads, then hands the result back for the
 * renderer thread to validate against the latest section generation. Keeping
 * that ownership split prevents old chunk work from resurrecting after unloads
 * or newer packets.</p>
 */
public final class AsyncSectionBuildPipeline implements AutoCloseable {
    private static final int CLOSE_JOIN_MILLIS = 100;

    private final BlockingQueue<Task> queuedTasks = new LinkedBlockingQueue<>();
    private final ConcurrentHashMap<SectionKey, Task> latestTasks = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<CompletedSectionBuild> completedBuilds = new ConcurrentLinkedQueue<>();
    private final List<Thread> workers;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong submittedSections = new AtomicLong();
    private final AtomicLong supersededSections = new AtomicLong();
    private final AtomicLong cancelledSections = new AtomicLong();
    private final AtomicLong startedSections = new AtomicLong();
    private final AtomicLong completedSections = new AtomicLong();
    private final AtomicLong fastEmptySections = new AtomicLong();
    private final AtomicLong discardedSections = new AtomicLong();
    private final AtomicLong failedSections = new AtomicLong();
    private final AtomicReference<String> lastFailure = new AtomicReference<>("none");

    public AsyncSectionBuildPipeline(int workerCount) {
        if (workerCount <= 0) {
            throw new IllegalArgumentException("workerCount must be positive");
        }
        this.workers = new ArrayList<>(workerCount);
        for (int index = 0; index < workerCount; index++) {
            Thread worker = new Thread(this::runWorker, "MCVulkanRT-SectionBuild-" + (index + 1));
            worker.setDaemon(true);
            worker.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
            workers.add(worker);
            worker.start();
        }
    }

    public void submit(SectionVoxelSnapshot snapshot, long generation) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (generation <= 0L) {
            throw new IllegalArgumentException("generation must be positive");
        }
        if (closed.get()) {
            throw new IllegalStateException("section build pipeline is closed");
        }

        Task task = new Task(snapshot, generation);
        Task previous = latestTasks.put(snapshot.key(), task);
        submittedSections.incrementAndGet();
        if (previous != null) {
            supersededSections.incrementAndGet();
        }
        queuedTasks.offer(task);
    }

    public void cancel(SectionKey key) {
        Objects.requireNonNull(key, "key");
        if (latestTasks.remove(key) != null) {
            cancelledSections.incrementAndGet();
        }
    }

    public void cancelAll() {
        int pending = latestTasks.size();
        if (pending > 0) {
            cancelledSections.addAndGet(pending);
        }
        latestTasks.clear();
        queuedTasks.clear();
        completedBuilds.clear();
    }

    public List<CompletedSectionBuild> drainCompleted(int maxResults) {
        if (maxResults <= 0) {
            throw new IllegalArgumentException("maxResults must be positive");
        }
        List<CompletedSectionBuild> results = new ArrayList<>(Math.min(maxResults, completedBuilds.size()));
        while (results.size() < maxResults) {
            CompletedSectionBuild result = completedBuilds.poll();
            if (result == null) {
                break;
            }
            results.add(result);
        }
        return results;
    }

    public boolean hasPendingWork() {
        return !latestTasks.isEmpty() || !queuedTasks.isEmpty() || !completedBuilds.isEmpty();
    }

    public int pendingSectionBuilds() {
        return latestTasks.size();
    }

    public int completedSectionBuildsWaiting() {
        return completedBuilds.size();
    }

    public boolean acceptsMoreWork(int maxInFlightTasks, int maxCompletedResultsWaiting) {
        return availableSubmissionSlots(maxInFlightTasks, maxCompletedResultsWaiting) > 0;
    }

    public int availableSubmissionSlots(int maxInFlightTasks, int maxCompletedResultsWaiting) {
        return availableSubmissionSlotsAfterDrainingCompleted(maxInFlightTasks, maxCompletedResultsWaiting, 0);
    }

    public int availableSubmissionSlotsAfterDrainingCompleted(
            int maxInFlightTasks,
            int maxCompletedResultsWaiting,
            int completedResultsToDrain
    ) {
        if (maxInFlightTasks <= 0) {
            throw new IllegalArgumentException("maxInFlightTasks must be positive");
        }
        if (maxCompletedResultsWaiting <= 0) {
            throw new IllegalArgumentException("maxCompletedResultsWaiting must be positive");
        }
        if (completedResultsToDrain < 0) {
            throw new IllegalArgumentException("completedResultsToDrain must not be negative");
        }
        int completedWaitingAfterDrain = Math.max(0, completedBuilds.size() - completedResultsToDrain);
        if (completedWaitingAfterDrain >= maxCompletedResultsWaiting) {
            return 0;
        }
        return Math.max(0, maxInFlightTasks - inFlightTaskCount());
    }

    public String summary(String name) {
        return name
                + "{workers=" + workers.size()
                + ", queuedTasks=" + queuedTasks.size()
                + ", latestTasks=" + latestTasks.size()
                + ", inFlightTasks=" + inFlightTaskCount()
                + ", completedWaiting=" + completedBuilds.size()
                + ", submittedSections=" + submittedSections.get()
                + ", supersededSections=" + supersededSections.get()
                + ", cancelledSections=" + cancelledSections.get()
                + ", startedSections=" + startedSections.get()
                + ", completedSections=" + completedSections.get()
                + ", fastEmptySections=" + fastEmptySections.get()
                + ", discardedSections=" + discardedSections.get()
                + ", failedSections=" + failedSections.get()
                + ", lastFailure=" + lastFailure.get()
                + "}";
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        latestTasks.clear();
        queuedTasks.clear();
        completedBuilds.clear();
        for (Thread worker : workers) {
            worker.interrupt();
        }
        for (Thread worker : workers) {
            try {
                worker.join(CLOSE_JOIN_MILLIS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void runWorker() {
        SectionMesher mesher = new SectionMesher();
        SectionMeshBuilder meshBuilder = new SectionMeshBuilder();
        while (!closed.get()) {
            Task task;
            try {
                task = queuedTasks.take();
            } catch (InterruptedException ex) {
                if (closed.get()) {
                    return;
                }
                Thread.currentThread().interrupt();
                return;
            }

            if (latestTasks.get(task.snapshot().key()) != task) {
                discardedSections.incrementAndGet();
                continue;
            }

            startedSections.incrementAndGet();
            try {
                CompletedSectionPayload payload = buildPayload(task.snapshot(), mesher, meshBuilder);
                if (latestTasks.remove(task.snapshot().key(), task)) {
                    completedBuilds.offer(new CompletedSectionBuild(
                            task.snapshot(),
                            task.generation(),
                            payload.encoded(),
                            payload.geometry(),
                            payload.mesh()
                    ));
                    completedSections.incrementAndGet();
                } else {
                    discardedSections.incrementAndGet();
                }
            } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
                failedSections.incrementAndGet();
                lastFailure.set(ex.getClass().getSimpleName() + ": " + ex.getMessage());
                latestTasks.remove(task.snapshot().key(), task);
                MCVulkanRT.LOGGER.warn(
                        "section build worker discarded failed section {}, generation={}",
                        task.snapshot().key(),
                        task.generation(),
                        ex
                );
            }
        }
    }

    private int inFlightTaskCount() {
        return Math.max(latestTasks.size(), queuedTasks.size());
    }

    private CompletedSectionPayload buildPayload(
            SectionVoxelSnapshot snapshot,
            SectionMesher mesher,
            SectionMeshBuilder meshBuilder
    ) {
        if (snapshot.hasOnlyAir() && !snapshot.hasFluid()) {
            fastEmptySections.incrementAndGet();
            SectionEncodedSnapshot encoded = new SectionEncodedSnapshot(
                    snapshot.key(),
                    new int[]{0},
                    new byte[]{0},
                    new int[]{0},
                    new int[]{SectionVoxelSnapshot.BLOCKS_PER_SECTION},
                    true,
                    false
            );
            SectionGeometrySnapshot geometry = new SectionGeometrySnapshot(
                    snapshot.key(),
                    List.of(),
                    encoded.paletteSize(),
                    encoded.runCount()
            );
            SectionTriangleMesh mesh = new SectionTriangleMesh(
                    snapshot.key(),
                    new short[0],
                    new int[0],
                    new int[0],
                    new byte[0],
                    new byte[0]
            );
            return new CompletedSectionPayload(encoded, geometry, mesh);
        }

        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(snapshot);
        SectionGeometrySnapshot geometry = mesher.build(snapshot, encoded.paletteSize(), encoded.runCount());
        SectionTriangleMesh mesh = meshBuilder.build(geometry);
        return new CompletedSectionPayload(encoded, geometry, mesh);
    }

    private record Task(SectionVoxelSnapshot snapshot, long generation) {
        private Task {
            snapshot = Objects.requireNonNull(snapshot, "snapshot");
        }
    }

    private record CompletedSectionPayload(
            SectionEncodedSnapshot encoded,
            SectionGeometrySnapshot geometry,
            SectionTriangleMesh mesh
    ) {
        private CompletedSectionPayload {
            encoded = Objects.requireNonNull(encoded, "encoded");
            geometry = Objects.requireNonNull(geometry, "geometry");
            mesh = Objects.requireNonNull(mesh, "mesh");
            if (!encoded.key().equals(geometry.key()) || !encoded.key().equals(mesh.key())) {
                throw new IllegalArgumentException("completed section payload keys must match");
            }
        }
    }

    public record CompletedSectionBuild(
            SectionVoxelSnapshot snapshot,
            long generation,
            SectionEncodedSnapshot encoded,
            SectionGeometrySnapshot geometry,
            SectionTriangleMesh mesh
    ) {
        public CompletedSectionBuild {
            snapshot = Objects.requireNonNull(snapshot, "snapshot");
            encoded = Objects.requireNonNull(encoded, "encoded");
            geometry = Objects.requireNonNull(geometry, "geometry");
            mesh = Objects.requireNonNull(mesh, "mesh");
            if (generation <= 0L) {
                throw new IllegalArgumentException("generation must be positive");
            }
            if (!snapshot.key().equals(encoded.key())
                    || !snapshot.key().equals(geometry.key())
                    || !snapshot.key().equals(mesh.key())) {
                throw new IllegalArgumentException("completed section build keys must match");
            }
        }

        public SectionKey key() {
            return snapshot.key();
        }
    }
}
