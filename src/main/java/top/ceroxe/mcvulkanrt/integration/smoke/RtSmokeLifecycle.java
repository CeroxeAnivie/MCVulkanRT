package top.ceroxe.mcvulkanrt.integration.smoke;

import net.minecraft.client.Minecraft;
import net.minecraft.client.CameraType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Provides a real client-owned shutdown edge for bounded smoke runs.
 *
 * <p>The harness must not terminate the JVM while a Provider frame is still in flight: doing so
 * loses the close/retirement evidence that proves ownership. This opt-in hook waits until the
 * managed world is ready, counts only useful in-world time, and asks Minecraft to stop normally.
 * The property is absent in ordinary gameplay, so the production lifecycle is unchanged.</p>
 */
public final class RtSmokeLifecycle {
    public static final String GRACEFUL_STOP_AFTER_WORLD_SECONDS_PROPERTY =
            "mcvulkanrt.smoke.gracefulStopAfterWorldSeconds";
    public static final String RUNTIME_MARKER = "MCVulkanRT smoke graceful shutdown";
    public static final String THIRD_PERSON_PROPERTY = "mcvulkanrt.smokeCameraPose.thirdPerson";
    public static final String THIRD_PERSON_MARKER = "MCVulkanRT smoke workload: thirdPerson=true";

    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/Smoke");
    private static long worldReadyNanos;
    private static boolean stopRequested;
    private static boolean thirdPersonApplied;

    private RtSmokeLifecycle() {
    }

    /** Called from the client tick owner; all state is render/client-process local. */
    public static void tick(Minecraft client) {
        double seconds = configuredSeconds();
        if (!(seconds > 0.0) || client == null) return;
        if (client.level == null || !client.isGameLoadFinished() || !client.isRunning()) {
            if (client.level == null) {
                worldReadyNanos = 0L;
                stopRequested = false;
                thirdPersonApplied = false;
            }
            return;
        }
        applyThirdPersonWorkload(client);
        long now = System.nanoTime();
        if (worldReadyNanos == 0L) {
            worldReadyNanos = now;
            return;
        }
        if (stopRequested || now - worldReadyNanos < secondsToNanos(seconds)) return;
        stopRequested = true;
        LOGGER.info("{} requested afterWorldSeconds={}", RUNTIME_MARKER, seconds);
        client.stop();
    }

    private static void applyThirdPersonWorkload(Minecraft client) {
        if (thirdPersonApplied || !Boolean.getBoolean(THIRD_PERSON_PROPERTY)) return;
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        // The smoke workload is a render-chain observation, not a physics test. A reused managed
        // save can contain a player above terrain from a previous visual run; allowing gravity to
        // move that player would continuously change the visible section set and prevent the
        // capture-first image gate from ever reaching a stable initial frame.
        client.player.setNoGravity(true);
        client.player.setDeltaMovement(0.0, 0.0, 0.0);
        thirdPersonApplied = true;
        LOGGER.info(THIRD_PERSON_MARKER);
    }

    private static double configuredSeconds() {
        String value = System.getProperty(GRACEFUL_STOP_AFTER_WORLD_SECONDS_PROPERTY);
        if (value == null || value.isBlank()) return 0.0;
        try {
            double parsed = Double.parseDouble(value);
            return Double.isFinite(parsed) && parsed > 0.0 ? parsed : 0.0;
        } catch (NumberFormatException ignored) {
            return 0.0;
        }
    }

    private static long secondsToNanos(double seconds) {
        double nanos = seconds * 1_000_000_000.0;
        return nanos >= Long.MAX_VALUE ? Long.MAX_VALUE : Math.max(1L, (long) nanos);
    }
}
