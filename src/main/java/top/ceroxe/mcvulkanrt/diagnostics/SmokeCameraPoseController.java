package top.ceroxe.mcvulkanrt.diagnostics;

import net.minecraft.client.Minecraft;
import net.minecraft.client.CameraType;
import net.minecraft.client.player.LocalPlayer;
import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Smoke-only camera stabilizer.
 *
 * <p>The RT presentation smoke needs a repeatable camera ray field. A reused
 * save may remember a sky-facing pitch from a previous manual run, which can
 * make a correct renderer look like it missed the world. This controller is
 * property-gated and writes only the local smoke client's view angles, keeping
 * normal gameplay and production startup untouched.</p>
 */
public final class SmokeCameraPoseController {
    public static final String ENABLED_PROPERTY = "mcvulkanrt.smokeCameraPose.enabled";
    public static final String PITCH_PROPERTY = "mcvulkanrt.smokeCameraPose.pitch";
    public static final String YAW_PROPERTY = "mcvulkanrt.smokeCameraPose.yaw";
    public static final String THIRD_PERSON_PROPERTY = "mcvulkanrt.smokeCameraPose.thirdPerson";
    public static final String ROTATE_PROPERTY = "mcvulkanrt.smokeCameraPose.rotate";
    public static final String YAW_DEGREES_PER_SECOND_PROPERTY =
            "mcvulkanrt.smokeCameraPose.yawDegreesPerSecond";
    public static final String FLIGHT_ALTITUDE_PROPERTY = "mcvulkanrt.smokeCameraPose.flightAltitude";
    public static final String FLIGHT_ASCENT_BLOCKS_PER_SECOND_PROPERTY =
            "mcvulkanrt.smokeCameraPose.flightAscentBlocksPerSecond";
    public static final String RELEASE_AFTER_SCREENSHOT_PROPERTY =
            "mcvulkanrt.smokeCameraPose.releaseAfterScreenshot";
    public static final String RESIDENCY_TRAVERSE_PROPERTY =
            "mcvulkanrt.smokeCameraPose.residencyTraverse";
    public static final String TRAVERSE_DIRECTION_DEGREES_PROPERTY =
            "mcvulkanrt.smokeCameraPose.traverseDirectionDegrees";
    public static final String TRAVERSE_SPEED_BLOCKS_PER_SECOND_PROPERTY =
            "mcvulkanrt.smokeCameraPose.traverseSpeedBlocksPerSecond";
    public static final String TRAVERSE_DISTANCE_BLOCKS_PROPERTY =
            "mcvulkanrt.smokeCameraPose.traverseDistanceBlocks";

    private static final float DEFAULT_PITCH = 60.0F;
    private static final float DEFAULT_YAW = 0.0F;
    private static final float DEFAULT_YAW_DEGREES_PER_SECOND = 90.0F;
    private static final float DEFAULT_FLIGHT_ALTITUDE = 192.0F;
    private static final float DEFAULT_FLIGHT_ASCENT_BLOCKS_PER_SECOND = 20.0F;
    private static final float DEFAULT_TRAVERSE_DIRECTION_DEGREES = 0.0F;
    private static final float DEFAULT_TRAVERSE_SPEED_BLOCKS_PER_SECOND = 12.0F;
    private static final float DEFAULT_TRAVERSE_DISTANCE_BLOCKS = 96.0F;
    private static final AtomicBoolean logged = new AtomicBoolean();
    private static final AtomicBoolean releaseLogged = new AtomicBoolean();
    private static final AtomicBoolean flightConfigured = new AtomicBoolean();
    private static final AtomicBoolean flightAltitudeReached = new AtomicBoolean();
    private static final AtomicBoolean traversalStartCaptured = new AtomicBoolean();
    private static final AtomicBoolean traversalReached = new AtomicBoolean();
    private static final AtomicLong rotationStartNanos = new AtomicLong();
    private static volatile double traversalStartX;
    private static volatile double traversalStartZ;

    private SmokeCameraPoseController() {
    }

    public static void beforeRenderFrame(Minecraft minecraft) {
        boolean enabled = Boolean.getBoolean(ENABLED_PROPERTY);
        boolean screenshotEnabled = Boolean.getBoolean(SmokeScreenshotCapture.ENABLED_PROPERTY);
        boolean screenshotRequested = SmokeScreenshotCapture.screenshotRequested();
        if (!shouldApplyPose(enabled, screenshotEnabled, screenshotRequested, releaseAfterScreenshot())) {
            if (enabled && screenshotEnabled && screenshotRequested && releaseLogged.compareAndSet(false, true)) {
                MCVulkanRT.LOGGER.info("mcvulkanrt smoke camera pose released: reason=screenshotRequested");
            }
            return;
        }
        if (minecraft == null) {
            return;
        }
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null) {
            return;
        }
        if (Boolean.getBoolean(THIRD_PERSON_PROPERTY)) {
            minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        }

        boolean rotate = Boolean.getBoolean(ROTATE_PROPERTY);
        boolean residencyTraverse = Boolean.getBoolean(RESIDENCY_TRAVERSE_PROPERTY);
        boolean explicitFixedPose = hasExplicitProperty(PITCH_PROPERTY) || hasExplicitProperty(YAW_PROPERTY);
        boolean lockPose = shouldLockPose(rotate, explicitFixedPose);
        float pitch = clampedFloatProperty(PITCH_PROPERTY, DEFAULT_PITCH, -90.0F, 90.0F);
        float initialYaw = normalizedYaw(floatProperty(YAW_PROPERTY, DEFAULT_YAW));
        boolean altitudeFlight = shouldAdvanceFlight(rotate, residencyTraverse);
        if (altitudeFlight) {
            configureFlight(player, true);
        }
        if (altitudeFlight) {
            advanceFlight(player);
        }
        if (residencyTraverse) {
            advanceResidencyTraversal(player);
        }
        float yaw = initialYaw;
        if (lockPose) {
            yaw = rotate
                    ? rotatingYaw(
                            initialYaw,
                            positiveFloatProperty(
                                    YAW_DEGREES_PER_SECOND_PROPERTY,
                                    DEFAULT_YAW_DEGREES_PER_SECOND
                            ),
                            elapsedRotationNanos(System.nanoTime())
                    )
                    : initialYaw;
            player.setXRot(pitch);
            player.xRotO = pitch;
            player.setYRot(yaw);
            player.yRotO = yaw;
            player.setYHeadRot(yaw);
            player.setYBodyRot(yaw);
        }

        if (logged.compareAndSet(false, true)) {
            MCVulkanRT.LOGGER.info(
                    "mcvulkanrt smoke camera pose applied: pitch={}, yaw={}, poseLocked={}, rotate={}, residencyTraverse={}, "
                            + "yawDegreesPerSecond={}, flightAltitude={}, thirdPerson={}, player=({}, {}, {})",
                    format(pitch),
                    format(yaw),
                    lockPose,
                    rotate,
                    residencyTraverse,
                    format(positiveFloatProperty(
                            YAW_DEGREES_PER_SECOND_PROPERTY,
                            DEFAULT_YAW_DEGREES_PER_SECOND
                    )),
                    format(clampedFloatProperty(
                            FLIGHT_ALTITUDE_PROPERTY,
                            DEFAULT_FLIGHT_ALTITUDE,
                            -20_000_000.0F,
                            20_000_000.0F
                    )),
                    minecraft.options.getCameraType() == CameraType.THIRD_PERSON_BACK,
                    format(player.getX()),
                    format(player.getY()),
                    format(player.getZ())
            );
        }
    }

    private static void configureFlight(LocalPlayer player, boolean altitudeFlight) {
        if (!flightConfigured.compareAndSet(false, true)) {
            return;
        }
        // The client and integrated server both require mayfly before accepting
        // flying. Setting only flying creates a camera controller which appears
        // active but is immediately rejected by normal survival movement rules.
        player.getAbilities().mayfly = true;
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        if (altitudeFlight) {
            MCVulkanRT.LOGGER.info(
                    "mcvulkanrt smoke camera flight started: targetAltitude={}, ascentBlocksPerSecond={}, sourceY={}",
                    format(flightAltitude()),
                    format(flightAscentBlocksPerSecond()),
                    format(player.getY())
            );
        }
    }

    private static void advanceFlight(LocalPlayer player) {
        float targetAltitude = flightAltitude();
        double verticalVelocity = flightVerticalVelocity(
                player.getY(),
                targetAltitude,
                flightAscentBlocksPerSecond()
        );
        if (verticalVelocity == 0.0D) {
            player.setDeltaMovement(player.getDeltaMovement().x, 0.0D, player.getDeltaMovement().z);
            if (flightAltitudeReached.compareAndSet(false, true)) {
                MCVulkanRT.LOGGER.info(
                        "mcvulkanrt smoke camera flight altitude reached: targetAltitude={}, playerY={}",
                        format(targetAltitude),
                        format(player.getY())
                );
            }
            return;
        }
        player.setDeltaMovement(
                player.getDeltaMovement().x,
                verticalVelocity,
                player.getDeltaMovement().z
        );
    }

    private static void advanceResidencyTraversal(LocalPlayer player) {
        if (traversalStartCaptured.compareAndSet(false, true)) {
            traversalStartX = player.getX();
            traversalStartZ = player.getZ();
            MCVulkanRT.LOGGER.info(
                    "mcvulkanrt smoke residency traversal started: directionDegrees={}, speedBlocksPerSecond={}, "
                            + "distanceBlocks={}, source=({}, {})",
                    format(traverseDirectionDegrees()),
                    format(traverseSpeedBlocksPerSecond()),
                    format(traverseDistanceBlocks()),
                    format(traversalStartX),
                    format(traversalStartZ)
            );
        }
        HorizontalTraversalVelocity velocity = horizontalTraversalVelocity(
                player.getX(),
                player.getZ(),
                traversalStartX,
                traversalStartZ,
                traverseDirectionDegrees(),
                traverseSpeedBlocksPerSecond(),
                traverseDistanceBlocks()
        );
        player.setDeltaMovement(velocity.xPerTick(), player.getDeltaMovement().y, velocity.zPerTick());
        if (velocity.complete() && traversalReached.compareAndSet(false, true)) {
            MCVulkanRT.LOGGER.info(
                    "mcvulkanrt smoke residency traversal reached: distanceBlocks={}, player=({}, {})",
                    format(traverseDistanceBlocks()),
                    format(player.getX()),
                    format(player.getZ())
            );
        }
    }

    static HorizontalTraversalVelocity horizontalTraversalVelocity(
            double currentX,
            double currentZ,
            double startX,
            double startZ,
            float directionDegrees,
            float speedBlocksPerSecond,
            float distanceBlocks
    ) {
        if (!Double.isFinite(currentX) || !Double.isFinite(currentZ)
                || !Double.isFinite(startX) || !Double.isFinite(startZ)
                || !Float.isFinite(directionDegrees)
                || !Float.isFinite(speedBlocksPerSecond) || speedBlocksPerSecond <= 0.0F
                || !Float.isFinite(distanceBlocks) || distanceBlocks <= 0.0F) {
            throw new IllegalArgumentException("horizontal traversal inputs must be finite and distances positive");
        }
        double radians = Math.toRadians(directionDegrees);
        double unitX = Math.cos(radians);
        double unitZ = Math.sin(radians);
        double progress = (currentX - startX) * unitX + (currentZ - startZ) * unitZ;
        double remaining = distanceBlocks - Math.max(0.0D, progress);
        if (remaining <= 0.25D) {
            return HorizontalTraversalVelocity.completeTraversal();
        }
        double step = Math.min(remaining, speedBlocksPerSecond / 20.0D);
        return new HorizontalTraversalVelocity(unitX * step, unitZ * step, false);
    }

    static double flightVerticalVelocity(double currentY, double targetY, float ascentBlocksPerSecond) {
        if (!Double.isFinite(currentY) || !Double.isFinite(targetY)
                || !Float.isFinite(ascentBlocksPerSecond) || ascentBlocksPerSecond <= 0.0F) {
            throw new IllegalArgumentException("flight inputs must be finite and ascent speed must be positive");
        }
        double remaining = targetY - currentY;
        if (remaining <= 0.5D) {
            return 0.0D;
        }
        return Math.min(remaining, ascentBlocksPerSecond / 20.0D);
    }

    static boolean dynamicTrajectoryReady() {
        return !Boolean.getBoolean(ROTATE_PROPERTY) || flightAltitudeReached.get();
    }

    static boolean shouldLockPose(boolean rotate, boolean explicitFixedPose) {
        return rotate || explicitFixedPose;
    }

    static boolean shouldAdvanceFlight(boolean rotate, boolean residencyTraverse) {
        return rotate || residencyTraverse;
    }

    private static boolean hasExplicitProperty(String property) {
        return System.getProperty(property) != null;
    }

    private static float flightAltitude() {
        return clampedFloatProperty(
                FLIGHT_ALTITUDE_PROPERTY,
                DEFAULT_FLIGHT_ALTITUDE,
                -20_000_000.0F,
                20_000_000.0F
        );
    }

    private static float flightAscentBlocksPerSecond() {
        return positiveFloatProperty(
                FLIGHT_ASCENT_BLOCKS_PER_SECOND_PROPERTY,
                DEFAULT_FLIGHT_ASCENT_BLOCKS_PER_SECOND
        );
    }

    private static float traverseDirectionDegrees() {
        return floatProperty(TRAVERSE_DIRECTION_DEGREES_PROPERTY, DEFAULT_TRAVERSE_DIRECTION_DEGREES);
    }

    private static float traverseSpeedBlocksPerSecond() {
        return positiveFloatProperty(
                TRAVERSE_SPEED_BLOCKS_PER_SECOND_PROPERTY,
                DEFAULT_TRAVERSE_SPEED_BLOCKS_PER_SECOND
        );
    }

    private static float traverseDistanceBlocks() {
        return positiveFloatProperty(TRAVERSE_DISTANCE_BLOCKS_PROPERTY, DEFAULT_TRAVERSE_DISTANCE_BLOCKS);
    }

    private static long elapsedRotationNanos(long nowNanos) {
        long startNanos = rotationStartNanos.get();
        if (startNanos == 0L && rotationStartNanos.compareAndSet(0L, nowNanos)) {
            return 0L;
        }
        startNanos = rotationStartNanos.get();
        return Math.max(0L, nowNanos - startNanos);
    }

    static float rotatingYaw(float initialYaw, float degreesPerSecond, long elapsedNanos) {
        if (!Float.isFinite(initialYaw) || !Float.isFinite(degreesPerSecond) || degreesPerSecond <= 0.0F) {
            throw new IllegalArgumentException("rotation inputs must be finite and speed must be positive");
        }
        if (elapsedNanos < 0L) {
            throw new IllegalArgumentException("elapsedNanos must not be negative");
        }
        double elapsedSeconds = elapsedNanos / 1_000_000_000.0D;
        return normalizedYaw((float) (initialYaw + degreesPerSecond * elapsedSeconds));
    }

    static boolean shouldApplyPose(
            boolean enabled,
            boolean screenshotEnabled,
            boolean screenshotRequested,
            boolean releaseAfterScreenshot
    ) {
        if (!enabled) {
            return false;
        }
        return !(releaseAfterScreenshot && screenshotEnabled && screenshotRequested);
    }

    private static boolean releaseAfterScreenshot() {
        return !"false".equalsIgnoreCase(System.getProperty(RELEASE_AFTER_SCREENSHOT_PROPERTY, "true"));
    }

    private static float clampedFloatProperty(String property, float defaultValue, float minInclusive, float maxInclusive) {
        float value = floatProperty(property, defaultValue);
        if (value < minInclusive) {
            return minInclusive;
        }
        if (value > maxInclusive) {
            return maxInclusive;
        }
        return value;
    }

    private static float floatProperty(String property, float defaultValue) {
        String raw = System.getProperty(property);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            float parsed = Float.parseFloat(raw.trim());
            return Float.isFinite(parsed) ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static float positiveFloatProperty(String property, float defaultValue) {
        float value = floatProperty(property, defaultValue);
        return value > 0.0F ? value : defaultValue;
    }

    private static float normalizedYaw(float yaw) {
        float normalized = yaw % 360.0F;
        if (normalized <= -180.0F) {
            normalized += 360.0F;
        } else if (normalized > 180.0F) {
            normalized -= 360.0F;
        }
        return normalized;
    }

    private static String format(float value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    record HorizontalTraversalVelocity(double xPerTick, double zPerTick, boolean complete) {
        HorizontalTraversalVelocity {
            if (!Double.isFinite(xPerTick) || !Double.isFinite(zPerTick)) {
                throw new IllegalArgumentException("horizontal traversal velocity must be finite");
            }
            if (complete && (xPerTick != 0.0D || zPerTick != 0.0D)) {
                throw new IllegalArgumentException("completed traversal must have zero horizontal velocity");
            }
        }

        static HorizontalTraversalVelocity completeTraversal() {
            return new HorizontalTraversalVelocity(0.0D, 0.0D, true);
        }
    }
}
