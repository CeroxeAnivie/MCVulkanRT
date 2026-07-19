package top.ceroxe.mcvulkanrt.renderer.presentation.wsi;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.presentation.VisualPresentedFrameRate;

import java.util.concurrent.atomic.AtomicLong;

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
    private static final long WINDOW_NANOS = 1_000_000_000L;
    private static final AtomicLong NEXT_LIFECYCLE_GENERATION = new AtomicLong();
    private static volatile LifecycleState lifecycle = new LifecycleState(0L);

    private VulkanSurfaceFrameTransaction() {
    }

    public static void beginFrame() {
        LifecycleState owner = lifecycle;
        FrameState state = owner.current.get();
        if (state.deferred) {
            owner.abandonedDeferredFrames++;
        }
        state.deferred = false;
        state.lateAcquireSucceeded = false;
        state.imageUnavailable = false;
        state.stagedVisualToken = null;
    }

    /**
     * Stages one fresh RT image for the current outer frame. A successful copy
     * into Minecraft's main target is not yet a WSI presentation; only the
     * synchronous present return or the asynchronous present worker may
     * consume this mailbox and advance the confirmed rate.
     */
    public static boolean stageFreshVisualSequence(long frameStateSequence) {
        if (frameStateSequence < 0L) {
            throw new IllegalArgumentException("staged visual sequence must not be negative");
        }
        LifecycleState owner = lifecycle;
        if (frameStateSequence <= owner.highestQueuedOrConfirmedVisualSequence.get()) {
            return false;
        }
        FrameState state = owner.current.get();
        QueuedVisualToken current = state.stagedVisualToken;
        if (current == null || frameStateSequence > current.frameStateSequence()) {
            state.stagedVisualToken = new QueuedVisualToken(owner.generation, frameStateSequence);
        }
        return state.stagedVisualToken.frameStateSequence() == frameStateSequence;
    }

    /** Returns the exact lifecycle-bound token without transferring ownership. */
    static QueuedVisualToken stagedVisualToken() {
        return lifecycle.current.get().stagedVisualToken;
    }

    /** Transfers a lifecycle-bound token only while its generation is still active. */
    static void markStagedVisualTokenQueued(QueuedVisualToken token) {
        LifecycleState owner = lifecycle;
        if (token == null || token.lifecycleGeneration() != owner.generation) {
            throw new IllegalStateException("async present attempted to queue a stale WSI lifecycle token");
        }
        FrameState state = owner.current.get();
        if (!token.equals(state.stagedVisualToken)) {
            throw new IllegalStateException("async present did not transfer the current staged visual token");
        }
        state.stagedVisualToken = null;
        owner.highestQueuedOrConfirmedVisualSequence.accumulateAndGet(token.frameStateSequence(), Math::max);
        owner.wsiQueuedVisualSequences.incrementAndGet();
    }

    /** Confirms the staged sequence only after Minecraft's synchronous WSI present returns. */
    public static boolean confirmSynchronousWsiPresentation() {
        FrameState state = lifecycle.current.get();
        QueuedVisualToken token = state.stagedVisualToken;
        state.stagedVisualToken = null;
        return confirmWsiPresentedToken(token);
    }

    /** Confirms only tokens belonging to the currently active client generation. */
    static boolean confirmQueuedWsiPresentation(QueuedVisualToken token) {
        return confirmWsiPresentedToken(token);
    }

    private static boolean confirmWsiPresentedToken(QueuedVisualToken token) {
        LifecycleState owner = lifecycle;
        if (token == null || token.lifecycleGeneration() != owner.generation) {
            return false;
        }
        boolean advanced = owner.wsiConfirmedFrameRate.recordFreshSharedPresentation(token.frameStateSequence());
        if (advanced) {
            owner.highestQueuedOrConfirmedVisualSequence.accumulateAndGet(token.frameStateSequence(), Math::max);
            owner.wsiConfirmedVisualSequences.incrementAndGet();
        }
        return advanced;
    }

    /** Global WSI-confirmed progress shared by every presentation backend. */
    public static WsiVisualProgressSnapshot wsiVisualProgressSnapshot() {
        LifecycleState owner = lifecycle;
        return new WsiVisualProgressSnapshot(
                owner.generation,
                owner.wsiConfirmedFrameRate.snapshot(),
                owner.wsiQueuedVisualSequences.get(),
                owner.wsiConfirmedVisualSequences.get()
        );
    }

    /** Returns true only when the original frame-start acquire must be deferred. */
    public static boolean deferInitialAcquire(boolean vulkanSurface, boolean rtFrontCommitted) {
        LifecycleState owner = lifecycle;
        if (!vulkanSurface || !rtFrontCommitted || !MinecraftFramePacingPolicy.delayVulkanBackbufferAcquireEnabled()) {
            owner.immediateInitialAcquires++;
            return false;
        }
        FrameState state = owner.current.get();
        if (state.deferred) {
            throw new IllegalStateException("Vulkan surface acquire was deferred twice in one frame");
        }
        state.deferred = true;
        owner.deferredInitialAcquires++;
        return true;
    }

    public static boolean requiresLateAcquire() {
        return lifecycle.current.get().deferred;
    }

    /**
     * Consumes the one late-acquire success that owns a real swapchain image.
     * The RT mailbox is copied immediately before Minecraft's own surface blit.
     */
    public static boolean consumeLateAcquirePresentationBoundary() {
        FrameState state = lifecycle.current.get();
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
        lifecycle.lateAcquireAttempts++;
    }

    public static void recordLateAcquireSuccess() {
        LifecycleState owner = lifecycle;
        FrameState state = owner.current.get();
        state.deferred = false;
        state.lateAcquireSucceeded = true;
        owner.lateAcquireSuccesses++;
    }

    public static void recordLateAcquireFailure() {
        LifecycleState owner = lifecycle;
        owner.current.get().deferred = false;
        owner.lateAcquireFailures++;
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
        LifecycleState owner = lifecycle;
        FrameState state = owner.current.get();
        if (!state.deferred) {
            throw new IllegalStateException("non-blocking Vulkan acquire occurred outside its late transaction");
        }
        long boundedElapsed = Math.max(0L, elapsedNanos);
        owner.nonBlockingAcquireTotalNanos += boundedElapsed;
        owner.nonBlockingAcquireMaxNanos = Math.max(owner.nonBlockingAcquireMaxNanos, boundedElapsed);
        if (result == notReadyResult) {
            state.imageUnavailable = true;
            owner.nonBlockingAcquireNonReadyResults++;
        } else if (result != 0 && result != 1000001003) { // VK_SUCCESS / VK_SUBOPTIMAL_KHR
            owner.nonBlockingAcquireUnexpectedResults++;
        }
    }

    /**
     * Completes the explicit no-image path after {@code GpuSurface} has
     * remained unacquired.  MC's existing guards then skip both final blit and
     * present, leaving the prior valid RT image visible in the window.
     */
    public static boolean completeLateAcquireUnavailable(boolean surfaceAcquired) {
        LifecycleState owner = lifecycle;
        FrameState state = owner.current.get();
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
        owner.lateAcquireUnavailableImages++;
        return true;
    }

    public static void recordAlreadyAcquiredAtLateBoundary() {
        LifecycleState owner = lifecycle;
        owner.current.get().deferred = false;
        owner.alreadyAcquiredLateBoundaries++;
    }

    /** Called after Minecraft's own present/tail path, never inside the RT submit path. */
    public static void endFrame() {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        LifecycleState owner = lifecycle;
        long now = System.nanoTime();
        if (owner.windowStartNanos == 0L) {
            owner.originNanos = now;
            owner.windowStartNanos = now;
            return;
        }
        if (now - owner.windowStartNanos < WINDOW_NANOS) {
            return;
        }
        MCVulkanRT.LOGGER.info(
                "rt smoke aggregate: T={}ms, aggregate=vulkanSurfaceFrameTransaction, windowMs={}, "
                        + "deferredInitialAcquires={}, immediateInitialAcquires={}, lateAcquireAttempts={}, "
                        + "lateAcquireSuccesses={}, lateAcquireFailures={}, alreadyAcquiredLateBoundaries={}, "
                        + "lateAcquireUnavailableImages={}, nonBlockingAcquireNotReady={}, "
                        + "nonBlockingAcquireUnexpectedResults={}, nonBlockingAcquireAvgMicros={}, "
                        + "nonBlockingAcquireMaxMicros={}, abandonedDeferredFrames={}",
                (now - owner.originNanos) / 1_000_000L,
                (now - owner.windowStartNanos) / 1_000_000L,
                owner.deferredInitialAcquires,
                owner.immediateInitialAcquires,
                owner.lateAcquireAttempts,
                owner.lateAcquireSuccesses,
                owner.lateAcquireFailures,
                owner.alreadyAcquiredLateBoundaries,
                owner.lateAcquireUnavailableImages,
                owner.nonBlockingAcquireNonReadyResults,
                owner.nonBlockingAcquireUnexpectedResults,
                owner.lateAcquireAttempts == 0L
                        ? 0L
                        : owner.nonBlockingAcquireTotalNanos / owner.lateAcquireAttempts / 1_000L,
                owner.nonBlockingAcquireMaxNanos / 1_000L,
                owner.abandonedDeferredFrames
        );
        owner.resetTelemetryWindow(now);
    }

    static void resetForTest() {
        resetClientLifecycle();
    }

    /** Resets all client-owned WSI transaction state at renderer/client teardown. */
    public static void resetClientLifecycle() {
        lifecycle = new LifecycleState(NEXT_LIFECYCLE_GENERATION.incrementAndGet());
    }

    public record WsiVisualProgressSnapshot(
            long lifecycleGeneration,
            VisualPresentedFrameRate.Snapshot frameRate,
            long queuedVisualSequences,
            long confirmedVisualSequences
    ) {
        public WsiVisualProgressSnapshot {
            if (lifecycleGeneration < 0L || frameRate == null
                    || queuedVisualSequences < 0L || confirmedVisualSequences < 0L) {
                throw new IllegalArgumentException("WSI visual progress values must be valid");
            }
        }
    }

    record QueuedVisualToken(long lifecycleGeneration, long frameStateSequence) {
        QueuedVisualToken {
            if (lifecycleGeneration < 0L || frameStateSequence < 0L) {
                throw new IllegalArgumentException("queued WSI token values must not be negative");
            }
        }
    }

    private static final class LifecycleState {
        private final long generation;
        private final ThreadLocal<FrameState> current = ThreadLocal.withInitial(FrameState::new);
        private final VisualPresentedFrameRate wsiConfirmedFrameRate = new VisualPresentedFrameRate();
        private final AtomicLong wsiQueuedVisualSequences = new AtomicLong();
        private final AtomicLong wsiConfirmedVisualSequences = new AtomicLong();
        private final AtomicLong highestQueuedOrConfirmedVisualSequence = new AtomicLong(-1L);
        private long originNanos;
        private long windowStartNanos;
        private long deferredInitialAcquires;
        private long immediateInitialAcquires;
        private long lateAcquireAttempts;
        private long lateAcquireSuccesses;
        private long lateAcquireFailures;
        private long lateAcquireUnavailableImages;
        private long nonBlockingAcquireTotalNanos;
        private long nonBlockingAcquireMaxNanos;
        private long nonBlockingAcquireNonReadyResults;
        private long nonBlockingAcquireUnexpectedResults;
        private long alreadyAcquiredLateBoundaries;
        private long abandonedDeferredFrames;

        private LifecycleState(long generation) {
            this.generation = generation;
        }

        private void resetTelemetryWindow(long nextWindowStartNanos) {
            windowStartNanos = nextWindowStartNanos;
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
    }

    private static final class FrameState {
        private boolean deferred;
        private boolean imageUnavailable;
        private boolean lateAcquireSucceeded;
        private QueuedVisualToken stagedVisualToken;
    }
}
