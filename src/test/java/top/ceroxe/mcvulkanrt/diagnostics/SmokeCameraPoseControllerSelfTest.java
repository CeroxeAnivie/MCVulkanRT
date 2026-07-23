package top.ceroxe.mcvulkanrt.diagnostics;

public final class SmokeCameraPoseControllerSelfTest {
    private SmokeCameraPoseControllerSelfTest() {
    }

    public static void main(String[] args) {
        disabledControllerNeverAppliesPose();
        enabledControllerAppliesUntilSmokeScreenshotIsRequested();
        explicitReleaseOptOutKeepsDeterministicSmokePose();
        rotationUsesElapsedTimeInsteadOfFrameCount();
        residencyTraversalDoesNotRequireCameraLock();
        flightTrajectoryClimbsWithoutOvershooting();
        horizontalTraversalCrossesChunksAndStopsAtTarget();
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

    private static void rotationUsesElapsedTimeInsteadOfFrameCount() {
        require(
                approximatelyEqual(SmokeCameraPoseController.rotatingYaw(10.0F, 90.0F, 500_000_000L), 55.0F),
                "camera rotation must remain independent of render FPS"
        );
        require(
                approximatelyEqual(SmokeCameraPoseController.rotatingYaw(170.0F, 90.0F, 500_000_000L), -145.0F),
                "camera rotation must normalize across the positive yaw boundary"
        );
        expectFailure(() -> SmokeCameraPoseController.rotatingYaw(0.0F, 0.0F, 1L));
        expectFailure(() -> SmokeCameraPoseController.rotatingYaw(0.0F, 90.0F, -1L));
    }

    private static void residencyTraversalDoesNotRequireCameraLock() {
        require(
                !SmokeCameraPoseController.shouldLockPose(false, false),
                "unattended residency traversal must not overwrite the observer's camera pose"
        );
        require(
                SmokeCameraPoseController.shouldLockPose(false, true),
                "an explicitly requested fixed pose must remain deterministic"
        );
        require(
                SmokeCameraPoseController.shouldLockPose(true, false),
                "rotating dynamic-view smoke must retain camera ownership"
        );
        require(
                SmokeCameraPoseController.shouldAdvanceFlight(false, true),
                "X-axis traversal must climb above terrain without requiring camera rotation"
        );
        require(
                !SmokeCameraPoseController.shouldAdvanceFlight(false, false),
                "ordinary smoke must not change player flight state"
        );
    }

    private static void flightTrajectoryClimbsWithoutOvershooting() {
        require(
                approximatelyEqual(
                        (float) SmokeCameraPoseController.flightVerticalVelocity(64.0D, 192.0D, 20.0F),
                        1.0F
                ),
                "creative flight should convert blocks per second into vanilla tick velocity"
        );
        require(
                approximatelyEqual(
                        (float) SmokeCameraPoseController.flightVerticalVelocity(191.75D, 192.0D, 20.0F),
                        0.0F
                ),
                "flight trajectory must settle at the target without oscillation"
        );
        expectFailure(() -> SmokeCameraPoseController.flightVerticalVelocity(64.0D, 192.0D, 0.0F));
    }

    private static void horizontalTraversalCrossesChunksAndStopsAtTarget() {
        SmokeCameraPoseController.HorizontalTraversalVelocity east =
                SmokeCameraPoseController.horizontalTraversalVelocity(0.0D, 0.0D, 0.0D, 0.0D, 0.0F, 12.0F, 96.0F);
        require(approximatelyEqual((float) east.xPerTick(), 0.6F)
                        && approximatelyEqual((float) east.zPerTick(), 0.0F)
                        && !east.complete(),
                "zero-degree traversal must move +X at blocks-per-second / 20 without FPS coupling");
        SmokeCameraPoseController.HorizontalTraversalVelocity south =
                SmokeCameraPoseController.horizontalTraversalVelocity(0.0D, 0.0D, 0.0D, 0.0D, 90.0F, 20.0F, 64.0F);
        require(approximatelyEqual((float) south.xPerTick(), 0.0F)
                        && approximatelyEqual((float) south.zPerTick(), 1.0F),
                "90-degree traversal must move +Z");
        SmokeCameraPoseController.HorizontalTraversalVelocity complete =
                SmokeCameraPoseController.horizontalTraversalVelocity(95.9D, 0.0D, 0.0D, 0.0D, 0.0F, 12.0F, 96.0F);
        require(complete.complete() && complete.xPerTick() == 0.0D && complete.zPerTick() == 0.0D,
                "bounded residency traversal must stop instead of moving the player forever");
        expectFailure(() -> SmokeCameraPoseController.horizontalTraversalVelocity(
                0.0D, 0.0D, 0.0D, 0.0D, 0.0F, 0.0F, 96.0F
        ));
    }

    private static boolean approximatelyEqual(float left, float right) {
        return Math.abs(left - right) < 0.0001F;
    }

    private static void expectFailure(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected failure");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
