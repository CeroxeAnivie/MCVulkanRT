package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

/** Verifies that the smoke causality recorder captures primitive events before its one-shot dump. */
public final class RtSceneCausalityRecorderSelfTest {
    private RtSceneCausalityRecorderSelfTest() {
    }

    public static void main(String[] args) {
        RtSceneCausalityRecorder.reset();
        SectionKey key = new SectionKey(-7, 3, 11);
        RtSceneCausalityRecorder.recordSection(RtSceneCausalityRecorder.MC_VISIBLE, key, -1L, -1L, 1L, 0);
        RtSceneCausalityRecorder.recordSection(RtSceneCausalityRecorder.CPU_TICKET, key, 42L, 9L, 0L, 0x10);
        RtSceneCausalityRecorder.recordWorld(8L, 1L, 6L, 0);
        // Successful frame edges are deliberately sampled at a fixed 64-frame cadence.
        RtSceneCausalityRecorder.recordFrame(RtSceneCausalityRecorder.SHARED_PRESENTED, 128L, 8L, 1L, 0);
        require(RtSceneCausalityRecorder.eventCountForTesting() == 4L, "all primitive events must remain in memory");
        RtSceneCausalityRecorder.dumpOnce("selfTest", 128L);
        System.out.println("RtSceneCausalityRecorderSelfTest passed");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
