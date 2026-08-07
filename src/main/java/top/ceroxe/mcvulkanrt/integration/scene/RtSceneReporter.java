package top.ceroxe.mcvulkanrt.integration.scene;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bounded-rate G8 transaction, latency and ownership export for smoke/JFR correlation. */
public final class RtSceneReporter {
    public static final String RUNTIME_MARKER = "MCVulkanRT G8 scene transaction audit";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G8");
    private static final long PERIOD_NANOS = 30_000_000_000L;
    private static long lastReportNanos;
    private static boolean acceptanceReported;
    private static boolean failureReported;

    private RtSceneReporter() {
    }

    public static void reportInstalled(RtSceneGateSnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        acceptanceReported = snapshot != null && snapshot.acceptedSceneRevision() >= 0L;
        failureReported = false;
        report("installed", snapshot);
    }

    public static void reportAfterTick(RtSceneGateSnapshot snapshot) {
        if (snapshot == null) return;
        long now = System.nanoTime();
        if (snapshot.gateFailed() && !failureReported) {
            failureReported = true;
            report("failure", snapshot);
        } else if (!acceptanceReported && snapshot.acceptedSceneRevision() >= 0L) {
            acceptanceReported = true;
            report("first-accepted", snapshot);
        } else if (now - lastReportNanos >= PERIOD_NANOS) {
            report("periodic", snapshot);
        }
    }

    public static void reportFinal(RtSceneGateSnapshot snapshot) {
        report("client-stopping", snapshot);
    }

    private static void report(String phase, RtSceneGateSnapshot snapshot) {
        if (snapshot == null) {
            LOGGER.error("{} {}: verdict=FAIL, reason=missing-scene-owner", RUNTIME_MARKER, phase);
            return;
        }
        lastReportNanos = System.nanoTime();
        RtScenePipelineJfrEvent.emit(phase, snapshot);
        LOGGER.info(
                "{} {}: verdict={}, takeover={}, lifecycle={}/{}/failure:{}/{}/{}, acceptedRevision={}, nextRevision={}, resourceGeneration={}/sectionClosure:{}, dynamicEnvironment=accepted:{}/epoch:{}/actorSatisfied:{}/transientSatisfied:{}/actorBlocker:{}/transientBlocker:{}/transientBlockerMask:0x{}, actorCompiler={}, transientCompiler={}, textureUpdates=pending:{}/peak:{}/coalesced:{}/backpressure:{}/staleGenerations:{}/discardedOnClose:{}, pendingResults={}/peak:{}, retirements={}/{}, prepared={}, inFlight={}, resetPending={}, transactions=built:{}/admitted:{}/accepted:{}/backpressure:{}/retryDeferredTicks:{}/retryBackoffNanos:{}/maxRetryBackoffNanos:{}/failures:{}, results=accepted:{}/released:{}/stale:{}/debt:{}, resets={}/{}, upserts=texture:{}/material:{}/mesh:{}/instance:{}, removals=mesh:{}/instance:{}, sectionMeshResidency=count:{}/peak:{}/bytes:{}/peakBytes:{}/upserts:{}/replacements:{}/removals:{}/misses:{}/resets:{}, assembly=P95:{}/max:{}/secondMax:{}, applyExecution=P95:{}/max:{}/secondMax:{}, applyTiming=timed:{}/untimed:{}, applyQueue=P95:{}/max:{}/secondMax:{}, applyObservation=P95:{}/max:{}/secondMax:{}, applyWall=P95:{}/max:{}/secondMax:{}, lastFailure={}/{}/{}, closed={}",
                RUNTIME_MARKER, phase, verdict(snapshot), snapshot.takeoverState(),
                snapshot.observedLifecycleState(), snapshot.observedProviderStatus(),
                snapshot.observedLifecycleFailureCode(), snapshot.observedLifecycleFailureType(),
                snapshot.observedLifecycleFailureDetail(),
                snapshot.acceptedSceneRevision(), snapshot.nextSceneRevision(),
                snapshot.acceptedResourceGeneration(), snapshot.acceptedSectionResourceClosureGeneration(),
                snapshot.acceptedDynamicEnvironmentRevision(),
                snapshot.acceptedDynamicEnvironmentLevelEpoch(),
                snapshot.actorSatisfiedEnvironmentRevision(),
                snapshot.transientSatisfiedEnvironmentRevision(), snapshot.actorBlockerStatus(),
                snapshot.transientBlockerStatus(),
                Long.toUnsignedString(snapshot.transientBlockerKindMask(), 16),
                actorSummary(snapshot), transientSummary(snapshot), snapshot.pendingTextureUpdates(),
                snapshot.maximumPendingTextureUpdates(), snapshot.coalescedTextureUpdates(),
                snapshot.textureUpdateBackpressure(), snapshot.staleTextureGenerations(),
                snapshot.textureUpdatesDiscardedOnClose(), snapshot.pendingResults(),
                snapshot.maximumPendingResults(), snapshot.pendingRetirements(),
                snapshot.acceptedRetirements(), snapshot.prepared(),
                snapshot.inFlight(), snapshot.resetPending(), snapshot.transactionsBuilt(),
                snapshot.transactionsAdmitted(), snapshot.transactionsAccepted(),
                snapshot.admissionBackpressure(), snapshot.retryDeferredTicks(),
                snapshot.currentRetryBackoffNanos(), snapshot.maximumRetryBackoffNanos(),
                snapshot.applyFailures(),
                snapshot.resultsAccepted(), snapshot.resultsReleased(), snapshot.staleResults(),
                snapshot.openResultLeases(), snapshot.resetsRequested(), snapshot.resetsAccepted(),
                snapshot.upsertedTextures(), snapshot.upsertedMaterials(), snapshot.upsertedMeshes(),
                snapshot.upsertedInstances(), snapshot.removedMeshes(), snapshot.removedInstances(),
                snapshot.residentSectionMeshes(), snapshot.maximumResidentSectionMeshes(),
                snapshot.retainedSectionMeshBytes(), snapshot.maximumRetainedSectionMeshBytes(),
                snapshot.residentMeshUpserts(), snapshot.residentMeshReplacements(),
                snapshot.residentMeshRemovals(), snapshot.residentMeshRemovalMisses(),
                snapshot.residentMeshResets(),
                snapshot.assemblyP95Nanos(), snapshot.assemblyMaximumNanos(),
                snapshot.assemblySecondMaximumNanos(), snapshot.applyP95Nanos(),
                snapshot.applyMaximumNanos(), snapshot.applySecondMaximumNanos(),
                snapshot.timedApplyCompletions(), snapshot.untimedApplyCompletions(),
                snapshot.applyQueueP95Nanos(), snapshot.applyQueueMaximumNanos(),
                snapshot.applyQueueSecondMaximumNanos(), snapshot.applyObservationP95Nanos(),
                snapshot.applyObservationMaximumNanos(), snapshot.applyObservationSecondMaximumNanos(),
                snapshot.applyWallP95Nanos(), snapshot.applyWallMaximumNanos(),
                snapshot.applyWallSecondMaximumNanos(), snapshot.lastFailureCode(),
                snapshot.lastFailureType(), snapshot.lastFailureDetail(), snapshot.closed()
        );
    }

    private static String actorSummary(RtSceneGateSnapshot snapshot) {
        if (snapshot.actorCompiler() == null) return "uninstalled";
        var actor = snapshot.actorCompiler();
        return "status:" + actor.lastStatus()
                + "/prepared:" + actor.preparedBatch()
                + "/mesh:" + actor.meshUpserts()
                + "/instance:" + actor.instanceUpserts()
                + "/transformOnly:" + actor.transformOnlyUpdates()
                + "/lightOnly:" + actor.lightOnlyUpdates()
                + "/uvOnly:" + actor.uvOnlyUpdates()
                + "/outlineOnly:" + actor.outlineOnlyUpdates()
                + "/pose:" + actor.poseUpdates()
                + "/blocked:" + actor.framesBlocked();
    }

    private static String transientSummary(RtSceneGateSnapshot snapshot) {
        if (snapshot.transientCompiler() == null) return "uninstalled";
        var transientScene = snapshot.transientCompiler();
        return "status:" + transientScene.lastStatus()
                + "/prepared:" + transientScene.preparedBatch()
                + "/activeParticle:" + transientScene.activeParticleMesh()
                + "/activeFire:" + transientScene.activeFireMesh()
                + "/activeWeather:" + transientScene.activeWeatherMesh()
                + "/activeWorldBorder:" + transientScene.activeWorldBorderMesh()
                + "/activeLeash:" + transientScene.activeLeashMesh()
                + "/mesh:" + transientScene.meshUpserts()
                + "/instance:" + transientScene.instanceUpserts()
                + "/removeMesh:" + transientScene.meshRemovals()
                + "/removeInstance:" + transientScene.instanceRemovals()
                + "/hostPrepared:0x" + Long.toUnsignedString(
                        transientScene.hostPreparation().hostPreparedKindMask(), 16)
                + "/framePrimitive:0x" + Long.toUnsignedString(
                        transientScene.hostPreparation().framePrimitiveKindMask(), 16)
                + "/hostFailure:0x" + Long.toUnsignedString(
                        transientScene.hostPreparation().failureKindMask(), 16)
                + "/oracle:0x" + Long.toUnsignedString(
                        transientScene.hostPreparation().oracleFingerprint(), 16)
                + "/hostBytes:" + transientScene.hostPreparation().preparedBytes()
                + "/hostRetained:" + transientScene.hostPreparation().retainedBytes()
                + "/primitiveResidency:" + transientScene.framePrimitives().activeMeshCount()
                + ':' + transientScene.framePrimitives().activeMeshBytes()
                + "/primitiveLimit:" + transientScene.framePrimitives().maximumActiveMeshCount()
                + ':' + transientScene.framePrimitives().maximumActiveMeshBytes()
                + "/primitiveMaterials:" + transientScene.framePrimitives().movingMaterialCount()
                + "/primitiveHistory:" + transientScene.framePrimitives()
                .submittedMovingHistoryCount()
                + "/primitiveOffered:" + transientScene.framePrimitives().offeredHistoryCount()
                + "/primitivePublication:" + transientScene.framePrimitives().activePublicationId()
                + ':' + transientScene.framePrimitives().nextPublicationId()
                + "/blocked:" + transientScene.framesBlocked();
    }

    static String verdict(RtSceneGateSnapshot snapshot) {
        if (snapshot.gateFailed()) return "FAIL";
        if (snapshot.pendingTextureUpdates() != 0 || snapshot.pendingResults() != 0
                || snapshot.pendingRetirements() != 0
                || snapshot.prepared() || snapshot.inFlight() || snapshot.resetPending()
                || snapshot.transientCompiler() != null
                && snapshot.transientCompiler().preparedBatch()) {
            return "DRAINING";
        }
        return snapshot.acceptedSceneRevision() >= 0L ? "PASS" : "HOST_ONLY";
    }
}
