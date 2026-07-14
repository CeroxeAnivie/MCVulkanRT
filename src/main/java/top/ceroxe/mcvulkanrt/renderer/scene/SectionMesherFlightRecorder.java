package top.ceroxe.mcvulkanrt.renderer.scene;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Causality-only phase evidence for a single immutable section mesh build.
 *
 * <p>The first RT foreground can only become visible after every frozen
 * section has completed CPU meshing.  A total worker duration cannot tell
 * whether its long tail is input classification or surface emission.  The
 * event also preserves block/fluid source counts and output faces, so an
 * observed surface cost can be joined to the exact material mix without
 * putting a clock inside the voxel loop. This recorder is therefore enabled only by the
 * existing smoke causality switch and emits fixed primitive fields to JFR.
 * Normal gameplay does not read a clock in the inner meshing loops.</p>
 */
public final class SectionMesherFlightRecorder {
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final long MAX_EVENTS = Long.getLong(
            "mcvulkanrt.takeoverFlightRecorder.sectionMesherMaxEvents", 16_384L
    );
    private static final AtomicLong ATTEMPTS = new AtomicLong();
    private static final ThreadMXBean THREAD_MX_BEAN = ManagementFactory.getThreadMXBean();

    private SectionMesherFlightRecorder() {
    }

    public static boolean enabled() {
        return ENABLED;
    }

    public static long currentThreadCpuNanos() {
        return THREAD_MX_BEAN.isCurrentThreadCpuTimeSupported()
                && THREAD_MX_BEAN.isThreadCpuTimeEnabled()
                ? Math.max(0L, THREAD_MX_BEAN.getCurrentThreadCpuTime())
                : 0L;
    }

    public static void record(
            SectionKey key,
            int faces,
            int blockSources,
            int fluidSources,
            long classificationNanos,
            long classificationCpuNanos,
            long surfaceEmissionNanos,
            long surfaceEmissionCpuNanos,
            long totalNanos
    ) {
        if (!ENABLED || ATTEMPTS.incrementAndGet() > MAX_EVENTS) {
            return;
        }
        SectionMesherEvent event = new SectionMesherEvent();
        if (!event.isEnabled()) {
            return;
        }
        event.sectionX = key.x();
        event.sectionY = key.y();
        event.sectionZ = key.z();
        event.faces = faces;
        event.blockSources = blockSources;
        event.fluidSources = fluidSources;
        event.classificationNanos = classificationNanos;
        event.classificationCpuNanos = classificationCpuNanos;
        event.surfaceEmissionNanos = surfaceEmissionNanos;
        event.surfaceEmissionCpuNanos = surfaceEmissionCpuNanos;
        event.totalNanos = totalNanos;
        event.commit();
    }

    @Name("top.ceroxe.mcvulkanrt.SectionMesherPhase")
    @Label("MCVulkanRT Section Mesher Phases")
    @Category({"MCVulkanRT", "Scene", "Meshing"})
    @StackTrace(false)
    static final class SectionMesherEvent extends Event {
        int sectionX;
        int sectionY;
        int sectionZ;
        int faces;
        int blockSources;
        int fluidSources;
        long classificationNanos;
        long classificationCpuNanos;
        long surfaceEmissionNanos;
        long surfaceEmissionCpuNanos;
        long totalNanos;
    }
}
