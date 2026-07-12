package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Process-local monotonic clock shared by every RT takeover layer.
 *
 * <p>Wall-clock log prefixes are too coarse for queue causality and can move when
 * the system clock is adjusted. All takeover diagnostics use this origin so a
 * smoke parser can subtract Minecraft, bridge, native, and presentation events
 * without correlating independent clocks.</p>
 */
public final class RtTakeoverTimeline {
    private static final long ORIGIN_NANOS = System.nanoTime();
    private static final boolean EDGE_LOGGING_ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final boolean VERBOSE_IO_ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.verboseIo");
    private static final Set<String> OBSERVED_EDGE_KEYS = ConcurrentHashMap.newKeySet();

    private RtTakeoverTimeline() {
    }

    public static long elapsedMillis() {
        return Math.max(0L, (System.nanoTime() - ORIGIN_NANOS) / 1_000_000L);
    }

    public static void resetEdges() {
        if (EDGE_LOGGING_ENABLED) {
            OBSERVED_EDGE_KEYS.clear();
        }
    }

    public static void logEdge(String edge, String details) {
        if (!EDGE_LOGGING_ENABLED) {
            return;
        }
        if (!VERBOSE_IO_ENABLED && !OBSERVED_EDGE_KEYS.add("edge:" + edge)) {
            return;
        }
        MCVulkanRT.LOGGER.info(
                "rt takeover edge: T={}ms, edge={}, {}",
                elapsedMillis(),
                edge,
                details == null || details.isBlank() ? "details=none" : details
        );
    }

    public static void logEdgeOnce(String key, String edge, String details) {
        if (EDGE_LOGGING_ENABLED && OBSERVED_EDGE_KEYS.add(key)) {
            logEdge(edge, details);
        }
    }

    public static boolean verboseIoEnabled() {
        return VERBOSE_IO_ENABLED;
    }
}
