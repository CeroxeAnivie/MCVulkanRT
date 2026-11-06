package top.ceroxe.mcvulkanrt.diagnostics;

import java.lang.management.ManagementFactory;
import jdk.jfr.*;

/** Timestamped submissions join JFR's OS thread IDs to native CPU and wait stack samples. */
@Name("mcvulkanrt.NativeSubmit") @Label("RTXPT submit") @StackTrace(false)
public final class NativeSubmitEvent extends Event implements AutoCloseable {
    private static final java.lang.management.ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    private final transient long cpuStart;
    public long submission, revision, cameraSequence, startNanos, endNanos, threadCpuNanos;
    public int width, height;
    public NativeSubmitEvent(long submission, long revision, long cameraSequence, int width, int height) {
        this.submission=submission; this.revision=revision; this.cameraSequence=cameraSequence;
        this.width=width; this.height=height;
        cpuStart=THREADS.isCurrentThreadCpuTimeSupported()?THREADS.getCurrentThreadCpuTime():-1;
        startNanos=System.nanoTime(); begin();
    }
    @Override public void close() {
        endNanos=System.nanoTime(); end();
        threadCpuNanos=cpuStart<0?-1:THREADS.getCurrentThreadCpuTime()-cpuStart;
        commit();
    }
}
