package top.ceroxe.mcvulkanrt.manualprofile;

import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinUser.GUITHREADINFO;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** Read the render thread's Win32 modal-loop flags while it is still inside a slow poll. */
final class ManualPollWindowState {
    private static final long SAMPLE_PERIOD_NS = TimeUnit.MILLISECONDS.toNanos(50);
    private record Sample(long start, int reads, int failed, int flags) {}
    private volatile long activePoll;
    private volatile Sample latest;

    static ManualPollWindowState start() {
        if (!Platform.isWindows()) return null;
        try {
            int threadId = Kernel32.INSTANCE.GetCurrentThreadId();
            var user32 = User32.INSTANCE;
            var state = new ManualPollWindowState();
            Thread owner = Thread.currentThread();
            Thread.ofPlatform().daemon().name("Manual slow GLFW poll sampler").start(() -> state.observe(owner, threadId, user32));
            return state;
        } catch (LinkageError failure) {
            System.getLogger("ManualProfile").log(System.Logger.Level.WARNING, "Win32 poll sampling unavailable", failure);
            return null;
        }
    }

    private void observe(Thread owner, int threadId, User32 user32) {
        var info = new GUITHREADINFO();
        while (owner.isAlive()) {
            LockSupport.parkNanos(SAMPLE_PERIOD_NS);
            long start = activePoll;
            if (start == 0 || System.nanoTime() - start < SAMPLE_PERIOD_NS) continue;
            boolean ok = user32.GetGUIThreadInfo(threadId, info);
            if (activePoll != start) continue;
            Sample prev = latest;
            if (prev == null || prev.start != start) prev = new Sample(start, 0, 0, 0);
            latest = new Sample(start, prev.reads + (ok ? 1 : 0), prev.failed + (ok ? 0 : 1), prev.flags | (ok ? info.flags : 0));
        }
    }

    void begin(long start) { activePoll = start; }

    void end(long start, ManualFrameEvent frame) {
        activePoll = 0;
        if (frame == null) return;
        Sample sample = latest;
        frame.winGuiSampler = true;
        if (sample != null && sample.start == start) {
            frame.winGuiSamples += sample.reads;
            frame.winGuiFailed += sample.failed;
            frame.winGuiFlags |= sample.flags;
        }
    }
}
