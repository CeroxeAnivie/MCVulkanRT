package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

/**
 * Render-thread bridge accounting for one Minecraft outer frame.
 *
 * <p>This intentionally records only work MCVulkanRT adds around Minecraft's
 * lifecycle. It lets the takeover report distinguish vanilla extraction/render
 * time from bridge snapshots and from the native Vulkan update without changing
 * scheduling or waiting for any worker.</p>
 */
public final class RtTakeoverBridgeTelemetry {
    private long frameSequence;
    private long terrainPrepareMicros;
    private long bootstrapPumpMicros;
    private long foregroundChunkFlushMicros;
    private long residentChunkFlushMicros;
    private long sectionRefreshFlushMicros;
    private long replacementMicros;
    private int foregroundChunksDrained;
    private int residentChunksDrained;
    private int sectionsRefreshed;
    private int foregroundChunksPending;
    private int residentChunksPending;
    private int sectionsPending;

    /** Returns the completed bridge record and starts accounting for the next outer frame. */
    public synchronized Snapshot beginFrame(long minecraftFrameSequence) {
        if (minecraftFrameSequence < 0L) {
            throw new IllegalArgumentException("minecraftFrameSequence must not be negative");
        }
        Snapshot previous = snapshot();
        frameSequence = minecraftFrameSequence;
        terrainPrepareMicros = 0L;
        bootstrapPumpMicros = 0L;
        foregroundChunkFlushMicros = 0L;
        residentChunkFlushMicros = 0L;
        sectionRefreshFlushMicros = 0L;
        replacementMicros = 0L;
        foregroundChunksDrained = 0;
        residentChunksDrained = 0;
        sectionsRefreshed = 0;
        foregroundChunksPending = 0;
        residentChunksPending = 0;
        sectionsPending = 0;
        return previous;
    }

    public synchronized void reset() {
        frameSequence = 0L;
        terrainPrepareMicros = 0L;
        bootstrapPumpMicros = 0L;
        foregroundChunkFlushMicros = 0L;
        residentChunkFlushMicros = 0L;
        sectionRefreshFlushMicros = 0L;
        replacementMicros = 0L;
        foregroundChunksDrained = 0;
        residentChunksDrained = 0;
        sectionsRefreshed = 0;
        foregroundChunksPending = 0;
        residentChunksPending = 0;
        sectionsPending = 0;
    }

    public synchronized void recordTerrainPrepare(long elapsedNanos) {
        terrainPrepareMicros += micros(elapsedNanos);
    }

    public synchronized void recordBootstrapPump(long elapsedNanos) {
        bootstrapPumpMicros += micros(elapsedNanos);
    }

    public synchronized void recordForegroundChunkFlush(long elapsedNanos, int before, int after) {
        foregroundChunkFlushMicros += micros(elapsedNanos);
        foregroundChunksDrained += drained(before, after);
        foregroundChunksPending = nonNegative(after);
    }

    public synchronized void recordResidentChunkFlush(long elapsedNanos, int before, int after) {
        residentChunkFlushMicros += micros(elapsedNanos);
        residentChunksDrained += drained(before, after);
        residentChunksPending = nonNegative(after);
    }

    public synchronized void recordSectionRefreshFlush(long elapsedNanos, int before, int after) {
        sectionRefreshFlushMicros += micros(elapsedNanos);
        sectionsRefreshed += drained(before, after);
        sectionsPending = nonNegative(after);
    }

    public synchronized void recordReplacement(long elapsedNanos) {
        replacementMicros += micros(elapsedNanos);
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(
                frameSequence,
                terrainPrepareMicros,
                bootstrapPumpMicros,
                foregroundChunkFlushMicros,
                residentChunkFlushMicros,
                sectionRefreshFlushMicros,
                replacementMicros,
                foregroundChunksDrained,
                residentChunksDrained,
                sectionsRefreshed,
                foregroundChunksPending,
                residentChunksPending,
                sectionsPending
        );
    }

    private static int drained(int before, int after) {
        return Math.max(0, nonNegative(before) - nonNegative(after));
    }

    private static int nonNegative(int value) {
        return Math.max(0, value);
    }

    private static long micros(long nanos) {
        return Math.max(0L, nanos / 1_000L);
    }

    public record Snapshot(
            long frameSequence,
            long terrainPrepareMicros,
            long bootstrapPumpMicros,
            long foregroundChunkFlushMicros,
            long residentChunkFlushMicros,
            long sectionRefreshFlushMicros,
            long replacementMicros,
            int foregroundChunksDrained,
            int residentChunksDrained,
            int sectionsRefreshed,
            int foregroundChunksPending,
            int residentChunksPending,
            int sectionsPending
    ) {
        public Snapshot {
            if (frameSequence < 0L || terrainPrepareMicros < 0L || bootstrapPumpMicros < 0L
                    || foregroundChunkFlushMicros < 0L || residentChunkFlushMicros < 0L
                    || sectionRefreshFlushMicros < 0L || replacementMicros < 0L
                    || foregroundChunksDrained < 0 || residentChunksDrained < 0 || sectionsRefreshed < 0
                    || foregroundChunksPending < 0 || residentChunksPending < 0 || sectionsPending < 0) {
                throw new IllegalArgumentException("bridge timing values must not be negative");
            }
        }

        public String asLogFragment() {
            return "bridge{seq=" + frameSequence
                    + ", prepareUs=" + terrainPrepareMicros
                    + ", pumpUs=" + bootstrapPumpMicros
                    + ", foregroundFlushUs=" + foregroundChunkFlushMicros
                    + ", residentFlushUs=" + residentChunkFlushMicros
                    + ", sectionFlushUs=" + sectionRefreshFlushMicros
                    + ", replacementUs=" + replacementMicros
                    + ", drained=chunks:" + foregroundChunksDrained + "/" + residentChunksDrained
                    + ",sections:" + sectionsRefreshed
                    + ", pending=chunks:" + foregroundChunksPending + "/" + residentChunksPending
                    + ",sections:" + sectionsPending
                    + "}";
        }
    }
}
