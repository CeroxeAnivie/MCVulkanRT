package top.ceroxe.mcvulkanrt.diagnostics;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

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
    public static final String RELEASE_AFTER_SCREENSHOT_PROPERTY =
            "mcvulkanrt.smokeCameraPose.releaseAfterScreenshot";

    private static final float DEFAULT_PITCH = 60.0F;
    private static final float DEFAULT_YAW = 0.0F;
    private static final AtomicBoolean logged = new AtomicBoolean();
    private static final AtomicBoolean releaseLogged = new AtomicBoolean();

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

        float pitch = clampedFloatProperty(PITCH_PROPERTY, DEFAULT_PITCH, -90.0F, 90.0F);
        float yaw = normalizedYaw(floatProperty(YAW_PROPERTY, DEFAULT_YAW));
        player.setXRot(pitch);
        player.xRotO = pitch;
        player.setYRot(yaw);
        player.yRotO = yaw;
        player.setYHeadRot(yaw);
        player.setYBodyRot(yaw);

        if (logged.compareAndSet(false, true)) {
            MCVulkanRT.LOGGER.info(
                    "mcvulkanrt smoke camera pose applied: pitch={}, yaw={}, player=({}, {}, {})",
                    format(pitch),
                    format(yaw),
                    format(player.getX()),
                    format(player.getY()),
                    format(player.getZ())
            );
        }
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
}
