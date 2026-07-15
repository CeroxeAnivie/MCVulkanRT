package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

/** Locks the recorder's no-hot-path-I/O and first-success one-shot contract. */
public final class RtFirstFrontCausalityRecorderSelfTest {
    private RtFirstFrontCausalityRecorderSelfTest() {
    }

    public static void main(String[] args) {
        recordsCorrelatedStagesAndDumpsOnlyOnce();
        System.out.println("RtFirstFrontCausalityRecorderSelfTest passed");
    }

    private static void recordsCorrelatedStagesAndDumpsOnlyOnce() {
        RtFirstFrontCausalityRecorder.reset();
        require(!RtFirstFrontCausalityRecorder.dumpedForTesting(), "reset must re-arm the recorder");
        SectionKey key = new SectionKey(3, 4, 5);
        RtFirstFrontCausalityRecorder.recordSection("cpuTicket", key, 7L, "queue=foreground");
        RtFirstFrontCausalityRecorder.recordSection("blasActiveInstalled", key, 7L, "slots=1");
        RtFirstFrontCausalityRecorder.recordWorld("worldTlasBound", 9L, "sections=1");
        RtFirstFrontCausalityRecorder.recordFrame("gpuFrameCompleted", 11L, "sections=1");
        RtFirstFrontCausalityRecorder.recordFrame("sharedFramePresented", 11L, "target=1280x720");
        RtFirstFrontCausalityRecorder.dumpOnce("test", 11L);
        require(RtFirstFrontCausalityRecorder.dumpedForTesting(), "first successful front must consume the dump");
        RtFirstFrontCausalityRecorder.dumpOnce("laterFrame", 12L);
        require(RtFirstFrontCausalityRecorder.dumpedForTesting(), "second front must not re-arm recorder I/O");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
