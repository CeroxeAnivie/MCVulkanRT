package top.ceroxe.mcvulkanrt.bridge.section;

import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Priority section dispatcher adapted at the renderer boundary.
 *
 * <p>Initial compiles use the low-priority lane. Rebuilds and replacements use
 * the high-priority lane. Every worker permanently owns one Minecraft builder
 * pack, while completed immutable payloads cross to the render thread through
 * a separate queue. No RT API method is reachable from a worker.</p>
 */
public final class SectionTaskDispatcher implements AutoCloseable {
    private final Object signal = new Object();
    private final Queue<BuildTask> highPriorityTasks = new ConcurrentLinkedQueue<>();
    private final Queue<BuildTask> lowPriorityTasks = new ConcurrentLinkedQueue<>();
    private final Queue<CompletedUpdate> completedUpdates = new ConcurrentLinkedQueue<>();
    private final Queue<WorkerFailure> failures = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<Long, BuildTask> currentTasks = new ConcurrentHashMap<>();
    private final Set<Long> compiledSections = ConcurrentHashMap.newKeySet();

    private volatile boolean stopping = true;
    private volatile long worldEpoch;
    private Thread[] threads = new Thread[0];
    private Worker[] workers = new Worker[0];
    private int idleThreads;

    public void resetWorld(boolean active) {
        cancelQueuedAndRunningTasks();
        stopThreads();
        worldEpoch = Math.addExact(worldEpoch, 1L);
        completedUpdates.clear();
        failures.clear();
        compiledSections.clear();
        if (active) {
            createThreads(defaultWorkerCount());
        }
    }

    public void schedule(
            List<SectionUpdateRenderState> updates,
            SectionCompiler compiler,
            CameraRenderState camera,
            ViewArea viewArea
    ) {
        if (stopping || updates.isEmpty()) {
            return;
        }
        Vec3 cameraPosition = camera.pos;
        long epoch = worldEpoch;
        for (SectionUpdateRenderState update : updates) {
            long sectionNode = update.sectionNode();
            SectionRenderDispatcher.RenderSection renderSection =
                    viewArea.getRenderSectionAt(SectionPos.of(sectionNode).origin());
            if (renderSection == null) {
                continue;
            }
            BuildTask task = new BuildTask(
                    epoch,
                    sectionNode,
                    renderSection,
                    update.region(),
                    compiler,
                    cameraPosition
            );
            BuildTask previous = currentTasks.put(sectionNode, task);
            boolean highPriority = compiledSections.contains(sectionNode) || previous != null;
            if (previous != null) {
                previous.cancel();
            }
            (highPriority ? highPriorityTasks : lowPriorityTasks).offer(task);
        }
        synchronized (signal) {
            signal.notifyAll();
        }
    }

    public void invalidate(long sectionNode) {
        BuildTask task = currentTasks.remove(sectionNode);
        if (task != null) {
            task.cancel();
        }
        if (compiledSections.remove(sectionNode)) {
            completedUpdates.offer(new RemovedSection(worldEpoch, sectionNode));
        }
    }

    public List<CompletedUpdate> drainCompletedUpdates() {
        throwCurrentFailure();
        ArrayList<CompletedUpdate> accepted = new ArrayList<>();
        CompletedUpdate update;
        while ((update = completedUpdates.poll()) != null) {
            if (update.epoch() != worldEpoch) {
                continue;
            }
            if (update instanceof BuiltSection built) {
                if (built.task().cancelled.get()
                        || !currentTasks.remove(built.sectionNode(), built.task())) {
                    continue;
                }
                compiledSections.add(built.sectionNode());
            }
            accepted.add(update);
        }
        throwCurrentFailure();
        return accepted;
    }

    public int queuedTaskCount() {
        return highPriorityTasks.size() + lowPriorityTasks.size();
    }

    public int idleThreadCount() {
        synchronized (signal) {
            return idleThreads;
        }
    }

    @Override
    public void close() {
        resetWorld(false);
    }

    private void createThreads(int count) {
        if (!stopping) {
            stopThreads();
        }
        Worker[] createdWorkers = new Worker[count];
        Thread[] createdThreads = new Thread[count];
        try {
            for (int i = 0; i < count; i++) {
                Worker worker = new Worker(new SectionBufferBuilderPack());
                Thread thread = new Thread(worker, "MCVulkanRT-Section-Builder-" + i);
                thread.setPriority(Thread.NORM_PRIORITY);
                createdWorkers[i] = worker;
                createdThreads[i] = thread;
            }
        } catch (Throwable allocationFailure) {
            for (Worker worker : createdWorkers) {
                if (worker != null) {
                    worker.close();
                }
            }
            throw allocationFailure;
        }
        workers = createdWorkers;
        threads = createdThreads;
        stopping = false;
        for (Thread thread : threads) {
            thread.start();
        }
    }

    private void stopThreads() {
        if (stopping) {
            return;
        }
        stopping = true;
        synchronized (signal) {
            signal.notifyAll();
        }
        boolean interrupted = false;
        for (Thread thread : threads) {
            while (thread.isAlive()) {
                try {
                    thread.join();
                } catch (InterruptedException interruption) {
                    interrupted = true;
                }
            }
        }
        for (Worker worker : workers) {
            worker.close();
        }
        threads = new Thread[0];
        workers = new Worker[0];
        synchronized (signal) {
            idleThreads = 0;
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while stopping section workers");
        }
    }

    private void cancelQueuedAndRunningTasks() {
        BuildTask task;
        while ((task = highPriorityTasks.poll()) != null) {
            task.cancel();
        }
        while ((task = lowPriorityTasks.poll()) != null) {
            task.cancel();
        }
        currentTasks.values().forEach(BuildTask::cancel);
        currentTasks.clear();
    }

    private BuildTask pollTask() {
        BuildTask task = highPriorityTasks.poll();
        return task != null ? task : lowPriorityTasks.poll();
    }

    private void runWorker(SectionBufferBuilderPack builders) {
        while (!stopping) {
            BuildTask task = pollTask();
            if (task == null) {
                synchronized (signal) {
                    while (!stopping && highPriorityTasks.isEmpty() && lowPriorityTasks.isEmpty()) {
                        idleThreads++;
                        try {
                            signal.wait();
                        } catch (InterruptedException interruption) {
                            Thread.currentThread().interrupt();
                            failures.offer(new WorkerFailure(worldEpoch, interruption));
                            return;
                        } finally {
                            idleThreads--;
                        }
                    }
                }
                continue;
            }
            execute(task, builders);
        }
    }

    private void execute(BuildTask task, SectionBufferBuilderPack builders) {
        if (task.cancelled.get() || task.epoch != worldEpoch) {
            return;
        }
        SectionCompiler.Results results = null;
        try {
            SectionPos sectionPos = SectionPos.of(task.sectionNode);
            VertexSorting sorting = VertexSorting.byDistance(
                    (float) (task.cameraPosition.x - sectionPos.minBlockX()),
                    (float) (task.cameraPosition.y - sectionPos.minBlockY()),
                    (float) (task.cameraPosition.z - sectionPos.minBlockZ())
            );
            results = task.compiler.compile(sectionPos, task.region, sorting, builders);
            SectionMeshPayload payload = SectionMeshPayload.decode(results);
            SectionMesh sectionMesh = new BridgeSectionMesh(results.visibilitySet, results.blockEntities);
            if (!task.cancelled.get()
                    && task.epoch == worldEpoch
                    && currentTasks.get(task.sectionNode) == task) {
                completedUpdates.offer(new BuiltSection(
                        task.epoch, task.sectionNode, task, task.renderSection, sectionMesh, payload
                ));
            }
        } catch (Throwable failure) {
            task.cancel();
            currentTasks.remove(task.sectionNode, task);
            failures.offer(new WorkerFailure(task.epoch, failure));
        } finally {
            if (results != null) {
                try {
                    results.release();
                } finally {
                    builders.clearAll();
                }
            } else {
                builders.discardAll();
            }
        }
    }

    private void throwCurrentFailure() {
        WorkerFailure failure;
        while ((failure = failures.poll()) != null) {
            if (failure.epoch == worldEpoch) {
                throw new IllegalStateException("Minecraft section compilation failed", failure.cause);
            }
        }
    }

    private static int defaultWorkerCount() {
        return Math.max((Runtime.getRuntime().availableProcessors() - 1) / 2, 1);
    }

    public sealed interface CompletedUpdate permits BuiltSection, RemovedSection {
        long epoch();

        long sectionNode();
    }

    public record BuiltSection(
            long epoch,
            long sectionNode,
            BuildTask task,
            SectionRenderDispatcher.RenderSection renderSection,
            SectionMesh sectionMesh,
            SectionMeshPayload payload
    ) implements CompletedUpdate {
        public BuiltSection {
            Objects.requireNonNull(task, "task");
            Objects.requireNonNull(renderSection, "renderSection");
            Objects.requireNonNull(sectionMesh, "sectionMesh");
            Objects.requireNonNull(payload, "payload");
        }
    }

    public record RemovedSection(long epoch, long sectionNode) implements CompletedUpdate {
    }

    private static final class BuildTask {
        private final long epoch;
        private final long sectionNode;
        private final SectionRenderDispatcher.RenderSection renderSection;
        private final RenderSectionRegion region;
        private final SectionCompiler compiler;
        private final Vec3 cameraPosition;
        private final AtomicBoolean cancelled = new AtomicBoolean();

        private BuildTask(
                long epoch,
                long sectionNode,
                SectionRenderDispatcher.RenderSection renderSection,
                RenderSectionRegion region,
                SectionCompiler compiler,
                Vec3 cameraPosition
        ) {
            this.epoch = epoch;
            this.sectionNode = sectionNode;
            this.renderSection = Objects.requireNonNull(renderSection, "renderSection");
            this.region = Objects.requireNonNull(region, "region");
            this.compiler = Objects.requireNonNull(compiler, "compiler");
            this.cameraPosition = Objects.requireNonNull(cameraPosition, "cameraPosition");
        }

        private void cancel() {
            cancelled.set(true);
        }
    }

    private record WorkerFailure(long epoch, Throwable cause) {
    }

    private final class Worker implements Runnable, AutoCloseable {
        private final SectionBufferBuilderPack builders;
        private boolean closed;

        private Worker(SectionBufferBuilderPack builders) {
            this.builders = builders;
        }

        @Override
        public void run() {
            try {
                runWorker(builders);
            } catch (Throwable failure) {
                failures.offer(new WorkerFailure(worldEpoch, failure));
            }
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                builders.close();
            }
        }
    }
}
