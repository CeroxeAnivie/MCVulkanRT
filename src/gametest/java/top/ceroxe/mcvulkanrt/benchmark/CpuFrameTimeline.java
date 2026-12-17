package top.ceroxe.mcvulkanrt.benchmark;

import jdk.jfr.Enabled;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** CPU markers commit on frame return even when every GPU query slot is still busy. */
public final class CpuFrameTimeline {
    public enum Point { CONFIGURE_START, CONFIGURE_END, ACQUIRE_START, ACQUIRE_END, EXTRACT_START, EXTRACT_END,
        RENDER_START, RENDER_END, BLIT_START, BLIT_END, SUBMIT_START, SUBMIT_END, PRESENT_START, PRESENT_END,
        SWAP_START, SWAP_END, LIMIT_START, LIMIT_END, FENCE_START, FENCE_END }

    private static final boolean ENABLED = ComponentTiming.ENABLED && Boolean.getBoolean("mcvulkanrt.cpuFrameTimeline");
    private static Sample current;

    @Name("mcvulkanrt.CpuFrameTimeline") @StackTrace(false) @Enabled(true)
    static final class Sample extends Event {
        long sequence, cpuStart, cpuEnd;
        long configureStart, configureEnd, acquireStart, acquireEnd, extractStart, extractEnd;
        long renderStart, renderEnd, blitStart, blitEnd, submitStart, submitEnd;
        long presentStart, presentEnd, swapStart, swapEnd, limitStart, limitEnd;
        long fenceStart, fenceEnd;
    }

    private CpuFrameTimeline() {}

    public static void begin() {
        if (!ENABLED) return;
        current = null;
        if (ComponentTiming.windowActive()) {
            var sample = new Sample();
            if (sample.isEnabled()) {
                sample.cpuStart = System.nanoTime();
                current = sample;
            }
        }
    }

    public static void sequence(long sequence) {
        if (current != null) current.sequence = sequence;
    }

    public static void mark(Point point) {
        var sample = current;
        if (sample == null) return;
        long now = System.nanoTime();
        switch (point) {
            case CONFIGURE_START -> sample.configureStart = now;
            case CONFIGURE_END -> sample.configureEnd = now;
            case ACQUIRE_START -> sample.acquireStart = now;
            case ACQUIRE_END -> sample.acquireEnd = now;
            case EXTRACT_START -> sample.extractStart = now;
            case EXTRACT_END -> sample.extractEnd = now;
            case RENDER_START -> sample.renderStart = now;
            case RENDER_END -> sample.renderEnd = now;
            case BLIT_START -> sample.blitStart = now;
            case BLIT_END -> sample.blitEnd = now;
            case SUBMIT_START -> sample.submitStart = now;
            case SUBMIT_END -> sample.submitEnd = now;
            case PRESENT_START -> sample.presentStart = now;
            case PRESENT_END -> sample.presentEnd = now;
            case SWAP_START -> sample.swapStart = now;
            case SWAP_END -> sample.swapEnd = now;
            case LIMIT_START -> sample.limitStart = now;
            case LIMIT_END -> sample.limitEnd = now;
            case FENCE_START -> sample.fenceStart = now;
            case FENCE_END -> sample.fenceEnd = now;
        }
    }

    public static void end() {
        var sample = current;
        if (sample == null) return;
        current = null;
        sample.cpuEnd = System.nanoTime();
        sample.commit();
    }
}
