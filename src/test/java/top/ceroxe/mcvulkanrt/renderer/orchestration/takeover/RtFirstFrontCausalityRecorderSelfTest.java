package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

/** Locks the recorder's no-hot-path-I/O and first-success one-shot contract. */
public final class RtFirstFrontCausalityRecorderSelfTest {
    private RtFirstFrontCausalityRecorderSelfTest() {
    }

    public static void main(String[] args) {
        recordsCorrelatedStagesAndDumpsOnlyOnce();
        boundsTextEvidenceWithoutDroppingExactStageCausality();
        recordsVisibleAuthorityAsOneBoundedBatch();
        System.out.println("RtFirstFrontCausalityRecorderSelfTest passed");
    }

    private static void recordsVisibleAuthorityAsOneBoundedBatch() {
        RtFirstFrontCausalityRecorder.reset();
        java.util.ArrayList<SectionKey> visible = new java.util.ArrayList<>();
        for (int index = 0; index < 96; index++) {
            visible.add(new SectionKey(index, 0, 0));
        }
        RtFirstFrontCausalityRecorder.recordVisibleAuthority(96, visible, java.util.Set.copyOf(visible));
        require(RtFirstFrontCausalityRecorder.recordedTextEventCountForTesting() == 64,
                "visible authority must fill but never exceed the fixed text window");
        require(RtFirstFrontCausalityRecorder.omittedTextEventCountForTesting() == 33L,
                "visible authority must account for its lifecycle plus every omitted section in one batch");
    }

    private static void boundsTextEvidenceWithoutDroppingExactStageCausality() {
        RtFirstFrontCausalityRecorder.reset();
        for (int index = 0; index < 96; index++) {
            RtFirstFrontCausalityRecorder.recordSectionKey(
                    "cpuTicket",
                    new SectionKey(index, 0, 0),
                    "queue=foreground"
            );
        }
        require(RtFirstFrontCausalityRecorder.recordedTextEventCountForTesting() == 64,
                "first-front text evidence must retain only its fixed 64-event window");
        require(RtFirstFrontCausalityRecorder.omittedTextEventCountForTesting() == 32L,
                "records beyond the text window must be counted rather than overwriting first-front evidence");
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
