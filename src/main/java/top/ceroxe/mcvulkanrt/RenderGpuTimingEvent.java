package top.ceroxe.mcvulkanrt;

import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.rt.renderer.api.Renderer;

/** Occasional public GPU timestamp snapshot, distinct from CPU delivery latency. */
@Name("mcvulkanrt.GpuTiming")
@StackTrace(false)
public final class RenderGpuTimingEvent extends Event {
    public long sequence, completedSamples, averageTraceNanos, averageTotalNanos, maxTotalNanos;
    public long nativeOpaqueInstances;
    public static void record(Renderer renderer, long sequence) {
        var event = new RenderGpuTimingEvent();
        if (!event.isEnabled()) return;
        var timing = renderer.diagnostics().frameGpuTiming();
        event.sequence = sequence; event.completedSamples = timing.completedSamples();
        event.averageTraceNanos = timing.averageTraceNanos(); event.averageTotalNanos = timing.averageTotalNanos();
        event.maxTotalNanos = timing.maxTotalNanos();
        event.nativeOpaqueInstances=top.ceroxe.mcvulkanrt.bridge.NativeTraversalScope.encodedInstances();
        event.commit();
    }
}
