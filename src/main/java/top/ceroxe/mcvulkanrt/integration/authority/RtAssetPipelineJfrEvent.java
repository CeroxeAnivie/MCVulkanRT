package top.ceroxe.mcvulkanrt.integration.authority;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompilerSnapshot;

/** Cold-path G7 aggregate retained in smoke JFR without adding per-Section allocation. */
@Name("top.ceroxe.mcvulkanrt.G7AssetPipeline")
@Label("MCVulkanRT G7 Asset Pipeline")
@Category("MCVulkanRT")
@StackTrace(false)
final class RtAssetPipelineJfrEvent extends Event {
    private static final boolean ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");

    String phase;
    long preflightAttempts;
    long preflightAwaitingAuthority;
    long authorityBlockedDeferrals;
    long authorityBlockedDebt;
    long authorityBlockedWakeups;
    long authorityBlockedSuppressedWakeups;
    long emptySections;
    long emptyLocalNoOps;
    long emptyRemovalCaptures;
    long captureAttempts;
    long submitted;
    long submissionBackpressure;
    long completionBackpressure;
    long compilerStarted;
    long compilerBuilt;
    long compilerEmpty;
    long readyDebt;
    long deferredDebt;
    long blockedDebt;
    long compilerPending;
    long compilerBuilding;
    long compilerCompleted;
    long activeResultLeases;
    long reservedResultBytes;
    int residentMeshes;
    int maximumResidentMeshes;
    long retainedMeshBytes;
    long maximumRetainedMeshBytes;
    long evictionRequests;
    long evictionCompletions;
    long distanceSwaps;
    long deferredCandidates;
    long heldCandidateAdmissions;
    long evictionsCancelledByReset;
    long heldCandidatesCancelledByReset;
    long evictionsDiscardedOnClose;
    long heldCandidatesDiscardedOnClose;
    int generalVacancyPermits;
    int heldVacancyPermits;
    int pendingEvictions;
    int heldCandidateDebt;
    boolean cameraReady;
    boolean saturated;
    boolean evictionPending;
    boolean candidateHeld;
    boolean residencyGateFailed;
    long admissionTraceOverwritten;
    long buildTraceOverwritten;
    boolean gateFailed;

    static void emit(String phase, RtAssetCompilationPipelineSnapshot pipeline) {
        if (!ENABLED) return;
        RtAssetPipelineJfrEvent event = new RtAssetPipelineJfrEvent();
        if (!event.shouldCommit()) return;
        RtAssetCompilerSnapshot compiler = pipeline.compiler();
        event.phase = phase;
        event.preflightAttempts = pipeline.preflightAttempts();
        event.preflightAwaitingAuthority = pipeline.preflightAwaitingAuthority();
        event.authorityBlockedDeferrals = pipeline.authorityBlockedDeferrals();
        event.authorityBlockedDebt = pipeline.authorityBlockedSectionDebt();
        event.authorityBlockedWakeups = pipeline.authorityBlockedWakeups();
        event.authorityBlockedSuppressedWakeups = pipeline.authorityBlockedSuppressedWakeups();
        event.emptySections = pipeline.preflightEmptySections();
        event.emptyLocalNoOps = pipeline.preflightEmptyLocalNoOps();
        event.emptyRemovalCaptures = pipeline.preflightEmptyRemovalCaptures();
        event.captureAttempts = pipeline.captureAttempts();
        event.submitted = pipeline.submitted();
        event.submissionBackpressure = pipeline.submissionBackpressure();
        event.completionBackpressure = pipeline.compilerCompletionBackpressure();
        event.compilerStarted = compiler.started();
        event.compilerBuilt = compiler.built();
        event.compilerEmpty = compiler.empty();
        event.readyDebt = pipeline.readySectionDebt();
        event.deferredDebt = pipeline.deferredSectionDebt();
        event.blockedDebt = pipeline.blockedSectionDebt();
        event.compilerPending = compiler.pending();
        event.compilerBuilding = compiler.building();
        event.compilerCompleted = compiler.completed();
        event.activeResultLeases = compiler.activeResultLeases();
        event.reservedResultBytes = compiler.reservedResultBytes();
        RtSectionResidencySnapshot residency = pipeline.residency();
        event.residentMeshes = residency.residentMeshes();
        event.maximumResidentMeshes = residency.maximumResidentMeshes();
        event.retainedMeshBytes = residency.retainedMeshBytes();
        event.maximumRetainedMeshBytes = residency.maximumRetainedMeshBytes();
        event.evictionRequests = residency.evictionRequests();
        event.evictionCompletions = residency.evictionCompletions();
        event.distanceSwaps = residency.distanceSwaps();
        event.deferredCandidates = residency.deferredCandidates();
        event.heldCandidateAdmissions = residency.heldCandidateAdmissions();
        event.evictionsCancelledByReset = residency.evictionsCancelledByReset();
        event.heldCandidatesCancelledByReset = residency.heldCandidatesCancelledByReset();
        event.evictionsDiscardedOnClose = residency.evictionsDiscardedOnClose();
        event.heldCandidatesDiscardedOnClose = residency.heldCandidatesDiscardedOnClose();
        event.generalVacancyPermits = residency.generalVacancyPermits();
        event.heldVacancyPermits = residency.heldVacancyPermits();
        event.pendingEvictions = residency.pendingEvictions();
        event.heldCandidateDebt = residency.heldCandidateDebt();
        event.cameraReady = residency.cameraReady();
        event.saturated = residency.saturated();
        event.evictionPending = residency.evictionPending();
        event.candidateHeld = residency.candidateHeld();
        event.residencyGateFailed = residency.gateFailed();
        event.admissionTraceOverwritten = pipeline.admissionTraceOverwritten();
        event.buildTraceOverwritten = compiler.traceOverwritten();
        event.gateFailed = pipeline.gateFailed();
        event.commit();
    }
}
