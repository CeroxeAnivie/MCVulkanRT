package top.ceroxe.mcvulkanrt.renderer;

import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** Monotonic timestamps for one presented native sequence. Future completion publishes the worker fields. */
@Name("mcvulkanrt.LightingFrameTiming")
@StackTrace(false)
final class LightingFrameTiming extends Event {
    long sequence, prepareStart, enqueued, workerStart, submitStart, submitEnd, acquired;
    long waitStart, waitEnd, compositeStart, compositeEnd;
    long outputOffered, displayWaitStart, displayWaitEnd;
    boolean presented;

    static LightingFrameTiming start(long sequence, long prepareStart) {
        if (!ComponentTiming.ENABLED || !ComponentTiming.windowActive()) return null;
        var timing = new LightingFrameTiming();
        if (!timing.isEnabled()) return null;
        timing.sequence = sequence;
        timing.prepareStart = prepareStart;
        return timing;
    }
}
