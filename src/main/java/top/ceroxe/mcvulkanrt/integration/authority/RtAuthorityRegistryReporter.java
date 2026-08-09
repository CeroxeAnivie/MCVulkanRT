package top.ceroxe.mcvulkanrt.integration.authority;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/** Bounded-rate G3 export. Registry mutation never performs text or file I/O. */
final class RtAuthorityRegistryReporter {
    static final String RUNTIME_MARKER = "MCVulkanRT G3 authority registry";

    private static final long PERIODIC_REPORT_INTERVAL_NANOS = 30_000_000_000L;
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G3");
    private static final AtomicBoolean FAILURE_REPORTED = new AtomicBoolean();
    private static long reportedWorldTransitions;
    private static long lastPeriodicReportNanos;
    private static boolean debtOutstanding;

    private RtAuthorityRegistryReporter() {
    }

    static void reportInstalled() {
        lastPeriodicReportNanos = System.nanoTime();
        debtOutstanding = false;
        LOGGER.info(
                "{} installed: owner=single-client-thread, chunkCapacity={}, sectionCapacity={}, entityCapacity={}, blockEntityCapacity={}, overflow=fail-closed",
                RUNTIME_MARKER,
                RtChunkMembershipIndex.MAX_RECORDS,
                RtSectionMembershipIndex.MAX_RECORDS,
                RtEntityMembershipIndex.MAX_RECORDS,
                RtBlockEntityMembershipIndex.MAX_RECORDS
        );
    }

    static void reportAfterDrain(RtAuthorityRegistry registry) {
        if (registry == null) return;
        long now = System.nanoTime();
        long transitions = registry.worldTransitions();
        RtAuthorityRegistrySnapshot snapshot = null;
        if (transitions != reportedWorldTransitions) {
            reportedWorldTransitions = transitions;
            snapshot = registry.snapshot();
            debtOutstanding = pending(snapshot) != 0;
            report("world-transition", snapshot);
            lastPeriodicReportNanos = now;
            return;
        }
        if (registry.gateFailed() && FAILURE_REPORTED.compareAndSet(false, true)) {
            report("failure", registry.snapshot());
            lastPeriodicReportNanos = now;
            return;
        }
        int debt = registry.pendingReconciliations() + registry.pendingLifecycleDebt();
        if (debt != 0 && !debtOutstanding) {
            debtOutstanding = true;
            report("debt-start", registry.snapshot());
            lastPeriodicReportNanos = now;
            return;
        }
        if (debt == 0 && debtOutstanding) {
            debtOutstanding = false;
            report("debt-cleared", registry.snapshot());
            lastPeriodicReportNanos = now;
            return;
        }
        if (now - lastPeriodicReportNanos >= PERIODIC_REPORT_INTERVAL_NANOS) {
            lastPeriodicReportNanos = now;
            report("periodic", registry.snapshot());
        }
    }

    static void reportFinal(RtAuthorityRegistrySnapshot snapshot) {
        if (snapshot != null) report("client-stopping", snapshot);
    }

    private static void report(String phase, RtAuthorityRegistrySnapshot snapshot) {
        int pending = pending(snapshot);
        String verdict = snapshot.gateFailed() ? "FAIL" : pending == 0 ? "PASS" : "DRAINING";
        LOGGER.info(
                "{} {}: verdict={}, levelEpoch={}, levelActive={}, lastSequence={}, lastGeneration={}, membershipEvents={}, stale={}, staleReasons=sequence:{}/inactiveLevel:{}/entityEnd:{}/entitySection:{}/blockEntityWithoutChunk:{}, firstStale={}/sequence:{}/type:{}/subject:{}, invalid={}, wrongThread={}, capacityRejected={}, reconcileFailures={}, pending={}/{}/{}, peakPending={}/{}/{}/{}, beOwnerWait=attempts:{}/recovered:{}/expired:{}/maxDeferrals:{}, reconcilePasses={}, reconcileWork={}, maxReconcileWork={}, maxReconcileNanos={}, secondMaxReconcileNanos={}, p95ReconcileNanos={}, chunks={}/{}, sections={}/{}, entities={}/{}, blockEntities={}/{}, retiring={}, tombstones={}, retirementAck={}/stale:{}, reclamation=tokens:{}/records:{}/debt:{}/peak:{}, chunkRefreshes={}, chunkReplacements={}, coalescedChunkPackets={}, entityReplacements={}, entityMoves={}, blockEntityReplacements={}, firstFailure={}",
                RUNTIME_MARKER,
                phase,
                verdict,
                snapshot.levelEpoch(),
                snapshot.levelActive(),
                snapshot.lastEventSequence(),
                snapshot.lastGeneration(),
                snapshot.acceptedMembershipEvents(),
                snapshot.staleEvents(),
                snapshot.nonMonotonicSequenceStaleEvents(),
                snapshot.inactiveLevelStaleEvents(),
                snapshot.entityTrackingEndStaleEvents(),
                snapshot.entitySectionStaleEvents(),
                snapshot.blockEntityWithoutChunkStaleEvents(),
                snapshot.firstStaleReason(),
                snapshot.firstStaleSequence(),
                snapshot.firstStaleEventType(),
                snapshot.firstStaleSubject(),
                snapshot.invalidEvents(),
                snapshot.wrongThreadEvents(),
                snapshot.capacityRejections(),
                snapshot.reconciliationFailures(),
                snapshot.pendingChunks(), snapshot.pendingSections(), snapshot.pendingBlockEntities(),
                snapshot.maximumPendingChunks(),
                snapshot.maximumPendingSections(),
                snapshot.maximumPendingBlockEntities(),
                snapshot.maximumPendingTotal(),
                snapshot.blockEntityOwnerWaitAttempts(),
                snapshot.blockEntityOwnerRecoveries(),
                snapshot.blockEntityOwnerExpirations(),
                snapshot.maximumBlockEntityOwnerDeferrals(),
                snapshot.reconciliationPasses(),
                snapshot.reconciliationWork(),
                snapshot.maximumReconciliationWork(),
                snapshot.maximumReconciliationNanos(),
                snapshot.secondMaximumReconciliationNanos(),
                snapshot.p95ReconciliationNanos(),
                snapshot.activeChunks(), snapshot.chunkRecords(),
                snapshot.activeSections(), snapshot.sectionRecords(),
                snapshot.activeEntities(), snapshot.entityRecords(),
                snapshot.activeBlockEntities(), snapshot.blockEntityRecords(),
                snapshot.retiringRecords(),
                snapshot.tombstoneRecords(),
                snapshot.retirementAcknowledgements(),
                snapshot.staleRetirementAcknowledgements(),
                snapshot.retirementReclamationTokens(),
                snapshot.retirementReclaimedRecords(),
                snapshot.retirementReclamationDebt(),
                snapshot.maximumRetirementReclamationDebt(),
                snapshot.chunkRefreshes(),
                snapshot.chunkReplacements(),
                snapshot.coalescedChunkPacketEvents(),
                snapshot.entityReplacements(),
                snapshot.entitySectionMoves(),
                snapshot.blockEntityReplacements(),
                firstFailureText(snapshot)
        );
    }

    /**
     * Keep the external diagnostic vocabulary stable: a clean registry has a concrete NONE value,
     * rather than Java's null spelling. This lets the smoke gate distinguish clean state from a
     * missing field without weakening the parser or hiding an actual failure object.
     */
    private static String firstFailureText(RtAuthorityRegistrySnapshot snapshot) {
        RtAuthorityFailure failure = snapshot.firstFailure();
        return failure == null ? "NONE" : failure.toString();
    }

    private static int pending(RtAuthorityRegistrySnapshot snapshot) {
        return snapshot.pendingChunks()
                + snapshot.pendingSections()
                + snapshot.pendingBlockEntities()
                + snapshot.retiringRecords()
                + snapshot.tombstoneRecords()
                + snapshot.retirementReclamationDebt();
    }
}
