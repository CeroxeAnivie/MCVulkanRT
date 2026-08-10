package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.actor.RtActorStateReporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotReporter;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactorySnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneReporter;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentReporter;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientStateReporter;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceReloadReporter;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Controlled, low-frequency text export. Never called by an individual authority observer. */
public final class McAuthorityObserverReporter {
    public static final String RUNTIME_MARKER = "MCVulkanRT G2 authority audit";

    private static final long PERIODIC_REPORT_INTERVAL_NANOS = 30_000_000_000L;
    private static final long DEBT_CLEAR_STABILITY_NANOS = 1_000_000_000L;
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G2");
    private static final AtomicBoolean FIRST_DRAIN_REPORTED = new AtomicBoolean();
    private static final AtomicBoolean FAILURE_REPORTED = new AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicLong REPORTED_TYPE_MASK = new java.util.concurrent.atomic.AtomicLong();
    private static long lastPeriodicReportNanos;
    private static long lastDebtObservedNanos;
    private static boolean debtOutstanding;

    private McAuthorityObserverReporter() {
    }

    static void reportInstalled() {
        lastPeriodicReportNanos = System.nanoTime();
        lastDebtObservedNanos = 0L;
        debtOutstanding = false;
        LOGGER.info(
                "{} installed: capacity={}, logicalEventBytes={}, storedEventBytes={}, slotMetadataBytes={}, reservedPrimitiveBytes={}, producerModel=MPMC, consumerModel=single-client-thread, maxDrainPerTick={}, overflow=fail-closed",
                RUNTIME_MARKER,
                McAuthorityEventQueue.DEFAULT_CAPACITY,
                McAuthorityEventQueue.LOGICAL_EVENT_BYTES,
                McAuthorityEventQueue.STORED_EVENT_BYTES,
                McAuthorityEventQueue.SLOT_METADATA_BYTES,
                (long) McAuthorityEventQueue.DEFAULT_CAPACITY
                        * McAuthorityEventQueue.RESERVED_PRIMITIVE_BYTES_PER_SLOT,
                McAuthorityObserverHub.MAX_DRAIN_PER_TICK
        );
    }

    static void reportAfterDrain(McAuthorityObserverHub hub) {
        boolean reported = false;
        if (FIRST_DRAIN_REPORTED.compareAndSet(false, true)) {
            McAuthorityObserverSnapshot snapshot = hub.snapshot();
            REPORTED_TYPE_MASK.setRelease(snapshot.observedTypeMask());
            report("first-drain", snapshot);
            reported = true;
        } else {
            long observed = hub.observedTypeMask();
            long reportedTypeMask = REPORTED_TYPE_MASK.getAcquire();
            if (observed != reportedTypeMask && REPORTED_TYPE_MASK.compareAndSet(reportedTypeMask, observed)) {
                report("new-types", hub.snapshot());
                reported = true;
            }
        }
        if (hub.gateFailed() && FAILURE_REPORTED.compareAndSet(false, true)) {
            report("failure", hub.snapshot());
            reported = true;
        }

        // Automated smoke terminates its owned JVM and therefore cannot rely on
        // Minecraft's graceful CLIENT_STOPPING callback. Export a bounded-rate
        // snapshot so a long run still has end-window debt and latency evidence.
        long now = System.nanoTime();
        long debt = hub.queueDepth();
        if (debt != 0L) {
            lastDebtObservedNanos = now;
            if (!debtOutstanding) {
                debtOutstanding = true;
                report("debt-start", hub.snapshot());
                reported = true;
            }
        } else if (debtOutstanding && now - lastDebtObservedNanos >= DEBT_CLEAR_STABILITY_NANOS) {
            // Startup arrives in adjacent bursts and can cross zero for one tick. Require a
            // stable zero window before announcing recovery, otherwise diagnostics oscillate.
            debtOutstanding = false;
            report("debt-cleared", hub.snapshot());
            reported = true;
        }

        if (!reported && now - lastPeriodicReportNanos >= PERIODIC_REPORT_INTERVAL_NANOS) {
            lastPeriodicReportNanos = now;
            report("periodic", hub.snapshot());
        }
    }

    public static void reportFinal() {
        reportFinal(false);
    }

    static void reportFinalFromShutdownHook() {
        reportFinal(true);
    }

    private static void reportFinal(boolean fromShutdownHook) {
        if (fromShutdownHook) {
            McAuthorityObservers.drainAndResetForShutdownFromHook();
        } else {
            McAuthorityObservers.drainAndResetForShutdown();
        }
        McAuthorityObserverSnapshot snapshot = McAuthorityObservers.snapshot();
        if (snapshot != null) report("client-stopping", snapshot);
        McAuthorityObserverHub hub = McAuthorityObservers.activeHub();
        if (hub == null) return;
        if (hub.registryInstalled()) RtAuthorityRegistryReporter.reportFinal(McAuthorityObservers.registrySnapshot());
        if (hub.contentDependencyInstalled()) {
            RtContentDependencyReporter.reportFinal(McAuthorityObservers.contentSnapshot());
        }
        if (hub.snapshotFactoryInstalled()) {
            RtSnapshotFactorySnapshot factory = McAuthorityObservers.snapshotFactorySnapshot();
            RtSnapshotReporter.reportFinal(factory);
            RtSnapshotCaptureAuditReporter.reportFinal(
                    McAuthorityObservers.snapshotCaptureAuditSnapshot(), factory
            );
            RtAssetResourceReloadReporter.reportFinal(RtAssetResourceCatalog.snapshot());
        }
        if (!hub.assetCompilationInstalled()) return;
        RtAssetCompilationPipelineSnapshot pipeline = McAuthorityObservers.assetPipelineSnapshot();
        RtAssetCompilerReporter.reportFinal(pipeline);
        if (!hub.downstreamOwnersInstalled()) return;
        RtSceneReporter.reportFinal(pipeline == null ? null : pipeline.scene());
        RtFrameEnvironmentReporter.reportFinal(McAuthorityObservers.frameEnvironmentSnapshot());
        RtActorStateReporter.reportFinal(McAuthorityObservers.actorStateSnapshot());
        RtTransientStateReporter.reportFinal(McAuthorityObservers.transientStateSnapshot());
    }

    private static void report(String phase, McAuthorityObserverSnapshot snapshot) {
        String verdict = verdict(snapshot);
        LOGGER.info(
                "{} {}: verdict={}, accepted={}, consumed={}, debt={}, drainPasses={}/timed:{}, peakDepth={}, maxDrainBatch={}, drainLatency=P95:{}/max:{}/secondMax:{}, overflow={}, sequenceViolations={}, typeMask=0x{}, "
                        + "producerThreadViolations={}, consumerThreadViolations={}, externalFailures={}, counts={}",
                RUNTIME_MARKER,
                phase,
                verdict,
                snapshot.acceptedEvents(),
                snapshot.consumedEvents(),
                snapshot.queueDepth(),
                snapshot.drainPasses(),
                snapshot.timedDrainPasses(),
                snapshot.maximumObservedDepth(),
                snapshot.maximumDrainBatch(),
                snapshot.p95DrainNanos(),
                snapshot.maximumDrainNanos(),
                snapshot.secondMaximumDrainNanos(),
                snapshot.overflowEvents(),
                snapshot.sequenceViolations(),
                Long.toUnsignedString(snapshot.observedTypeMask(), 16),
                snapshot.producerThreadViolations(),
                snapshot.consumerThreadViolations(),
                snapshot.externalFailures(),
                Arrays.toString(snapshot.countsByType())
        );
    }

    static String verdict(McAuthorityObserverSnapshot snapshot) {
        if (snapshot.gateFailed()) return "FAIL";
        return snapshot.queueDepth() == 0L ? "PASS" : "DRAINING";
    }
}
