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
        /**
         * A neutral boundary value keeps diagnostics total during bootstrap and
         * after a world reset, when no Minecraft outer frame has completed yet.
         */
        public static Snapshot empty() {
            return new Snapshot(0L, 0L, 0L, 0L, 0L, 0L, 0L, 0, 0, 0, 0, 0, 0);
        }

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

    /**
     * Immutable ownership evidence produced by the Minecraft bridge.
     *
     * <p>The renderer deliberately owns none of the bridge queues represented
     * here. Keeping their counters in this dependency-free value object lets
     * the bridge publish diagnostic evidence without making renderer code
     * depend on mixin hook state or implementation types.</p>
     */
    public record OwnershipSnapshot(
            int visibleChunks,
            int residentChunks,
            int residentOnlyChunks,
            int snapshottedChunks,
            int backgroundInvalidationKeys,
            int pendingForegroundChunks,
            int pendingResidentChunks,
            int pendingUnclassifiedChunks,
            int pendingSectionRefreshes,
            ResidentWindowSnapshot residentWindow,
            long backgroundPacketInvalidations,
            long backgroundDeferredInvalidations,
            long foregroundFirstAdmissions,
            long foregroundContentAdmissions,
            long foregroundReextractAfterEviction,
            long foregroundSourceReuses,
            long bootstrapPinClears,
            long lightRefreshesCoveredByPendingChunkSnapshots
    ) {
        public OwnershipSnapshot {
            residentWindow = java.util.Objects.requireNonNull(residentWindow, "residentWindow");
            if (visibleChunks < 0 || residentChunks < 0 || residentOnlyChunks < 0
                    || snapshottedChunks < 0 || backgroundInvalidationKeys < 0
                    || pendingForegroundChunks < 0 || pendingResidentChunks < 0
                    || pendingUnclassifiedChunks < 0 || pendingSectionRefreshes < 0
                    || backgroundPacketInvalidations < 0L || backgroundDeferredInvalidations < 0L
                    || foregroundFirstAdmissions < 0L || foregroundContentAdmissions < 0L
                    || foregroundReextractAfterEviction < 0L || foregroundSourceReuses < 0L
                    || bootstrapPinClears < 0L || lightRefreshesCoveredByPendingChunkSnapshots < 0L) {
                throw new IllegalArgumentException("bridge ownership counters must not be negative");
            }
        }

        public static OwnershipSnapshot empty() {
            return new OwnershipSnapshot(
                    0, 0, 0, 0, 0, 0, 0, 0, 0,
                    ResidentWindowSnapshot.empty(),
                    0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L
            );
        }

        public String asLogFragment() {
            return "bridgeOwnership{visibleChunks=" + visibleChunks
                    + ", residentChunks=" + residentChunks
                    + ", residentOnlyChunks=" + residentOnlyChunks
                    + ", snapshottedChunks=" + snapshottedChunks
                    + ", backgroundInvalidationKeys=" + backgroundInvalidationKeys
                    + ", pendingForegroundChunks=" + pendingForegroundChunks
                    + ", pendingResidentChunks=" + pendingResidentChunks
                    + ", pendingUnclassifiedChunks=" + pendingUnclassifiedChunks
                    + ", pendingSectionRefreshes=" + pendingSectionRefreshes
                    + ", lastScan=loaded:" + residentWindow.scannedLoadedChunks()
                    + ",visible:" + residentWindow.visibleChunks()
                    + ",residentOnly:" + residentWindow.residentOnlyChunks()
                    + ",entered:" + residentWindow.enteredChunks()
                    + ",left:" + residentWindow.leftChunks()
                    + ",queuedResident:" + residentWindow.newlyQueuedResidentChunks()
                    + ",requestedRadius:" + residentWindow.requestedRadius()
                    + ",cacheKnown:" + residentWindow.cacheWindowKnown()
                    + ",cacheRadius:" + residentWindow.cacheRadius()
                    + ",cacheCenterDelta:" + residentWindow.cacheCenterDeltaX() + '/' + residentWindow.cacheCenterDeltaZ()
                    + ", admissions=backgroundPacket:" + backgroundPacketInvalidations
                    + ",backgroundDeferred:" + backgroundDeferredInvalidations
                    + ",foregroundFirst:" + foregroundFirstAdmissions
                    + ",foregroundContent:" + foregroundContentAdmissions
                    + ",foregroundAfterEviction:" + foregroundReextractAfterEviction
                    + ",foregroundReuse:" + foregroundSourceReuses
                    + ",bootstrapPinClears:" + bootstrapPinClears
                    + ",lightRefreshesCoveredByChunk:" + lightRefreshesCoveredByPendingChunkSnapshots
                    + "}";
        }
    }

    /** Immutable resident-window contribution to {@link OwnershipSnapshot}. */
    public record ResidentWindowSnapshot(
            int scannedLoadedChunks,
            int visibleChunks,
            int residentOnlyChunks,
            int enteredChunks,
            int leftChunks,
            int newlyQueuedResidentChunks,
            int requestedRadius,
            boolean cacheWindowKnown,
            int cacheRadius,
            int cacheCenterDeltaX,
            int cacheCenterDeltaZ
    ) {
        public ResidentWindowSnapshot {
            if (scannedLoadedChunks < 0 || visibleChunks < 0 || residentOnlyChunks < 0
                    || enteredChunks < 0 || leftChunks < 0 || newlyQueuedResidentChunks < 0
                    || requestedRadius < 0 || cacheRadius < -1) {
                throw new IllegalArgumentException("resident window counts must not be negative");
            }
        }

        public static ResidentWindowSnapshot empty() {
            return new ResidentWindowSnapshot(0, 0, 0, 0, 0, 0, 0, false, -1, 0, 0);
        }
    }

    /**
     * Coherent boundary publication: timing and ownership are captured and
     * transferred together so diagnostics cannot accidentally combine facts
     * from two different outer Minecraft frames.
     */
    public record Publication(Snapshot telemetry, OwnershipSnapshot ownership) {
        public Publication {
            telemetry = java.util.Objects.requireNonNull(telemetry, "telemetry");
            ownership = java.util.Objects.requireNonNull(ownership, "ownership");
        }

        public static Publication empty() {
            return new Publication(Snapshot.empty(), OwnershipSnapshot.empty());
        }
    }
}
