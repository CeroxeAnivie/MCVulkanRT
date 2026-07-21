package top.ceroxe.mcvulkanrt.renderer.diagnostics;

import top.ceroxe.mcvulkanrt.renderer.RendererCausalityTrace;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCausality;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameSubmission;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

/** Verifies exact stage totals and bounded recent detail for smoke causality. */
public final class RtSceneCausalityRecorderSelfTest {
    private RtSceneCausalityRecorderSelfTest() {
    }

    public static void main(String[] args) {
        RtSceneCausalityRecorder.reset();
        SectionKey key = new SectionKey(-7, 3, 11);
        RtSceneCausalityRecorder.recordSection(RtSceneCausalityRecorder.HOST_VISIBLE, key, -1L, -1L, 1L, 0);
        RtSceneCausalityRecorder.recordSection(RtSceneCausalityRecorder.CPU_TICKET, key, 42L, 9L, 0L, 0x10);
        RtSceneCausalityRecorder.recordWorld(8L, 1L, 6L, 0);
        // Successful frame edges are deliberately sampled at a fixed 64-frame cadence.
        RtSceneCausalityRecorder.recordFrame(RtSceneCausalityRecorder.SHARED_PRESENTED, 128L, 8L, 1L, 0);
        for (int event = 0; event < 96; event++) {
            RtSceneCausalityRecorder.recordSection(
                    RtSceneCausalityRecorder.CPU_TICKET,
                    key,
                    43L + event,
                    10L,
                    event,
                    0
            );
        }
        require(RtSceneCausalityRecorder.recentEventCapacityForTesting() == 64,
                "recent detail must remain fixed at 64 entries");
        require(RtSceneCausalityRecorder.eventCountForTesting() == 100L,
                "all primitive event attempts must be counted");
        require(RtSceneCausalityRecorder.stageEventCountForTesting(RtSceneCausalityRecorder.HOST_VISIBLE) == 1L,
                "single-stage totals must remain exact");
        require(RtSceneCausalityRecorder.stageEventCountForTesting(RtSceneCausalityRecorder.CPU_TICKET) == 97L,
                "overwritten recent detail must not reduce exact stage totals");
        RendererFrameCausality causality = new RendererFrameCausality(
                73L,
                RendererFrameSubmission.Source.FRAME_END,
                128L
        );
        RtSceneCausalityRecorder.recordPublication(73L, 11L, 12L, 13L, 14L, 15L, 0);
        RtSceneCausalityRecorder.recordDispatch(causality, 128L, 11L, 12L, 16L, 0);
        RendererCausalityTrace trace = RtSceneCausalityRecorder.trace(73L);
        require(trace.available() && trace.eventCount() == 2L && trace.eventsOutsideWindow() == 0L,
                "typed trace lookup must retain every bounded production edge");
        require(trace.retainedStages().stream().map(RendererCausalityTrace.StageEvidence::stage).toList()
                        .equals(java.util.List.of(
                                RtSceneCausalityRecorder.SCENE_PUBLISHED,
                                RtSceneCausalityRecorder.GPU_DISPATCH
                        )),
                "trace lookup must expose ordered stage evidence rather than only the last stage");
        RtSceneCausalityRecorder.dumpOnce("selfTest", 128L);
        System.out.println("RtSceneCausalityRecorderSelfTest passed");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
