package top.ceroxe.mcvulkanrt.integration.authority;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/** Bounded-rate G4 export; no text formatting occurs on the authority mutation path. */
final class RtContentDependencyReporter {
    static final String RUNTIME_MARKER = "MCVulkanRT G4 content dependency tracker";

    // G4's real smoke window is 40 seconds and startup debt can begin after world entry. A
    // bounded five-second sample keeps terminal convergence observable without putting formatting
    // on the mutation path; later gates still consume this same immutable snapshot interface.
    private static final long REPORT_INTERVAL_NANOS = 5_000_000_000L;
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G4");
    private static final AtomicBoolean FAILURE_REPORTED = new AtomicBoolean();
    private static long lastReportNanos;
    private static boolean debtOutstanding;

    private RtContentDependencyReporter() {
    }

    static void reportInstalled() {
        lastReportNanos = System.nanoTime();
        debtOutstanding = false;
        LOGGER.info(
                "{} installed: owner=single-client-thread, contentEventCapacity={}, packetFrontierCapacity={}, lightTicketCapacity={}, dependencyVector=exact-27, hashForDiagnosticsOnly=true",
                RUNTIME_MARKER,
                RtContentEventBuffer.DEFAULT_CAPACITY,
                RtContentEventBuffer.DEFAULT_CAPACITY,
                RtLightTicketLedger.MAX_TICKETS
        );
    }

    static void reportAfterDrain(RtAuthorityRegistry registry) {
        if (registry == null) return;
        RtContentTrackerSnapshot snapshot = registry.contentSnapshot();
        long now = System.nanoTime();
        boolean debt = hasDebt(snapshot);
        if (snapshot.gateFailed() && FAILURE_REPORTED.compareAndSet(false, true)) {
            report("failure", snapshot);
            lastReportNanos = now;
            return;
        }
        if (debt != debtOutstanding) {
            debtOutstanding = debt;
            report(debt ? "debt-start" : "debt-cleared", snapshot);
            lastReportNanos = now;
            return;
        }
        if (now - lastReportNanos >= REPORT_INTERVAL_NANOS) {
            report("periodic", snapshot);
            lastReportNanos = now;
        }
    }

    static void reportFinal(RtContentTrackerSnapshot snapshot) {
        if (snapshot != null) report("client-stopping", snapshot);
    }

    private static void report(String phase, RtContentTrackerSnapshot snapshot) {
        boolean debt = hasDebt(snapshot);
        String verdict = snapshot.gateFailed() ? "FAIL" : debt ? "DRAINING" : "PASS";
        LOGGER.info(
                "{} {}: verdict={}, lastRevision={}, resourceEpochs={}/{}/{}, assetResourceGeneration={}, events={}, packets={}/superseded:{}, fullTickets=staged:{}/committed:{}, incrementalTickets=queued:{}/committed:{}, staleTickets={}, invalid={}/missingFrontier:{}/invalidPacketTicket:{}, mutations=block:{}/be:{}/biome:{}, lightBoundaries={}, fanout=geometry:{}/shading:{}/light:{}/max:{}, readyAdmission=offered:{}/notReadyFiltered:{}/neverNonEmptyFiltered:{}, stamps=captured:{}/rejected:{}/validated:{}/stale:{}, membershipRelease=checks:{}/frontiers:{}/tickets:{}/sectionLights:{}/failures:{}, pendingTotal={}/peak:{}, contentQueue={}/peak:{}, stagedSectionLights={}/peak:{}, frontiers={}/peak:{}/perChunkPeak:{}, tickets={}/peak:{}",
                RUNTIME_MARKER,
                phase,
                verdict,
                snapshot.lastRevision(),
                snapshot.geometryResourceEpoch(),
                snapshot.materialResourceEpoch(),
                snapshot.renderConfigEpoch(),
                snapshot.assetResourceGeneration(),
                snapshot.processedEvents(),
                snapshot.fullPackets(),
                snapshot.supersededFullPackets(),
                snapshot.fullTicketsStaged(),
                snapshot.fullTicketsCommitted(),
                snapshot.incrementalTicketsQueued(),
                snapshot.incrementalTicketsCommitted(),
                snapshot.staleTickets(),
                snapshot.invalidContentEvents(),
                snapshot.missingPacketFrontierEvents(),
                snapshot.invalidPacketTickets(),
                snapshot.blockMutations(),
                snapshot.blockEntityMutations(),
                snapshot.biomeMutations(),
                snapshot.lightCommitBoundaries(),
                snapshot.geometryFanoutSections(),
                snapshot.shadingFanoutSections(),
                snapshot.lightFanoutSections(),
                snapshot.maximumFanoutSections(),
                snapshot.readyAdmissions(),
                snapshot.notReadyAdmissionsFiltered(),
                snapshot.neverNonEmptyAdmissionsFiltered(),
                snapshot.readyStampCaptures(),
                snapshot.rejectedStampCaptures(),
                snapshot.stampValidations(),
                snapshot.staleStampRejections(),
                snapshot.membershipReleaseChecks(),
                snapshot.releasedPacketFrontiers(),
                snapshot.releasedLightTickets(),
                snapshot.releasedSectionLights(),
                snapshot.membershipReleaseFailures(),
                snapshot.pendingContentEvents(),
                snapshot.maximumPendingContentEvents(),
                snapshot.pendingContentQueueEvents(),
                snapshot.maximumPendingContentQueueEvents(),
                snapshot.pendingSectionLights(),
                snapshot.maximumPendingSectionLights(),
                snapshot.pendingPacketFrontiers(),
                snapshot.maximumPendingPacketFrontiers(),
                snapshot.maximumPacketFrontiersPerChunk(),
                snapshot.outstandingLightTickets(),
                snapshot.maximumOutstandingLightTickets()
        );
    }

    private static boolean hasDebt(RtContentTrackerSnapshot snapshot) {
        return snapshot.pendingContentEvents() != 0
                || snapshot.pendingPacketFrontiers() != 0
                || snapshot.outstandingLightTickets() != 0;
    }
}
