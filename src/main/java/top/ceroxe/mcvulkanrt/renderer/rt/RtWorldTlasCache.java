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
    private static final int DEFAULT_MIN_INITIAL_INSTANCES = 64;
    private static final String MIN_REBUILD_INTERVAL_MILLIS_PROPERTY = "mcvulkanrt.rt.worldTlas.minRebuildIntervalMillis";
    private static final String MIN_INITIAL_INSTANCES_PROPERTY = "mcvulkanrt.rt.worldTlas.minInitialInstances";

    private final VkDevice device;
    private final long allocator;
    private final RtCommandContext commandContext;
    private final int scratchAlignmentBytes;
    private final long minRebuildIntervalNanos;
    private final int minInitialInstances;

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
                ),
                positiveIntProperty(MIN_INITIAL_INSTANCES_PROPERTY, DEFAULT_MIN_INITIAL_INSTANCES)
        );
    }

    RtWorldTlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes,
            long minRebuildIntervalMillis,
            int minInitialInstances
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
        if (minInitialInstances <= 0) {
            throw new IllegalArgumentException("minInitialInstances must be positive");
        }
        this.minRebuildIntervalNanos = minRebuildIntervalMillis * 1_000_000L;
        this.minInitialInstances = minInitialInstances;
    }

    synchronized WorldTlasUpdate processFrameBudget(RtSectionBlasCache sectionBlasCache) {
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
        if (shouldDeferInitialBuild(currentTlas == null, input.instances().size(), input.pendingSectionBuilds(), minInitialInstances)) {
            deferredPasses++;
            deferredByPendingBacklog = true;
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
        return new WorldTlasUpdate(currentTlas, builtRevision, input.materialSnapshot());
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
                + ", minInitialInstances=" + minInitialInstances
                + (currentTlas == null ? ", worldTlas=empty" : ", " + currentTlas.summary("worldTlas"))
                + "}";
    }

    synchronized long protectedSectionRevision() {
        return builtRevision;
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

    static boolean shouldDeferInitialBuild(
            boolean currentTlasMissing,
            int instanceCount,
            int pendingSectionBuilds,
            int minInitialInstances
    ) {
        if (instanceCount < 0) {
            throw new IllegalArgumentException("instanceCount must not be negative");
        }
        if (pendingSectionBuilds < 0) {
            throw new IllegalArgumentException("pendingSectionBuilds must not be negative");
        }
        if (minInitialInstances <= 0) {
            throw new IllegalArgumentException("minInitialInstances must be positive");
        }
        return currentTlasMissing && pendingSectionBuilds > 0 && instanceCount < minInitialInstances;
    }

    record WorldTlasUpdate(
            RtAccelerationStructure topLevelAccelerationStructure,
            long revision,
            RtSceneMaterialTable.Snapshot materialSnapshot
    ) {
        WorldTlasUpdate {
            topLevelAccelerationStructure = Objects.requireNonNull(
                    topLevelAccelerationStructure,
                    "topLevelAccelerationStructure"
            );
            materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            if (revision < 0L) {
                throw new IllegalArgumentException("revision must not be negative");
            }
            if (materialSnapshot.sectionCount() <= 0) {
                throw new IllegalArgumentException("world TLAS material snapshot must not be empty");
            }
        }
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

    private static int positiveIntProperty(String name, int defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }
}
