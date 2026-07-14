package top.ceroxe.mcvulkanrt.diagnostics;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Smoke-only ground truth for the RT center ray.
 *
 * <p>The RT path can legitimately render the miss shader when the camera center
 * ray is looking into empty sky. This probe asks Minecraft's own collision
 * raycaster the same question from the same frame state, so a black/flat RT
 * frame can be classified as either a real scene miss or a renderer-space bug.
 * It is deliberately property gated to keep normal gameplay free of diagnostic
 * side effects.</p>
 */
public final class SmokeCameraRaycastProbe {
    private static final String ENABLED_PROPERTY = "mcvulkanrt.smokeCameraRaycast.enabled";
    private static final String INTERVAL_PROPERTY = "mcvulkanrt.smokeCameraRaycast.interval";
    private static final String DISTANCE_PROPERTY = "mcvulkanrt.smokeCameraRaycast.distance";
    private static final int DEFAULT_INTERVAL = 30;
    private static final double DEFAULT_DISTANCE = 256.0D;
    /*
     * Screenshot capture consumes this compact, sequence-keyed fact instead of
     * inferring ground coverage from a camera pitch.  The probe itself remains
     * smoke-only, so normal gameplay never performs this collision query.
     */
    private static final AtomicLong latestProbedSequence = new AtomicLong(-1L);
    private static final AtomicLong latestBlockHitSequence = new AtomicLong(-1L);
    private static final AtomicLong latestObservedFrameSequence = new AtomicLong(-1L);

    private SmokeCameraRaycastProbe() {
    }

    public static void afterFrameState(RendererFrameState frameState) {
        if (!Boolean.getBoolean(ENABLED_PROPERTY) || frameState == null || !frameState.valid()) {
            return;
        }
        long sequence = frameState.sequence();
        latestObservedFrameSequence.set(sequence);
        int interval = positiveIntProperty(INTERVAL_PROPERTY, DEFAULT_INTERVAL);

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null) {
            return;
        }

        double distance = positiveDoubleProperty(DISTANCE_PROPERTY, DEFAULT_DISTANCE);
        Vec3 start = new Vec3(frameState.cameraX(), frameState.cameraY(), frameState.cameraZ());
        Vec3 direction = new Vec3(
                frameState.cameraForwardX(),
                frameState.cameraForwardY(),
                frameState.cameraForwardZ()
        ).normalize();
        Vec3 end = start.add(direction.scale(distance));

        BlockHitResult hit = minecraft.level.clip(new ClipContext(
                start,
                end,
                ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,
                minecraft.getCameraEntity()
        ));

        latestProbedSequence.set(sequence);
        boolean blockHit = hit.getType() == HitResult.Type.BLOCK;
        if (blockHit) {
            latestBlockHitSequence.set(sequence);
        }
        boolean shouldLog = sequence <= 4L || sequence % interval == 0L;

        if (blockHit) {
            if (!shouldLog) {
                return;
            }
            BlockPos blockPos = hit.getBlockPos();
            BlockState state = minecraft.level.getBlockState(blockPos);
            MCVulkanRT.LOGGER.info(
                    "mcvulkanrt smoke camera raycast: seq={}, type=BLOCK, start=({}, {}, {}), dir=({}, {}, {}), hit=({}, {}, {}), block={}, distance={}",
                    sequence,
                    start.x,
                    start.y,
                    start.z,
                    direction.x,
                    direction.y,
                    direction.z,
                    blockPos.getX(),
                    blockPos.getY(),
                    blockPos.getZ(),
                    state,
                    start.distanceTo(hit.getLocation())
            );
            return;
        }

        if (shouldLog) {
            MCVulkanRT.LOGGER.info(
                "mcvulkanrt smoke camera raycast: seq={}, type={}, start=({}, {}, {}), dir=({}, {}, {}), maxDistance={}",
                sequence,
                hit.getType(),
                start.x,
                start.y,
                start.z,
                direction.x,
                direction.y,
                direction.z,
                distance
            );
        }
    }

    /**
     * The capture gate accepts only a collision result collected from the same
     * immutable frame state. A prior downward-facing frame must not authorize a
     * later sky-facing image while the smoke camera is rotating.
     */
    static CaptureEligibility captureEligibility(boolean requireBlockHit) {
        if (!requireBlockHit) {
            return CaptureEligibility.ready("cameraBlockHitNotRequired");
        }
        long frameSequence = latestObservedFrameSequence.get();
        /* All three ledgers start at -1. Unknown must not masquerade as a same-frame hit. */
        if (frameSequence < 0L) {
            return CaptureEligibility.waiting("missingCurrentCameraRaycast");
        }
        if (latestProbedSequence.get() != frameSequence) {
            return CaptureEligibility.waiting("missingCurrentCameraRaycast");
        }
        if (latestBlockHitSequence.get() != frameSequence) {
            return CaptureEligibility.waiting("cameraRayMiss");
        }
        return CaptureEligibility.ready("cameraRayBlockHit");
    }

    static record CaptureEligibility(boolean ready, String reason) {
        private static CaptureEligibility ready(String reason) {
            return new CaptureEligibility(true, reason);
        }

        private static CaptureEligibility waiting(String reason) {
            return new CaptureEligibility(false, reason);
        }
    }

    private static int positiveIntProperty(String name, int defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static double positiveDoubleProperty(String name, double defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            double parsed = Double.parseDouble(value);
            return Double.isFinite(parsed) && parsed > 0.0D ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }
}
