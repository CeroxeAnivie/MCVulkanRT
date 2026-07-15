package top.ceroxe.mcvulkanrt.renderer.presentation.wsi;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Fixed-capacity causal evidence for the Vulkan WSI image lifecycle.
 *
 * <p>Vulkan timeout diagnosis needs the exact acquire, blit-signal and
 * present order for the same image and binary semaphore.  Per-frame text
 * logging would itself create low-FPS artifacts, so this recorder is dormant
 * outside causality smoke runs, writes structured JFR events only when that
 * event is enabled, and retains a small allocation-free ring for failure
 * dumps.</p>
 */
public final class VulkanPresentFlightRecorder {
    public static final int PHASE_ACQUIRE_BLOCKING = 1;
    public static final int PHASE_ACQUIRE_LATE = 2;
    public static final int PHASE_BLIT_SIGNAL = 3;
    public static final int PHASE_SCHEDULER_CREATED = 4;
    public static final int PHASE_ENQUEUED = 5;
    public static final int PHASE_ENQUEUE_REJECTED_FULL = 6;
    public static final int PHASE_WORKER_START = 7;
    public static final int PHASE_PRESENT_COMPLETE = 8;
    public static final int PHASE_PRESENT_RESULT = 9;
    public static final int PHASE_IMAGE_REACQUIRED = 10;
    public static final int PHASE_ENQUEUE_REJECTED_CREDIT = 11;

    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final int CAPACITY = 128;
    private static final AtomicLong NEXT_SEQUENCE = new AtomicLong();
    private static final Slot[] RING = createRing();

    private VulkanPresentFlightRecorder() {
    }

    public static void recordAcquire(
            int result,
            int imageIndex,
            long semaphore,
            long swapchain,
            long requestedTimeoutNanos,
            long elapsedNanos,
            boolean late
    ) {
        record(
                late ? PHASE_ACQUIRE_LATE : PHASE_ACQUIRE_BLOCKING,
                0L, imageIndex, semaphore, 0L, swapchain, requestedTimeoutNanos,
                elapsedNanos, 0L, 0, result
        );
    }

    public static void recordBlitSignal(int imageIndex, long semaphore, long swapchain) {
        record(PHASE_BLIT_SIGNAL, 0L, imageIndex, semaphore, 0L, swapchain, 0L, 0L, 0L, 0, 0);
    }

    public static void record(
            int phase,
            long tokenSequence,
            int imageIndex,
            long semaphore,
            long queue,
            long elapsedNanos,
            long completedTokens,
            int pendingTokens,
            int result
    ) {
        record(
                phase,
                tokenSequence,
                imageIndex,
                semaphore,
                queue,
                0L,
                0L,
                elapsedNanos,
                completedTokens,
                pendingTokens,
                result
        );
    }

    private static void record(
            int phase,
            long tokenSequence,
            int imageIndex,
            long semaphore,
            long queue,
            long swapchain,
            long requestedTimeoutNanos,
            long elapsedNanos,
            long completedTokens,
            int pendingTokens,
            int result
    ) {
        if (!ENABLED) {
            return;
        }
        long sequence = NEXT_SEQUENCE.incrementAndGet();
        Slot slot = RING[(int) (sequence & (CAPACITY - 1))];
        /* Invalidate the old sequence before reusing this slot for another writer. */
        slot.sequence = 0L;
        slot.timestampNanos = System.nanoTime();
        slot.phase = phase;
        slot.tokenSequence = tokenSequence;
        slot.imageIndex = imageIndex;
        slot.semaphore = semaphore;
        slot.queue = queue;
        slot.swapchain = swapchain;
        slot.requestedTimeoutNanos = requestedTimeoutNanos;
        slot.elapsedNanos = elapsedNanos;
        slot.completedTokens = completedTokens;
        slot.pendingTokens = pendingTokens;
        slot.result = result;
        slot.sequence = sequence;

        VulkanPresentEvent event = new VulkanPresentEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.sequence = sequence;
        event.phase = phase;
        event.tokenSequence = tokenSequence;
        event.imageIndex = imageIndex;
        event.semaphore = semaphore;
        event.queue = queue;
        event.swapchain = swapchain;
        event.requestedTimeoutNanos = requestedTimeoutNanos;
        event.elapsedNanos = elapsedNanos;
        event.completedTokens = completedTokens;
        event.pendingTokens = pendingTokens;
        event.result = result;
        event.commit();
    }

    public static void dumpOnFailure(String reason) {
        if (!ENABLED) {
            return;
        }
        long newest = NEXT_SEQUENCE.get();
        StringBuilder evidence = new StringBuilder(4_096)
                .append("rt Vulkan WSI causal snapshot: reason=").append(reason)
                .append(", newestSequence=").append(newest);
        long first = Math.max(1L, newest - CAPACITY + 1L);
        for (long sequence = first; sequence <= newest; sequence++) {
            Slot slot = RING[(int) (sequence & (CAPACITY - 1))];
            if (slot.sequence != sequence) {
                continue;
            }
            evidence.append("\n  wsi{").append("seq=").append(sequence)
                    .append(", phase=").append(slot.phase)
                    .append(", token=").append(slot.tokenSequence)
                    .append(", image=").append(slot.imageIndex)
                    .append(", semaphore=0x").append(Long.toHexString(slot.semaphore))
                    .append(", queue=0x").append(Long.toHexString(slot.queue))
                    .append(", swapchain=0x").append(Long.toHexString(slot.swapchain))
                    .append(", requestedTimeoutUs=").append(slot.requestedTimeoutNanos / 1_000L)
                    .append(", elapsedUs=").append(slot.elapsedNanos / 1_000L)
                    .append(", completed=").append(slot.completedTokens)
                    .append(", pending=").append(slot.pendingTokens)
                    .append(", result=").append(slot.result).append('}');
        }
        MCVulkanRT.LOGGER.error(evidence.toString());
    }

    private static Slot[] createRing() {
        Slot[] slots = new Slot[CAPACITY];
        for (int index = 0; index < slots.length; index++) {
            slots[index] = new Slot();
        }
        return slots;
    }

    private static final class Slot {
        private volatile long sequence;
        private long timestampNanos;
        private int phase;
        private long tokenSequence;
        private int imageIndex;
        private long semaphore;
        private long queue;
        private long swapchain;
        private long requestedTimeoutNanos;
        private long elapsedNanos;
        private long completedTokens;
        private int pendingTokens;
        private int result;
    }

    @Name("top.ceroxe.mcvulkanrt.VulkanPresentLifecycle")
    @Label("MCVulkanRT Vulkan Present Lifecycle")
    @Category({"MCVulkanRT", "Vulkan", "WSI"})
    @StackTrace(false)
    static final class VulkanPresentEvent extends Event {
        long sequence;
        int phase;
        long tokenSequence;
        int imageIndex;
        long semaphore;
        long queue;
        long swapchain;
        long requestedTimeoutNanos;
        long elapsedNanos;
        long completedTokens;
        int pendingTokens;
        int result;
    }
}
