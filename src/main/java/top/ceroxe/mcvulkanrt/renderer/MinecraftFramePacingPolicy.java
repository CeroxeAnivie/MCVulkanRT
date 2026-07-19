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
    private static final int HIGH_FPS_BENCHMARK_MINIMUM = 500;
    public static final String FORCE_IMMEDIATE_PRESENT_PROPERTY =
            "mcvulkanrt.framePacing.forceImmediatePresent";
    public static final String FORCE_SWAP_INTERVAL_ZERO_PROPERTY =
            "mcvulkanrt.framePacing.forceSwapIntervalZero";
    public static final String BYPASS_NATIVE_SURFACE_PRESENT_PROPERTY =
            "mcvulkanrt.framePacing.bypassNativeSurfacePresent";
    public static final String DELAY_VULKAN_BACKBUFFER_ACQUIRE_PROPERTY =
            "mcvulkanrt.framePacing.delayVulkanBackbufferAcquire";
    public static final String ASYNC_VULKAN_PRESENT_PROPERTY =
            "mcvulkanrt.framePacing.asyncVulkanPresent";
    /**
     * Requested Vulkan viewport queue depth while RT owns the world path.
     *
     * <p>This is deliberately a swapchain <em>minimum</em>, not an assumed
     * returned image count. Vulkan is free to return more images and the
     * surface capability maximum remains authoritative.</p>
     */
    public static final String VULKAN_SWAPCHAIN_IMAGE_COUNT_PROPERTY =
            "mcvulkanrt.framePacing.vulkanSwapchainImageCount";
    public static final String SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY =
            "mcvulkanrt.smoke.frameLimitOverride";
    public static final String FRAME_LIMIT_OVERRIDE_PROPERTY =
            "mcvulkanrt.frameLimitOverride";

    private static final int MINECRAFT_LIMITER_BYPASS_FPS = 260;
    private static final int VANILLA_VULKAN_SWAPCHAIN_MINIMUM_IMAGES = 3;
    private static final int DEFAULT_RT_VULKAN_SWAPCHAIN_IMAGES = 5;
    private static final long INITIAL_SWAP_INTERVAL_LOGS = 4L;
    private static final long SWAP_INTERVAL_LOG_INTERVAL = 128L;
    private static final AtomicLong swapIntervalZeroApplications = new AtomicLong();
    private static final AtomicLong swapIntervalZeroFailures = new AtomicLong();
    private static final AtomicLong nativeSurfacePresentsBypassed = new AtomicLong();
    private static final AtomicLong nativeSurfacePresentsAllowed = new AtomicLong();
    private static final AtomicLong vulkanSwapchainConfigurations = new AtomicLong();
    private static volatile GpuSurface.PresentMode lastVulkanPresentMode;
    private static volatile int lastVulkanSwapchainImageCount;
    private static volatile VulkanSwapchainImageRequest lastVulkanSwapchainImageRequest;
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

    /**
     * Mirrors UE's default {@code r.Vulkan.DelayAcquireBackBuffer=1}: render
     * the world to an intermediate target first, then acquire the actual
     * swapchain image immediately before the final blit and present.
     */
    public static boolean delayVulkanBackbufferAcquireEnabled() {
        return booleanProperty(DELAY_VULKAN_BACKBUFFER_ACQUIRE_PROPERTY, highFpsModeEnabled());
    }

    /**
     * Enables the experimental dedicated WSI queue path.
     *
     * <p>It is deliberately opt-in.  A successful {@code vkQueuePresentKHR}
     * return on a second same-family queue was insufficient on the real MC
     * surface: four completed presents exhausted every swapchain image.  MC's
     * graphics queue remains the verified surface owner until a validation
     * run proves the alternate queue can recycle acquired images.</p>
     */
    public static boolean asyncVulkanPresentEnabled() {
        return booleanProperty(ASYNC_VULKAN_PRESENT_PROPERTY, false);
    }

    /**
     * Chooses the only swapchain-depth request RT is allowed to make.
     *
     * <p>MC's surface remains the lifetime owner. This policy only translates
     * the UE-style display queue target into a valid Vulkan
     * {@code VkSwapchainCreateInfoKHR.minImageCount}; it never manufactures an
     * image index or a semaphore. A zero maximum has Vulkan's documented
     * meaning of "no maximum".</p>
     */
    public static VulkanSwapchainImageRequest selectVulkanSwapchainImageRequest(
            int capabilityMinimum,
            int capabilityMaximum
    ) {
        return selectVulkanSwapchainImageRequest(
                capabilityMinimum,
                capabilityMaximum,
                highFpsModeEnabled()
        );
    }

    static VulkanSwapchainImageRequest selectVulkanSwapchainImageRequest(
            int capabilityMinimum,
            int capabilityMaximum,
            boolean rtDepthExpansionEnabled
    ) {
        if (capabilityMinimum <= 0) {
            throw new IllegalArgumentException("Vulkan surface minimum image count must be positive");
        }
        if (capabilityMaximum > 0 && capabilityMaximum < capabilityMinimum) {
            throw new IllegalArgumentException(
                    "Vulkan surface maximum image count must be zero or no less than its minimum"
            );
        }

        int policyRequested = rtDepthExpansionEnabled
                ? positiveIntProperty(
                VULKAN_SWAPCHAIN_IMAGE_COUNT_PROPERTY,
                DEFAULT_RT_VULKAN_SWAPCHAIN_IMAGES
        )
                : VANILLA_VULKAN_SWAPCHAIN_MINIMUM_IMAGES;
        int selected = Math.max(capabilityMinimum, policyRequested);
        if (capabilityMaximum > 0) {
            selected = Math.min(selected, capabilityMaximum);
        }
        return new VulkanSwapchainImageRequest(
                policyRequested,
                capabilityMinimum,
                capabilityMaximum,
                selected,
                rtDepthExpansionEnabled
        );
    }

    /** Captures the exact create-time request so the post-create log can include the driver result. */
    public static void observeVulkanSwapchainImageRequest(VulkanSwapchainImageRequest request) {
        lastVulkanSwapchainImageRequest = Objects.requireNonNull(request, "request");
    }

    public static boolean smokeHighFpsBenchmarkEnabled() {
        return RendererCore.renderReplacementEnabled()
                && frameLimitOverride(SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY) >= HIGH_FPS_BENCHMARK_MINIMUM;
    }

    public static boolean highFpsModeEnabled() {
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

    static int positiveIntProperty(String property, int defaultValue) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    public static boolean booleanProperty(String property, boolean defaultValue) {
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

    /** Records driver-returned Vulkan swapchain capacity once per configuration, never per frame. */
    public static void observeVulkanSwapchainConfiguration(
            GpuSurface.PresentMode presentMode,
            int actualImageCount
    ) {
        if (actualImageCount <= 0) {
            throw new IllegalArgumentException("Vulkan swapchain image count must be positive");
        }
        lastVulkanPresentMode = Objects.requireNonNull(presentMode, "presentMode");
        lastVulkanSwapchainImageCount = actualImageCount;
        VulkanSwapchainImageRequest request = lastVulkanSwapchainImageRequest;
        long configurations = vulkanSwapchainConfigurations.incrementAndGet();
        MCVulkanRT.LOGGER.info(
                "rt Vulkan viewport configuration: ordinal={}, presentMode={}, actualSwapchainImages={}, "
                        + "policyRequestedMinimumImages={}, capabilityMinimumImages={}, capabilityMaximumImages={}, "
                        + "selectedMinimumImages={}, rtDepthExpansion={}, delayAcquire={}, outputRingPolicy=rendererOwned",
                configurations,
                presentMode,
                actualImageCount,
                request == null ? "unobserved" : request.policyRequestedImages(),
                request == null ? "unobserved" : request.capabilityMinimumImages(),
                request == null ? "unobserved" : request.capabilityMaximumImages(),
                request == null ? "unobserved" : request.selectedMinimumImages(),
                request != null && request.rtDepthExpansionEnabled(),
                delayVulkanBackbufferAcquireEnabled()
        );
    }

    public static String summary() {
        return "mcFramePacing{highFpsMode=" + highFpsModeEnabled()
                + ", smokeHighFpsBenchmark=" + smokeHighFpsBenchmarkEnabled()
                + ", forceImmediatePresent=" + forceImmediatePresentEnabled()
                + ", forceSwapIntervalZero=" + forceSwapIntervalZeroEnabled()
                + ", bypassNativeSurfacePresent=" + bypassNativeSurfacePresentEnabled()
                + ", delayVulkanBackbufferAcquire=" + delayVulkanBackbufferAcquireEnabled()
                + ", asyncVulkanPresent=" + asyncVulkanPresentEnabled()
                + ", smokeFrameLimitOverride=" + frameLimitOverride(SMOKE_FRAME_LIMIT_OVERRIDE_PROPERTY)
                + ", frameLimitOverride=" + frameLimitOverride(FRAME_LIMIT_OVERRIDE_PROPERTY)
                + ", swapIntervalZeroApplications=" + swapIntervalZeroApplications.get()
                + ", swapIntervalZeroFailures=" + swapIntervalZeroFailures.get()
                + ", nativeSurfacePresentsBypassed=" + nativeSurfacePresentsBypassed.get()
                + ", nativeSurfacePresentsAllowed=" + nativeSurfacePresentsAllowed.get()
                + ", vulkanSwapchainConfigurations=" + vulkanSwapchainConfigurations.get()
                + ", lastVulkanPresentMode=" + (lastVulkanPresentMode == null ? "unknown" : lastVulkanPresentMode)
                + ", lastVulkanSwapchainImageCount=" + lastVulkanSwapchainImageCount
                + ", lastVulkanSwapchainImageRequest=" + lastVulkanSwapchainImageRequest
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

    /** Immutable evidence for one Vulkan viewport creation decision. */
    public record VulkanSwapchainImageRequest(
            int policyRequestedImages,
            int capabilityMinimumImages,
            int capabilityMaximumImages,
            int selectedMinimumImages,
            boolean rtDepthExpansionEnabled
    ) {
    }
}
