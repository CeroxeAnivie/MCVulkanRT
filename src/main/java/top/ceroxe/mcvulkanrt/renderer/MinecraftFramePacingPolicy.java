package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.systems.GpuSurface;
import org.lwjgl.glfw.GLFW;
import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.util.Collection;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Owns the Minecraft outer-surface frame pacing policy for RT replacement.
 *
 * <p>The RT path can render and blit far faster than a display refresh. Leaving
 * Minecraft's OpenGL surface in FIFO/vsync mode turns the final
 * {@code glfwSwapBuffers} into the frame clock and hides all GPUScene/TLAS
 * scheduling work behind a 16 ms wall. UE's RHI present path treats this as an
 * explicit present policy decision ({@code SyncInterval == 0} for uncapped
 * output), so keep the same decision centralized here instead of scattering
 * swap-interval tweaks through render code.</p>
 */
public final class MinecraftFramePacingPolicy {
    public static final String FORCE_IMMEDIATE_PRESENT_PROPERTY =
            "mcvulkanrt.framePacing.forceImmediatePresent";
    public static final String FORCE_SWAP_INTERVAL_ZERO_PROPERTY =
            "mcvulkanrt.framePacing.forceSwapIntervalZero";
    public static final String BYPASS_NATIVE_SURFACE_PRESENT_PROPERTY =
            "mcvulkanrt.framePacing.bypassNativeSurfacePresent";
    public static final String SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY =
            "mcvulkanrt.smoke.frameLimitOverride";
    public static final String FRAME_LIMIT_OVERRIDE_PROPERTY =
            "mcvulkanrt.frameLimitOverride";

    private static final int MINECRAFT_LIMITER_BYPASS_FPS = 260;
    private static final long INITIAL_SWAP_INTERVAL_LOGS = 4L;
    private static final long SWAP_INTERVAL_LOG_INTERVAL = 128L;
    private static final AtomicLong swapIntervalZeroApplications = new AtomicLong();
    private static final AtomicLong swapIntervalZeroFailures = new AtomicLong();
    private static final AtomicLong nativeSurfacePresentsBypassed = new AtomicLong();
    private static final AtomicLong nativeSurfacePresentsAllowed = new AtomicLong();
    private static volatile String lastSwapIntervalZeroFailure = "";

    private MinecraftFramePacingPolicy() {
    }

    public static GpuSurface.PresentMode selectPresentMode(
            Collection<GpuSurface.PresentMode> supportedModes,
            GpuSurface.PresentMode vanillaMode
    ) {
        GpuSurface.PresentMode immediate = immediatePresentMode(supportedModes);
        return immediate == null ? vanillaMode : immediate;
    }

    public static GpuSurface.PresentMode immediatePresentMode(Collection<GpuSurface.PresentMode> supportedModes) {
        if (!forceImmediatePresentEnabled() || supportedModes == null
                || !supportedModes.contains(GpuSurface.PresentMode.IMMEDIATE)) {
            return null;
        }
        return GpuSurface.PresentMode.IMMEDIATE;
    }

    public static boolean forceImmediatePresentEnabled() {
        return booleanProperty(FORCE_IMMEDIATE_PRESENT_PROPERTY, highFpsModeEnabled());
    }

    public static boolean forceSwapIntervalZeroEnabled() {
        return booleanProperty(FORCE_SWAP_INTERVAL_ZERO_PROPERTY, highFpsModeEnabled());
    }

    public static boolean bypassNativeSurfacePresentEnabled() {
        /*
         * Do not fold this into highFpsModeEnabled().
         *
         * The RT replacement still renders into Minecraft's main render target;
         * Minecraft.renderFrame then blits that target into the window surface
         * and GlSurface.present performs the actual front-buffer swap. Cancelling
         * that present decouples CPU timing from the display, but it also prevents
         * the already-produced RT frame from ever becoming visible in the real
         * game window. Keep the hazardous benchmark-only path available as an
         * explicit opt-in instead of making every RT replacement run black-screen.
         */
        return booleanProperty(BYPASS_NATIVE_SURFACE_PRESENT_PROPERTY, false);
    }

    public static boolean smokeHighFpsBenchmarkEnabled() {
        return RendererCore.renderReplacementEnabled()
                && frameLimitOverride(SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY) >= 1_000;
    }

    static boolean highFpsModeEnabled() {
        return RendererCore.renderReplacementEnabled()
                || frameLimitOverride(SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY) >= MINECRAFT_LIMITER_BYPASS_FPS
                || frameLimitOverride(FRAME_LIMIT_OVERRIDE_PROPERTY) >= MINECRAFT_LIMITER_BYPASS_FPS;
    }

    static int frameLimitOverride(String property) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            return 0;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            return Math.max(0, parsed);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    static boolean booleanProperty(String property, boolean defaultValue) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        return !"false".equalsIgnoreCase(value.trim());
    }

    public static void enforceSwapIntervalZeroAfterSurfaceConfiguration(
            long windowHandle,
            GpuSurface.PresentMode configuredMode,
            String reason
    ) {
        if (!forceSwapIntervalZeroEnabled()) {
            return;
        }
        if (configuredMode == GpuSurface.PresentMode.IMMEDIATE) {
            return;
        }
        try {
            long currentContext = GLFW.glfwGetCurrentContext();
            if (windowHandle == 0L || currentContext != windowHandle) {
                throw new IllegalStateException(
                        "configured GlSurface is not the current GLFW context: window=0x"
                                + Long.toHexString(windowHandle)
                                + ", current=0x" + Long.toHexString(currentContext)
                );
            }
            GLFW.glfwSwapInterval(0);
            long applications = swapIntervalZeroApplications.incrementAndGet();
            if (applications <= INITIAL_SWAP_INTERVAL_LOGS
                    || applications % SWAP_INTERVAL_LOG_INTERVAL == 0L) {
                MCVulkanRT.LOGGER.info(
                        "mc frame pacing forced glfwSwapInterval(0): count={}, reason={}, {}",
                        applications,
                        reason == null || reason.isBlank() ? "unspecified" : reason,
                        summary()
                );
            }
        } catch (RuntimeException | LinkageError throwable) {
            long failures = swapIntervalZeroFailures.incrementAndGet();
            lastSwapIntervalZeroFailure = throwable.getClass().getSimpleName() + ": " + throwable.getMessage();
            if (failures <= INITIAL_SWAP_INTERVAL_LOGS || failures % SWAP_INTERVAL_LOG_INTERVAL == 0L) {
                MCVulkanRT.LOGGER.warn(
                        "mc frame pacing failed to force glfwSwapInterval(0): failures={}, reason={}, {}",
                        failures,
                        reason == null || reason.isBlank() ? "unspecified" : reason,
                        summary(),
                        throwable
                );
            }
        }
    }

    public static boolean shouldBypassNativeSurfacePresent() {
        if (!bypassNativeSurfacePresentEnabled()) {
            nativeSurfacePresentsAllowed.incrementAndGet();
            return false;
        }
        long bypassed = nativeSurfacePresentsBypassed.incrementAndGet();
        if (bypassed <= INITIAL_SWAP_INTERVAL_LOGS || bypassed % SWAP_INTERVAL_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info(
                    "mc frame pacing bypassed native GlSurface.present: count={}, {}",
                    bypassed,
                    summary()
            );
        }
        return true;
    }

    public static String summary() {
        return "mcFramePacing{highFpsMode=" + highFpsModeEnabled()
                + ", smokeHighFpsBenchmark=" + smokeHighFpsBenchmarkEnabled()
                + ", forceImmediatePresent=" + forceImmediatePresentEnabled()
                + ", forceSwapIntervalZero=" + forceSwapIntervalZeroEnabled()
                + ", bypassNativeSurfacePresent=" + bypassNativeSurfacePresentEnabled()
                + ", smokeFrameLimitOverride=" + frameLimitOverride(SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY)
                + ", frameLimitOverride=" + frameLimitOverride(FRAME_LIMIT_OVERRIDE_PROPERTY)
                + ", swapIntervalZeroApplications=" + swapIntervalZeroApplications.get()
                + ", swapIntervalZeroFailures=" + swapIntervalZeroFailures.get()
                + ", nativeSurfacePresentsBypassed=" + nativeSurfacePresentsBypassed.get()
                + ", nativeSurfacePresentsAllowed=" + nativeSurfacePresentsAllowed.get()
                + (lastSwapIntervalZeroFailure.isBlank()
                ? ""
                : ", lastSwapIntervalZeroFailure=" + lastSwapIntervalZeroFailure)
                + "}";
    }

    static void restoreProperty(String property, String previous) {
        Objects.requireNonNull(property, "property");
        if (previous == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, previous);
        }
    }
}
