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

    private SmokeCameraRaycastProbe() {
    }

    public static void afterFrameState(RendererFrameState frameState) {
        if (!Boolean.getBoolean(ENABLED_PROPERTY) || frameState == null || !frameState.valid()) {
            return;
        }
        long sequence = frameState.sequence();
        int interval = positiveIntProperty(INTERVAL_PROPERTY, DEFAULT_INTERVAL);
        if (sequence > 4L && sequence % interval != 0L) {
            return;
        }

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

        if (hit.getType() == HitResult.Type.BLOCK) {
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
