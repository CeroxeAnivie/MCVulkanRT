package top.ceroxe.mcvulkanrt.renderer.presentation.wsi;

import com.mojang.blaze3d.vulkan.VulkanGpuSurface;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.rt.device.VulkanQueueHostSync;
import top.ceroxe.mcvulkanrt.mixin.accessor.VulkanGpuSurfaceAccessor;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.rt.device.MinecraftVulkanDeviceRegistry;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Owns asynchronous WSI present tokens after Minecraft has finished its blit.
 *
 * <p>Minecraft's {@code VulkanGpuSurface} records the final copy on the
 * graphics queue and signals one binary semaphore per swapchain image. The
 * original implementation immediately calls {@code vkQueuePresentKHR} on the
 * render thread. In RT mode this is the last CPU serialization point even
 * when the scene, trace, and image copy are already asynchronous. UE's Vulkan
 * viewport keeps rendering and present ownership separate through a bounded
 * backbuffer ring. This class applies that rule without taking ownership of
 * Minecraft's swapchain, acquire operation, or command encoder: it transfers
 * only an already-complete image token to a dedicated queue from the same
 * queue family.</p>
 *
 * <p>Every token is bounded by the driver-returned swapchain image count.
 * Configuration and close drain the queue before Minecraft destroys WSI
 * resources. Hardware or drivers without a second graphics queue return
 * {@code false}; the caller then executes Minecraft's original synchronous
 * present unchanged.</p>
 */
public final class VulkanPresentScheduler {
    private static final Object LOCK = new Object();
    private static final Map<VulkanGpuSurface, Scheduler> SCHEDULERS = new IdentityHashMap<>();
    private VulkanPresentScheduler() {
    }

    /**
     * Delayed acquire has the same ownership prerequisite as asynchronous
     * present.  On Minecraft's single-queue device it would only postpone the
     * original blocking WSI path; a zero-time probe then has no independent
     * release worker and can freeze the front buffer indefinitely.
     */
    public static boolean canOwnDeferredAcquire(VulkanGpuSurface surface) {
        if (surface == null || !MinecraftFramePacingPolicy.asyncVulkanPresentEnabled()) {
            return false;
        }
        try {
            VulkanGpuSurfaceAccessor access = (VulkanGpuSurfaceAccessor) (Object) surface;
            return MinecraftVulkanDeviceRegistry.hasDedicatedPresentQueue(access.mcvulkanrt$device());
        } catch (RuntimeException | LinkageError exception) {
            return false;
        }
    }

    /** Returns true only after the exact Minecraft surface token is transferred. */
    public static boolean enqueue(VulkanGpuSurface surface) {
        Objects.requireNonNull(surface, "surface");
        /*
         * Before an RT front exists Minecraft still performs a blocking
         * acquire at renderFrame entry. Do not let a background presenter own
         * that bootstrap/GUI path: it cannot legally convert a missing image
         * into the no-image frame that the RT transaction understands.
         */
        if (!MinecraftFramePacingPolicy.asyncVulkanPresentEnabled()
                || !MCVulkanRT.rendererQueries().hasCommittedRenderReplacementFrame()) {
            return false;
        }
        try {
            Scheduler scheduler;
            synchronized (LOCK) {
                scheduler = SCHEDULERS.computeIfAbsent(surface, Scheduler::create);
            }
            VulkanSurfaceFrameTransaction.QueuedVisualToken stagedVisualToken =
                    VulkanSurfaceFrameTransaction.stagedVisualToken();
            boolean enqueued = scheduler.enqueue(stagedVisualToken);
            if (enqueued && stagedVisualToken != null) {
                VulkanSurfaceFrameTransaction.markStagedVisualTokenQueued(stagedVisualToken);
            }
            return enqueued;
        } catch (RuntimeException | LinkageError exception) {
            MCVulkanRT.LOGGER.warn("rt Vulkan async present unavailable; preserving Minecraft synchronous present", exception);
            return false;
        }
    }

    /**
     * Returns asynchronous present credit only when Vulkan gives an image back
     * to Minecraft through a successful acquire. A present return alone is not
     * an ownership transition.
     */
    public static void onImageAcquired(VulkanGpuSurface surface, int imageIndex) {
        if (surface == null || imageIndex < 0) {
            return;
        }
        Scheduler scheduler;
        synchronized (LOCK) {
            scheduler = SCHEDULERS.get(surface);
        }
        if (scheduler != null) {
            scheduler.onImageAcquired(imageIndex);
        }
    }

    /** Applies worker-observed WSI failure from the render thread before the next acquire. */
    public static void applyPendingFailureOnRenderThread(VulkanGpuSurface surface) {
        if (surface == null) {
            return;
        }
        Scheduler scheduler;
        synchronized (LOCK) {
            scheduler = SCHEDULERS.get(surface);
        }
        if (scheduler != null) {
            scheduler.applyPendingFailureOnRenderThread();
        }
    }

    /** Called before Minecraft tears down or replaces its swapchain resources. */
    public static void drainBeforeSurfaceReconfigure(VulkanGpuSurface surface, String reason) {
        if (surface == null) {
            return;
        }
        Scheduler scheduler;
        synchronized (LOCK) {
            scheduler = SCHEDULERS.get(surface);
        }
        if (scheduler != null) {
            scheduler.drain(reason == null ? "surfaceReconfigure" : reason);
        }
    }

    /** Drops the drained generation after Minecraft has installed a new swapchain. */
    public static void resetAfterSurfaceReconfigure(VulkanGpuSurface surface) {
        if (surface == null) {
            return;
        }
        Scheduler scheduler;
        synchronized (LOCK) {
            scheduler = SCHEDULERS.remove(surface);
        }
        if (scheduler != null) {
            scheduler.close();
        }
    }

    /** Releases the worker only after every submitted token has completed. */
    public static void close(VulkanGpuSurface surface) {
        if (surface == null) {
            return;
        }
        Scheduler scheduler;
        synchronized (LOCK) {
            scheduler = SCHEDULERS.remove(surface);
        }
        if (scheduler != null) {
            scheduler.close();
        }
    }

    private static final class Scheduler implements AutoCloseable {
        private final VulkanGpuSurface surface;
        private final VulkanGpuSurfaceAccessor access;
        private final VkQueue presentQueue;
        private final ArrayBlockingQueue<PresentToken> pending;
        private final VulkanPresentImageLedger imageLedger;
        private final Thread worker;
        private final AtomicBoolean accepting = new AtomicBoolean(true);
        private final AtomicBoolean closed = new AtomicBoolean();
        private final Object drainMonitor = new Object();
        private final AtomicLong issued = new AtomicLong();
        private final AtomicLong submitted = new AtomicLong();
        private final AtomicLong completed = new AtomicLong();
        private final AtomicLong rejectedFull = new AtomicLong();
        private final AtomicLong failures = new AtomicLong();
        private long lastPresentNanos;
        private long maxPresentNanos;
        private long totalPresentNanos;
        private volatile String pendingSurfaceFailure;

        private Scheduler(VulkanGpuSurface surface, VkQueue presentQueue, int imageCount) {
            this.surface = surface;
            this.access = (VulkanGpuSurfaceAccessor) (Object) surface;
            this.presentQueue = Objects.requireNonNull(presentQueue, "presentQueue");
            if (imageCount < 2) {
                throw new IllegalArgumentException("async present requires at least two swapchain images");
            }
            /* Queue depth and image-reuse credit are independent contracts. */
            this.pending = new ArrayBlockingQueue<>(Math.max(1, imageCount - 1));
            this.imageLedger = new VulkanPresentImageLedger(
                    imageCount,
                    /* Reserve exactly one image for WSI forward progress.
                     * Once RT owns the front, late acquire is zero-timeout;
                     * when all other images are queued it deliberately keeps
                     * rendering without a display image rather than falling
                     * back to a blocking graphics-thread present. */
                    imageCount - 1
            );
            this.worker = Thread.ofPlatform()
                    .name("MCVulkanRT-VulkanPresent")
                    .daemon(true)
                    .unstarted(this::run);
            this.worker.start();
            VulkanPresentFlightRecorder.record(
                    VulkanPresentFlightRecorder.PHASE_SCHEDULER_CREATED,
                    0L,
                    -1,
                    0L,
                    presentQueue.address(),
                    0L,
                    0L,
                    pending.remainingCapacity(),
                    0
            );
            MCVulkanRT.LOGGER.info(
                    "rt Vulkan async present scheduler enabled: surface=0x{}, queue=0x{}, capacity={}",
                    Integer.toHexString(System.identityHashCode(surface)),
                    Long.toHexString(presentQueue.address()),
                    pending.remainingCapacity()
            );
        }

        static Scheduler create(VulkanGpuSurface surface) {
            VulkanGpuSurfaceAccessor access = (VulkanGpuSurfaceAccessor) (Object) surface;
            VkQueue dedicatedQueue = MinecraftVulkanDeviceRegistry.dedicatedPresentQueue(access.mcvulkanrt$device());
            if (dedicatedQueue == null) {
                throw new IllegalStateException("Minecraft device did not create a dedicated same-family present queue");
            }
            long[] semaphores = access.mcvulkanrt$presentSemaphores();
            return new Scheduler(surface, dedicatedQueue, semaphores.length);
        }

        boolean enqueue(VulkanSurfaceFrameTransaction.QueuedVisualToken stagedVisualToken) {
            if (!accepting.get() || closed.get()) {
                return false;
            }
            int imageIndex = access.mcvulkanrt$currentImageIndex();
            long swapchain = access.mcvulkanrt$swapchain();
            long[] semaphores = access.mcvulkanrt$presentSemaphores();
            if (imageIndex < 0 || imageIndex >= semaphores.length || swapchain == 0L) {
                return false;
            }
            long sequence = issued.incrementAndGet();
            if (imageLedger.submitPresent(imageIndex, sequence) == 0L) {
                rejectedFull.incrementAndGet();
                VulkanPresentFlightRecorder.record(
                        VulkanPresentFlightRecorder.PHASE_ENQUEUE_REJECTED_CREDIT,
                        sequence, imageIndex, semaphores[imageIndex], presentQueue.address(),
                        0L, completed.get(), imageLedger.outstandingImages(), 0
                );
                return false;
            }
            PresentToken token = new PresentToken(
                    sequence,
                    swapchain,
                    imageIndex,
                    semaphores[imageIndex],
                    stagedVisualToken
            );
            if (!pending.offer(token)) {
                imageLedger.reacquireImage(imageIndex);
                rejectedFull.incrementAndGet();
                VulkanPresentFlightRecorder.record(
                        VulkanPresentFlightRecorder.PHASE_ENQUEUE_REJECTED_FULL,
                        token.sequence(), imageIndex, token.waitSemaphore(), presentQueue.address(),
                        0L, completed.get(), imageLedger.outstandingImages(), 0
                );
                return false;
            }
            /* GpuSurface clears its acquired flag after this redirected call returns. */
            access.mcvulkanrt$setCurrentImageIndex(-1);
            submitted.incrementAndGet();
            VulkanPresentFlightRecorder.record(
                    VulkanPresentFlightRecorder.PHASE_ENQUEUED,
                    token.sequence(),
                    imageIndex,
                    token.waitSemaphore(),
                    presentQueue.address(),
                    0L,
                    completed.get(),
                    imageLedger.outstandingImages(),
                    0
            );
            return true;
        }

        void drain(String reason) {
            accepting.set(false);
            synchronized (drainMonitor) {
                long deadline = System.nanoTime() + 5_000_000_000L;
                while (completed.get() < submitted.get() && !closed.get()) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0L) {
                        throw new IllegalStateException(
                                        "timed out draining Vulkan present tokens before " + reason
                                        + ": submitted=" + submitted.get() + ", completed=" + completed.get()
                        );
                    }
                    try {
                        long millis = Math.max(1L, remaining / 1_000_000L);
                        drainMonitor.wait(millis);
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("interrupted draining Vulkan present tokens before " + reason, exception);
                    }
                }
            }
        }

        private void onImageAcquired(int imageIndex) {
            long token = imageLedger.reacquireImage(imageIndex);
            VulkanPresentFlightRecorder.record(
                    VulkanPresentFlightRecorder.PHASE_IMAGE_REACQUIRED,
                    token,
                    imageIndex,
                    0L,
                    presentQueue.address(),
                    0L,
                    completed.get(),
                    imageLedger.outstandingImages(),
                    0
            );
        }

        private void run() {
            while (!closed.get()) {
                PresentToken token;
                try {
                    token = pending.take();
                } catch (InterruptedException exception) {
                    if (closed.get()) {
                        return;
                    }
                    continue;
                }
                long started = System.nanoTime();
                VulkanPresentFlightRecorder.record(
                        VulkanPresentFlightRecorder.PHASE_WORKER_START,
                        token.sequence(),
                        token.imageIndex(),
                        token.waitSemaphore(),
                        presentQueue.address(),
                        0L,
                        completed.get(),
                        imageLedger.outstandingImages(),
                        0
                );
                int result = Integer.MIN_VALUE;
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    VkPresentInfoKHR info = VkPresentInfoKHR.calloc(stack).sType$Default();
                    info.pWaitSemaphores(stack.longs(token.waitSemaphore()));
                    info.pSwapchains(stack.longs(token.swapchain()));
                    info.pImageIndices(stack.ints(token.imageIndex()));
                    result = VulkanQueueHostSync.present(presentQueue, info);
                    if (result == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR) {
                        publishSurfaceFailure("present out of date");
                    } else if (result == KHRSwapchain.VK_SUBOPTIMAL_KHR) {
                        pendingSurfaceFailure = "present suboptimal";
                    } else if (result != VK10.VK_SUCCESS) {
                        throw new IllegalStateException("vkQueuePresentKHR failed with VkResult=" + result);
                    }
                    confirmVisualPresentationForResult(result, token.visualToken());
                } catch (RuntimeException | LinkageError exception) {
                    failures.incrementAndGet();
                    publishSurfaceFailure("async present failure: " + exception.getMessage());
                    VulkanPresentFlightRecorder.dumpOnFailure("async vkQueuePresentKHR failure: " + exception.getClass().getSimpleName());
                    MCVulkanRT.LOGGER.error("rt Vulkan async present failed", exception);
                } finally {
                    long elapsed = System.nanoTime() - started;
                    lastPresentNanos = elapsed;
                    maxPresentNanos = Math.max(maxPresentNanos, elapsed);
                    totalPresentNanos += elapsed;
                    long completedSequence = completed.incrementAndGet();
                    VulkanPresentFlightRecorder.record(
                            result == VK10.VK_SUCCESS
                                    ? VulkanPresentFlightRecorder.PHASE_PRESENT_COMPLETE
                                    : VulkanPresentFlightRecorder.PHASE_PRESENT_RESULT,
                            token.sequence(),
                            token.imageIndex(),
                            token.waitSemaphore(),
                            presentQueue.address(),
                            elapsed,
                            completedSequence,
                            imageLedger.outstandingImages(),
                            result
                    );
                    synchronized (drainMonitor) {
                        drainMonitor.notifyAll();
                    }
                }
            }
        }

        private void publishSurfaceFailure(String reason) {
            pendingSurfaceFailure = reason == null || reason.isBlank() ? "async present failed" : reason;
        }

        private void applyPendingFailureOnRenderThread() {
            String failure = pendingSurfaceFailure;
            if (failure == null) {
                return;
            }
            pendingSurfaceFailure = null;
            access.mcvulkanrt$setSwapchainSuboptimal(true);
            access.mcvulkanrt$setSwapchainOutOfDate(true);
            MCVulkanRT.LOGGER.warn("rt Vulkan async present requested swapchain recovery: {}", failure);
        }

        @Override
        public void close() {
            if (closed.get()) {
                return;
            }
            accepting.set(false);
            try {
                drain("surfaceClose");
            } finally {
                if (closed.compareAndSet(false, true)) {
                    worker.interrupt();
                }
            }
        }
    }

    static boolean confirmVisualPresentationForResult(int result, long visualSequence) {
        if (visualSequence < 0L) {
            return false;
        }
        return confirmVisualPresentationForResult(
                result,
                new VulkanSurfaceFrameTransaction.QueuedVisualToken(
                        VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot().lifecycleGeneration(),
                        visualSequence
                )
        );
    }

    private static boolean confirmVisualPresentationForResult(
            int result,
            VulkanSurfaceFrameTransaction.QueuedVisualToken visualToken
    ) {
        if (result != VK10.VK_SUCCESS && result != KHRSwapchain.VK_SUBOPTIMAL_KHR) {
            return false;
        }
        return VulkanSurfaceFrameTransaction.confirmQueuedWsiPresentation(visualToken);
    }

    private record PresentToken(
            long sequence,
            long swapchain,
            int imageIndex,
            long waitSemaphore,
            VulkanSurfaceFrameTransaction.QueuedVisualToken visualToken
    ) {
        private PresentToken {
            if (sequence <= 0L || swapchain == 0L || imageIndex < 0 || waitSemaphore == 0L) {
                throw new IllegalArgumentException("invalid Vulkan present token");
            }
        }
    }
}
