package top.ceroxe.mcvulkanrt.integration.actor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bounded-rate G11 actor generation, offscreen-policy and failure export. */
public final class RtActorStateReporter {
    public static final String RUNTIME_MARKER = "MCVulkanRT G11 actor state audit";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G11");
    private static final long PERIOD_NANOS = 30_000_000_000L;
    private static long lastReportNanos;
    private static boolean publicationReported;
    private static boolean failureReported;

    private RtActorStateReporter() {
    }

    public static void reportInstalled(RtActorGateSnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        publicationReported = snapshot != null && snapshot.framesPublished() != 0L;
        failureReported = snapshot != null && snapshot.gateFailed();
        report("installed", snapshot);
    }

    public static void reportAfterFrame(RtActorRenderStateOwner owner) {
        long now = System.nanoTime();
        RtActorGateSnapshot snapshot = owner.gateSnapshot();
        if (snapshot.gateFailed() && !failureReported) {
            failureReported = true;
            report("failure", snapshot);
        } else if (snapshot.framesPublished() != 0L && !publicationReported) {
            publicationReported = true;
            report("first-published", snapshot);
        } else if (now - lastReportNanos >= PERIOD_NANOS) {
            report("periodic", snapshot);
        }
    }

    public static void reportFinal(RtActorGateSnapshot snapshot) {
        report("client-stopping", snapshot);
    }

    private static void report(String phase, RtActorGateSnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        if (snapshot == null) {
            LOGGER.error("{} {}: verdict=FAIL, reason=missing-actor-owner", RUNTIME_MARKER, phase);
            return;
        }
        RtActorStateJfrEvent.emit(phase, snapshot);
        LOGGER.info(
                "{} {}: verdict={}, frames={}/{}, updates=tick:{}/entityVisible:{}/beVisible:{}, membership=active:{}/{}/activate:{}/retire:{}/pending:{}/stale:{}, visibleFrame={}/{}, model=frame:{}/{}/total:{}/{}/aborted:{}/{}/assets:{}/assetBytes:{}/payloadBytes:{}/generation:{}/{}/materials=generation:{}/renderTypes:{}/hostIdentities:{}/canonical:{}/sprites:{}/bytes:{}/handoff:{}/{}/pages:{}/{}, rejects=invalid:{}/wrongThread:{}/reentrant:{}/aborted:{}/capacity:{}/{}/{}, transition={}/{}, levelEpoch={}, levelActive={}, frameSequence={}, stateRevision={}, offscreen=entity:{}/be:{}, firstFailure={}/{}, frameOpen={}, closed={}",
                RUNTIME_MARKER, phase, verdict(snapshot),
                snapshot.framesStarted(), snapshot.framesPublished(),
                snapshot.entityTickUpdates(), snapshot.entityVisibleUpdates(),
                snapshot.blockEntityVisibleUpdates(), snapshot.activeEntityRecords(),
                snapshot.activeBlockEntityRecords(), snapshot.membershipActivations(),
                snapshot.membershipRetirements(), snapshot.membershipPendingSkips(),
                snapshot.staleGenerationSkips(), snapshot.visibleEntitiesThisFrame(),
                snapshot.visibleBlockEntitiesThisFrame(),
                snapshot.modelSubmissionsThisFrame(), snapshot.modelPartsThisFrame(),
                snapshot.modelSubmissionsTotal(), snapshot.modelPartsTotal(),
                snapshot.modelAbortedSubmissions(), snapshot.modelAbortedParts(),
                snapshot.modelAssetCount(), snapshot.modelAssetPrimitiveBytes(),
                snapshot.modelPayloadRetainedPrimitiveBytes(),
                snapshot.modelFrameResourceGeneration(), snapshot.modelResourceGeneration(),
                snapshot.modelMaterialResourceGeneration(), snapshot.modelRenderTypeCount(),
                snapshot.modelHostRenderTypeIdentityCount(),
                snapshot.modelCanonicalRenderTypeCount(),
                snapshot.modelSpriteCount(), snapshot.modelMaterialRetainedBytes(),
                snapshot.modelFramesOffered(), snapshot.modelFrameBackpressure(),
                snapshot.modelSubmissionPageAllocations(), snapshot.modelPartPageAllocations(),
                snapshot.invalidInputs(),
                snapshot.wrongThreadAccesses(), snapshot.reentrantFrames(),
                snapshot.abortedFrames(), snapshot.entityCapacityRejected(),
                snapshot.blockEntityCapacityRejected(), snapshot.modelCapacityRejected(),
                snapshot.observedTransitionToken(),
                snapshot.appliedTransitionToken(), snapshot.levelEpoch(), snapshot.levelActive(),
                snapshot.frameSequence(), snapshot.stateRevision(),
                RtActorOffscreenStrategy.ENTITY_TICK_COMMON_STATE_REDUCED_RATE,
                RtActorOffscreenStrategy.BLOCK_ENTITY_EVICT_AND_REBUILD,
                snapshot.firstFailureCode(), snapshot.firstFailureType(),
                snapshot.frameOpen(), snapshot.closed()
        );
    }

    static String verdict(RtActorGateSnapshot snapshot) {
        if (snapshot.gateFailed()) return "FAIL";
        if (snapshot.frameOpen()) return "DRAINING";
        if (snapshot.framesPublished() == 0L) return snapshot.closed() ? "HOST_ONLY" : "WAITING";
        return "PASS";
    }
}
