package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.vulkan.VkDevice;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * World-level TLAS cache built from the renderer-owned section BLAS set.
 *
 * <p>The section BLAS cache can change many times while Minecraft streams chunks.
 * Rebuilding the TLAS after every small BLAS batch would put a second synchronous
 * Vulkan build on the render path exactly when chunk loading is already hot. This
 * cache therefore separates two contracts: background dispatch may bind a
 * streaming TLAS once enough section BLASes exist, while presentation remains
 * guarded by {@link RtSceneReadiness}. That keeps RTX hardware busy during chunk
 * loading without letting partial-TLAS frames hide vanilla terrain.</p>
 */
final class RtWorldTlasCache implements AutoCloseable {
    private static final long UNBUILT_REVISION = -1L;
    private static final long DEFAULT_MIN_REBUILD_INTERVAL_MILLIS = 100L;
    private static final long DEFAULT_MIN_STREAMING_REBUILD_INTERVAL_MILLIS = 180L;
    private static final int DEFAULT_MIN_INITIAL_INSTANCES = 64;
    private static final long DEFAULT_MIN_STREAMING_REVISION_DELTA = 96L;
    private static final int DEFAULT_MIN_STREAMING_INSTANCE_DELTA = 64;
    private static final int MIN_EMPTY_TRANSITION_STABLE_FRAMES = 120;
    private static final boolean DEFAULT_ALLOW_BACKLOGGED_STREAMING_REBUILDS = true;
    private static final String MIN_REBUILD_INTERVAL_MILLIS_PROPERTY = "mcvulkanrt.rt.worldTlas.minRebuildIntervalMillis";
    private static final String MIN_STREAMING_REBUILD_INTERVAL_MILLIS_PROPERTY =
            "mcvulkanrt.rt.worldTlas.minStreamingRebuildIntervalMillis";
    private static final String MIN_INITIAL_INSTANCES_PROPERTY = "mcvulkanrt.rt.worldTlas.minInitialInstances";
    private static final String MIN_STREAMING_REVISION_DELTA_PROPERTY =
            "mcvulkanrt.rt.worldTlas.minStreamingRevisionDelta";
    private static final String MIN_STREAMING_INSTANCE_DELTA_PROPERTY =
            "mcvulkanrt.rt.worldTlas.minStreamingInstanceDelta";
    private static final String ALLOW_BACKLOGGED_STREAMING_REBUILDS_PROPERTY =
            "mcvulkanrt.rt.worldTlas.allowBackloggedStreamingRebuilds";

    private final VkDevice device;
    private final long allocator;
    private final RtCommandContext commandContext;
    private final int scratchAlignmentBytes;
    private final long minRebuildIntervalNanos;
    private final long minStreamingRebuildIntervalNanos;
    private final int minInitialInstances;
    private final long minStreamingRevisionDelta;
    private final int minStreamingInstanceDelta;
    private final boolean allowBackloggedStreamingRebuilds;

    private RtAccelerationStructure currentTlas;
    private PendingWorldTlasBuild pendingWorldTlasBuild;
    private final List<RtAccelerationStructure> retiredWorldTlases = new ArrayList<>();
    private long builtRevision = UNBUILT_REVISION;
    private long boundRevision = UNBUILT_REVISION;
    private int builtInstances;
    private long latestObservedRevision = UNBUILT_REVISION;
    private int latestObservedInstances;
    private int latestObservedPendingSectionBuilds;
    private long latestObservedPendingTriangles;
    private long latestObservedCachedTriangles;
    private long rebuildPasses;
    private long streamingRebuildPasses;
    private long deferredPasses;
    private long coalescedPasses;
    private long emptyTransitions;
    private long asyncBuildSubmissions;
    private long asyncBuildCompletions;
    private long asyncBuildPollsNotReady;
    private long asyncBuildCloseWaits;
    private long asyncBuildReplacements;
    private long streamingBoundWorldTlasUpdates;
    private long discardedUnboundWorldTlasUpdates;
    private long descriptorBusyWorldTlasDeferrals;
    private long staleWorldTlasCompletionsBoundForDispatch;
    private long presentationBlockedRebuildDeferrals;
    private long emptyInputTransitionDeferrals;
    private long urgentRebuildRequests;
    private long urgentRebuildSubmissions;
    private long retiredWorldTlasBatches;
    private long releasedRetiredWorldTlasBatches;
    private long totalInstancesBuilt;
    private long lastRebuildMillis;
    private long maxRebuildMillis;
    private long totalRebuildMillis;
    private long lastAsyncBuildLatencyMillis;
    private long maxAsyncBuildLatencyMillis;
    private long totalAsyncBuildLatencyMillis;
    private long nextCoalescedRebuildNanos;
    private long nextStreamingRebuildNanos;
    private boolean deferredByPendingBacklog;
    private int consecutiveEmptyInputs;
    private String lastUnboundWorldTlasDiscardReason = "none";
    private String lastPresentationBlockedRebuildReason = "none";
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
                positiveLongProperty(
                        MIN_STREAMING_REBUILD_INTERVAL_MILLIS_PROPERTY,
                        DEFAULT_MIN_STREAMING_REBUILD_INTERVAL_MILLIS
                ),
                positiveIntProperty(MIN_INITIAL_INSTANCES_PROPERTY, DEFAULT_MIN_INITIAL_INSTANCES),
                strictlyPositiveLongProperty(
                        MIN_STREAMING_REVISION_DELTA_PROPERTY,
                        DEFAULT_MIN_STREAMING_REVISION_DELTA
                ),
                positiveIntProperty(
                        MIN_STREAMING_INSTANCE_DELTA_PROPERTY,
                        DEFAULT_MIN_STREAMING_INSTANCE_DELTA
                ),
                booleanProperty(
                        ALLOW_BACKLOGGED_STREAMING_REBUILDS_PROPERTY,
                        DEFAULT_ALLOW_BACKLOGGED_STREAMING_REBUILDS
                )
        );
    }

    RtWorldTlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes,
            long minRebuildIntervalMillis,
            long minStreamingRebuildIntervalMillis,
            int minInitialInstances,
            long minStreamingRevisionDelta,
            int minStreamingInstanceDelta,
            boolean allowBackloggedStreamingRebuilds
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
        if (minStreamingRebuildIntervalMillis < 0L) {
            throw new IllegalArgumentException("minStreamingRebuildIntervalMillis must not be negative");
        }
        if (minInitialInstances <= 0) {
            throw new IllegalArgumentException("minInitialInstances must be positive");
        }
        if (minStreamingRevisionDelta <= 0L) {
            throw new IllegalArgumentException("minStreamingRevisionDelta must be positive");
        }
        if (minStreamingInstanceDelta <= 0) {
            throw new IllegalArgumentException("minStreamingInstanceDelta must be positive");
        }
        this.minRebuildIntervalNanos = minRebuildIntervalMillis * 1_000_000L;
        this.minStreamingRebuildIntervalNanos = minStreamingRebuildIntervalMillis * 1_000_000L;
        this.minInitialInstances = minInitialInstances;
        this.minStreamingRevisionDelta = minStreamingRevisionDelta;
        this.minStreamingInstanceDelta = minStreamingInstanceDelta;
        this.allowBackloggedStreamingRebuilds = allowBackloggedStreamingRebuilds;
    }

    synchronized WorldTlasUpdate processFrameBudget(
            RtSectionBlasCache sectionBlasCache,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog,
            boolean worldSceneDescriptorsCanBeUpdated,
            boolean forceCurrentRevision
    ) {
        Objects.requireNonNull(sectionBlasCache, "sectionBlasCache");
        Objects.requireNonNull(rendererBacklog, "rendererBacklog");
        if (closed) {
            throw new IllegalStateException("RT world TLAS cache is already closed");
        }

        RtSectionBlasCache.TlasBuildStats stats = sectionBlasCache.snapshotTlasBuildStats();
        latestObservedRevision = stats.revision();
        latestObservedInstances = stats.instances();
        latestObservedPendingSectionBuilds = stats.pendingSectionBuilds();
        latestObservedPendingTriangles = stats.pendingTriangles();
        latestObservedCachedTriangles = stats.cachedTriangles();
        if (forceCurrentRevision) {
            urgentRebuildRequests++;
        }

        if (stats.instances() == 0) {
            consecutiveEmptyInputs++;
            if (shouldDeferEmptyWorldTransition(
                    currentTlas != null,
                    pendingWorldTlasBuild != null,
                    rendererBacklog,
                    consecutiveEmptyInputs,
                    MIN_EMPTY_TRANSITION_STABLE_FRAMES,
                    forceCurrentRevision
            )) {
                deferredPasses++;
                emptyInputTransitionDeferrals++;
                return null;
            }
            if (shouldDeferEmptyWorldTransitionForDescriptor(worldSceneDescriptorsCanBeUpdated, currentTlas != null)) {
                descriptorBusyWorldTlasDeferrals++;
                return null;
            }
            transitionToEmpty(stats.revision());
            return null;
        }
        consecutiveEmptyInputs = 0;

        if (shouldPollCompletedWorldTlasBuild(worldSceneDescriptorsCanBeUpdated)) {
            WorldTlasUpdate completedUpdate = pollPendingWorldTlasBuild(stats.revision());
            if (completedUpdate != null) {
                return completedUpdate;
            }
        } else if (shouldDeferWorldTlasCompletionForDescriptor(worldSceneDescriptorsCanBeUpdated, pendingWorldTlasBuild != null)) {
            descriptorBusyWorldTlasDeferrals++;
        }

        if (stats.revision() == builtRevision || pendingWorldTlasBuild != null) {
            return null;
        }
        if (shouldDeferInitialBuild(
                currentTlas == null,
                stats.instances(),
                stats.pendingSectionBuilds(),
                minInitialInstances,
                allowBackloggedStreamingRebuilds
        )) {
            deferredPasses++;
            deferredByPendingBacklog = true;
            return null;
        }

        if (!forceCurrentRevision
                && currentTlas != null
                && stats.hasPendingSectionBuilds()
                && shouldDeferStreamingRebuild(stats)) {
            deferredPasses++;
            deferredByPendingBacklog = true;
            return null;
        }

        if (!forceCurrentRevision && shouldCoalesceStableUpdate()) {
            coalescedPasses++;
            return null;
        }

        RtSectionBlasCache.TlasBuildInput input = sectionBlasCache.snapshotTlasBuildInput();
        if (input.instances().isEmpty()) {
            return null;
        }
        submitRebuild(input, forceCurrentRevision);
        return null;
    }

    synchronized String summary(String name) {
        return name
                + "{hasTlas=" + (currentTlas != null)
                + ", builtRevision=" + builtRevision
                + ", boundRevision=" + boundRevision
                + ", protectedSectionRevision=" + protectedSectionRevision()
                + ", latestRevision=" + latestObservedRevision
                + ", builtInstances=" + builtInstances
                + ", observedInstances=" + latestObservedInstances
                + ", pendingSectionBuilds=" + latestObservedPendingSectionBuilds
                + ", pendingTriangles=" + latestObservedPendingTriangles
                + ", cachedTriangles=" + latestObservedCachedTriangles
                + ", rebuildPasses=" + rebuildPasses
                + ", streamingRebuildPasses=" + streamingRebuildPasses
                + ", deferredPasses=" + deferredPasses
                + ", coalescedPasses=" + coalescedPasses
                + ", emptyTransitions=" + emptyTransitions
                + ", pendingWorldTlasBuild=" + (pendingWorldTlasBuild != null)
                + ", pendingWorldTlasRevision=" + (pendingWorldTlasBuild == null ? UNBUILT_REVISION : pendingWorldTlasBuild.revision())
                + ", pendingWorldTlasInstances=" + (pendingWorldTlasBuild == null ? 0 : pendingWorldTlasBuild.instanceCount())
                + ", asyncBuildSubmissions=" + asyncBuildSubmissions
                + ", asyncBuildCompletions=" + asyncBuildCompletions
                + ", asyncBuildPollsNotReady=" + asyncBuildPollsNotReady
                + ", asyncBuildCloseWaits=" + asyncBuildCloseWaits
                + ", asyncBuildReplacements=" + asyncBuildReplacements
                + ", streamingBoundWorldTlasUpdates=" + streamingBoundWorldTlasUpdates
                + ", discardedUnboundWorldTlasUpdates=" + discardedUnboundWorldTlasUpdates
                + ", descriptorBusyWorldTlasDeferrals=" + descriptorBusyWorldTlasDeferrals
                + ", staleWorldTlasCompletionsBoundForDispatch=" + staleWorldTlasCompletionsBoundForDispatch
                + ", presentationBlockedRebuildDeferrals=" + presentationBlockedRebuildDeferrals
                + ", emptyInputTransitionDeferrals=" + emptyInputTransitionDeferrals
                + ", urgentRebuildRequests=" + urgentRebuildRequests
                + ", urgentRebuildSubmissions=" + urgentRebuildSubmissions
                + ", retiredWorldTlasBatches=" + retiredWorldTlasBatches
                + ", releasedRetiredWorldTlasBatches=" + releasedRetiredWorldTlasBatches
                + ", pendingRetiredWorldTlases=" + retiredWorldTlases.size()
                + ", consecutiveEmptyInputs=" + consecutiveEmptyInputs
                + ", lastUnboundWorldTlasDiscardReason=" + lastUnboundWorldTlasDiscardReason
                + ", lastPresentationBlockedRebuildReason=" + lastPresentationBlockedRebuildReason
                + ", totalInstancesBuilt=" + totalInstancesBuilt
                + ", lastRebuildMillis=" + lastRebuildMillis
                + ", maxRebuildMillis=" + maxRebuildMillis
                + ", totalRebuildMillis=" + totalRebuildMillis
                + ", lastAsyncBuildLatencyMillis=" + lastAsyncBuildLatencyMillis
                + ", maxAsyncBuildLatencyMillis=" + maxAsyncBuildLatencyMillis
                + ", totalAsyncBuildLatencyMillis=" + totalAsyncBuildLatencyMillis
                + ", minRebuildIntervalMillis=" + minRebuildIntervalNanos / 1_000_000L
                + ", minStreamingRebuildIntervalMillis=" + minStreamingRebuildIntervalNanos / 1_000_000L
                + ", minInitialInstances=" + minInitialInstances
                + ", minStreamingRevisionDelta=" + minStreamingRevisionDelta
                + ", minStreamingInstanceDelta=" + minStreamingInstanceDelta
                + ", allowBackloggedStreamingRebuilds=" + allowBackloggedStreamingRebuilds
                + (currentTlas == null ? ", worldTlas=empty" : ", " + currentTlas.summary("worldTlas"))
                + "}";
    }

    synchronized RtSceneReadiness readiness() {
        return new RtSceneReadiness(
                currentTlas != null,
                latestObservedInstances,
                latestObservedPendingSectionBuilds,
                latestObservedPendingTriangles,
                latestObservedCachedTriangles,
                builtRevision,
                latestObservedRevision,
                deferredByPendingBacklog
        );
    }

    synchronized long protectedSectionRevision() {
        return protectedSectionRevision(
                currentTlas != null,
                builtRevision,
                boundRevision,
                pendingWorldTlasBuild == null ? UNBUILT_REVISION : pendingWorldTlasBuild.revision()
        );
    }

    synchronized void commitBoundWorldTlas(WorldTlasUpdate update, String bindReason) {
        Objects.requireNonNull(update, "update");
        bindReason = Objects.requireNonNull(bindReason, "bindReason");
        if (closed) {
            throw new IllegalStateException("RT world TLAS cache is already closed");
        }
        if (currentTlas != update.topLevelAccelerationStructure()) {
            throw new IllegalStateException("cannot commit stale world TLAS update");
        }
        boundRevision = update.revision();
        if (!RtSceneReadiness.READY_REASON.equals(bindReason)) {
            streamingBoundWorldTlasUpdates++;
        }
        retireWorldTlas(update.previousTopLevelAccelerationStructure());
    }

    synchronized void releaseRetiredWorldTlases() {
        RuntimeException failure = closeRetiredWorldTlases(null);
        if (failure != null) {
            throw failure;
        }
    }

    synchronized void rollbackUnboundWorldTlas(WorldTlasUpdate update, Throwable failure) {
        Objects.requireNonNull(update, "update");
        Objects.requireNonNull(failure, "failure");
        if (currentTlas != update.topLevelAccelerationStructure()) {
            return;
        }
        currentTlas = update.previousTopLevelAccelerationStructure();
        builtRevision = update.previousRevision();
        builtInstances = update.previousInstanceCount();
        deferredByPendingBacklog = update.previousDeferredByPendingBacklog();
        closeSuppressing(failure, update.topLevelAccelerationStructure());
    }

    synchronized void discardUnboundWorldTlas(WorldTlasUpdate update, String reason) {
        Objects.requireNonNull(update, "update");
        reason = Objects.requireNonNull(reason, "reason");
        if (closed) {
            throw new IllegalStateException("RT world TLAS cache is already closed");
        }
        if (currentTlas != update.topLevelAccelerationStructure()) {
            return;
        }
        currentTlas = update.previousTopLevelAccelerationStructure();
        builtRevision = update.previousRevision();
        builtInstances = update.previousInstanceCount();
        deferredByPendingBacklog = update.previousDeferredByPendingBacklog();
        discardedUnboundWorldTlasUpdates++;
        lastUnboundWorldTlasDiscardReason = reason;
        close(update.topLevelAccelerationStructure());
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        RuntimeException failure = closePendingWorldTlasBuildCollecting(null);
        if (currentTlas != null) {
            try {
                currentTlas.close();
            } catch (RuntimeException ex) {
                if (failure == null) {
                    failure = ex;
                } else {
                    failure.addSuppressed(ex);
                }
            }
            currentTlas = null;
        }
        failure = closeRetiredWorldTlases(failure);
        if (failure != null) {
            throw failure;
        }
    }

    private void transitionToEmpty(long revision) {
        closePendingWorldTlasBuild();
        if (currentTlas != null) {
            retireWorldTlas(currentTlas);
            currentTlas = null;
        }
        builtRevision = revision;
        boundRevision = UNBUILT_REVISION;
        builtInstances = 0;
        deferredByPendingBacklog = false;
        consecutiveEmptyInputs = 0;
        nextCoalescedRebuildNanos = 0L;
        nextStreamingRebuildNanos = 0L;
        emptyTransitions++;
    }

    private boolean shouldDeferStreamingRebuild(RtSectionBlasCache.TlasBuildStats stats) {
        return shouldDeferStreamingRebuild(
                builtRevision,
                builtInstances,
                stats.revision(),
                stats.instances(),
                stats.pendingSectionBuilds(),
                System.nanoTime(),
                nextStreamingRebuildNanos,
                minStreamingRevisionDelta,
                minStreamingInstanceDelta,
                allowBackloggedStreamingRebuilds
        );
    }

    private boolean shouldCoalesceStableUpdate() {
        if (currentTlas == null || deferredByPendingBacklog || minRebuildIntervalNanos == 0L) {
            return false;
        }

        long now = System.nanoTime();
        return now < nextCoalescedRebuildNanos;
    }

    private void submitRebuild(RtSectionBlasCache.TlasBuildInput input, boolean urgent) {
        long rebuildStart = System.nanoTime();
        RtAccelerationStructure.WorldTlasBuildSubmission submission =
                RtAccelerationStructure.submitWorldTlasAsync(
                        device,
                        allocator,
                        commandContext,
                        scratchAlignmentBytes,
                        input.instances()
                );

        pendingWorldTlasBuild = new PendingWorldTlasBuild(
                submission,
                input.revision(),
                input.instances().size(),
                input.materialSnapshot(),
                input.hasPendingSectionBuilds()
        );
        rebuildPasses++;
        if (urgent) {
            urgentRebuildSubmissions++;
        }
        if (input.hasPendingSectionBuilds()) {
            streamingRebuildPasses++;
        }
        recordRebuildTelemetry(System.nanoTime() - rebuildStart);
        asyncBuildSubmissions++;
        deferredByPendingBacklog = input.hasPendingSectionBuilds();
        nextCoalescedRebuildNanos = System.nanoTime() + minRebuildIntervalNanos;
        nextStreamingRebuildNanos = System.nanoTime() + minStreamingRebuildIntervalNanos;
    }

    private WorldTlasUpdate pollPendingWorldTlasBuild(long latestRevision) {
        if (latestRevision < 0L) {
            throw new IllegalArgumentException("latestRevision must not be negative");
        }
        PendingWorldTlasBuild pending = pendingWorldTlasBuild;
        if (pending == null) {
            return null;
        }

        RtAccelerationStructure.CompletedWorldTlasBuild completed = pending.submission().completeIfReady();
        if (completed == null) {
            asyncBuildPollsNotReady++;
            return null;
        }

        pendingWorldTlasBuild = null;
        asyncBuildCompletions++;
        recordAsyncBuildLatencyTelemetry(completed.elapsedNanos());
        if (completedWorldTlasIsBehindLatestRevision(pending.revision(), latestRevision)) {
            staleWorldTlasCompletionsBoundForDispatch++;
        }

        RtAccelerationStructure previous = currentTlas;
        long previousRevision = builtRevision;
        int previousInstanceCount = builtInstances;
        boolean previousDeferredByPendingBacklog = deferredByPendingBacklog;
        try {
            currentTlas = completed.accelerationStructure();
            builtRevision = pending.revision();
            builtInstances = pending.instanceCount();
            totalInstancesBuilt += pending.instanceCount();
            deferredByPendingBacklog = pending.submittedWithPendingBacklog();
            return new WorldTlasUpdate(
                    currentTlas,
                    builtRevision,
                    builtInstances,
                    pending.materialSnapshot(),
                    previous,
                    previousRevision,
                    previousInstanceCount,
                    previousDeferredByPendingBacklog
            );
        } catch (RuntimeException ex) {
            currentTlas = previous;
            builtRevision = previousRevision;
            builtInstances = previousInstanceCount;
            deferredByPendingBacklog = previousDeferredByPendingBacklog;
            completed.accelerationStructure().close();
            throw ex;
        }
    }

    private void closePendingWorldTlasBuild() {
        RuntimeException failure = closePendingWorldTlasBuildCollecting(null);
        if (failure != null) {
            throw failure;
        }
    }

    private RuntimeException closePendingWorldTlasBuildCollecting(RuntimeException failure) {
        PendingWorldTlasBuild pending = pendingWorldTlasBuild;
        if (pending == null) {
            return failure;
        }
        pendingWorldTlasBuild = null;
        asyncBuildCloseWaits++;
        try {
            pending.close();
        } catch (RuntimeException ex) {
            if (failure == null) {
                return ex;
            }
            failure.addSuppressed(ex);
        }
        return failure;
    }

    static boolean shouldDeferInitialBuild(
            boolean currentTlasMissing,
            int instanceCount,
            int pendingSectionBuilds,
            int minInitialInstances,
            boolean allowBackloggedInitialBuilds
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
        if (!currentTlasMissing || pendingSectionBuilds == 0) {
            return false;
        }
        if (!allowBackloggedInitialBuilds) {
            return true;
        }
        return instanceCount < minInitialInstances;
    }

    static boolean shouldDeferStreamingRebuild(
            long builtRevision,
            int builtInstances,
            long latestRevision,
            int latestInstances,
            int pendingSectionBuilds,
            long nowNanos,
            long nextStreamingRebuildNanos,
            long minStreamingRevisionDelta,
            int minStreamingInstanceDelta,
            boolean allowBackloggedStreamingRebuilds
    ) {
        if (builtRevision < UNBUILT_REVISION) {
            throw new IllegalArgumentException("builtRevision must be -1 or greater");
        }
        if (builtInstances < 0) {
            throw new IllegalArgumentException("builtInstances must not be negative");
        }
        if (latestRevision < UNBUILT_REVISION) {
            throw new IllegalArgumentException("latestRevision must be -1 or greater");
        }
        if (latestInstances < 0) {
            throw new IllegalArgumentException("latestInstances must not be negative");
        }
        if (pendingSectionBuilds < 0) {
            throw new IllegalArgumentException("pendingSectionBuilds must not be negative");
        }
        if (minStreamingRevisionDelta <= 0L) {
            throw new IllegalArgumentException("minStreamingRevisionDelta must be positive");
        }
        if (minStreamingInstanceDelta <= 0) {
            throw new IllegalArgumentException("minStreamingInstanceDelta must be positive");
        }
        if (pendingSectionBuilds == 0 || builtRevision == UNBUILT_REVISION) {
            return false;
        }
        if (!allowBackloggedStreamingRebuilds) {
            return true;
        }

        long revisionDelta = latestRevision - builtRevision;
        int instanceDelta = Math.abs(latestInstances - builtInstances);
        if (revisionDelta <= 0L) {
            return true;
        }
        return nowNanos < nextStreamingRebuildNanos
                && revisionDelta < minStreamingRevisionDelta
                && instanceDelta < minStreamingInstanceDelta;
    }

    static String predictedFrameDispatchBlockReason(
            RtSectionBlasCache.TlasBuildInput input,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog
    ) {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(rendererBacklog, "rendererBacklog");
        return new RtSceneReadiness(
                true,
                input.instances().size(),
                input.pendingSectionBuilds(),
                input.pendingTriangles(),
                input.cachedTriangles(),
                input.revision(),
                input.revision(),
                input.hasPendingSectionBuilds()
        ).frameDispatchBlockReason(rendererBacklog);
    }

    static boolean shouldDeferPresentationBlockedRebuild(String predictedBlockReason) {
        Objects.requireNonNull(predictedBlockReason, "predictedBlockReason");
        return false;
    }

    static boolean shouldPollCompletedWorldTlasBuild(boolean worldSceneDescriptorsCanBeUpdated) {
        return worldSceneDescriptorsCanBeUpdated;
    }

    static boolean shouldDeferWorldTlasCompletionForDescriptor(
            boolean worldSceneDescriptorsCanBeUpdated,
            boolean pendingWorldTlasBuildPresent
    ) {
        return !worldSceneDescriptorsCanBeUpdated && pendingWorldTlasBuildPresent;
    }

    static boolean shouldDeferEmptyWorldTransitionForDescriptor(
            boolean worldSceneDescriptorsCanBeUpdated,
            boolean currentTlasLive
    ) {
        return !worldSceneDescriptorsCanBeUpdated && currentTlasLive;
    }

    static boolean shouldDeferEmptyWorldTransition(
            boolean currentTlasLive,
            boolean pendingWorldTlasBuildPresent,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog,
            int consecutiveEmptyInputs,
            int minStableEmptyFrames,
            boolean forceCurrentRevision
    ) {
        Objects.requireNonNull(rendererBacklog, "rendererBacklog");
        if (consecutiveEmptyInputs < 0) {
            throw new IllegalArgumentException("consecutiveEmptyInputs must not be negative");
        }
        if (minStableEmptyFrames <= 0) {
            throw new IllegalArgumentException("minStableEmptyFrames must be positive");
        }
        if (forceCurrentRevision) {
            return false;
        }
        return currentTlasLive
                && (pendingWorldTlasBuildPresent
                || rendererBacklog.hasPendingRendererWork()
                || consecutiveEmptyInputs < minStableEmptyFrames);
    }

    static boolean completedWorldTlasIsBehindLatestRevision(long completedRevision, long latestRevision) {
        if (completedRevision < 0L) {
            throw new IllegalArgumentException("completedRevision must not be negative");
        }
        if (latestRevision < 0L) {
            throw new IllegalArgumentException("latestRevision must not be negative");
        }
        return completedRevision < latestRevision;
    }

    static long protectedSectionRevision(
            boolean currentTlasLive,
            long builtRevision,
            long boundRevision,
            long pendingWorldTlasRevision
    ) {
        if (builtRevision < UNBUILT_REVISION) {
            throw new IllegalArgumentException("builtRevision must be -1 or greater");
        }
        if (boundRevision < UNBUILT_REVISION) {
            throw new IllegalArgumentException("boundRevision must be -1 or greater");
        }
        if (pendingWorldTlasRevision < UNBUILT_REVISION) {
            throw new IllegalArgumentException("pendingWorldTlasRevision must be -1 or greater");
        }
        if (currentTlasLive && builtRevision == UNBUILT_REVISION) {
            throw new IllegalArgumentException("live world TLAS must have a built revision");
        }
        if (!currentTlasLive && boundRevision != UNBUILT_REVISION) {
            throw new IllegalArgumentException("bound world TLAS revision requires a live TLAS");
        }

        long protectedRevision = Long.MAX_VALUE;
        if (currentTlasLive) {
            protectedRevision = Math.min(protectedRevision, builtRevision);
        }
        if (boundRevision != UNBUILT_REVISION) {
            protectedRevision = Math.min(protectedRevision, boundRevision);
        }
        if (pendingWorldTlasRevision != UNBUILT_REVISION) {
            protectedRevision = Math.min(protectedRevision, pendingWorldTlasRevision);
        }
        return protectedRevision;
    }

    record WorldTlasUpdate(
            RtAccelerationStructure topLevelAccelerationStructure,
            long revision,
            int instanceCount,
            RtSceneMaterialTable.Snapshot materialSnapshot,
            RtAccelerationStructure previousTopLevelAccelerationStructure,
            long previousRevision,
            int previousInstanceCount,
            boolean previousDeferredByPendingBacklog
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
            if (instanceCount <= 0) {
                throw new IllegalArgumentException("world TLAS update instance count must be positive");
            }
            if (materialSnapshot.sectionCount() <= 0) {
                throw new IllegalArgumentException("world TLAS material snapshot must not be empty");
            }
            if (materialSnapshot.sectionCount() != instanceCount) {
                throw new IllegalArgumentException("world TLAS material snapshot must match instance count");
            }
            if (previousRevision < UNBUILT_REVISION) {
                throw new IllegalArgumentException("previousRevision must be -1 or greater");
            }
            if (previousInstanceCount < 0) {
                throw new IllegalArgumentException("previousInstanceCount must not be negative");
            }
        }
    }

    private void recordRebuildTelemetry(long elapsedNanos) {
        long elapsedMillis = elapsedNanos / 1_000_000L;
        lastRebuildMillis = elapsedMillis;
        maxRebuildMillis = Math.max(maxRebuildMillis, elapsedMillis);
        totalRebuildMillis += elapsedMillis;
    }

    private void recordAsyncBuildLatencyTelemetry(long elapsedNanos) {
        long elapsedMillis = elapsedNanos / 1_000_000L;
        lastAsyncBuildLatencyMillis = elapsedMillis;
        maxAsyncBuildLatencyMillis = Math.max(maxAsyncBuildLatencyMillis, elapsedMillis);
        totalAsyncBuildLatencyMillis += elapsedMillis;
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

    private static long strictlyPositiveLongProperty(String name, long defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(value);
            return parsed > 0L ? parsed : defaultValue;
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

    private static boolean booleanProperty(String name, boolean defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        if ("true".equalsIgnoreCase(value)) {
            return true;
        }
        if ("false".equalsIgnoreCase(value)) {
            return false;
        }
        return defaultValue;
    }

    private void retireWorldTlas(RtAccelerationStructure accelerationStructure) {
        if (accelerationStructure == null) {
            return;
        }
        retiredWorldTlases.add(accelerationStructure);
        retiredWorldTlasBatches++;
    }

    private RuntimeException closeRetiredWorldTlases(RuntimeException failure) {
        for (RtAccelerationStructure accelerationStructure : retiredWorldTlases) {
            failure = closeCollecting(failure, accelerationStructure);
            releasedRetiredWorldTlasBatches++;
        }
        retiredWorldTlases.clear();
        return failure;
    }

    private static void close(RtAccelerationStructure accelerationStructure) {
        if (accelerationStructure != null) {
            accelerationStructure.close();
        }
    }

    private static RuntimeException closeCollecting(
            RuntimeException failure,
            RtAccelerationStructure accelerationStructure
    ) {
        if (accelerationStructure == null) {
            return failure;
        }
        try {
            accelerationStructure.close();
            return failure;
        } catch (RuntimeException ex) {
            if (failure == null) {
                return ex;
            }
            failure.addSuppressed(ex);
            return failure;
        }
    }

    private static void closeSuppressing(Throwable failure, RtAccelerationStructure accelerationStructure) {
        if (accelerationStructure == null) {
            return;
        }
        try {
            accelerationStructure.close();
        } catch (RuntimeException ex) {
            failure.addSuppressed(ex);
        }
    }

    private record PendingWorldTlasBuild(
            RtAccelerationStructure.WorldTlasBuildSubmission submission,
            long revision,
            int instanceCount,
            RtSceneMaterialTable.Snapshot materialSnapshot,
            boolean submittedWithPendingBacklog
    ) implements AutoCloseable {
        private PendingWorldTlasBuild {
            submission = Objects.requireNonNull(submission, "submission");
            materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            if (revision < 0L) {
                throw new IllegalArgumentException("pending TLAS revision must not be negative");
            }
            if (instanceCount <= 0) {
                throw new IllegalArgumentException("pending TLAS instance count must be positive");
            }
            if (materialSnapshot.sectionCount() != instanceCount) {
                throw new IllegalArgumentException("pending TLAS material snapshot must match instance count");
            }
        }

        @Override
        public void close() {
            submission.close();
        }
    }
}
