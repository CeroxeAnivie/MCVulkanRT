package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.vulkan.VkDevice;

import java.util.Objects;

/**
 * World-level TLAS cache built from the renderer-owned section BLAS set.
 *
 * <p>The section BLAS cache can change many times while Minecraft streams chunks.
 * Rebuilding the TLAS after every small BLAS batch would put a second synchronous
 * Vulkan build on the render path exactly when chunk loading is already hot. This
 * cache therefore rebuilds immediately for the first usable TLAS, closes stale TLAS
 * on full empty transitions, and otherwise waits until the section BLAS backlog is
 * drained before replacing an existing world TLAS.</p>
 */
final class RtWorldTlasCache implements AutoCloseable {
    private static final long UNBUILT_REVISION = -1L;
    private static final long DEFAULT_MIN_REBUILD_INTERVAL_MILLIS = 100L;
    private static final String MIN_REBUILD_INTERVAL_MILLIS_PROPERTY = "mcvulkanrt.rt.worldTlas.minRebuildIntervalMillis";

    private final VkDevice device;
    private final long allocator;
    private final RtCommandContext commandContext;
    private final int scratchAlignmentBytes;
    private final long minRebuildIntervalNanos;

    private RtAccelerationStructure currentTlas;
    private long builtRevision = UNBUILT_REVISION;
    private long latestObservedRevision = UNBUILT_REVISION;
    private int latestObservedInstances;
    private int latestObservedPendingSectionBuilds;
    private long latestObservedPendingTriangles;
    private long latestObservedCachedTriangles;
    private long rebuildPasses;
    private long deferredPasses;
    private long coalescedPasses;
    private long emptyTransitions;
    private long totalInstancesBuilt;
    private long lastRebuildMillis;
    private long maxRebuildMillis;
    private long totalRebuildMillis;
    private long nextCoalescedRebuildNanos;
    private boolean deferredByPendingBacklog;
    private boolean closed;

    RtWorldTlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes
    ) {
        this(
                device,
                allocator,
                commandContext,
                scratchAlignmentBytes,
                positiveLongProperty(
                        MIN_REBUILD_INTERVAL_MILLIS_PROPERTY,
                        DEFAULT_MIN_REBUILD_INTERVAL_MILLIS
                )
        );
    }

    RtWorldTlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes,
            long minRebuildIntervalMillis
    ) {
        this.device = Objects.requireNonNull(device, "device");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        this.allocator = allocator;
        this.commandContext = Objects.requireNonNull(commandContext, "commandContext");
        if (scratchAlignmentBytes <= 0) {
            throw new IllegalArgumentException("scratchAlignmentBytes must be positive");
        }
        this.scratchAlignmentBytes = scratchAlignmentBytes;
        if (minRebuildIntervalMillis < 0L) {
            throw new IllegalArgumentException("minRebuildIntervalMillis must not be negative");
        }
        this.minRebuildIntervalNanos = minRebuildIntervalMillis * 1_000_000L;
    }

    synchronized RtAccelerationStructure processFrameBudget(RtSectionBlasCache sectionBlasCache) {
        Objects.requireNonNull(sectionBlasCache, "sectionBlasCache");
        if (closed) {
            throw new IllegalStateException("RT world TLAS cache is already closed");
        }

        RtSectionBlasCache.TlasBuildInput input = sectionBlasCache.snapshotTlasBuildInput();
        latestObservedRevision = input.revision();
        latestObservedInstances = input.instances().size();
        latestObservedPendingSectionBuilds = input.pendingSectionBuilds();
        latestObservedPendingTriangles = input.pendingTriangles();
        latestObservedCachedTriangles = input.cachedTriangles();

        if (input.revision() == builtRevision) {
            return null;
        }
        if (input.instances().isEmpty()) {
            transitionToEmpty(input.revision());
            return null;
        }

        /*
         * The first TLAS is allowed through even during chunk streaming so the backend
         * reaches a real world top-level AS early. Once one exists, replacing it waits
         * for BLAS backlog drain; stale-but-valid TLAS is much cheaper than rebuilding
         * a large TLAS every frame during terrain generation.
         */
        if (currentTlas != null && input.hasPendingSectionBuilds()) {
            deferredPasses++;
            deferredByPendingBacklog = true;
            return null;
        }

        if (shouldCoalesceStableUpdate()) {
            coalescedPasses++;
            return null;
        }

        rebuild(input);
        return currentTlas;
    }

    synchronized String summary(String name) {
        return name
                + "{hasTlas=" + (currentTlas != null)
                + ", builtRevision=" + builtRevision
                + ", latestRevision=" + latestObservedRevision
                + ", observedInstances=" + latestObservedInstances
                + ", pendingSectionBuilds=" + latestObservedPendingSectionBuilds
                + ", pendingTriangles=" + latestObservedPendingTriangles
                + ", cachedTriangles=" + latestObservedCachedTriangles
                + ", rebuildPasses=" + rebuildPasses
                + ", deferredPasses=" + deferredPasses
                + ", coalescedPasses=" + coalescedPasses
                + ", emptyTransitions=" + emptyTransitions
                + ", totalInstancesBuilt=" + totalInstancesBuilt
                + ", lastRebuildMillis=" + lastRebuildMillis
                + ", maxRebuildMillis=" + maxRebuildMillis
                + ", totalRebuildMillis=" + totalRebuildMillis
                + ", minRebuildIntervalMillis=" + minRebuildIntervalNanos / 1_000_000L
                + (currentTlas == null ? ", worldTlas=empty" : ", " + currentTlas.summary("worldTlas"))
                + "}";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (currentTlas != null) {
            currentTlas.close();
            currentTlas = null;
        }
    }

    private void transitionToEmpty(long revision) {
        if (currentTlas != null) {
            currentTlas.close();
            currentTlas = null;
        }
        builtRevision = revision;
        deferredByPendingBacklog = false;
        nextCoalescedRebuildNanos = 0L;
        emptyTransitions++;
    }

    private boolean shouldCoalesceStableUpdate() {
        if (currentTlas == null || deferredByPendingBacklog || minRebuildIntervalNanos == 0L) {
            return false;
        }

        long now = System.nanoTime();
        return now < nextCoalescedRebuildNanos;
    }

    private void rebuild(RtSectionBlasCache.TlasBuildInput input) {
        long rebuildStart = System.nanoTime();
        RtAccelerationStructure next = RtAccelerationStructure.buildWorldTlas(
                device,
                allocator,
                commandContext,
                scratchAlignmentBytes,
                input.instances()
        );

        RtAccelerationStructure previous = currentTlas;
        try {
            if (previous != null) {
                previous.close();
            }
        } catch (RuntimeException ex) {
            next.close();
            throw ex;
        }

        currentTlas = next;
        builtRevision = input.revision();
        rebuildPasses++;
        totalInstancesBuilt += input.instances().size();
        recordRebuildTelemetry(System.nanoTime() - rebuildStart);
        deferredByPendingBacklog = false;
        nextCoalescedRebuildNanos = System.nanoTime() + minRebuildIntervalNanos;
    }

    private void recordRebuildTelemetry(long elapsedNanos) {
        long elapsedMillis = elapsedNanos / 1_000_000L;
        lastRebuildMillis = elapsedMillis;
        maxRebuildMillis = Math.max(maxRebuildMillis, elapsedMillis);
        totalRebuildMillis += elapsedMillis;
    }

    private static long positiveLongProperty(String name, long defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(value);
            return parsed >= 0L ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }
}
