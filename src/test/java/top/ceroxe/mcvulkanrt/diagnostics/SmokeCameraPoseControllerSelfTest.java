package top.ceroxe.mcvulkanrt.diagnostics;

public final class SmokeCameraPoseControllerSelfTest {
    private SmokeCameraPoseControllerSelfTest() {
    }

    public static void main(String[] args) {
        disabledControllerNeverAppliesPose();
        enabledControllerAppliesUntilSmokeScreenshotIsRequested();
        explicitReleaseOptOutKeepsDeterministicSmokePose();
        System.out.println("SmokeCameraPoseControllerSelfTest passed");
    }

    private static void disabledControllerNeverAppliesPose() {
        require(
                !SmokeCameraPoseController.shouldApplyPose(false, false, false, true),
                "disabled smoke camera pose must not touch the user's view"
        );
    }

    private static void enabledControllerAppliesUntilSmokeScreenshotIsRequested() {
        require(
                SmokeCameraPoseController.shouldApplyPose(true, true, false, true),
                "smoke camera pose should stabilize the view before screenshot capture"
        );
        require(
                !SmokeCameraPoseController.shouldApplyPose(true, true, true, true),
                "smoke camera pose must release after the screenshot request so manual validation can move"
        );
    }

    private static void explicitReleaseOptOutKeepsDeterministicSmokePose() {
        require(
                SmokeCameraPoseController.shouldApplyPose(true, true, true, false),
                "explicit release opt-out should preserve deterministic camera locking for isolated automation"
        );
        require(
                SmokeCameraPoseController.shouldApplyPose(true, false, true, true),
                "camera-only diagnostics without screenshot capture should keep the requested fixed pose"
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
