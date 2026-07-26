package top.ceroxe.mcvulkanrt.integration.lifecycle;

import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.RayTracingRendererConfig;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;

import java.time.Duration;
import java.util.concurrent.TimeoutException;

final class RtLifecycleTestSupport {
    static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final CameraState CAMERA = CameraState.lookAt(0.0, 0.0, 0.0, 0.0, 0.0, -1.0)
            .verticalFieldOfViewDegrees(70.0)
            .aspectRatio(16.0 / 9.0)
            .build();

    private RtLifecycleTestSupport() {
    }

    static RtRendererLifecycle lifecycle(
            FakeRayTracingRenderer renderer,
            int commandCapacity,
            int traceCapacity,
            boolean requireInterop
    ) {
        RayTracingRendererConfig config = RayTracingRendererConfig.defaults().toBuilder()
                .cpuFrameReadbackEnabled(false)
                .build();
        return new RtRendererLifecycle(
                ignored -> renderer,
                config,
                commandCapacity,
                new RtLifecycleTrace(traceCapacity),
                requireInterop
        );
    }

    static RtLifecycleSnapshot start(RtRendererLifecycle lifecycle) throws Exception {
        return lifecycle.startAsync().await(TIMEOUT);
    }

    static RenderFrameRequest frame(long sequence, long minimumSceneRevision) {
        return RenderFrameRequest.builder(sequence, 1920, 1080, CAMERA)
                .minimumSceneRevision(minimumSceneRevision)
                .build();
    }

    static <T> T await(RtCommandAdmission<T> admission) throws Exception {
        require(admission.accepted(), "command was unexpectedly rejected: " + admission.failureCode());
        return admission.completion().await(TIMEOUT);
    }

    static RtLifecycleException awaitFailure(RtCompletion<?> completion) throws Exception {
        try {
            completion.await(TIMEOUT);
            throw new AssertionError("command unexpectedly succeeded");
        } catch (RtLifecycleException expected) {
            require(completion.failureNow().isPresent(), "failed completion lost its cause");
            return expected;
        } catch (TimeoutException timeout) {
            throw new AssertionError("failed command did not complete", timeout);
        }
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
