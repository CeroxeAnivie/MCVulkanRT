package top.ceroxe.mcvulkanrt.integration.frame;

import com.sun.management.ThreadMXBean;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.DepthProjectionState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;
import top.ceroxe.rt.renderer.api.LightmapState;
import top.ceroxe.rt.renderer.api.PrimitiveInstance;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.SubmissionDeferralReason;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentMapper;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentSnapshot;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameLightmapCompiler;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtFramePrimitivePublication;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Adversarial G9 causality, backpressure, ownership and throughput gate. */
public final class RtFrameCoordinatorSelfTest {
    private static final CameraState CAMERA = CameraState.lookAt(0, 64, 0, 0, 64, -1)
            .aspectRatio(16.0 / 9.0).build();
    private static final FramePrimitiveBatch PRIMITIVE_BATCH = FramePrimitiveBatch.of(
            List.of(PrimitiveInstance.builder(71L).build())
    );

    private RtFrameCoordinatorSelfTest() {
    }

    public static void main(String[] arguments) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        stagedHalfFrameConservation();
        exactDynamicHandoffHistoryRejectsAbaAndEviction();
        backpressureRetainsExactRequest();
        knownDepthProjectionIsForwardedToRequest();
        crossStageSyntheticFrameOracle();
        exactDynamicRevisionIsSubmittedOnce();
        primitivePublicationSubmissionConservation();
        primitivePublicationDiscardConservation();
        matchingLeaseClosesAndCommitsCausality();
        mismatchedRenderedRevisionFailsClosed();
        closeDrainsCompletedPollLease();
        semanticBlockPreventsWastefulFrameAdmission();
        PerformanceSample performance = performance();
        System.out.printf(
                "G9_SELF_TEST_PASS frames=%d framesPerSecond=%d allocatedBytesPerFrame=%d elapsedNanos=%d%n",
                performance.frames(), performance.framesPerSecond(),
                performance.allocatedBytesPerFrame(), performance.elapsedNanos()
        );
    }

    private static void stagedHalfFrameConservation() {
        RtFrameRuntime.install(new ControlledGateway());
        try {
            stageRuntimeFrame();
            RtFrameGateSnapshot open = RtFrameRuntime.snapshot();
            check(open.capturesStaged() == 1L && open.stagedCaptureDebt() == 1L
                            && open.stagedCapturesConserved(),
                    "staged half-frame was not observable as exactly one owned debt: " + open);
            RtFrameRuntime.abortStaged();
            RtFrameGateSnapshot aborted = RtFrameRuntime.snapshot();
            check(aborted.capturesAborted() == 1L && aborted.stagedCaptureDebt() == 0L
                            && aborted.stagedCapturesConserved(),
                    "explicit abort did not close staged ownership: " + aborted);
            RtFrameRuntime.abortStaged();
            check(RtFrameRuntime.snapshot().capturesAborted() == 1L,
                    "idempotent fallback abort changed closed-frame accounting");
        } finally {
            RtFrameRuntime.close();
        }

        RtFrameRuntime.install(new ControlledGateway());
        try {
            stageRuntimeFrame();
            Thread wrongWriter = new Thread(RtFrameRuntime::commitStaged, "wrong-frame-committer");
            wrongWriter.start();
            try {
                wrongWriter.join();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("wrong-writer check was interrupted", exception);
            }
            RtFrameGateSnapshot rejected = RtFrameRuntime.snapshot();
            check(rejected.gateFailed() && rejected.capturesStaged() == 1L
                            && rejected.capturesCommitted() == 0L
                            && rejected.capturesAborted() == 1L
                            && rejected.stagedCaptureDebt() == 0L,
                    "wrong-thread commit leaked or misclassified the half-frame: " + rejected);
        } finally {
            RtFrameRuntime.close();
        }

        RtFrameRuntime.install(new ControlledGateway());
        try {
            stageRuntimeFrame();
            stageRuntimeFrame();
            RtFrameGateSnapshot duplicate = RtFrameRuntime.snapshot();
            check(duplicate.gateFailed() && duplicate.capturesStaged() == 1L
                            && duplicate.stagedCaptureDebt() == 1L,
                    "double stage replaced the predecessor or hid the causality failure: " + duplicate);
            RtFrameRuntime.abortStaged();
            check(RtFrameRuntime.snapshot().stagedCaptureDebt() == 0L,
                    "double-stage recovery did not close the original half-frame");
        } finally {
            RtFrameRuntime.close();
        }

        // Close must convert a still-open half-frame to an abort and leave no static state that
        // can poison the next client lifecycle. A clean re-install is the externally visible proof.
        RtFrameRuntime.install(new ControlledGateway());
        stageRuntimeFrame();
        RtFrameRuntime.close();
        RtFrameRuntime.install(new ControlledGateway());
        RtFrameRuntime.close();
    }

    private static void stageRuntimeFrame() {
        RtFrameRuntime.stage(
                1L, 1920, 1080, 0.0D, 64.0D, 0.0D,
                0.0F, 0.0F, -1.0F,
                1.0F, 0.0F, 0.0F,
                0.0F, 1.0F, 0.0F,
                70.0F,
                0.5F, 0.6F, 0.7F, 1.0F,
                0.0F, 128.0F, 0.0F, 128.0F,
                0xff80a0c0, 0.5F, 1.0F
        );
    }

    private static void exactDynamicHandoffHistoryRejectsAbaAndEviction() {
        RtFrameHandoffBuffer history = new RtFrameHandoffBuffer(4);
        for (long revision = 1L; revision <= 4L; revision++) {
            history.offer(handoffFrame(7L, revision));
        }
        check(history.exact(7L, 2L) != null,
                "exact dynamic handoff frame was not retained");
        history.discardBefore(7L, 2L);
        check(history.snapshot().size() == 3 && history.exact(7L, 1L) == null,
                "accepted dynamic revision did not release older immutable frames");
        check(history.exact(8L, 2L) == null,
                "same revision from another level epoch crossed the ABA boundary");

        history.offer(handoffFrame(7L, 5L));
        check(history.exact(7L, 1L) == null && history.snapshot().evictions() == 0L,
                "pruned history retained an overwritten frame or reported a false eviction");
        RtFrameHandoffBuffer saturated = new RtFrameHandoffBuffer(2);
        saturated.offer(handoffFrame(9L, 1L));
        saturated.offer(handoffFrame(9L, 2L));
        saturated.offer(handoffFrame(9L, 3L));
        check(saturated.exact(9L, 1L) == null && saturated.snapshot().evictions() == 1L,
                "bounded history overwrite was not an observable exact miss");
        history.offer(handoffFrame(8L, 1L));
        check(history.snapshot().size() == 1 && history.exact(7L, 5L) == null
                        && history.exact(8L, 1L) != null,
                "world transition retained an old-epoch handoff frame");

        boolean duplicateRejected = false;
        try {
            history.offer(handoffFrame(8L, 1L));
        } catch (IllegalStateException expected) {
            duplicateRejected = true;
        }
        check(duplicateRejected, "duplicate dynamic handoff identity was silently replaced");
        history.clear();
        check(history.snapshot().size() == 0, "frame handoff history did not clear");
    }

    private static RtFrameHandoffFrame handoffFrame(long levelEpoch, long revision) {
        return new RtFrameHandoffFrame(
                Thread.currentThread().threadId(), levelEpoch, revision, 1920, 1080,
                CAMERA, EnvironmentState.neutral(), LightmapState.fullIntensity(),
                DistanceFogState.disabled(), DepthProjectionState.unknown()
        );
    }

    private static void backpressureRetainsExactRequest() {
        ControlledGateway gateway = new ControlledGateway();
        gateway.rejectSubmitOnce = true;
        gateway.deferSubmitOnce = true;
        RtFrameCoordinator coordinator = new RtFrameCoordinator(gateway, 8);
        capture(coordinator, 7L);
        capture(coordinator, 7L);
        capture(coordinator, 7L);
        capture(coordinator, -1L);
        RtFrameGateSnapshot snapshot = coordinator.snapshot();
        check(snapshot.requestsBuilt() == 1L && snapshot.admissionBackpressure() == 1L
                        && snapshot.providerDeferred() == 1L && snapshot.framesScheduled() == 1L,
                "recoverable refusal rebuilt or lost the exact frame request: " + snapshot);
        check(gateway.firstRequest == gateway.lastRequest && gateway.lastRequest.sequence() == 0L,
                "retry changed immutable request identity or sequence");
        coordinator.close();
        RtFrameGateSnapshot closed = coordinator.snapshot();
        check(!closed.submitInFlight() && !closed.pollInFlight()
                        && closed.shutdownTransferredScheduledFrames() == 1L,
                "G9 close hid Provider-owned scheduled work: " + closed);
    }

    private static void exactDynamicRevisionIsSubmittedOnce() {
        ControlledGateway gateway = new ControlledGateway();
        RtFrameCoordinator coordinator = new RtFrameCoordinator(gateway, 8);
        captureDynamic(coordinator, 7L, 2L, 41L);
        captureDynamic(coordinator, 7L, 2L, 41L);
        captureDynamic(coordinator, 7L, 2L, 41L);
        RtFrameGateSnapshot first = coordinator.snapshot();
        check(first.requestsBuilt() == 1L && first.framesScheduled() == 1L
                        && first.lastOwnedEnvironmentLevelEpoch() == 2L
                        && first.lastOwnedEnvironmentRevision() == 41L,
                "one accepted dynamic revision was rebuilt or resubmitted: " + first);

        captureDynamic(coordinator, 8L, 2L, 42L);
        captureDynamic(coordinator, 8L, 2L, 42L);
        RtFrameGateSnapshot second = coordinator.snapshot();
        check(second.requestsBuilt() == 2L && second.framesScheduled() == 2L,
                "new accepted dynamic revision was not admitted exactly once: " + second);

        captureDynamic(coordinator, 9L, 3L, 1L);
        captureDynamic(coordinator, 9L, 3L, 1L);
        check(coordinator.snapshot().requestsBuilt() == 3L,
                "new level epoch did not establish a fresh handoff identity");
        captureDynamic(coordinator, 9L, 2L, 43L);
        check(coordinator.snapshot().gateFailed(),
                "old level epoch was accepted after the handoff advanced");
        coordinator.close();
    }

    private static void knownDepthProjectionIsForwardedToRequest() {
        ControlledGateway gateway = new ControlledGateway();
        RtFrameCoordinator coordinator = new RtFrameCoordinator(gateway, 8);
        DepthProjectionState projection = DepthProjectionState.vulkanPerspective(0.05F, 1024.0F);
        boolean owned = coordinator.capture(
                1920, 1080, CAMERA, EnvironmentState.neutral(), LightmapState.fullIntensity(),
                DistanceFogState.disabled(), 7L, 1L, RtFrameBlockReason.NONE, false,
                PRIMITIVE_BATCH, 301L, 1L, 1L, projection
        );
        RenderFrameRequest request = gateway.firstRequest;
        check(owned && request != null && request.sequence() == 0L
                        && request.width() == 1920 && request.height() == 1080
                        && request.depthProjection().equals(projection)
                        && request.depthProjection().known()
                        && request.depthProjection().nearPlane() == 0.05F
                        && request.depthProjection().farPlane() == 1024.0F,
                "synthetic frame oracle lost the exact depth projection contract: " + request);
        coordinator.close();
    }

    /**
     * Cross-stage contract oracle: an immutable G11 environment plus an accepted frame
     * publication must arrive at the API request unchanged. This deliberately exercises the
     * same mapper and coordinator path used by production, while keeping Provider execution
     * deterministic and independent of a native Vulkan device.
     */
    private static void crossStageSyntheticFrameOracle() {
        RtFrameEnvironmentSnapshot snapshot = new RtFrameEnvironmentSnapshot(
                41L, 9L, 3L, 31,
                new RtFrameEnvironmentSnapshot.Camera(
                        1920, 1080, 123L, 0.5F,
                        4.0D, 65.0D, -8.0D,
                        0.0F, 0.0F, -1.0F,
                        1.0F, 0.0F, 0.0F,
                        0.0F, 1.0F, 0.0F,
                        70.0F, 4, 0.0F, 0.0F, true, false
                ),
                new RtFrameEnvironmentSnapshot.Fog(
                        4, 0.2F, 0.3F, 0.4F, 1.0F,
                        -8.0F, 128.0F, 0.0F, 128.0F,
                        128.0F, 192.0F, 70.0F, 1024.0F
                ),
                new RtFrameEnvironmentSnapshot.Lightmap(
                        false, 1.0F, 1.0F, 1.0F, 1.0F, 1.0F,
                        1.0F, 1.0F, 1.0F, 1.0F, 1.0F, 1.0F,
                        1.0F, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F, 0.0F
                ),
                new RtFrameEnvironmentSnapshot.Sky(
                        0, false, 0.5F, 1.0F, 0.0F, 1.0F, 1.0F,
                        0, 0, 0x0080A0C0, 0.0F, 0.0F, 0.0F, 0x0080A0C0, 192.0F
                ),
                new RtFrameEnvironmentSnapshot.Weather(0.0F, 8, 0, 0)
        );
        RtFrameEnvironmentMapper.Mapped mapped = RtFrameEnvironmentMapper.map(
                snapshot, new RtFrameLightmapCompiler()
        );
        RtFramePrimitivePublication publication = new RtFramePrimitivePublication(
                401L, snapshot.revision(), 17L, PRIMITIVE_BATCH
        );
        ControlledGateway gateway = new ControlledGateway();
        RtFrameCoordinator coordinator = new RtFrameCoordinator(gateway, 8);
        boolean owned = coordinator.capture(
                mapped.width(), mapped.height(), mapped.camera(), mapped.environment(),
                mapped.lightmap(), mapped.fog(), 73L, 2L, RtFrameBlockReason.NONE, false,
                publication.batch(), publication.publicationId(), mapped.levelEpoch(),
                mapped.revision(), mapped.depthProjection()
        );
        RenderFrameRequest request = gateway.firstRequest;
        check(owned && request != null
                        && request.minimumSceneRevision() == 73L
                        && request.sequence() == 0L
                        && request.width() == mapped.width() && request.height() == mapped.height()
                        && request.camera().equals(mapped.camera())
                        && request.environment().equals(mapped.environment())
                        && request.lightmap().equals(mapped.lightmap())
                        && request.fog().equals(mapped.fog())
                        && request.primitiveBatch() == publication.batch()
                        && request.depthProjection().equals(mapped.depthProjection())
                        && request.depthProjection().nearPlane() == 0.05F
                        && request.depthProjection().farPlane() == 1024.0F,
                "cross-stage synthetic frame oracle diverged before Provider submission: " + request
        );
        coordinator.close();
    }

    private static void primitivePublicationSubmissionConservation() {
        ControlledGateway gateway = new ControlledGateway();
        gateway.rejectSubmitOnce = true;
        gateway.deferSubmitOnce = true;
        RecordingPrimitiveCommitSink sink = new RecordingPrimitiveCommitSink();
        RtFrameCoordinator coordinator = new RtFrameCoordinator(
                gateway, RtFrameLeaseSink.unavailable(), sink, 8
        );

        capture(coordinator, 7L, PRIMITIVE_BATCH, 101L);
        check(sink.submittedCount == 0 && sink.discardedCount == 0,
                "recoverable admission refusal acknowledged a primitive publication");
        capture(coordinator, 7L, PRIMITIVE_BATCH, 101L);
        check(sink.submittedCount == 0 && sink.discardedCount == 0,
                "an in-flight deferred attempt acknowledged a primitive publication");
        capture(coordinator, 7L, PRIMITIVE_BATCH, 101L);
        check(sink.submittedCount == 0 && sink.discardedCount == 0,
                "Provider deferred advanced primitive motion history");
        capture(coordinator, -1L);

        check(gateway.firstRequest == gateway.lastRequest
                        && gateway.firstRequest.primitiveBatch() == PRIMITIVE_BATCH,
                "retry changed immutable request or frame primitive batch identity");
        check(sink.submittedCount == 1 && sink.lastSubmittedId == 101L
                        && sink.discardedCount == 0,
                "scheduled frame did not acknowledge its exact primitive publication once");
        coordinator.close();
        check(sink.submittedCount == 1 && sink.discardedCount == 0,
                "close discarded a primitive publication already submitted");
    }

    private static void primitivePublicationDiscardConservation() {
        ControlledGateway blockedGateway = new ControlledGateway();
        blockedGateway.rejectSubmitOnce = true;
        RecordingPrimitiveCommitSink blockedSink = new RecordingPrimitiveCommitSink();
        RtFrameCoordinator blocked = new RtFrameCoordinator(
                blockedGateway, RtFrameLeaseSink.unavailable(), blockedSink, 8
        );
        capture(blocked, 8L, PRIMITIVE_BATCH, 201L);
        capture(blocked, 8L, true);
        check(blockedSink.submittedCount == 0 && blockedSink.discardedCount == 1
                        && blockedSink.lastDiscardedId == 201L
                        && !blocked.snapshot().preparedRequest(),
                "semantic block did not discard the exact prepared publication");
        blocked.close();
        check(blockedSink.discardedCount == 1,
                "close discarded a semantic-cancelled publication twice");

        ControlledGateway failedGateway = new ControlledGateway();
        failedGateway.terminalRejectSubmitOnce = RtLifecycleFailureCode.PROVIDER_STATE_REJECTED;
        RecordingPrimitiveCommitSink failedSink = new RecordingPrimitiveCommitSink();
        RtFrameCoordinator failed = new RtFrameCoordinator(
                failedGateway, RtFrameLeaseSink.unavailable(), failedSink, 8
        );
        capture(failed, 9L, PRIMITIVE_BATCH, 202L);
        check(failed.snapshot().gateFailed() && !failed.snapshot().preparedRequest()
                        && failedSink.submittedCount == 0 && failedSink.discardedCount == 1
                        && failedSink.lastDiscardedId == 202L,
                "terminal admission failure retained or mis-acknowledged a publication");
        failed.close();
        check(failedSink.discardedCount == 1,
                "close discarded a terminally failed publication twice");

        ControlledGateway closeGateway = new ControlledGateway();
        closeGateway.rejectSubmitOnce = true;
        RecordingPrimitiveCommitSink closeSink = new RecordingPrimitiveCommitSink();
        RtFrameCoordinator closing = new RtFrameCoordinator(
                closeGateway, RtFrameLeaseSink.unavailable(), closeSink, 8
        );
        capture(closing, 10L, PRIMITIVE_BATCH, 203L);
        closing.close();
        check(closeSink.submittedCount == 0 && closeSink.discardedCount == 1
                        && closeSink.lastDiscardedId == 203L
                        && !closing.snapshot().preparedRequest(),
                "close did not discard its exact unscheduled primitive publication");
    }

    private static void matchingLeaseClosesAndCommitsCausality() {
        ControlledGateway gateway = new ControlledGateway();
        RtFrameCoordinator coordinator = new RtFrameCoordinator(gateway, 8);
        capture(coordinator, 11L);
        capture(coordinator, 11L);
        gateway.nextLease = new FakeLease(91L, 0L, 11L);
        capture(coordinator, 11L);
        capture(coordinator, 11L);
        RtFrameGateSnapshot snapshot = coordinator.snapshot();
        check(snapshot.completedLeases() == 1L && snapshot.leasesClosed() == 1L
                        && snapshot.lastCompletedSequence() == 0L
                        && snapshot.lastRenderedSceneRevision() == 11L
                        && snapshot.scheduledDebt() <= 2 && !snapshot.gateFailed(),
                "matching completed lease did not close and commit exact causality: " + snapshot);
        coordinator.close();
    }

    private static void mismatchedRenderedRevisionFailsClosed() {
        ControlledGateway gateway = new ControlledGateway();
        RtFrameCoordinator coordinator = new RtFrameCoordinator(gateway, 8);
        capture(coordinator, 20L);
        capture(coordinator, 20L);
        FakeLease stale = new FakeLease(92L, 0L, 19L);
        gateway.nextLease = stale;
        capture(coordinator, 20L);
        capture(coordinator, 20L);
        RtFrameGateSnapshot snapshot = coordinator.snapshot();
        check(snapshot.gateFailed()
                        && snapshot.lastFailureCode() == RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION
                        && snapshot.completedLeases() == 0L && stale.state() == GpuFrameLease.LeaseState.CLOSED,
                "old-world lease was accepted or leaked: " + snapshot);
        coordinator.close();
    }

    private static void closeDrainsCompletedPollLease() {
        ControlledGateway gateway = new ControlledGateway();
        RtFrameCoordinator coordinator = new RtFrameCoordinator(gateway, 8);
        capture(coordinator, 30L);
        capture(coordinator, 30L);
        FakeLease lease = new FakeLease(93L, 0L, 30L);
        gateway.nextLease = lease;
        capture(coordinator, 30L);
        coordinator.close();
        check(lease.state() == GpuFrameLease.LeaseState.CLOSED
                        && coordinator.snapshot().leasesClosed() == 1L
                        && !coordinator.snapshot().pollInFlight(),
                "G9 close abandoned a completed poll lease");
    }

    private static void semanticBlockPreventsWastefulFrameAdmission() {
        ControlledGateway gateway = new ControlledGateway();
        RtFrameCoordinator coordinator = new RtFrameCoordinator(gateway, 8);
        for (int index = 0; index < 4; index++) capture(coordinator, 40L, true);
        RtFrameGateSnapshot blocked = coordinator.snapshot();
        check(blocked.requestsBuilt() == 0L && blocked.submissionsAdmitted() == 0L
                        && blocked.framesScheduled() == 0L && blocked.semanticBlockedSkips() == 4L
                        && gateway.firstRequest == null,
                "semantic blocker still admitted disposable RT frames: " + blocked);

        capture(coordinator, 40L, false);
        capture(coordinator, 40L, false);
        RtFrameGateSnapshot resumed = coordinator.snapshot();
        check(resumed.requestsBuilt() >= 1L && resumed.framesScheduled() == 1L
                        && resumed.lastScheduledSequence() == 0L && !resumed.gateFailed(),
                "frame admission did not resume cleanly after semantic readiness: " + resumed);
        coordinator.close();
    }

    private static PerformanceSample performance() {
        performance(2_048, 0L, Long.MAX_VALUE);
        return performance(8_192, 40_000L, 4_096L);
    }

    private static PerformanceSample performance(
            int frames,
            long minimumFramesPerSecond,
            long maximumAllocatedBytesPerFrame
    ) {
        ControlledGateway gateway = new ControlledGateway();
        gateway.autoLease = true;
        RtFrameCoordinator coordinator = new RtFrameCoordinator(gateway, 1 << 12);
        ThreadMXBean allocation = allocationBean();
        long threadId = Thread.currentThread().threadId();
        long allocatedBefore = allocation == null ? 0L : allocation.getThreadAllocatedBytes(threadId);
        long started = System.nanoTime();
        while (coordinator.completedLeaseCount() < frames) {
            capture(coordinator, 1L);
        }
        long elapsed = System.nanoTime() - started;
        long allocated = allocation == null ? 0L
                : allocation.getThreadAllocatedBytes(threadId) - allocatedBefore;
        RtFrameGateSnapshot snapshot = coordinator.snapshot();
        long framesPerSecond = frames * 1_000_000_000L / elapsed;
        long allocatedPerFrame = allocated / frames;
        check(framesPerSecond >= minimumFramesPerSecond,
                "G9 coordinator throughput below gate: " + framesPerSecond);
        check(allocation == null || allocatedPerFrame <= maximumAllocatedBytesPerFrame,
                "G9 coordinator allocation above gate: " + allocatedPerFrame);
        check(!snapshot.gateFailed() && snapshot.completedLeases() == snapshot.leasesClosed()
                        && snapshot.scheduledDebt() <= 2,
                "G9 performance run retained lease/debt or failed: " + snapshot);
        coordinator.close();
        return new PerformanceSample(frames, elapsed, framesPerSecond, allocatedPerFrame);
    }

    private static void capture(RtFrameCoordinator coordinator, long acceptedRevision) {
        capture(coordinator, acceptedRevision, false);
    }

    private static void capture(
            RtFrameCoordinator coordinator,
            long acceptedRevision,
            boolean semanticBlocked
    ) {
        coordinator.capture(
                1920, 1080, CAMERA, EnvironmentState.neutral(), LightmapState.fullIntensity(),
                DistanceFogState.disabled(),
                acceptedRevision, 1L, semanticBlocked, false
        );
    }

    private static void captureDynamic(
            RtFrameCoordinator coordinator,
            long acceptedRevision,
            long environmentLevelEpoch,
            long environmentRevision
    ) {
        coordinator.capture(
                1920, 1080, CAMERA, EnvironmentState.neutral(), LightmapState.fullIntensity(),
                DistanceFogState.disabled(), acceptedRevision, 1L, RtFrameBlockReason.NONE,
                false, FramePrimitiveBatch.empty(), 0L,
                environmentLevelEpoch, environmentRevision
        );
    }

    private static void capture(
            RtFrameCoordinator coordinator,
            long acceptedRevision,
            FramePrimitiveBatch primitiveBatch,
            long publicationId
    ) {
        coordinator.capture(
                1920, 1080, CAMERA, EnvironmentState.neutral(), LightmapState.fullIntensity(),
                DistanceFogState.disabled(), acceptedRevision, 1L, RtFrameBlockReason.NONE,
                false, primitiveBatch, publicationId
        );
    }

    private static ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (!(bean instanceof ThreadMXBean allocation) || !allocation.isThreadAllocatedMemorySupported()) {
            return null;
        }
        if (!allocation.isThreadAllocatedMemoryEnabled()) allocation.setThreadAllocatedMemoryEnabled(true);
        return allocation;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record PerformanceSample(
            long frames, long elapsedNanos, long framesPerSecond, long allocatedBytesPerFrame
    ) {
    }

    private static final class ControlledGateway implements RtFrameGateway {
        private boolean rejectSubmitOnce;
        private boolean deferSubmitOnce;
        private boolean autoLease;
        private RtLifecycleFailureCode terminalRejectSubmitOnce = RtLifecycleFailureCode.NONE;
        private RenderFrameRequest firstRequest;
        private RenderFrameRequest lastRequest;
        private FakeLease nextLease;
        private long lastScheduledSequence = -1L;
        private long lastScheduledRevision = -1L;

        @Override
        public Ticket<RayTracingRenderer.FrameSubmissionAttempt> submit(RenderFrameRequest request) {
            if (firstRequest == null) firstRequest = request;
            lastRequest = request;
            if (terminalRejectSubmitOnce != RtLifecycleFailureCode.NONE) {
                RtLifecycleFailureCode rejection = terminalRejectSubmitOnce;
                terminalRejectSubmitOnce = RtLifecycleFailureCode.NONE;
                return ImmediateTicket.rejected(rejection);
            }
            if (rejectSubmitOnce) {
                rejectSubmitOnce = false;
                return ImmediateTicket.rejected(RtLifecycleFailureCode.COMMAND_QUEUE_FULL);
            }
            if (deferSubmitOnce) {
                deferSubmitOnce = false;
                return ImmediateTicket.completed(new RayTracingRenderer.FrameSubmissionDeferred(
                        SubmissionDeferralReason.RESOURCE_PRESSURE, "pressure"));
            }
            lastScheduledSequence = request.sequence();
            lastScheduledRevision = request.minimumSceneRevision();
            return ImmediateTicket.completed(new RayTracingRenderer.FrameSubmitted(
                    RayTracingRenderer.FrameSubmissionResult.accepted(
                            request.sequence(), request.minimumSceneRevision(), Set.of()
                    )
            ));
        }

        @Override
        public Ticket<VulkanFrameInterop.FramePollResult> pollCompleted() {
            FakeLease lease = nextLease;
            nextLease = null;
            if (lease == null && autoLease && lastScheduledSequence >= 0L) {
                lease = new FakeLease(
                        lastScheduledSequence + 1L, lastScheduledSequence, lastScheduledRevision
                );
            }
            return ImmediateTicket.completed(lease == null
                    ? VulkanFrameInterop.FrameNotReady.INSTANCE
                    : new VulkanFrameInterop.FrameAvailable(lease));
        }
    }

    private static final class RecordingPrimitiveCommitSink
            implements RtFramePrimitiveCommitSink {
        private int submittedCount;
        private int discardedCount;
        private long lastSubmittedId;
        private long lastDiscardedId;

        @Override
        public void submitted(long publicationId) {
            submittedCount++;
            lastSubmittedId = publicationId;
        }

        @Override
        public void discarded(long publicationId) {
            discardedCount++;
            lastDiscardedId = publicationId;
        }
    }

    private static final class ImmediateTicket<T> implements RtFrameGateway.Ticket<T> {
        private final boolean accepted;
        private final T result;
        private final RtLifecycleFailureCode rejection;

        private ImmediateTicket(boolean accepted, T result, RtLifecycleFailureCode rejection) {
            this.accepted = accepted;
            this.result = result;
            this.rejection = rejection;
        }

        static <T> ImmediateTicket<T> completed(T result) {
            return new ImmediateTicket<>(true, result, RtLifecycleFailureCode.NONE);
        }

        static <T> ImmediateTicket<T> rejected(RtLifecycleFailureCode rejection) {
            return new ImmediateTicket<>(false, null, rejection);
        }

        @Override public boolean accepted() { return accepted; }
        @Override public RtLifecycleFailureCode rejection() { return rejection; }
        @Override public boolean isDone() { return accepted; }
        @Override public T resultNow() { return result; }
        @Override public Throwable failureNow() { return null; }
        @Override public RtLifecycleFailureCode completionFailureCode() { return RtLifecycleFailureCode.NONE; }
    }

    private static final class FakeLease implements GpuFrameLease {
        private final FrameDescriptor descriptor;
        private LeaseState state = LeaseState.ACTIVE;

        private FakeLease(long resourceId, long frameSequence, long renderedRevision) {
            descriptor = FrameDescriptor.builder()
                    .resourceId(resourceId)
                    .frameSequence(frameSequence)
                    .renderedSceneRevision(renderedRevision)
                    .extent(1920, 1080)
                    .format(new VulkanFormat(37))
                    .imageType(new VulkanImageType(1))
                    .imageTiling(new VulkanImageTiling(1))
                    .imageUsage(new VulkanImageUsage(16))
                    .imageCreateFlags(new VulkanImageCreateFlags(0))
                    .imageLayout(new VulkanImageLayout(1))
                    .mipLevels(1)
                    .arrayLayers(1)
                    .sampleCount(new VulkanSampleCount(1))
                    .sharingMode(new VulkanSharingMode(0))
                    .producerQueueFamily(new VulkanQueueFamily(0))
                    .memoryTypeIndex(0)
                    .allocationSize(8_294_400L)
                    .allocationOffset(0L)
                    .dedicatedAllocation(true)
                    .build();
        }

        @Override public FrameDescriptor descriptor() { return descriptor; }
        @Override public GpuFrameLease.ExportedNativeHandle<VulkanMemoryHandleType> memoryHandle() {
            throw new UnsupportedOperationException("G9 never imports the lease");
        }
        @Override public Optional<AcquireSignal> acquireSignal() { return Optional.empty(); }
        @Override public ConsumerCompletionCapabilities consumerCompletionCapabilities() {
            return ConsumerCompletionCapabilities.cpuOnly();
        }
        @Override public void release(ConsumerCompletion completion) {
            throw new UnsupportedOperationException("G9 does not submit consumer GPU work");
        }
        @Override public LeaseState state() { return state; }
        @Override public void close() {
            if (state != LeaseState.ACTIVE) throw new IllegalStateException("lease closed twice");
            state = LeaseState.CLOSED;
        }
    }
}
