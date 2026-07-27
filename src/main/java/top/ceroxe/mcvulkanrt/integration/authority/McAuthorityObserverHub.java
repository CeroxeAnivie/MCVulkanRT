package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.snapshot.MinecraftSnapshotSource;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactory;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactorySnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;

/** Owns the bounded G2 transport and its audit consumer. */
public final class McAuthorityObserverHub {
    static final int MAX_DRAIN_PER_TICK = 1 << 12;
    private static final int MAX_SHUTDOWN_DRAIN_PASSES = 64;

    private final McAuthorityEventQueue queue;
    private final McAuthorityObserverAudit audit;
    private final RtAuthorityRegistry registry;
    private final RtSnapshotFactory snapshotFactory;
    private final RtAssetCompilationPipeline assetPipeline;
    private final McAuthorityEventConsumer consumer = this::accept;

    public McAuthorityObserverHub(RtSceneApplyGateway sceneGateway) {
        this(
                McAuthorityEventQueue.DEFAULT_CAPACITY,
                new RtAuthorityRegistry(new MinecraftAuthorityWorldView()),
                true,
                sceneGateway
        );
    }

    public McAuthorityObserverHub(int capacity) {
        this(capacity, null, false, null);
    }

    McAuthorityObserverHub(int capacity, RtAuthorityRegistry registry) {
        this(capacity, registry, false, null);
    }

    private McAuthorityObserverHub(
            int capacity,
            RtAuthorityRegistry registry,
            boolean installProductionSnapshots,
            RtSceneApplyGateway sceneGateway
    ) {
        this.queue = new McAuthorityEventQueue(capacity);
        this.audit = new McAuthorityObserverAudit();
        this.registry = registry;
        if (installProductionSnapshots) {
            snapshotFactory = new RtSnapshotFactory(registry, new MinecraftSnapshotSource());
            assetPipeline = new RtAssetCompilationPipeline(
                    registry, snapshotFactory, java.util.Objects.requireNonNull(sceneGateway, "sceneGateway")
            );
        } else {
            snapshotFactory = null;
            assetPipeline = null;
        }
    }

    public boolean observe(
            McAuthorityEventType type,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1,
            long payload2,
            long payload3,
            long payload4,
            long payload5
    ) {
        return queue.offer(
                type, flags, subject, secondary,
                payload0, payload1, payload2, payload3, payload4, payload5
        );
    }

    public int drain(int limit) {
        if (!audit.enterDrain(Thread.currentThread().threadId())) return 0;
        long depthBefore = queue.depth();
        long started = System.nanoTime();
        int drained = 0;
        try {
            drained = queue.drainTo(consumer, limit);
            return drained;
        } finally {
            audit.recordDrain(depthBefore, drained, System.nanoTime() - started);
        }
    }

    int drainAvailableBounded() {
        // Keep one client tick below the measured G2 latency budget. The much larger queue is
        // an overflow absorption reserve, not permission to consume an entire frame at once.
        int drained = drain(Math.min(queue.capacity(), MAX_DRAIN_PER_TICK));
        if (registry != null) {
            registry.reconcilePending(
                    RtAuthorityRegistry.MAX_RECONCILIATION_WORK_PER_TICK,
                    RtAuthorityRegistry.MAX_RECONCILIATION_NANOS_PER_TICK
            );
            registry.processPendingContentEvents(
                    RtAuthorityRegistry.MAX_CONTENT_WORK_PER_TICK,
                    RtAuthorityRegistry.MAX_CONTENT_NANOS_PER_TICK
            );
            registry.confirmPendingRetirements(
                    RtAuthorityRegistry.MAX_RETIREMENT_MAINTENANCE_PER_TICK
            );
            registry.reclaimAcknowledgedRetirements(
                    RtAuthorityRegistry.MAX_RETIREMENT_MAINTENANCE_PER_TICK
            );
            if (assetPipeline != null) assetPipeline.tick();
        }
        return drained;
    }

    public void markExternalFailure() {
        markExternalFailures(1L);
    }

    public void markExternalFailures(long count) {
        audit.markExternalFailures(count);
    }

    public McAuthorityObserverSnapshot snapshot() {
        return audit.snapshot(queue);
    }

    long queueDepth() {
        return queue.depth();
    }

    long observedTypeMask() {
        return audit.observedTypeMask();
    }

    boolean gateFailed() {
        return audit.gateFailed(queue);
    }

    RtAuthorityRegistry registry() {
        return registry;
    }

    RtAuthorityRegistrySnapshot registrySnapshot() {
        return registry == null ? null : registry.snapshot();
    }

    RtContentTrackerSnapshot contentSnapshot() {
        return registry == null ? null : registry.contentSnapshot();
    }

    RtSnapshotFactory snapshotFactory() {
        return snapshotFactory;
    }

    RtSnapshotFactorySnapshot snapshotFactorySnapshot() {
        return snapshotFactory == null ? null : snapshotFactory.snapshot();
    }

    RtAssetCompilationPipelineSnapshot assetPipelineSnapshot() {
        return assetPipeline == null ? null : assetPipeline.snapshot();
    }

    long acceptedSceneRevision() {
        return assetPipeline == null ? -1L : assetPipeline.acceptedSceneRevision();
    }

    long acceptedSceneResetCount() {
        return assetPipeline == null ? 0L : assetPipeline.acceptedSceneResetCount();
    }

    boolean frameSemanticBlocked() {
        return assetPipeline == null || assetPipeline.frameSemanticBlocked();
    }

    boolean frameGateFailed() {
        return gateFailed() || assetPipeline == null || assetPipeline.frameGateFailed();
    }

    void drainAndResetForShutdown() {
        int passes = 0;
        while (queue.depth() != 0L && passes < MAX_SHUTDOWN_DRAIN_PASSES) {
            int drained = drain(queue.capacity());
            if (drained == 0) break;
            passes++;
        }
        if (queue.depth() != 0L) markExternalFailure();
        if (assetPipeline != null) assetPipeline.close();
        if (snapshotFactory != null) snapshotFactory.close();
        if (registry != null) registry.shutdown();
    }

    private void accept(
            long sequence,
            long monotonicNanos,
            long producerThreadId,
            int eventType,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1,
            long payload2,
            long payload3,
            long payload4,
            long payload5
    ) {
        audit.accept(
                sequence, monotonicNanos, producerThreadId, eventType, flags, subject, secondary,
                payload0, payload1, payload2, payload3, payload4, payload5
        );
        if (registry != null) {
            registry.accept(
                    sequence, monotonicNanos, producerThreadId, eventType, flags, subject, secondary,
                    payload0, payload1, payload2, payload3, payload4, payload5
            );
        }
    }
}
