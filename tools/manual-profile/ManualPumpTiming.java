package top.ceroxe.mcvulkanrt.manualprofile;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;

/** The following ManualFrame carries its preceding gap through the existing JFR export. */
public final class ManualPumpTiming {
    public enum Family { WINDOW, MOUSE, KEYBOARD }
    private static ThreadMXBean cpuClock;
    private static ManualPollWindowState windows;
    private static Thread renderThread;
    private static ManualFrameEvent gap;
    private static long pollWallStart, pollCpuStart, callbackStart;
    private static int depth;
    private static String outerCallback;
    private static Family outerFamily;

    private ManualPumpTiming() {}

    public static void afterRender(long ordinal) {
        gap = new ManualFrameEvent();
        gap.gapFromOrdinal = ordinal;
    }

    public static ManualFrameEvent takeFrame() {
        if (renderThread == null) {
            renderThread = Thread.currentThread();
            ThreadMXBean threads = ManagementFactory.getThreadMXBean();
            if (threads.isCurrentThreadCpuTimeSupported() && threads.isThreadCpuTimeEnabled()) cpuClock = threads;
            windows = ManualPollWindowState.start();
        }
        var frame = gap;
        gap = null;
        // A synchronous loading-screen render can split an open poll. Neither half
        // is a whole poll, and its eventual return must not write into the next gap.
        if (frame != null && pollWallStart != 0) {
            frame.incompleteCallbacks = true;
            if (windows != null) windows.end(pollWallStart, null);
        }
        pollWallStart = 0;
        depth = 0;
        return frame == null ? new ManualFrameEvent() : frame;
    }

    public static ManualFrameEvent gap() {
        return Thread.currentThread() == renderThread ? gap : null;
    }

    public static void beginPoll(ManualFrameEvent frame) {
        pollCpuStart = cpuClock == null ? -1 : cpuClock.getCurrentThreadCpuTime();
        pollWallStart = System.nanoTime();
        if (frame.pollCalls++ == 0) frame.pollStart = pollWallStart;
        if (windows != null) windows.begin(pollWallStart);
    }

    public static void endPoll(ManualFrameEvent frame) {
        if (gap != frame) return;
        frame.pollEnd = System.nanoTime();
        frame.pollWallNs += frame.pollEnd - pollWallStart;
        long cpuEnd = cpuClock == null ? -1 : cpuClock.getCurrentThreadCpuTime();
        if (windows != null) windows.end(pollWallStart, frame);
        if (frame.pollCpuNs >= 0 && pollCpuStart >= 0 && cpuEnd >= pollCpuStart) {
            frame.pollCpuNs += cpuEnd - pollCpuStart;
        } else frame.pollCpuNs = -1;
        if (depth != 0) frame.incompleteCallbacks = true;
        pollWallStart = 0;
        depth = 0;
    }

    public static void enterCallback(Family family, String name) {
        if (Thread.currentThread() != renderThread || pollWallStart == 0) return;
        ++gap.pollCallbacks;
        switch (family) {
            case WINDOW -> ++gap.windowCallbacks;
            case MOUSE -> ++gap.mouseCallbacks;
            case KEYBOARD -> ++gap.keyboardCallbacks;
        }
        if (depth++ == 0) {
            outerFamily = family;
            outerCallback = name;
            callbackStart = System.nanoTime();
        }
    }

    public static void leaveCallback() {
        if (Thread.currentThread() != renderThread || depth == 0 || --depth != 0) return;
        long elapsed = System.nanoTime() - callbackStart;
        gap.callbackNs += elapsed;
        switch (outerFamily) {
            case WINDOW -> gap.windowCallbackNs += elapsed;
            case MOUSE -> gap.mouseCallbackNs += elapsed;
            case KEYBOARD -> gap.keyboardCallbackNs += elapsed;
        }
        if (elapsed > gap.longestCallbackNs) {
            gap.longestCallbackNs = elapsed;
            gap.longestCallback = outerCallback;
        }
    }
}
