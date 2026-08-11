package top.ceroxe.mcvulkanrt.integration.lifecycle;

import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.RayTracingRendererConfig;
import top.ceroxe.rt.renderer.api.SceneTransaction;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.ArrayList;
import java.util.List;

final class RtLifecycleFailureSelfTestCases {
    private RtLifecycleFailureSelfTestCases() {
    }

    static void runAll() throws Exception {
        invalidHostInputsAreRejected();
        cpuReadbackIsForcedOff();
        openUsesOneAuthoritativeHealthObservation();
        structuredReporterFollowsRealStateTransitions();
        readyApplySubmitAndIdempotentClose();
        closeBeforeStart();
        nullProviderIsRejected();
        missingInteropCleansOpen();
        inconsistentOpenCleansOpen();
        failedOpenCleanupCannotReportClean();
        revisionContractMismatchFreezesLane();
        nullProviderResultFreezesLane();
        terminalProviderStateFreezesLane();
        outstandingLeaseDebtFailsCloseGate();
        closeExceptionFailsCloseGate();
    }

    private static void structuredReporterFollowsRealStateTransitions() throws Exception {
        List<String> messages = new ArrayList<>();
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        RtRendererLifecycle lifecycle = new RtRendererLifecycle(
                ignored -> renderer,
                RayTracingRendererConfig.expertBuilder().build(),
                8,
                new RtLifecycleTrace(64),
                true,
                new RtLifecycleReporter(messages::add)
        );
        RtLifecycleTestSupport.start(lifecycle);
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT),
                "reported lifecycle did not close cleanly");
        RtLifecycleTestSupport.require(messages.size() == 2,
                "clean lifecycle did not emit exactly READY and CLOSED evidence: " + messages);
        requireStructuredMarker(messages.get(0), "state=READY", "worker=true", "cleanup=false");
        requireStructuredMarker(messages.get(1), "state=CLOSED", "worker=false", "cleanup=true");
    }

    private static void requireStructuredMarker(String message, String... expectedFields) {
        RtLifecycleTestSupport.require(message.startsWith("MCVulkanRT G1 renderer lifecycle "),
                "G1 lifecycle marker prefix changed: " + message);
        for (String field : expectedFields) {
            RtLifecycleTestSupport.require(message.contains(field),
                    "G1 lifecycle marker omitted " + field + ": " + message);
        }
        for (String field : List.of("epoch=", "provider=", "failureCode=", "queue=", "inFlight=",
                "lease=", "nativeCleanup=", "recovery=", "interop=", "worker=", "cleanup=",
                "traceOverwritten=", "traceDropped=")) {
            RtLifecycleTestSupport.require(message.contains(field),
                    "G1 lifecycle marker omitted structured field " + field + ": " + message);
        }
    }

    private static void openUsesOneAuthoritativeHealthObservation() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 8, 64, true);
        RtLifecycleSnapshot opened = RtLifecycleTestSupport.start(lifecycle);
        RtLifecycleTestSupport.require(opened.state() == RtLifecycleState.READY,
                "single-observation open did not become READY");
        RtLifecycleTestSupport.require(renderer.healthObservationCount() == 1,
                "renderer open sampled health more than once before publishing READY");
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT),
                "single-observation lifecycle did not close cleanly");
    }

    private static void cpuReadbackIsForcedOff() throws Exception {
        AtomicBoolean gpuOnlyConfigObserved = new AtomicBoolean();
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        RtRendererLifecycle lifecycle = new RtRendererLifecycle(
                config -> {
                    gpuOnlyConfigObserved.set(!config.cpuFrameReadbackEnabled());
                    return renderer;
                },
                RayTracingRendererConfig.expertBuilder().build(),
                8,
                new RtLifecycleTrace(64),
                true
        );
        RtLifecycleTestSupport.start(lifecycle);
        RtLifecycleTestSupport.require(gpuOnlyConfigObserved.get(),
                "lifecycle allowed CPU frame readback into the Provider config");
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT),
                "GPU-only config test did not close cleanly");
    }

    private static void invalidHostInputsAreRejected() {
        expectThrows(IllegalArgumentException.class, () -> new RtLifecycleTrace(63));
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        expectThrows(IllegalArgumentException.class,
                () -> RtLifecycleTestSupport.lifecycle(renderer, 1, 64, true));
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 2, 64, true);
        expectThrows(NullPointerException.class, () -> lifecycle.apply(null));
        expectThrows(NullPointerException.class, () -> lifecycle.trySubmit(null));
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT),
                "invalid-input lifecycle did not close cleanly");
    }

    private static void readyApplySubmitAndIdempotentClose() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 32, 256, true);
        RtLifecycleSnapshot started = RtLifecycleTestSupport.start(lifecycle);
        RtLifecycleTestSupport.require(started.state() == RtLifecycleState.READY, "lifecycle did not become READY");
        RtLifecycleTestSupport.require(started.providerStatus() == RtProviderStatus.READY, "provider was not READY");
        RtLifecycleTestSupport.require(started.vulkanInteropAvailable(), "Vulkan interop evidence was absent");

        RayTracingRenderer.SceneUpdateResult update = RtLifecycleTestSupport.await(
                lifecycle.apply(SceneTransaction.empty(7L))
        );
        RtLifecycleTestSupport.require(update.acceptedSceneRevision() == 7L, "accepted revision changed");
        RtLifecycleSnapshot afterApply = lifecycle.snapshot();
        RtLifecycleTestSupport.require(afterApply.completedCommands() == 1L && afterApply.inFlight() == 0,
                "completion became visible before host command evidence committed");
        RayTracingRenderer.FrameSubmissionAttempt attempt = RtLifecycleTestSupport.await(
                lifecycle.trySubmit(RtLifecycleTestSupport.frame(11L, 7L))
        );
        RtLifecycleTestSupport.require(attempt instanceof RayTracingRenderer.FrameSubmitted, "frame was not submitted");

        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "clean close failed");
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "repeated close failed");
        RtLifecycleTestSupport.require(renderer.closeCount() == 1, "Provider close was invoked more than once");
        RtLifecycleSnapshot closed = lifecycle.snapshot();
        RtLifecycleTestSupport.require(closed.cleanupComplete(), "clean close did not prove cleanup");
        RtLifecycleTestSupport.require(closed.outstandingGpuFrameLeases() == 0, "clean close retained lease debt");
    }

    private static void closeBeforeStart() {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 2, 64, true);
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "NEW close failed");
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "NEW repeated close failed");
        RtLifecycleTestSupport.require(renderer.closeCount() == 0, "unopened Provider was closed");
    }

    private static void missingInteropCleansOpen() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(false);
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 8, 64, true);
        RtLifecycleSnapshot failed = RtLifecycleTestSupport.start(lifecycle);
        requireFailure(failed, RtLifecycleFailureCode.VULKAN_INTEROP_MISSING);
        RtLifecycleTestSupport.require(renderer.closeCount() == 1, "missing-interop open did not close Provider");
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "cleaned open failure did not close cleanly");
    }

    private static void nullProviderIsRejected() throws Exception {
        RtRendererLifecycle lifecycle = new RtRendererLifecycle(
                ignored -> null,
                RayTracingRendererConfig.expertBuilder().build(),
                8,
                new RtLifecycleTrace(64),
                true
        );
        requireFailure(RtLifecycleTestSupport.start(lifecycle), RtLifecycleFailureCode.OPEN_RETURNED_NULL);
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT),
                "null Provider failure did not close cleanly");
    }

    private static void inconsistentOpenCleansOpen() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        renderer.mismatchHealthAtOpen();
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 8, 64, true);
        RtLifecycleSnapshot failed = RtLifecycleTestSupport.start(lifecycle);
        requireFailure(failed, RtLifecycleFailureCode.OPEN_FAILED);
        RtLifecycleTestSupport.require(renderer.closeCount() == 1, "inconsistent open did not close Provider");
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "cleaned mismatch did not close cleanly");
    }

    private static void failedOpenCleanupCannotReportClean() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        renderer.mismatchHealthAtOpen();
        renderer.leaveCloseDebt();
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 8, 64, true);
        RtLifecycleSnapshot failed = RtLifecycleTestSupport.start(lifecycle);
        requireFailure(failed, RtLifecycleFailureCode.OPEN_FAILURE_CLEANUP_FAILED);
        RtLifecycleTestSupport.require(!lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "unknown open cleanup reported clean");
        RtLifecycleTestSupport.require(!lifecycle.snapshot().cleanupComplete(), "cleanup debt was hidden");
    }

    private static void revisionContractMismatchFreezesLane() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        renderer.contractMismatchOnApply();
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 8, 128, true);
        RtLifecycleTestSupport.start(lifecycle);
        RtCommandAdmission<RayTracingRenderer.SceneUpdateResult> admitted = lifecycle.apply(SceneTransaction.empty(1L));
        RtLifecycleTestSupport.require(admitted.accepted(), "contract test command was not admitted");
        RtLifecycleException commandFailure = RtLifecycleTestSupport.awaitFailure(admitted.completion());
        RtLifecycleTestSupport.require(
                commandFailure.failureCode() == RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                "contract failure completion lost its stable code"
        );
        requireFailure(lifecycle.snapshot(), RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION);
        RtLifecycleTestSupport.require(
                lifecycle.apply(SceneTransaction.empty(2L)).failureCode()
                        == RtLifecycleFailureCode.PROVIDER_TERMINAL_FAILURE,
                "contract violation did not freeze new admission"
        );
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "contract failure leaked resources");
    }

    private static void terminalProviderStateFreezesLane() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        renderer.terminalFailureOnApply();
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 8, 128, true);
        RtLifecycleTestSupport.start(lifecycle);
        RtCommandAdmission<RayTracingRenderer.SceneUpdateResult> admitted = lifecycle.apply(SceneTransaction.empty(1L));
        RtLifecycleException commandFailure = RtLifecycleTestSupport.awaitFailure(admitted.completion());
        RtLifecycleTestSupport.require(
                commandFailure.failureCode() == RtLifecycleFailureCode.PROVIDER_DEVICE_FAILURE,
                "device failure completion lost its stable code"
        );
        requireFailure(lifecycle.snapshot(), RtLifecycleFailureCode.PROVIDER_TERMINAL_FAILURE);
        RtLifecycleTestSupport.require(!lifecycle.trySubmit(RtLifecycleTestSupport.frame(1L, 0L)).accepted(),
                "terminal Provider still accepted a frame");
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "terminal failure leaked resources");
    }

    private static void nullProviderResultFreezesLane() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        renderer.nullResultOnApply();
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 8, 128, true);
        RtLifecycleTestSupport.start(lifecycle);
        RtCommandAdmission<RayTracingRenderer.SceneUpdateResult> admitted =
                lifecycle.apply(SceneTransaction.empty(1L));
        RtLifecycleException commandFailure = RtLifecycleTestSupport.awaitFailure(admitted.completion());
        RtLifecycleTestSupport.require(
                commandFailure.failureCode() == RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                "null-result completion lost its stable code"
        );
        requireFailure(lifecycle.snapshot(), RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION);
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT),
                "null result contract failure leaked resources");
    }

    private static void outstandingLeaseDebtFailsCloseGate() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        renderer.outstandingLeases(1);
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 8, 64, true);
        RtLifecycleTestSupport.start(lifecycle);
        RtLifecycleTestSupport.require(!lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "pre-close lease debt reported clean");
        requireFailure(lifecycle.snapshot(), RtLifecycleFailureCode.OUTSTANDING_GPU_FRAME_LEASES);
    }

    private static void closeExceptionFailsCloseGate() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        renderer.failClose();
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 8, 64, true);
        RtLifecycleTestSupport.start(lifecycle);
        RtLifecycleTestSupport.require(!lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "close exception reported clean");
        requireFailure(lifecycle.snapshot(), RtLifecycleFailureCode.CLOSE_FAILED);
    }

    private static void requireFailure(RtLifecycleSnapshot snapshot, RtLifecycleFailureCode expected) {
        RtLifecycleTestSupport.require(snapshot.state() == RtLifecycleState.FAILED
                        || snapshot.state() == RtLifecycleState.CLOSED,
                "failure snapshot had invalid state: " + snapshot.state());
        RtLifecycleTestSupport.require(snapshot.activeFailure().code() == expected,
                "expected " + expected + " but got " + snapshot.activeFailure().code());
    }

    private static void expectThrows(Class<? extends Throwable> expected, ThrowingAction action) {
        try {
            action.run();
            throw new AssertionError("expected " + expected.getName());
        } catch (Throwable failure) {
            if (!expected.isInstance(failure)) {
                throw new AssertionError("expected " + expected.getName() + " but got " + failure, failure);
            }
        }
    }

    @FunctionalInterface
    private interface ThrowingAction {
        void run() throws Exception;
    }
}
