package top.ceroxe.mcvulkanrt.renderer.presentation.wsi;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTimeline;

/**
 * Tracks ownership of Minecraft's Vulkan swapchain image for one outer frame.
 *
 * <p>UE's Vulkan viewport intentionally delays backbuffer acquisition until it
 * has finished rendering into an intermediate image.  RT already has a
 * persistent offscreen output ring, so acquiring Minecraft's swapchain image
 * at {@code renderFrame} entry only serializes CPU extraction and RT dispatch
 * behind the compositor.  This transaction moves that acquisition to the
 * existing Minecraft main-target blit boundary without taking ownership of
 * the swapchain, its semaphores, or its present call.</p>
 */
public final class VulkanSurfaceFrameTransaction {
    private static final ThreadLocal<FrameState> CURRENT = ThreadLocal.withInitial(FrameState::new);
    private static final long WINDOW_NANOS = 1_000_000_000L;

    private static long originNanos;
    private static long windowStartNanos;
    private static long deferredInitialAcquires;
    private static long immediateInitialAcquires;
    private static long lateAcquireAttempts;
    private static long lateAcquireSuccesses;
    private static long lateAcquireFailures;
    private static long lateAcquireUnavailableImages;
    private static long nonBlockingAcquireTotalNanos;
    private static long nonBlockingAcquireMaxNanos;
    private static long nonBlockingAcquireNonReadyResults;
    private static long nonBlockingAcquireUnexpectedResults;
    private static long alreadyAcquiredLateBoundaries;
    private static long abandonedDeferredFrames;

    private VulkanSurfaceFrameTransaction() {
    }

    public static void beginFrame() {
        FrameState state = CURRENT.get();
        if (state.deferred) {
            abandonedDeferredFrames++;
        }
        state.deferred = false;
    }

    /** Returns true only when the original frame-start acquire must be deferred. */
    public static boolean deferInitialAcquire(boolean vulkanSurface, boolean rtFrontCommitted) {
        if (!vulkanSurface || !rtFrontCommitted || !MinecraftFramePacingPolicy.delayVulkanBackbufferAcquireEnabled()) {
            immediateInitialAcquires++;
            return false;
        }
        FrameState state = CURRENT.get();
        if (state.deferred) {
            throw new IllegalStateException("Vulkan surface acquire was deferred twice in one frame");
        }
        state.deferred = true;
        deferredInitialAcquires++;
        return true;
    }

    public static boolean requiresLateAcquire() {
        return CURRENT.get().deferred;
    }

    /**
     * Consumes the one late-acquire success that owns a real swapchain image.
     * The RT mailbox is copied immediately before Minecraft's own surface blit.
     */
    public static boolean consumeLateAcquirePresentationBoundary() {
        FrameState state = CURRENT.get();
        if (!state.lateAcquireSucceeded) {
            return false;
        }
        state.lateAcquireSucceeded = false;
        return true;
    }

    /**
     * Returns whether the <em>current</em> backend acquire is the late acquire
     * owned by this transaction and can therefore use Vulkan's non-blocking
     * mailbox-style probe.
     *
     * <p>This is deliberately transaction-scoped rather than renderer-scoped.
     * Warmup, resize recovery, and non-RT frames retain Minecraft's original
     * blocking acquisition contract.</p>
     */
    public static boolean usesNonBlockingLateAcquire() {
        /*
         * A zero-time acquire is valid only when the viewport owns a real
         * presentation queue and can prove a later retry will be driven by an
         * image-release event. Minecraft's single-queue Vulkan backend has no
         * such wake-up source: treating VK_NOT_READY as a complete frame
         * consumed every swapchain image and froze the visible RT front while
         * dispatch continued offscreen. Keep delayed acquire, but retain MC's
         * bounded acquire wait until the renderer owns that complete WSI lane.
         */
        return false;
    }

    public static void recordLateAcquireAttempt() {
        lateAcquireAttempts++;
    }

    public static void recordLateAcquireSuccess() {
        CURRENT.get().deferred = false;
        CURRENT.get().lateAcquireSucceeded = true;
        lateAcquireSuccesses++;
    }

    public static void recordLateAcquireFailure() {
        CURRENT.get().deferred = false;
        lateAcquireFailures++;
    }

    /**
     * Captures the exact driver result from a zero-timeout late acquire.
     *
     * <p>The caller must immediately throw before {@code GpuSurface} can mark
     * itself acquired when the result is {@code VK_NOT_READY}.  That preserves
     * Minecraft's acquired/blitted/presented lifecycle without inventing an
     * image index or consuming a binary semaphore.</p>
     */
    public static void recordNonBlockingLateAcquireResult(int result, long elapsedNanos, int notReadyResult) {
        FrameState state = CURRENT.get();
        if (!state.deferred) {
            throw new IllegalStateException("non-blocking Vulkan acquire occurred outside its late transaction");
        }
        long boundedElapsed = Math.max(0L, elapsedNanos);
        nonBlockingAcquireTotalNanos += boundedElapsed;
        nonBlockingAcquireMaxNanos = Math.max(nonBlockingAcquireMaxNanos, boundedElapsed);
        if (result == notReadyResult) {
            state.imageUnavailable = true;
            nonBlockingAcquireNonReadyResults++;
        } else if (result != 0 && result != 1000001003) { // VK_SUCCESS / VK_SUBOPTIMAL_KHR
            nonBlockingAcquireUnexpectedResults++;
        }
    }

    /**
     * Completes the explicit no-image path after {@code GpuSurface} has
     * remained unacquired.  MC's existing guards then skip both final blit and
     * present, leaving the prior valid RT image visible in the window.
     */
    public static boolean completeLateAcquireUnavailable(boolean surfaceAcquired) {
        FrameState state = CURRENT.get();
        if (!state.imageUnavailable) {
            return false;
        }
        if (!state.deferred || surfaceAcquired) {
            throw new IllegalStateException(
                    "VK_NOT_READY late acquire violated surface ownership: deferred="
                            + state.deferred + ", surfaceAcquired=" + surfaceAcquired
            );
        }
        state.imageUnavailable = false;
        state.deferred = false;
        lateAcquireUnavailableImages++;
        return true;
    }

    public static void recordAlreadyAcquiredAtLateBoundary() {
        CURRENT.get().deferred = false;
        alreadyAcquiredLateBoundaries++;
    }

    /** Called after Minecraft's own present/tail path, never inside the RT submit path. */
    public static void endFrame() {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long now = System.nanoTime();
        if (windowStartNanos == 0L) {
            originNanos = now;
            windowStartNanos = now;
            return;
        }
        if (now - windowStartNanos < WINDOW_NANOS) {
            return;
        }
        MCVulkanRT.LOGGER.info(
                "rt smoke aggregate: T={}ms, aggregate=vulkanSurfaceFrameTransaction, windowMs={}, "
                        + "deferredInitialAcquires={}, immediateInitialAcquires={}, lateAcquireAttempts={}, "
                        + "lateAcquireSuccesses={}, lateAcquireFailures={}, alreadyAcquiredLateBoundaries={}, "
                        + "lateAcquireUnavailableImages={}, nonBlockingAcquireNotReady={}, "
                        + "nonBlockingAcquireUnexpectedResults={}, nonBlockingAcquireAvgMicros={}, "
                        + "nonBlockingAcquireMaxMicros={}, abandonedDeferredFrames={}",
                (now - originNanos) / 1_000_000L,
                (now - windowStartNanos) / 1_000_000L,
                deferredInitialAcquires,
                immediateInitialAcquires,
                lateAcquireAttempts,
                lateAcquireSuccesses,
                lateAcquireFailures,
                alreadyAcquiredLateBoundaries,
                lateAcquireUnavailableImages,
                nonBlockingAcquireNonReadyResults,
                nonBlockingAcquireUnexpectedResults,
                lateAcquireAttempts == 0L ? 0L : nonBlockingAcquireTotalNanos / lateAcquireAttempts / 1_000L,
                nonBlockingAcquireMaxNanos / 1_000L,
                abandonedDeferredFrames
        );
        windowStartNanos = now;
        deferredInitialAcquires = 0L;
        immediateInitialAcquires = 0L;
        lateAcquireAttempts = 0L;
        lateAcquireSuccesses = 0L;
        lateAcquireFailures = 0L;
        lateAcquireUnavailableImages = 0L;
        nonBlockingAcquireTotalNanos = 0L;
        nonBlockingAcquireMaxNanos = 0L;
        nonBlockingAcquireNonReadyResults = 0L;
        nonBlockingAcquireUnexpectedResults = 0L;
        alreadyAcquiredLateBoundaries = 0L;
        abandonedDeferredFrames = 0L;
    }

    static void resetForTest() {
        CURRENT.remove();
        windowStartNanos = 0L;
        originNanos = 0L;
        deferredInitialAcquires = 0L;
        immediateInitialAcquires = 0L;
        lateAcquireAttempts = 0L;
        lateAcquireSuccesses = 0L;
        lateAcquireFailures = 0L;
        alreadyAcquiredLateBoundaries = 0L;
        abandonedDeferredFrames = 0L;
    }

    private static final class FrameState {
        private boolean deferred;
        private boolean imageUnavailable;
        private boolean lateAcquireSucceeded;
    }
}
