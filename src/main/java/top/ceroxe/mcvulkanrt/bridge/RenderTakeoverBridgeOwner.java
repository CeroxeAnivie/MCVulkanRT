package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Owns Minecraft world-tail takeover state and its outer-frame telemetry.
 *
 * <p>The per-LevelRenderer marker, completed-frame publication and presentation
 * failure policy form one state machine. They must not be split between hook
 * methods, otherwise a failed early present can leave the tail marked as RT
 * owned or publish counters from different outer frames.</p>
 */
final class RenderTakeoverBridgeOwner {
    private final RenderObservationFailures failures;
    private final Supplier<RtTakeoverBridgeTelemetry.OwnershipSnapshot> ownershipSnapshot;
    private final RtTakeoverBridgeTelemetry telemetry = new RtTakeoverBridgeTelemetry();
    private final AtomicReference<RtTakeoverBridgeTelemetry.Snapshot> completedFrame =
            new AtomicReference<>(telemetry.snapshot());
    private final ThreadLocal<Boolean> rtOwnedWorldFrameGraph = ThreadLocal.withInitial(() -> false);

    RenderTakeoverBridgeOwner(
            RenderObservationFailures failures,
            Supplier<RtTakeoverBridgeTelemetry.OwnershipSnapshot> ownershipSnapshot
    ) {
        this.failures = Objects.requireNonNull(failures, "failures");
        this.ownershipSnapshot = Objects.requireNonNull(ownershipSnapshot, "ownershipSnapshot");
    }

    void beginFrame(long frameSequence) {
        RtTakeoverBridgeTelemetry.Snapshot completed = telemetry.beginFrame(frameSequence);
        completedFrame.set(completed);
        publish(completed);
    }

    void beginLevelRenderer() {
        rtOwnedWorldFrameGraph.set(false);
    }

    void reset() {
        telemetry.reset();
        completedFrame.set(telemetry.snapshot());
        rtOwnedWorldFrameGraph.set(false);
        publish(RtTakeoverBridgeTelemetry.Snapshot.empty());
    }

    void publishCurrent() {
        publish(telemetry.snapshot());
    }

    void recordTerrainPrepare(long elapsedNanos) {
        telemetry.recordTerrainPrepare(elapsedNanos);
    }

    void recordBootstrapPump(long elapsedNanos) {
        telemetry.recordBootstrapPump(elapsedNanos);
    }

    void recordForegroundChunkFlush(long elapsedNanos, int before, int after) {
        telemetry.recordForegroundChunkFlush(elapsedNanos, before, after);
    }

    void recordResidentChunkFlush(long elapsedNanos, int before, int after) {
        telemetry.recordResidentChunkFlush(elapsedNanos, before, after);
    }

    void recordSectionRefreshFlush(long elapsedNanos, int before, int after) {
        telemetry.recordSectionRefreshFlush(elapsedNanos, before, after);
    }

    boolean tryReplaceLevelRender(RenderTarget mainRenderTarget) {
        long start = System.nanoTime();
        try {
            publishCurrent();
            return MCVulkanRT.presentation().tryReplaceLevelRender(mainRenderTarget);
        } catch (RuntimeException | LinkageError failure) {
            failures.warn("levelRendererReplacement", failure);
            return false;
        } finally {
            telemetry.recordReplacement(System.nanoTime() - start);
        }
    }

    boolean tryOwnWorldTail(RenderTarget mainRenderTarget) {
        if (!renderReplacementOwnsWorldTail()) {
            return false;
        }
        boolean presented;
        try {
            publishCurrent();
            presented = MCVulkanRT.presentation().tryReplaceLevelRender(mainRenderTarget);
        } catch (RuntimeException | LinkageError failure) {
            long count = failures.record();
            if (failures.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn(
                        "RT replacement bridge failed after takeover; retaining RT ownership, failures={}",
                        count,
                        failure
                );
            }
            presented = MCVulkanRT.presentation().retainRtOwnershipAfterBridgeFailure(
                    mainRenderTarget,
                    failure.getClass().getSimpleName()
            );
        }
        if (presented) {
            rtOwnedWorldFrameGraph.set(true);
        }
        return presented;
    }

    boolean consumeRtOwnedWorldFrameGraph() {
        boolean owned = rtOwnedWorldFrameGraph.get();
        rtOwnedWorldFrameGraph.set(false);
        return owned;
    }

    RtTakeoverBridgeTelemetry.Snapshot currentTelemetry() {
        return telemetry.snapshot();
    }

    RtTakeoverBridgeTelemetry.Snapshot completedTelemetry() {
        return completedFrame.get();
    }

    boolean renderReplacementOwnsWorldTail() {
        try {
            return MCVulkanRT.rendererQueries().renderReplacementOwnsWorldTail();
        } catch (RuntimeException | LinkageError failure) {
            failures.warn("worldTailOwnership", failure);
            return false;
        }
    }

    boolean capturesDynamicWorldFacts() {
        try {
            return MCVulkanRT.rendererQueries().capturesDynamicWorldFacts();
        } catch (RuntimeException | LinkageError failure) {
            failures.warn("dynamicWorldCapture", failure);
            return false;
        }
    }

    boolean dynamicEntityTerrainReady(int chunkX, int chunkZ, boolean vanillaReady) {
        if (vanillaReady) {
            return true;
        }
        try {
            return MCVulkanRT.rendererQueries().hasCommittedTerrainChunk(chunkX, chunkZ);
        } catch (RuntimeException | LinkageError failure) {
            failures.warn("dynamicTerrainCoverage", failure);
            return false;
        }
    }

    private void publish(RtTakeoverBridgeTelemetry.Snapshot telemetrySnapshot) {
        RtTakeoverBridgeTelemetry.OwnershipSnapshot rendererOwnership = ownershipSnapshot.get();
        try {
            MCVulkanRT.frameObservations().onObservedBridgeFrame(
                    new RtTakeoverBridgeTelemetry.Publication(telemetrySnapshot, rendererOwnership)
            );
        } catch (RuntimeException | LinkageError failure) {
            failures.warn("bridgeFramePublication", failure);
        }
    }
}
