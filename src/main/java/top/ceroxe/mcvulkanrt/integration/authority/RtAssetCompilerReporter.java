package top.ceroxe.mcvulkanrt.integration.authority;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompiler;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompilerSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneResidencyLimits;

/** Low-frequency G7 export; worker and capture hot paths never format text. */
final class RtAssetCompilerReporter {
    static final String RUNTIME_MARKER = "MCVulkanRT G7 host asset compilation";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G7");
    private static final long PERIODIC_NANOS = 10_000_000_000L;
    private static long lastReportNanos;
    private static long lastReportedCompletions;
    private static boolean failureReported;

    private RtAssetCompilerReporter() {
    }

    static void reportInstalled(RtAssetCompilationPipelineSnapshot pipeline) {
        if (pipeline == null) return;
        lastReportNanos = System.nanoTime();
        RtAssetCompilerSnapshot compiler = pipeline.compiler();
        LOGGER.info(
                "{} installed: taskCapacity={}, workers={}, resultByteCapacity={}, perResultByteCapacity={}, stableIdCapacity={}, stableIdPrimitiveBytes={}, residencySoftMeshes={}, residencyHardMeshes={}, residencySoftBytes={}, residencyHardBytes={}, residencyConcurrentEvictions={}, residencyRetirementPollsPerMaintenance={}, admissionPerTick=256, admissionBudgetNanos=1000000, readyQueue=bounded-coalescing-indexed-fifo, deferredQueue=bounded-coalescing-min-heap, blockedLedger=adaptive-bounded-exact-revision-event-woken, blockedRetirementScansPerTick=1024, workerLiveMinecraftRefs=false",
                RUNTIME_MARKER,
                RtAssetCompiler.DEFAULT_TASK_CAPACITY,
                RtAssetCompiler.DEFAULT_WORKERS,
                compiler.resultByteCapacity(),
                RtAssetCompiler.DEFAULT_PER_RESULT_BYTE_CAPACITY,
                compiler.stableIdCapacity(),
                compiler.stableIdPrimitiveBytes(),
                RtSceneResidencyLimits.SOFT_RESIDENT_MESHES,
                RtSceneResidencyLimits.HARD_RESIDENT_MESHES,
                RtSceneResidencyLimits.SOFT_RETAINED_MESH_BYTES,
                RtSceneResidencyLimits.HARD_RETAINED_MESH_BYTES,
                RtSceneResidencyLimits.MAX_CONCURRENT_EVICTIONS,
                RtSceneResidencyLimits.MAX_RETIREMENT_POLLS_PER_MAINTENANCE
        );
    }

    static void reportAfterTick(RtAssetCompilationPipelineSnapshot pipeline) {
        if (pipeline == null) return;
        long now = System.nanoTime();
        boolean failed = pipeline.gateFailed();
        boolean firstCompletion = lastReportedCompletions == 0L && pipeline.completions() != 0L;
        if (failed && !failureReported) {
            failureReported = true;
            report("failure", pipeline);
        } else if (firstCompletion || now - lastReportNanos >= PERIODIC_NANOS) {
            report(firstCompletion ? "first-completion" : "periodic", pipeline);
        }
    }

    static void reportFinal(RtAssetCompilationPipelineSnapshot pipeline) {
        if (pipeline != null) report("client-stopping", pipeline);
    }

    private static void report(String phase, RtAssetCompilationPipelineSnapshot pipeline) {
        lastReportNanos = System.nanoTime();
        lastReportedCompletions = pipeline.completions();
        RtAssetPipelineJfrEvent.emit(phase, pipeline);
        RtAssetCompilerSnapshot compiler = pipeline.compiler();
        String verdict = verdict(pipeline);
        logReport(phase, pipeline, compiler, verdict);
    }

    static String verdict(RtAssetCompilationPipelineSnapshot pipeline) {
        RtAssetCompilerSnapshot compiler = pipeline.compiler();
        return pipeline.gateFailed() ? "FAIL"
                : pipeline.readySectionDebt() == 0
                && pipeline.deferredSectionDebt() == 0
                && pipeline.awaitingAuthorityDebt() == 0
                && compiler.pending() == 0 && compiler.building() == 0
                && compiler.completed() == 0 && compiler.activeResultLeases() == 0
                && compiler.reservedResultBytes() == 0L
                ? "PASS" : "DRAINING";
    }

    private static void logReport(
            String phase,
            RtAssetCompilationPipelineSnapshot pipeline,
            RtAssetCompilerSnapshot compiler,
            String verdict
    ) {
        RtSectionResidencySnapshot residency = pipeline.residency();
        LOGGER.info(
                "{} {}: verdict={}, preflight=attempts:{}/captureRequired:{}/empty:{}/emptyLocalNoOp:{}/emptyRemovalCapture:{}/notReady:{}/awaitingAuthority:{}/authorityDeferrals:{}/authorityDebt:{}/offers:{}/coalesced:{}/wakeups:{}/suppressed:{}/backpressure:{}/blocked:{}/failures:{}/blockers:resources:{}/fluid:{}/ao:{}/animation:{}/origin:{}, captures=attempts:{}/captured:{}/notReady:{}/backpressure:{}/failures:{}, submissions=accepted:{}/coalesced:{}/backpressure:{}, completionBackpressure={}, completions={}, resultsClosed={}, readyDebt={}/peak:{}/backpressure:{}, deferredDebt={}/peak:{}/offers:{}/coalesced:{}/polled:{}/cancelled:{}/backpressure:{}/primitiveBytes:{}/maxDeferrals:{}/shutdownDiscarded:{}, awaitingAuthorityDebt={}/peak:{}/offers:{}/coalesced:{}/polled:{}/backpressure:{}/primitiveBytes:{}, blockedDebt={}/peak:{}/offers:{}/coalesced:{}/wakeups:{}/suppressed:{}/retired:{}/retirementScans:{}/backpressure:{}/primitiveBytes:{}, residency=count:{}/peak:{}/bytes:{}/peakBytes:{}/evictions:{}/completed:{}/capacity:{}/distance:{}/admissions:{}/{}/{}/heldAdmitted:{}/deferred:{}/held:{}/staleHeld:{}/resetCancelled:{}/{}/closeDiscarded:{}/{}/cameraChanges:{}/readyRequeues:{}/cameraPriority=selected:{}/inFlightSuppressed:{}/emptyAccepted:{}/emptyInvalidated:{}/emptyDebt:{}/permits:general:{}/held:{}/pendingDebt:{}/heldDebt:{}/cameraReady:{}/cameraRegion=ready:{}/required:{}/resident:{}/acceptedEmpty:{}/missing:{}/stale:{}/firstStale:{}/saturated:{}/pending:{}/candidateHeld:{}/gateFailed:{}, lastFailure=key:{}/status:{}/stage:{}/dependency:{}, admissionTrace={}/capacity:{}/bytes:{}/overwritten:{}, compiler=started:{}/built:{}/empty:{}/stale:{}/blocked:{}/backpressure:{}/failures:{}, blockers=resources:{}/fluid:{}/ao:{}/animation:{}/origin:{}, taskDebt=pending:{}/building:{}/completed:{}, resultDebt=leases:{}/peak:{}/bytes:{}/peakBytes:{}/capacity:{}, ids={}/capacity:{}/primitiveBytes:{}, latencyP95Nanos={}, maxNanos={}, secondMaxNanos={}, trace={}/overwritten:{}, closed={}",
                RUNTIME_MARKER, phase, verdict,
                pipeline.preflightAttempts(), pipeline.preflightCaptureRequired(),
                pipeline.preflightEmptySections(), pipeline.preflightEmptyLocalNoOps(),
                pipeline.preflightEmptyRemovalCaptures(),
                pipeline.preflightNotReady(), pipeline.preflightAwaitingAuthority(),
                pipeline.authorityBlockedDeferrals(),
                pipeline.authorityBlockedSectionDebt(), pipeline.authorityBlockedOffers(),
                pipeline.authorityBlockedCoalesced(), pipeline.authorityBlockedWakeups(),
                pipeline.authorityBlockedSuppressedWakeups(), pipeline.authorityBlockedBackpressure(),
                pipeline.preflightBlocked(),
                pipeline.preflightFailures(), pipeline.preflightBlockedResourceGeneration(),
                pipeline.preflightBlockedFluidAssets(), pipeline.preflightBlockedAmbientOcclusion(),
                pipeline.preflightBlockedAnimationClock(), pipeline.preflightBlockedOriginPrecision(),
                pipeline.captureAttempts(), pipeline.captured(), pipeline.captureNotReady(),
                pipeline.captureBackpressure(), pipeline.captureFailures(),
                pipeline.submitted(), pipeline.coalesced(), pipeline.submissionBackpressure(),
                pipeline.compilerCompletionBackpressure(), pipeline.completions(),
                pipeline.resultsClosed(), pipeline.readySectionDebt(),
                pipeline.maximumReadySectionDebt(), pipeline.readySectionBackpressure(),
                pipeline.deferredSectionDebt(), pipeline.maximumDeferredSectionDebt(),
                pipeline.deferredOffers(), pipeline.deferredCoalesced(),
                pipeline.deferredPolled(), pipeline.deferredCancelled(),
                pipeline.deferredBackpressure(), pipeline.boundedDeferredPrimitiveBytes(),
                pipeline.maximumCaptureDeferrals(),
                pipeline.deferredDiscardedOnClose(), pipeline.awaitingAuthorityDebt(),
                pipeline.maximumAwaitingAuthorityDebt(), pipeline.awaitingAuthorityOffers(),
                pipeline.awaitingAuthorityCoalesced(), pipeline.awaitingAuthorityPolled(),
                pipeline.awaitingAuthorityBackpressure(),
                pipeline.boundedAwaitingAuthorityPrimitiveBytes(), pipeline.blockedSectionDebt(),
                pipeline.maximumBlockedSectionDebt(), pipeline.blockedOffers(),
                pipeline.blockedCoalesced(), pipeline.blockedWakeups(),
                pipeline.blockedSuppressedWakeups(), pipeline.blockedRetiredGenerations(),
                pipeline.blockedRetirementScans(),
                pipeline.blockedBackpressure(), pipeline.boundedBlockedPrimitiveBytes(),
                residency.residentMeshes(), residency.maximumResidentMeshes(),
                residency.retainedMeshBytes(), residency.maximumRetainedMeshBytes(),
                residency.evictionRequests(), residency.evictionCompletions(),
                residency.capacityEvictions(), residency.distanceSwaps(),
                residency.initialAdmissions(), residency.residentUpdateAdmissions(),
                residency.replacementAdmissions(), residency.heldCandidateAdmissions(),
                residency.deferredCandidates(),
                residency.heldCandidates(), residency.staleHeldCandidates(),
                residency.evictionsCancelledByReset(),
                residency.heldCandidatesCancelledByReset(),
                residency.evictionsDiscardedOnClose(),
                residency.heldCandidatesDiscardedOnClose(),
                residency.cameraSectionChanges(), residency.readyRequeues(),
                residency.cameraCandidateSelections(),
                residency.cameraCandidateInFlightSuppressions(),
                residency.acceptedEmptyCameraProofs(),
                residency.invalidatedEmptyCameraProofs(), residency.emptyCameraProofDebt(),
                residency.generalVacancyPermits(), residency.heldVacancyPermits(),
                residency.pendingEvictions(),
                residency.heldCandidateDebt(), residency.cameraReady(),
                residency.cameraRegionReadySections(), residency.cameraRegionRequiredSections(),
                residency.cameraRegionResidentSections(),
                residency.cameraRegionAcceptedEmptySections(),
                residency.cameraRegionMissingSections(),
                residency.cameraRegionStaleSections(), residency.cameraRegionFirstStaleSection(),
                residency.saturated(),
                residency.evictionPending(), residency.candidateHeld(), residency.gateFailed(),
                pipeline.lastFailureSectionKey(),
                pipeline.lastFailureStatus(), pipeline.lastFailureStage(),
                pipeline.lastFailureDependencyFingerprint(), pipeline.admissionTraceSequence(),
                pipeline.admissionTraceCapacity(), pipeline.boundedAdmissionTraceBytes(),
                pipeline.admissionTraceOverwritten(),
                compiler.started(), compiler.built(), compiler.empty(), compiler.stale(),
                compiler.blocked(), compiler.backpressure(), compiler.failures(),
                compiler.blockedResourceGeneration(),
                compiler.blockedFluidAssets(), compiler.blockedAmbientOcclusion(),
                compiler.blockedAnimationClock(), compiler.blockedOriginPrecision(),
                compiler.pending(), compiler.building(), compiler.completed(),
                compiler.activeResultLeases(), compiler.maximumActiveResultLeases(),
                compiler.reservedResultBytes(), compiler.maximumReservedResultBytes(),
                compiler.resultByteCapacity(), compiler.stableIdEntries(),
                compiler.stableIdCapacity(), compiler.stableIdPrimitiveBytes(),
                compiler.p95DurationUpperBoundNanos(), compiler.maximumDurationNanos(),
                compiler.secondMaximumDurationNanos(), compiler.traceSequence(),
                compiler.traceOverwritten(), compiler.closed()
        );
        if (residency.cameraRegionStaleSections() != 0) {
            LOGGER.info(
                    "{} {} camera-stale-diagnostic: key={}, mismatchMask=0x{}, stateRecord={}, residentRecord={}, stateChunk={}, residentChunk={}, stateGeometry={}, residentGeometry={}, stateShading={}, residentShading={}, stateLight={}, residentLight={}, stateBiome={}, residentBiome={}",
                    RUNTIME_MARKER, phase, residency.cameraRegionFirstStaleSection(),
                    Integer.toHexString(residency.cameraRegionFirstStaleMismatchMask()),
                    residency.cameraRegionFirstStaleStateRecordGeneration(),
                    residency.cameraRegionFirstStaleResidentRecordGeneration(),
                    residency.cameraRegionFirstStaleStateChunkGeneration(),
                    residency.cameraRegionFirstStaleResidentChunkGeneration(),
                    residency.cameraRegionFirstStaleStateGeometryRevision(),
                    residency.cameraRegionFirstStaleResidentGeometryRevision(),
                    residency.cameraRegionFirstStaleStateShadingRevision(),
                    residency.cameraRegionFirstStaleResidentShadingRevision(),
                    residency.cameraRegionFirstStaleStateLightRevision(),
                    residency.cameraRegionFirstStaleResidentLightRevision(),
                    residency.cameraRegionFirstStaleStateBiomeRevision(),
                    residency.cameraRegionFirstStaleResidentBiomeRevision()
            );
        }
    }
}
