package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactory;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactorySnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotReporter;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneReporter;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Process-wide primitive facade used by Fabric callbacks and narrow Mixins.
 *
 * <p>Mixin classes never receive the hub and therefore cannot retain Minecraft objects. If an
 * event arrives before Fabric initialization, it is counted and makes the gate fail after the
 * hub is installed instead of crashing the client or silently pretending that the event existed.</p>
 */
public final class McAuthorityObservers {
    public static final long UNUSED = Long.MIN_VALUE;

    private static final AtomicReference<McAuthorityObserverHub> ACTIVE = new AtomicReference<>();
    private static final AtomicLong EARLY_EVENTS = new AtomicLong();

    private McAuthorityObservers() {
    }

    public static McAuthorityObserverHub activateProduction(RtSceneApplyGateway sceneGateway) {
        McAuthorityObserverHub hub = new McAuthorityObserverHub(sceneGateway);
        if (!ACTIVE.compareAndSet(null, hub)) {
            throw new IllegalStateException("Minecraft authority observers were initialized twice");
        }
        long earlyEvents = EARLY_EVENTS.getAndSet(0L);
        if (earlyEvents != 0L) hub.markExternalFailures(earlyEvents);
        return hub;
    }

    public static int drainAtClientTick() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub == null) return 0;
        int drained = hub.drainAvailableBounded();
        if (drained > 0) {
            McAuthorityObserverReporter.reportAfterDrain(hub);
        }
        RtAuthorityRegistryReporter.reportAfterDrain(hub.registry());
        RtContentDependencyReporter.reportAfterDrain(hub.registry());
        RtAssetCompilationPipelineSnapshot pipeline = hub.assetPipelineSnapshot();
        RtAssetCompilerReporter.reportAfterTick(pipeline);
        RtSnapshotReporter.reportAfterTick(hub.snapshotFactorySnapshot());
        // The G7 and G8 reporters observe the same immutable point in this client tick. Reusing
        // it avoids constructing a second full pipeline/compiler/scene snapshot on every frame.
        RtSceneReporter.reportAfterTick(pipeline == null ? null : pipeline.scene());
        return drained;
    }

    public static McAuthorityObserverSnapshot snapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.snapshot();
    }

    public static RtAuthorityRegistrySnapshot registrySnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.registrySnapshot();
    }

    public static RtContentTrackerSnapshot contentSnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.contentSnapshot();
    }

    /** Client-thread G5 entry for the later G6 adapter; callers must honor non-blocking results. */
    public static RtSnapshotFactory snapshotFactory() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.snapshotFactory();
    }

    public static RtSnapshotFactorySnapshot snapshotFactorySnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.snapshotFactorySnapshot();
    }

    public static RtAssetCompilationPipelineSnapshot assetPipelineSnapshot() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? null : hub.assetPipelineSnapshot();
    }

    public static RtSceneGateSnapshot sceneSnapshot() {
        RtAssetCompilationPipelineSnapshot pipeline = assetPipelineSnapshot();
        return pipeline == null ? null : pipeline.scene();
    }

    public static long acceptedSceneRevision() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? -1L : hub.acceptedSceneRevision();
    }

    public static long acceptedSceneResetCount() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null ? 0L : hub.acceptedSceneResetCount();
    }

    public static boolean frameSemanticBlocked() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null || hub.frameSemanticBlocked();
    }

    public static boolean frameGateFailed() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        return hub == null || hub.frameGateFailed();
    }

    public static void markInstallationFailure() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub == null) {
            EARLY_EVENTS.incrementAndGet();
        } else {
            hub.markExternalFailure();
        }
    }

    static void drainAndResetForShutdown() {
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub != null) hub.drainAndResetForShutdown();
    }

    public static void emit(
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
        McAuthorityObserverHub hub = ACTIVE.getAcquire();
        if (hub == null) {
            EARLY_EVENTS.incrementAndGet();
            return;
        }
        hub.observe(
                type, flags, subject, secondary,
                payload0, payload1, payload2, payload3, payload4, payload5
        );
    }
}
