package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import java.util.OptionalLong;
import top.ceroxe.rt.renderer.api.FrameCompositionEvidence;
import top.ceroxe.rt.renderer.api.FrameCompositionPlan;
import top.ceroxe.rt.renderer.api.FrameCompositionRequest;
import top.ceroxe.rt.renderer.api.FrameOutputFormat;
import top.ceroxe.rt.renderer.api.FramePresentationEvidence;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.ResourceMutationKey;
import top.ceroxe.rt.renderer.api.ResourceVersion;

/**
 * Adversarially observes final evidence instead of replaying the forward assembly path.
 */
public final class RendererApiReverseFrameEvidenceSelfTest {
    private RendererApiReverseFrameEvidenceSelfTest() {
    }

    public static void main(String[] args) {
        FrameCompositionRequest request = request();
        FrameCompositionEvidence composition = new FrameCompositionEvidence(
                request.frameSequence(), request.sceneRevision(), request.width(), request.height(),
                request.format(), FrameCompositionEvidence.Outcome.GPU_COMPLETED, OptionalLong.empty(),
                "provider completed the requested composition");
        ResourceMutationKey output = new ResourceMutationKey(
                new ResourceGenerationKey(new RenderResourceId(71L), ResourceVersion.initial()), 91L);
        FramePresentationEvidence visible = new FramePresentationEvidence(output, 91L,
                FramePresentationEvidence.Outcome.VISIBLE, OptionalLong.of(12L),
                "host presented the copied RT image");
        RendererApiReverseFrameEvidence.requireVisible(request, composition, visible);

        expectFailure(() -> RendererApiReverseFrameEvidence.requireVisible(request,
                new FrameCompositionEvidence(99L, request.sceneRevision(), request.width(), request.height(),
                        request.format(), FrameCompositionEvidence.Outcome.GPU_COMPLETED, OptionalLong.empty(),
                        "stale composition"), visible), "stale composition was accepted");
        FramePresentationEvidence queued = new FramePresentationEvidence(output, 91L,
                FramePresentationEvidence.Outcome.CONSUMER_ACCEPTED, OptionalLong.of(12L),
                "copy queued but not visible");
        expectFailure(() -> RendererApiReverseFrameEvidence.requireVisible(request, composition, queued),
                "queued copy was accepted as visible");
        System.out.println("REVERSE_FRAME_EVIDENCE_OK adversarialCases=2");
    }

    private static FrameCompositionRequest request() {
        ResourceMutationKey source = new ResourceMutationKey(
                new ResourceGenerationKey(new RenderResourceId(70L), ResourceVersion.initial()), 90L);
        return new FrameCompositionRequest(
                List.of(new FrameCompositionPlan.Layer(source, FrameCompositionPlan.Operation.REPLACE)),
                1280, 720, FrameOutputFormat.SDR_RGBA8, 7L, 8L);
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
        } catch (RuntimeException expected) {
            return;
        }
        throw new AssertionError(message);
    }
}
