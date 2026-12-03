package top.ceroxe.mcvulkanrt.benchmark;

import java.util.Arrays;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** Owned by the render thread; no allocation in the frame callback. */
public final class FrameProbe {
    private static final long[] intervals = new long[100_000];
    private static int count, unexpected, waitingFrames, fallbackFrames, activeFrames;
    private static int loadedMin, loadedMax, sectionsMin, sectionsMax, over33ms, over50ms;
    private static long last, total;
    private static long tracesAtStart, reuseAtStart;
    private static double rtMilliseconds;
    private static boolean running, rt, allowStreaming;
    private static Window window;
    private static final SlowFrame slowFrame = new SlowFrame();
    @jdk.jfr.Name("mcvulkanrt.SlowFrame")
    @jdk.jfr.Threshold("8 ms")
    @jdk.jfr.StackTrace(false)
    static final class SlowFrame extends jdk.jfr.Event {
        boolean rayTracing;
        int frame, sections;
        double intervalMs;
        String mode;
    }
    @jdk.jfr.Name("mcvulkanrt.BenchmarkWindow")
    @jdk.jfr.StackTrace(false)
    static final class Window extends jdk.jfr.Event {
        boolean rayTracing, streaming;
        int frames;
        double fps;
    }
    private FrameProbe() {}
    public static void start(boolean enabled) {
        start(enabled, false);
    }
    public static void start(boolean enabled, boolean streamingAllowed) {
        count = 0; unexpected = 0; waitingFrames = 0; fallbackFrames = 0; activeFrames = 0;
        loadedMin = Integer.MAX_VALUE; loadedMax = 0; sectionsMin = Integer.MAX_VALUE; sectionsMax = 0;
        over33ms = 0; over50ms = 0; last = 0; total = 0; rtMilliseconds = 0;
        rt = enabled; allowStreaming = streamingAllowed; running = true;
        tracesAtStart = top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.tracedFrames();
        reuseAtStart = top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.reusedFrames();
        window = new Window(); window.rayTracing = enabled; window.streaming = streamingAllowed; window.begin();
        ComponentTiming.beginWindow(enabled, streamingAllowed);
    }
    private static final boolean MANUAL_DIAGNOSTICS=Boolean.getBoolean("mcvulkanrt.manualSlowDiagnostics");
    public static void frame() {
        if (MANUAL_DIAGNOSTICS && ManualInputControl.active()) {
            ManualFrameDiagnostics.frame();
            return;
        }
        if (!running) return;
        long now = System.nanoTime();
        if (last != 0) {
            if (count == intervals.length) throw new IllegalStateException("Benchmark sample capacity exceeded");
            long duration = now - last;
            ShadowPathComparison.recordFrame(duration);
            intervals[count++] = duration; total += duration;
            var state = RenderStatus.current();
            if (duration > 8_000_000L && slowFrame.isEnabled()) {
                slowFrame.end();
                slowFrame.rayTracing = rt; slowFrame.frame = count - 1;
                slowFrame.intervalMs = duration / 1e6; slowFrame.sections = state.sections();
                slowFrame.mode = state.mode().name(); slowFrame.commit();
            }
            if (duration > 33_333_333L) over33ms++;
            if (duration > 50_000_000L) over50ms++;
            if (state.mode() == RenderStatus.Mode.ACTIVE) activeFrames++;
            boolean expected = state.mode() == (rt ? RenderStatus.Mode.ACTIVE : RenderStatus.Mode.DISABLED);
            if (!expected) {
                if (state.mode() == RenderStatus.Mode.WAITING && allowStreaming) waitingFrames++;
                else unexpected++;
            }
            if (state.mode() == RenderStatus.Mode.FALLBACK) fallbackFrames++;
            if (rt && state.mode() == RenderStatus.Mode.ACTIVE) rtMilliseconds += state.milliseconds();
        }
        var client = Minecraft.getInstance();
        int loaded = client.level == null ? 0 : client.level.getChunkSource().getLoadedChunksCount();
        int sections = RenderStatus.current().sections();
        loadedMin = Math.min(loadedMin, loaded); loadedMax = Math.max(loadedMax, loaded);
        sectionsMin = Math.min(sectionsMin, sections); sectionsMax = Math.max(sectionsMax, sections);
        ComponentTiming.traceFrame(last==0?0:now-last,
            client.player==null?0:client.player.getYRot(),client.player==null?0:client.player.getXRot());
        last = now;
        if (slowFrame.isEnabled()) slowFrame.begin();
    }
    public static Result stop() {
        running = false;
        if (count < 2) throw new IllegalStateException("Insufficient benchmark frames");
        long[] samples = Arrays.copyOf(intervals, count), sorted = samples.clone();
        Arrays.sort(sorted);
        int over16ms = 0, over25ms = 0, slowRun = 0, longestSlowRun = 0;
        for (long duration : samples) {
            if (duration > 16_666_667L) { over16ms++; longestSlowRun = Math.max(longestSlowRun, ++slowRun); }
            else slowRun = 0;
            if (duration > 25_000_000L) over25ms++;
        }
        var result = new Result(count, total / 1e9, count * 1e9 / total, total / 1e6 / count,
                percentile(sorted, .50), percentile(sorted, .95), percentile(sorted, .99), percentile(sorted, .999),
                sorted[count - 1] / 1e6, rtMilliseconds / Math.max(activeFrames, 1), unexpected,
                activeFrames, waitingFrames, fallbackFrames, loadedMin, loadedMax,
                sectionsMin, sectionsMax, over16ms, over25ms, over33ms, over50ms, longestSlowRun,
                top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.tracedFrames() - tracesAtStart,
                top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.reusedFrames() - reuseAtStart, samples);
        window.frames = count; window.fps = result.fps(); window.end(); window.commit(); window = null;
        ComponentTiming.endWindow(result.frames());
        return result;
    }
    public static void stopIfRunning() { running = false; window = null; }
    private static double percentile(long[] values, double fraction) {
        return values[(int)Math.ceil(values.length * fraction) - 1] / 1e6;
    }
    public record Result(int frames, double seconds, double fps, double meanMs, double p50Ms,
            double p95Ms, double p99Ms, double p999Ms, double maxMs, double rtMs, int unexpectedFrames,
            int activeFrames, int waitingFrames, int fallbackFrames, int loadedMin, int loadedMax,
            int sectionsMin, int sectionsMax, int over16ms, int over25ms, int over33ms, int over50ms,
            int longestSlowRun, long tracedFrames, long reusedFrames, long[] intervalsNs) {
        public String summary() {
            return String.format(Locale.ROOT,
                    "frames=%d, seconds=%.3f, FPS=%.2f, meanMs=%.3f, p50Ms=%.3f, p95Ms=%.3f, p99Ms=%.3f, p999Ms=%.3f, maxMs=%.3f, RTms=%.3f, active=%d, waiting=%d, fallback=%d, loadedChunks=%d..%d, RTSections=%d..%d, >16.7ms=%d, >25ms=%d, >33ms=%d, >50ms=%d, longestSlowRun=%d, unexpectedFrames=%d, traced=%d, reused=%d",
                    frames, seconds, fps, meanMs, p50Ms, p95Ms, p99Ms, p999Ms, maxMs, rtMs, activeFrames,
                    waitingFrames, fallbackFrames, loadedMin, loadedMax, sectionsMin, sectionsMax,
                    over16ms, over25ms, over33ms, over50ms, longestSlowRun, unexpectedFrames, tracedFrames, reusedFrames);
        }
    }
}
