package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.CpuFrame;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;
import top.ceroxe.rt.renderer.api.RendererDiagnostics;
import top.ceroxe.rt.renderer.api.RendererHealth;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.SubmissionRejectedException;
import net.minecraft.client.renderer.state.level.CameraRenderState;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Deterministic, hardware-free checks for the bridge temporal boundary. */
public final class RendererTimelineSelfTest {
    private RendererTimelineSelfTest() {
    }

    public static void main(String[] ignoredArguments) {
        cameraAdapterRejectsTransitionalProjection();
        deferredAdmissionDoesNotConsumeSequence();
        rejectedSceneAdmissionRetriesTheSameRevision();
        scenePublicationWaitsForFrameAdmission();
        sceneAndProviderRevisionsMustMatchExactly();
        System.out.println("Renderer timeline self-test passed.");
    }

    private static void cameraAdapterRejectsTransitionalProjection() {
        CameraRenderState camera = new CameraRenderState();
        camera.initialized = true;
        require(MinecraftCameraAdapter.adapt(camera).isEmpty(),
                "identity projection was accepted as a world camera");

        camera.projectionMatrix.perspective(
                (float) Math.toRadians(70.0),
                16.0F / 9.0F,
                0.05F,
                1024.0F
        );
        require(MinecraftCameraAdapter.adapt(camera).isPresent(),
                "valid perspective camera was rejected");
    }

    private static void deferredAdmissionDoesNotConsumeSequence() {
        RendererTimeline timeline = new RendererTimeline();
        FakeRenderer renderer = new FakeRenderer();
        require(timeline.tryApply(renderer, SceneTransaction.builder(1L).resetScene().build()),
                "initial scene transaction was rejected");

        renderer.deferNextFrame = true;
        require(!timeline.trySubmit(renderer, 1280, 720, camera()),
                "deferred attempt was reported as submitted");
        require(timeline.acceptedFrameSequence() == -1L,
                "deferred attempt consumed a frame sequence");

        require(timeline.trySubmit(renderer, 1280, 720, camera()),
                "retry was not accepted");
        require(timeline.trySubmit(renderer, 1280, 720, camera()),
                "second frame was not accepted");
        require(renderer.requestedSequences.equals(List.of(0L, 0L, 1L)),
                "deferred retry did not reuse its logical sequence: " + renderer.requestedSequences);
        require(renderer.minimumSceneRevisions.equals(List.of(1L, 1L, 1L)),
                "frame requests lost the accepted scene dependency");
    }

    private static void rejectedSceneAdmissionRetriesTheSameRevision() {
        RendererTimeline timeline = new RendererTimeline();
        FakeRenderer renderer = new FakeRenderer();
        require(timeline.tryApply(renderer, SceneTransaction.builder(1L).resetScene().build()),
                "initial scene transaction was rejected");

        SceneTransaction pending = SceneTransaction.empty(2L);
        renderer.rejectNextScene = true;
        require(!timeline.tryApply(renderer, pending),
                "recoverable scene refusal was reported as accepted");
        require(timeline.acceptedSceneRevision() == 1L,
                "recoverable scene refusal consumed a revision");
        require(timeline.tryApply(renderer, pending),
                "same-revision scene retry was not accepted");
        require(renderer.requestedSceneRevisions.equals(List.of(1L, 2L, 2L)),
                "scene retry did not preserve its logical revision: "
                        + renderer.requestedSceneRevisions);
    }

    private static void scenePublicationWaitsForFrameAdmission() {
        RendererTimeline timeline = new RendererTimeline();
        FakeRenderer renderer = new FakeRenderer();
        require(timeline.tryApply(renderer, SceneTransaction.builder(1L).resetScene().build()),
                "initial scene transaction was rejected");
        require(!timeline.acceptedSceneHasSubmittedFrame(),
                "newly accepted scene was considered frame-visible before admission");

        renderer.deferNextFrame = true;
        require(!timeline.trySubmit(renderer, 640, 360, camera()),
                "synthetic deferred frame was accepted");
        require(!timeline.acceptedSceneHasSubmittedFrame(),
                "deferred frame incorrectly released scene publication");

        require(timeline.trySubmit(renderer, 640, 360, camera()),
                "current scene did not admit its visibility frame");
        require(timeline.acceptedSceneHasSubmittedFrame(),
                "accepted frame did not release the next scene publication");

        require(timeline.tryApply(renderer, SceneTransaction.empty(2L)),
                "second scene transaction was rejected");
        require(!timeline.acceptedSceneHasSubmittedFrame(),
                "older frame admission incorrectly covered a newer scene revision");
    }

    private static void sceneAndProviderRevisionsMustMatchExactly() {
        RendererTimeline timeline = new RendererTimeline();
        FakeRenderer renderer = new FakeRenderer();
        require(timeline.tryApply(renderer, SceneTransaction.builder(1L).resetScene().build()),
                "initial scene transaction was rejected");
        require(timeline.acceptedSceneRevision() == 1L, "scene revision was not committed");

        expect(IllegalArgumentException.class,
                () -> timeline.tryApply(renderer, SceneTransaction.builder(3L).resetScene().build()));
        require(timeline.acceptedSceneRevision() == 1L,
                "rejected scene transaction mutated the accepted revision");

        renderer.sceneResultDelta = 1L;
        expect(IllegalStateException.class,
                () -> timeline.tryApply(renderer, SceneTransaction.builder(2L).resetScene().build()));
        require(timeline.acceptedSceneRevision() == 1L,
                "provider revision mismatch mutated the accepted revision");

        renderer.sceneResultDelta = 0L;
        renderer.frameResultDelta = 1L;
        expect(IllegalStateException.class,
                () -> timeline.trySubmit(renderer, 64, 64, camera()));
        require(timeline.acceptedFrameSequence() == -1L,
                "provider sequence mismatch mutated the accepted sequence");
    }

    private static CameraState camera() {
        return CameraState.explicitBasis(0.0, 0.0, 0.0)
                .forward(0.0F, 0.0F, -1.0F)
                .right(1.0F, 0.0F, 0.0F)
                .up(0.0F, 1.0F, 0.0F)
                .projectionTangents(1.0F, 1.0F)
                .build();
    }

    private static void expect(Class<? extends Throwable> type, Runnable action) {
        try {
            action.run();
        } catch (Throwable failure) {
            if (type.isInstance(failure)) {
                return;
            }
            throw new AssertionError("expected " + type.getName() + ", got " + failure, failure);
        }
        throw new AssertionError("expected " + type.getName() + " to be thrown");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeRenderer implements RayTracingRenderer {
        private final List<Long> requestedSequences = new ArrayList<>();
        private final List<Long> minimumSceneRevisions = new ArrayList<>();
        private final List<Long> requestedSceneRevisions = new ArrayList<>();
        private boolean deferNextFrame;
        private boolean rejectNextScene;
        private long sceneResultDelta;
        private long frameResultDelta;

        @Override
        public Status status() {
            return Status.READY;
        }

        @Override
        public RendererHealth health() {
            throw new AssertionError("health was not expected");
        }

        @Override
        public SceneUpdateResult apply(SceneTransaction transaction) {
            requestedSceneRevisions.add(transaction.revision());
            if (rejectNextScene) {
                rejectNextScene = false;
                throw new SubmissionRejectedException("test scene backpressure");
            }
            return new SceneUpdateResult(Math.addExact(transaction.revision(), sceneResultDelta));
        }

        @Override
        public FrameSubmissionResult submit(RenderFrameRequest request) {
            throw new AssertionError("trySubmit override must own frame admission");
        }

        @Override
        public FrameSubmissionAttempt trySubmit(RenderFrameRequest request) {
            requestedSequences.add(request.sequence());
            minimumSceneRevisions.add(request.minimumSceneRevision());
            if (deferNextFrame) {
                deferNextFrame = false;
                return new FrameSubmissionDeferred("test backpressure");
            }
            return new FrameSubmitted(FrameSubmissionResult.accepted(
                    Math.addExact(request.sequence(), frameResultDelta),
                    request.minimumSceneRevision(),
                    Set.of()
            ));
        }

        @Override
        public Optional<CpuFrame> pollLatestCpuFrame() {
            throw new AssertionError("CPU readback was not expected");
        }

        @Override
        public RendererDiagnostics diagnostics() {
            throw new AssertionError("diagnostics were not expected");
        }

        @Override
        public void close() {
        }
    }
}
