package top.ceroxe.mcvulkanrt.integration.api;

/** Regression gate for the one-way terrain/prepared frame pairing contract. */
public final class RtCaptureFrameBundleSelfTest {
    private RtCaptureFrameBundleSelfTest() { }

    public static void main(String[] args) {
        check(RtCaptureFrameBundle.frameAligned(100L, 100L), "equal frames rejected");
        check(RtCaptureFrameBundle.frameAligned(100L, 116L), "prepared lead rejected");
        check(RtCaptureFrameBundle.frameAligned(100L, 117L), "larger prepared lead rejected");
        check(!RtCaptureFrameBundle.frameAligned(100L, 99L), "stale prepared frame accepted");
        check(!RtCaptureFrameBundle.frameAligned(0L, 1L), "invalid terrain frame accepted");
        check(!RtCaptureFrameBundle.frameAligned(1L, 0L), "invalid prepared frame accepted");
        System.out.println("CAPTURE_FIRST_DYNAMIC_ADMISSION_POLICY_PASS");
        System.out.println("CAPTURE_FIRST_BUNDLE_ALIGNMENT_PASS");
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
