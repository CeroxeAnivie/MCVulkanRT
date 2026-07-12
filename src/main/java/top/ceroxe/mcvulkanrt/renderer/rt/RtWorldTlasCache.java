package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.vulkan.VkDevice;
import top.ceroxe.mcvulkanrt.diagnostics.RtMaterialDiagnostics;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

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
    private static final long DEFAULT_MIN_STREAMING_REBUILD_INTERVAL_MILLIS = 16L;
    private static final int DEFAULT_MIN_INITIAL_INSTANCES = 1;
    private static final long DEFAULT_MIN_STREAMING_REVISION_DELTA = 256L;
    private static final int DEFAULT_MIN_STREAMING_INSTANCE_DELTA = 128;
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
    private final List<RetiredWorldTlas> retiredWorldTlases = new ArrayList<>();
    private RtSceneMaterialTable.Snapshot builtMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
    private RtSceneMaterialTable.Snapshot cachedSectionMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
    private RtSceneMaterialTable.Snapshot cachedDynamicMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
    private RtSceneMaterialTable.Snapshot cachedWorldMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
    private long builtRevision = UNBUILT_REVISION;
    private long boundRevision = UNBUILT_REVISION;
    private long builtSectionRevision = UNBUILT_REVISION;
    private long boundSectionRevision = UNBUILT_REVISION;
    private long builtSectionResourceRevision = UNBUILT_REVISION;
    private long boundSectionResourceRevision = UNBUILT_REVISION;
    private long builtDynamicRevision = UNBUILT_REVISION;
    private long boundDynamicRevision = UNBUILT_REVISION;
    private long builtDynamicTopologyRevision = UNBUILT_REVISION;
    private long boundDynamicTopologyRevision = UNBUILT_REVISION;
    private long builtDynamicGeometryRevision = UNBUILT_REVISION;
    private long boundDynamicGeometryRevision = UNBUILT_REVISION;
    private int builtInstanceTopologyHash;
    private int builtInstances;
    private int builtSectionInstances;
    private int builtDynamicInstances;
    private long latestObservedRevision = UNBUILT_REVISION;
    private int latestObservedInstances;
    private int latestObservedSectionInstances;
    private int latestObservedPendingSectionBuilds;
    private long latestObservedPendingTriangles;
    private long latestObservedCachedTriangles;
    private long latestObservedSectionRevision = UNBUILT_REVISION;
    private long latestObservedSectionResourceRevision = UNBUILT_REVISION;
    private long latestObservedSectionMaterialRevision = UNBUILT_REVISION;
    private long latestObservedDynamicRevision = UNBUILT_REVISION;
    private long latestObservedDynamicTopologyRevision = UNBUILT_REVISION;
    private long latestObservedDynamicGeometryRevision = UNBUILT_REVISION;
    private long latestObservedDynamicSceneRevision;
    private int latestObservedDynamicInstances;
    private boolean latestObservedPendingDynamicBuild;
    private long latestObservedDynamicPrimitives;
    private long latestObservedDynamicFaces;
    private long latestObservedDynamicTriangles;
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
            RtDynamicBlasCache dynamicBlasCache,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog,
            boolean worldSceneDescriptorsCanBeUpdated,
            boolean forceCurrentRevision,
            String urgencySource
    ) {
        Objects.requireNonNull(sectionBlasCache, "sectionBlasCache");
        Objects.requireNonNull(dynamicBlasCache, "dynamicBlasCache");
        Objects.requireNonNull(rendererBacklog, "rendererBacklog");
        urgencySource = Objects.requireNonNull(urgencySource, "urgencySource");
        if (closed) {
            throw new IllegalStateException("RT world TLAS cache is already closed");
        }

        SceneTlasBuildStats stats = SceneTlasBuildStats.from(
                sectionBlasCache.snapshotTlasBuildStats(),
                dynamicBlasCache.snapshotTlasBuildStats()
        );
        observe(stats);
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

        WorldTlasUpdate completedUpdate = pollPendingWorldTlasBuild(stats.revision());
        if (completedUpdate != null) {
            return completedUpdate;
        }

        if (stats.revision() == builtRevision || pendingWorldTlasBuild != null) {
            return null;
        }
        if (!VulkanRtDeviceContext.initialWorldFrontBuildReady(
                currentTlas != null,
                sectionBlasCache.authoritativeViewEstablished(),
                sectionBlasCache.authoritativeForegroundEstablished(),
                sectionBlasCache.initialForegroundCoverageIncomplete()
        )) {
            deferredPasses++;
            deferredByPendingBacklog = true;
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

        if (!forceCurrentRevision && shouldCoalesceStableUpdate(stats)) {
            coalescedPasses++;
            return null;
        }

        RtSectionBlasCache.TlasBuildInput sectionInput = sectionBlasCache.snapshotTlasBuildInput();
        SceneTlasBuildInput input = snapshotTlasBuildInput(
                sectionInput,
                dynamicBlasCache.snapshotTlasBuildInput(sectionInput.materialSnapshot().sectionCount())
        );
        if (input.instances().isEmpty()) {
            return null;
        }
        submitRebuild(input, forceCurrentRevision, urgencySource);
        return null;
    }

    synchronized String summary(String name) {
        return name
                + "{hasTlas=" + (currentTlas != null)
                + ", builtRevision=" + builtRevision
                + ", boundRevision=" + boundRevision
                + ", protectedSectionRevision=" + protectedSectionRevision()
                + ", protectedSectionSceneRevision=" + protectedSectionSceneRevision()
                + ", protectedDynamicRevision=" + protectedDynamicRevision()
                + ", builtSectionRevision=" + builtSectionRevision
                + ", boundSectionRevision=" + boundSectionRevision
                + ", builtSectionResourceRevision=" + builtSectionResourceRevision
                + ", boundSectionResourceRevision=" + boundSectionResourceRevision
                + ", builtDynamicRevision=" + builtDynamicRevision
                + ", boundDynamicRevision=" + boundDynamicRevision
                + ", builtDynamicTopologyRevision=" + builtDynamicTopologyRevision
                + ", boundDynamicTopologyRevision=" + boundDynamicTopologyRevision
                + ", builtDynamicGeometryRevision=" + builtDynamicGeometryRevision
                + ", boundDynamicGeometryRevision=" + boundDynamicGeometryRevision
                + ", builtInstanceTopologyHash=0x" + Integer.toHexString(builtInstanceTopologyHash)
                + ", latestRevision=" + latestObservedRevision
                + ", latestSectionRevision=" + latestObservedSectionRevision
                + ", latestSectionResourceRevision=" + latestObservedSectionResourceRevision
                + ", latestSectionMaterialRevision=" + latestObservedSectionMaterialRevision
                + ", latestDynamicRevision=" + latestObservedDynamicRevision
                + ", latestDynamicTopologyRevision=" + latestObservedDynamicTopologyRevision
                + ", latestDynamicGeometryRevision=" + latestObservedDynamicGeometryRevision
                + ", latestDynamicSceneRevision=" + latestObservedDynamicSceneRevision
                + ", builtInstances=" + builtInstances
                + ", builtSectionInstances=" + builtSectionInstances
                + ", builtDynamicInstances=" + builtDynamicInstances
                + ", observedInstances=" + latestObservedInstances
                + ", observedSectionInstances=" + latestObservedSectionInstances
                + ", observedDynamicInstances=" + latestObservedDynamicInstances
                + ", pendingSectionBuilds=" + latestObservedPendingSectionBuilds
                + ", pendingDynamicBuild=" + latestObservedPendingDynamicBuild
                + ", pendingTriangles=" + latestObservedPendingTriangles
                + ", cachedTriangles=" + latestObservedCachedTriangles
                + ", dynamicPrimitives=" + latestObservedDynamicPrimitives
                + ", dynamicFaces=" + latestObservedDynamicFaces
                + ", dynamicTriangles=" + latestObservedDynamicTriangles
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
                latestObservedSectionInstances,
                latestObservedDynamicInstances,
                currentTlas == null ? 0 : builtSectionInstances,
                currentTlas == null ? 0 : builtDynamicInstances,
                latestObservedPendingSectionBuilds,
                latestObservedPendingDynamicBuild,
                latestObservedPendingTriangles,
                latestObservedCachedTriangles,
                builtRevision,
                latestObservedRevision,
                deferredByPendingBacklog
        );
    }

    synchronized RtSceneReadiness readiness(
            RtSectionBlasCache sectionBlasCache,
            RtDynamicBlasCache dynamicBlasCache
    ) {
        Objects.requireNonNull(sectionBlasCache, "sectionBlasCache");
        Objects.requireNonNull(dynamicBlasCache, "dynamicBlasCache");
        if (closed) {
            throw new IllegalStateException("RT world TLAS cache is already closed");
        }
        observe(SceneTlasBuildStats.from(
                sectionBlasCache.snapshotTlasBuildStats(),
                dynamicBlasCache.snapshotTlasBuildStats()
        ));
        return readiness();
    }

    private void observe(SceneTlasBuildStats stats) {
        latestObservedRevision = stats.revision();
        latestObservedInstances = stats.instances();
        latestObservedSectionInstances = stats.sectionInstances();
        latestObservedPendingSectionBuilds = stats.pendingSectionBuilds();
        latestObservedPendingTriangles = stats.pendingTriangles();
        latestObservedCachedTriangles = stats.cachedTriangles();
        latestObservedSectionRevision = stats.sectionRevision();
        latestObservedSectionResourceRevision = stats.sectionResourceRevision();
        latestObservedSectionMaterialRevision = stats.sectionMaterialRevision();
        latestObservedDynamicRevision = stats.dynamicRevision();
        latestObservedDynamicTopologyRevision = stats.dynamicTopologyRevision();
        latestObservedDynamicGeometryRevision = stats.dynamicGeometryRevision();
        latestObservedDynamicSceneRevision = stats.dynamicSceneRevision();
        latestObservedDynamicInstances = stats.dynamicInstances();
        latestObservedPendingDynamicBuild = stats.pendingDynamicBuild();
        latestObservedDynamicPrimitives = stats.dynamicPrimitives();
        latestObservedDynamicFaces = stats.dynamicFaces();
        latestObservedDynamicTriangles = stats.dynamicTriangles();
        promoteUnreferencedSectionResourceRevision(stats);
    }

    private void promoteUnreferencedSectionResourceRevision(SceneTlasBuildStats stats) {
        if (currentTlas == null || pendingWorldTlasBuild != null || stats.sectionRevision() != builtSectionRevision) {
            return;
        }
        builtSectionResourceRevision = Math.max(builtSectionResourceRevision, stats.sectionResourceRevision());
        if (boundSectionRevision == stats.sectionRevision()) {
            boundSectionResourceRevision = Math.max(
                    boundSectionResourceRevision,
                    stats.sectionResourceRevision()
            );
        }
    }

    synchronized boolean boundDynamicRevisionIsCurrent(long dynamicRevision) {
        if (dynamicRevision < 0L) {
            throw new IllegalArgumentException("dynamicRevision must not be negative");
        }
        return currentTlas != null
                && boundDynamicRevision >= 0L
                && boundDynamicRevision == dynamicRevision;
    }

    synchronized long boundDynamicRevision() {
        return boundDynamicRevision;
    }

    synchronized long boundDynamicTopologyRevision() {
        return boundDynamicTopologyRevision;
    }

    synchronized long boundDynamicGeometryRevision() {
        return boundDynamicGeometryRevision;
    }

    synchronized boolean boundDynamicGeometryRevisionIsCurrent(long dynamicGeometryRevision) {
        if (dynamicGeometryRevision < 0L) {
            throw new IllegalArgumentException("dynamicGeometryRevision must not be negative");
        }
        return currentTlas != null
                && boundDynamicGeometryRevision >= 0L
                && boundDynamicGeometryRevision == dynamicGeometryRevision;
    }

    synchronized boolean boundDynamicStructureIsCurrent(
            long dynamicTopologyRevision,
            long dynamicGeometryRevision
    ) {
        if (dynamicTopologyRevision < 0L || dynamicGeometryRevision < 0L) {
            throw new IllegalArgumentException("dynamic structure revisions must not be negative");
        }
        return currentTlas != null
                && boundDynamicTopologyRevision == dynamicTopologyRevision
                && boundDynamicGeometryRevision == dynamicGeometryRevision;
    }

    synchronized RtSceneMaterialTable.Snapshot snapshotBuiltMaterialForCurrentGeometry(
            RtSectionBlasCache sectionBlasCache,
            RtDynamicBlasCache dynamicBlasCache
    ) {
        Objects.requireNonNull(sectionBlasCache, "sectionBlasCache");
        Objects.requireNonNull(dynamicBlasCache, "dynamicBlasCache");
        if (closed) {
            throw new IllegalStateException("RT world TLAS cache is already closed");
        }
        if (currentTlas == null || builtMaterialSnapshot.sectionCount() <= 0) {
            return null;
        }
        if (!materialSnapshotRevisionsMatchBuiltGeometry(
                sectionBlasCache.sceneRevision(),
                builtSectionRevision,
                dynamicBlasCache.revision(),
                builtDynamicRevision
        )) {
            return null;
        }

        RtSectionBlasCache.TlasBuildInput sectionInput = sectionBlasCache.snapshotTlasBuildInput();
        RtDynamicBlasCache.TlasBuildInput dynamicInput =
                dynamicBlasCache.snapshotTlasBuildInput(sectionInput.materialSnapshot().sectionCount());
        if (sectionInput.revision() != builtSectionRevision || dynamicInput.revision() != builtDynamicRevision) {
            return null;
        }

        SceneTlasBuildInput input = snapshotTlasBuildInput(sectionInput, dynamicInput);
        if (input.instances().size() != builtInstances
                || input.sectionInstanceCount() != builtSectionInstances
                || input.dynamicInstanceCount() != builtDynamicInstances
                || input.materialSnapshot().instanceLayoutHash() != builtMaterialSnapshot.instanceLayoutHash()) {
            return null;
        }
        return input.materialSnapshot();
    }

    static boolean materialSnapshotRevisionsMatchBuiltGeometry(
            long sectionRevision,
            long builtSectionRevision,
            long dynamicRevision,
            long builtDynamicRevision
    ) {
        return sectionRevision == builtSectionRevision && dynamicRevision == builtDynamicRevision;
    }

    synchronized long protectedSectionRevision() {
        return protectedSectionRevision(
                currentTlas != null,
                builtSectionResourceRevision,
                boundSectionResourceRevision,
                pendingWorldTlasBuild == null ? UNBUILT_REVISION : pendingWorldTlasBuild.sectionResourceRevision()
        );
    }

    synchronized long protectedSectionSceneRevision() {
        return protectedSectionRevision(
                currentTlas != null,
                builtSectionRevision,
                boundSectionRevision,
                pendingWorldTlasBuild == null ? UNBUILT_REVISION : pendingWorldTlasBuild.sectionRevision()
        );
    }

    synchronized long protectedDynamicRevision() {
        return protectedSectionRevision(
                currentTlas != null,
                builtDynamicRevision,
                boundDynamicRevision,
                pendingWorldTlasBuild == null ? UNBUILT_REVISION : pendingWorldTlasBuild.dynamicRevision()
        );
    }

    synchronized void commitBoundWorldTlas(WorldTlasUpdate update, String bindReason) {
        commitBoundWorldTlas(update, bindReason, 0L);
    }

    synchronized void commitBoundWorldTlas(
            WorldTlasUpdate update,
            String bindReason,
            long retiredDescriptorGeneration
    ) {
        Objects.requireNonNull(update, "update");
        bindReason = Objects.requireNonNull(bindReason, "bindReason");
        if (retiredDescriptorGeneration < 0L) {
            throw new IllegalArgumentException("retiredDescriptorGeneration must not be negative");
        }
        if (closed) {
            throw new IllegalStateException("RT world TLAS cache is already closed");
        }
        if (currentTlas != update.topLevelAccelerationStructure()) {
            throw new IllegalStateException("cannot commit stale world TLAS update");
        }
        boundRevision = update.revision();
        boundSectionRevision = update.sectionRevision();
        boundSectionResourceRevision = update.sectionResourceRevision();
        boundDynamicRevision = update.dynamicRevision();
        boundDynamicTopologyRevision = update.dynamicTopologyRevision();
        boundDynamicGeometryRevision = update.dynamicGeometryRevision();
        if (!RtSceneReadiness.READY_REASON.equals(bindReason)) {
            streamingBoundWorldTlasUpdates++;
        }
        assignUnboundRetirements(retiredDescriptorGeneration);
        retireWorldTlas(update.previousTopLevelAccelerationStructure(), retiredDescriptorGeneration);
    }

    synchronized void releaseRetiredWorldTlases() {
        releaseRetiredWorldTlasesThrough(Long.MAX_VALUE);
    }

    synchronized void releaseRetiredWorldTlasesThrough(long completedDescriptorGeneration) {
        if (completedDescriptorGeneration < 0L) {
            throw new IllegalArgumentException("completedDescriptorGeneration must not be negative");
        }
        RuntimeException failure = closeRetiredWorldTlasesThrough(null, completedDescriptorGeneration);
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
        builtMaterialSnapshot = update.previousMaterialSnapshot();
        builtRevision = update.previousRevision();
        builtSectionRevision = update.previousSectionRevision();
        builtSectionResourceRevision = update.previousSectionResourceRevision();
        builtDynamicRevision = update.previousDynamicRevision();
        builtDynamicTopologyRevision = update.previousDynamicTopologyRevision();
        builtDynamicGeometryRevision = update.previousDynamicGeometryRevision();
        builtInstanceTopologyHash = update.previousInstanceTopologyHash();
        builtInstances = update.previousInstanceCount();
        builtSectionInstances = update.previousSectionInstanceCount();
        builtDynamicInstances = update.previousDynamicInstanceCount();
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
        builtMaterialSnapshot = update.previousMaterialSnapshot();
        builtRevision = update.previousRevision();
        builtSectionRevision = update.previousSectionRevision();
        builtSectionResourceRevision = update.previousSectionResourceRevision();
        builtDynamicRevision = update.previousDynamicRevision();
        builtDynamicTopologyRevision = update.previousDynamicTopologyRevision();
        builtDynamicGeometryRevision = update.previousDynamicGeometryRevision();
        builtInstanceTopologyHash = update.previousInstanceTopologyHash();
        builtInstances = update.previousInstanceCount();
        builtSectionInstances = update.previousSectionInstanceCount();
        builtDynamicInstances = update.previousDynamicInstanceCount();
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
        failure = closeRetiredWorldTlasesThrough(failure, Long.MAX_VALUE);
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
        builtMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
        cachedSectionMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
        cachedDynamicMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
        cachedWorldMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
        builtRevision = revision;
        boundRevision = UNBUILT_REVISION;
        builtSectionRevision = latestObservedSectionRevision;
        builtSectionResourceRevision = latestObservedSectionResourceRevision;
        boundSectionRevision = UNBUILT_REVISION;
        boundSectionResourceRevision = UNBUILT_REVISION;
        builtDynamicRevision = latestObservedDynamicRevision;
        boundDynamicRevision = UNBUILT_REVISION;
        builtDynamicTopologyRevision = latestObservedDynamicTopologyRevision;
        boundDynamicTopologyRevision = UNBUILT_REVISION;
        builtDynamicGeometryRevision = latestObservedDynamicGeometryRevision;
        boundDynamicGeometryRevision = UNBUILT_REVISION;
        builtInstanceTopologyHash = 0;
        builtInstances = 0;
        builtSectionInstances = 0;
        builtDynamicInstances = 0;
        deferredByPendingBacklog = false;
        consecutiveEmptyInputs = 0;
        nextCoalescedRebuildNanos = 0L;
        nextStreamingRebuildNanos = 0L;
        emptyTransitions++;
    }

    private boolean shouldDeferStreamingRebuild(SceneTlasBuildStats stats) {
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

    private boolean shouldCoalesceStableUpdate(SceneTlasBuildStats stats) {
        return shouldCoalesceStableUpdate(
                currentTlas != null,
                deferredByPendingBacklog,
                minRebuildIntervalNanos,
                stats.sectionRevision(),
                builtSectionRevision,
                stats.dynamicRevision(),
                builtDynamicRevision,
                System.nanoTime(),
                nextCoalescedRebuildNanos
        );
    }

    private SceneTlasBuildInput snapshotTlasBuildInput(
            RtSectionBlasCache.TlasBuildInput sectionInput,
            RtDynamicBlasCache.TlasBuildInput dynamicInput
    ) {
        Objects.requireNonNull(sectionInput, "sectionInput");
        Objects.requireNonNull(dynamicInput, "dynamicInput");
        DynamicRenderScene dynamicScene = dynamicInput.dynamicScene();
        if (dynamicScene.revision() != dynamicInput.latestSceneRevision()) {
            throw new IllegalStateException("dynamic TLAS input and scene payload revisions must match");
        }
        RtSceneMaterialTable.Snapshot sectionMaterialSnapshot = sectionInput.materialSnapshot();
        List<RtAccelerationStructure.TlasInstance> instances =
                new ArrayList<>(sectionInput.instances().size() + dynamicInput.instances().size());
        instances.addAll(sectionInput.instances());
        instances.addAll(dynamicInput.instances());
        long materialRevision = combinedRevision(
                sectionMaterialSnapshot.revision(),
                dynamicInput.revision()
        );
        int instanceLayoutHash = instanceLayoutHash(instances);
        int instanceTopologyHash = instanceTopologyHash(instances);
        RtSceneMaterialTable.Snapshot dynamicMaterialSnapshot =
                RtSceneMaterialTable.Snapshot.fromSectionMaterialsIncremental(
                        cachedDynamicMaterialSnapshot,
                        dynamicInput.materials(),
                        dynamicInput.revision(),
                        sectionMaterialSnapshot.sectionCount() == 0 ? instanceLayoutHash : 0
                );
        RtSceneMaterialTable.Snapshot materialSnapshot;
        RtSceneMaterialTable.Snapshot previousWorldMaterialSnapshot = cachedWorldMaterialSnapshot;
        if (dynamicMaterialSnapshot.sectionCount() == 0) {
            materialSnapshot = sectionMaterialSnapshot;
        } else if (sectionMaterialSnapshot.sectionCount() == 0) {
            materialSnapshot = dynamicMaterialSnapshot;
        } else {
            materialSnapshot = RtSceneMaterialTable.Snapshot.composeIncremental(
                    cachedWorldMaterialSnapshot,
                    cachedSectionMaterialSnapshot,
                    sectionMaterialSnapshot,
                    cachedDynamicMaterialSnapshot,
                    dynamicMaterialSnapshot,
                    materialRevision,
                    instanceLayoutHash
            );
        }
        cachedSectionMaterialSnapshot = sectionMaterialSnapshot;
        cachedDynamicMaterialSnapshot = dynamicMaterialSnapshot;
        cachedWorldMaterialSnapshot = materialSnapshot;
        if (!materialSnapshot.signature().equals(previousWorldMaterialSnapshot.signature())) {
            logMaterialSnapshot("worldTlas", materialSnapshot);
        }

        return new SceneTlasBuildInput(
                combinedRevision(sectionInput.revision(), dynamicInput.revision()),
                sectionInput.revision(),
                sectionInput.resourceRevision(),
                sectionInput.viewState(),
                dynamicInput.revision(),
                dynamicInput.topologyRevision(),
                dynamicInput.geometryRevision(),
                dynamicScene,
                instanceTopologyHash,
                sectionInput.sectionKeys(),
                sectionInput.sectionContentRevisions(),
                instances,
                sectionInput.instances().size(),
                dynamicInput.instances().size(),
                materialSnapshot,
                sectionInput.pendingSectionBuilds(),
                dynamicInput.pendingBuild(),
                sectionInput.pendingTriangles(),
                sectionInput.cachedTriangles() + dynamicInput.triangleCount()
        );
    }

    private static void logMaterialSnapshot(String stage, RtSceneMaterialTable.Snapshot snapshot) {
        RtSceneMaterialTable.SnapshotSignature signature = snapshot.signature();
        RtMaterialDiagnostics.materialSnapshotChanged(
                stage,
                snapshot.revision(),
                signature.sectionCount(),
                signature.faceCount(),
                signature.fallbackColorFaceCount(),
                signature.fluidFaceCount(),
                signature.emissiveFaceCount(),
                signature.textureRecords(),
                signature.texturePixels(),
                signature.textureRevision(),
                snapshot.instanceLayoutHash(),
                signature.sectionRecordHash(),
                signature.faceRecordHash()
        );
    }

    private void submitRebuild(SceneTlasBuildInput input, boolean urgent, String urgencySource) {
        long rebuildStart = System.nanoTime();
        boolean updateExistingTlas = shouldUpdateWorldTlas(
                currentTlas != null,
                builtInstanceTopologyHash,
                input.instanceTopologyHash()
        );
        RtAccelerationStructure.WorldTlasBuildSubmission submission =
                updateExistingTlas
                        ? RtAccelerationStructure.submitWorldTlasUpdateAsync(
                        device,
                        allocator,
                        commandContext,
                        scratchAlignmentBytes,
                        currentTlas,
                        input.instances()
                )
                        : RtAccelerationStructure.submitWorldTlasAsync(
                        device,
                        allocator,
                        commandContext,
                        scratchAlignmentBytes,
                        input.instances()
                );

        pendingWorldTlasBuild = new PendingWorldTlasBuild(
                submission,
                input.revision(),
                input.sectionRevision(),
                input.sectionResourceRevision(),
                input.viewState(),
                input.dynamicRevision(),
                input.dynamicTopologyRevision(),
                input.dynamicGeometryRevision(),
                input.dynamicScene(),
                input.instanceTopologyHash(),
                Set.copyOf(input.sectionKeys()),
                input.sectionContentRevisions(),
                input.instances().size(),
                input.sectionInstanceCount(),
                input.dynamicInstanceCount(),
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
        RtTakeoverTimeline.logEdge(
                "worldTlasSubmitted",
                "revision=" + input.revision()
                        + ", sectionRevision=" + input.sectionRevision()
                        + ", instances=" + input.instances().size()
                        + ", foregroundSections=" + input.sectionKeys().size()
                        + ", pendingSectionBuilds=" + input.pendingSectionBuilds()
                        + ", urgent=" + urgent
                        + ", urgencySource=" + (urgent ? urgencySource : "none")
        );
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
            RtTakeoverTimeline.logEdgeOnce(
                    "worldTlasNotReady:" + pending.revision(),
                    "worldTlasPollNotReady",
                    "revision=" + pending.revision()
                            + ", instances=" + pending.instanceCount()
                            + ", pollsNotReady=" + asyncBuildPollsNotReady
            );
            return null;
        }

        pendingWorldTlasBuild = null;
        asyncBuildCompletions++;
        recordAsyncBuildLatencyTelemetry(completed.elapsedNanos());
        RtTakeoverTimeline.logEdge(
                "worldTlasCompleted",
                "revision=" + pending.revision()
                        + ", instances=" + pending.instanceCount()
                        + ", gpuLatencyMs=" + completed.elapsedNanos() / 1_000_000L
        );
        if (completedWorldTlasIsBehindLatestRevision(pending.revision(), latestRevision)) {
            staleWorldTlasCompletionsBoundForDispatch++;
        }

        RtAccelerationStructure previous = currentTlas;
        RtSceneMaterialTable.Snapshot previousMaterialSnapshot = builtMaterialSnapshot;
        long previousRevision = builtRevision;
        long previousSectionRevision = builtSectionRevision;
        long previousSectionResourceRevision = builtSectionResourceRevision;
        long previousDynamicRevision = builtDynamicRevision;
        long previousDynamicTopologyRevision = builtDynamicTopologyRevision;
        long previousDynamicGeometryRevision = builtDynamicGeometryRevision;
        int previousInstanceTopologyHash = builtInstanceTopologyHash;
        int previousInstanceCount = builtInstances;
        int previousSectionInstanceCount = builtSectionInstances;
        int previousDynamicInstanceCount = builtDynamicInstances;
        boolean previousDeferredByPendingBacklog = deferredByPendingBacklog;
        try {
            currentTlas = completed.accelerationStructure();
            builtMaterialSnapshot = pending.materialSnapshot();
            builtRevision = pending.revision();
            builtSectionRevision = pending.sectionRevision();
            builtSectionResourceRevision = pending.sectionResourceRevision();
            builtDynamicRevision = pending.dynamicRevision();
            builtDynamicTopologyRevision = pending.dynamicTopologyRevision();
            builtDynamicGeometryRevision = pending.dynamicGeometryRevision();
            builtInstanceTopologyHash = pending.instanceTopologyHash();
            builtInstances = pending.instanceCount();
            builtSectionInstances = pending.sectionInstanceCount();
            builtDynamicInstances = pending.dynamicInstanceCount();
            totalInstancesBuilt += pending.instanceCount();
            deferredByPendingBacklog = pending.submittedWithPendingBacklog();
            return new WorldTlasUpdate(
                    currentTlas,
                    builtRevision,
                    builtSectionRevision,
                    builtSectionResourceRevision,
                    pending.viewState(),
                    builtDynamicRevision,
                    builtDynamicTopologyRevision,
                    builtDynamicGeometryRevision,
                    pending.dynamicScene(),
                    builtInstanceTopologyHash,
                    pending.sectionKeys(),
                    pending.sectionContentRevisions(),
                    builtInstances,
                    builtSectionInstances,
                    builtDynamicInstances,
                    pending.materialSnapshot(),
                    pending.submittedWithPendingBacklog(),
                    previous,
                    previousMaterialSnapshot,
                    previousRevision,
                    previousSectionRevision,
                    previousSectionResourceRevision,
                    previousDynamicRevision,
                    previousDynamicTopologyRevision,
                    previousDynamicGeometryRevision,
                    previousInstanceTopologyHash,
                    previousInstanceCount,
                    previousSectionInstanceCount,
                    previousDynamicInstanceCount,
                    previousDeferredByPendingBacklog
            );
        } catch (RuntimeException ex) {
            currentTlas = previous;
            builtMaterialSnapshot = previousMaterialSnapshot;
            builtRevision = previousRevision;
            builtSectionRevision = previousSectionRevision;
            builtSectionResourceRevision = previousSectionResourceRevision;
            builtDynamicRevision = previousDynamicRevision;
            builtDynamicTopologyRevision = previousDynamicTopologyRevision;
            builtDynamicGeometryRevision = previousDynamicGeometryRevision;
            builtInstanceTopologyHash = previousInstanceTopologyHash;
            builtInstances = previousInstanceCount;
            builtSectionInstances = previousSectionInstanceCount;
            builtDynamicInstances = previousDynamicInstanceCount;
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

    static boolean shouldCoalesceStableUpdate(
            boolean currentTlasLive,
            boolean deferredByPendingBacklog,
            long minRebuildIntervalNanos,
            long latestSectionRevision,
            long builtSectionRevision,
            long latestDynamicRevision,
            long builtDynamicRevision,
            long nowNanos,
            long nextCoalescedRebuildNanos
    ) {
        if (minRebuildIntervalNanos < 0L) {
            throw new IllegalArgumentException("minRebuildIntervalNanos must not be negative");
        }
        if (latestSectionRevision < UNBUILT_REVISION || builtSectionRevision < UNBUILT_REVISION) {
            throw new IllegalArgumentException("section revisions must be -1 or greater");
        }
        if (latestDynamicRevision < UNBUILT_REVISION || builtDynamicRevision < UNBUILT_REVISION) {
            throw new IllegalArgumentException("dynamic revisions must be -1 or greater");
        }
        if (!currentTlasLive || deferredByPendingBacklog || minRebuildIntervalNanos == 0L) {
            return false;
        }
        return latestSectionRevision == builtSectionRevision
                && latestDynamicRevision == builtDynamicRevision
                && nowNanos < nextCoalescedRebuildNanos;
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
        return true;
    }

    static boolean shouldDeferWorldTlasCompletionForDescriptor(
            boolean worldSceneDescriptorsCanBeUpdated,
            boolean pendingWorldTlasBuildPresent
    ) {
        return false;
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
            long sectionRevision,
            long sectionResourceRevision,
            RendererViewState viewState,
            long dynamicRevision,
            long dynamicTopologyRevision,
            long dynamicGeometryRevision,
            DynamicRenderScene dynamicScene,
            int instanceTopologyHash,
            Set<SectionKey> sectionKeys,
            java.util.Map<SectionKey, Long> sectionContentRevisions,
            int instanceCount,
            int sectionInstanceCount,
            int dynamicInstanceCount,
            RtSceneMaterialTable.Snapshot materialSnapshot,
            boolean submittedWithPendingBacklog,
            RtAccelerationStructure previousTopLevelAccelerationStructure,
            RtSceneMaterialTable.Snapshot previousMaterialSnapshot,
            long previousRevision,
            long previousSectionRevision,
            long previousSectionResourceRevision,
            long previousDynamicRevision,
            long previousDynamicTopologyRevision,
            long previousDynamicGeometryRevision,
            int previousInstanceTopologyHash,
            int previousInstanceCount,
            int previousSectionInstanceCount,
            int previousDynamicInstanceCount,
            boolean previousDeferredByPendingBacklog
    ) {
        WorldTlasUpdate {
            topLevelAccelerationStructure = Objects.requireNonNull(
                    topLevelAccelerationStructure,
                    "topLevelAccelerationStructure"
            );
            materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            dynamicScene = Objects.requireNonNull(dynamicScene, "dynamicScene");
            viewState = Objects.requireNonNull(viewState, "viewState");
            sectionKeys = Set.copyOf(sectionKeys);
            sectionContentRevisions = java.util.Map.copyOf(Objects.requireNonNull(
                    sectionContentRevisions,
                    "sectionContentRevisions"
            ));
            if (!sectionContentRevisions.keySet().equals(sectionKeys)) {
                throw new IllegalArgumentException("world TLAS section revisions must exactly cover section keys");
            }
            previousMaterialSnapshot = Objects.requireNonNull(previousMaterialSnapshot, "previousMaterialSnapshot");
            if (revision < 0L) {
                throw new IllegalArgumentException("revision must not be negative");
            }
            if (sectionRevision < 0L || sectionResourceRevision < 0L || dynamicRevision < 0L
                    || dynamicTopologyRevision < 0L
                    || dynamicGeometryRevision < 0L) {
                throw new IllegalArgumentException("world TLAS stream revisions must not be negative");
            }
            if (instanceCount <= 0) {
                throw new IllegalArgumentException("world TLAS update instance count must be positive");
            }
            if (sectionInstanceCount < 0 || dynamicInstanceCount < 0) {
                throw new IllegalArgumentException("world TLAS update split instance counts must not be negative");
            }
            if ((long) sectionInstanceCount + dynamicInstanceCount != instanceCount) {
                throw new IllegalArgumentException("world TLAS update instance count must equal section plus dynamic instances");
            }
            if (materialSnapshot.sectionCount() <= 0) {
                throw new IllegalArgumentException("world TLAS material snapshot must not be empty");
            }
            if (materialSnapshot.sectionCount() < instanceCount) {
                throw new IllegalArgumentException("world TLAS material slots must cover active instances");
            }
            if (previousRevision < UNBUILT_REVISION) {
                throw new IllegalArgumentException("previousRevision must be -1 or greater");
            }
            if (previousSectionRevision < UNBUILT_REVISION
                    || previousSectionResourceRevision < UNBUILT_REVISION
                    || previousDynamicRevision < UNBUILT_REVISION
                    || previousDynamicTopologyRevision < UNBUILT_REVISION
                    || previousDynamicGeometryRevision < UNBUILT_REVISION) {
                throw new IllegalArgumentException("previous stream revisions must be -1 or greater");
            }
            if (previousInstanceCount < 0) {
                throw new IllegalArgumentException("previousInstanceCount must not be negative");
            }
            if (previousSectionInstanceCount < 0 || previousDynamicInstanceCount < 0) {
                throw new IllegalArgumentException("previous split instance counts must not be negative");
            }
            if ((long) previousSectionInstanceCount + previousDynamicInstanceCount != previousInstanceCount) {
                throw new IllegalArgumentException("previous instance count must equal section plus dynamic instances");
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
        retireWorldTlas(accelerationStructure, -1L);
    }

    private void retireWorldTlas(
            RtAccelerationStructure accelerationStructure,
            long descriptorGeneration
    ) {
        if (accelerationStructure == null) {
            return;
        }
        if (descriptorGeneration < -1L) {
            throw new IllegalArgumentException("descriptorGeneration must be -1 or non-negative");
        }
        retiredWorldTlases.add(new RetiredWorldTlas(accelerationStructure, descriptorGeneration));
        retiredWorldTlasBatches++;
    }

    private void assignUnboundRetirements(long descriptorGeneration) {
        if (descriptorGeneration < 0L) {
            throw new IllegalArgumentException("descriptorGeneration must not be negative");
        }
        for (int index = 0; index < retiredWorldTlases.size(); index++) {
            RetiredWorldTlas retired = retiredWorldTlases.get(index);
            if (retired.descriptorGeneration() < 0L) {
                retiredWorldTlases.set(index, retired.withDescriptorGeneration(descriptorGeneration));
            }
        }
    }

    private RuntimeException closeRetiredWorldTlasesThrough(
            RuntimeException failure,
            long completedDescriptorGeneration
    ) {
        for (int index = retiredWorldTlases.size() - 1; index >= 0; index--) {
            RetiredWorldTlas retired = retiredWorldTlases.get(index);
            if (!closed && (retired.descriptorGeneration() < 0L
                    || retired.descriptorGeneration() > completedDescriptorGeneration)) {
                continue;
            }
            failure = closeCollecting(failure, retired.accelerationStructure());
            retiredWorldTlases.remove(index);
            releasedRetiredWorldTlasBatches++;
        }
        return failure;
    }

    private record RetiredWorldTlas(
            RtAccelerationStructure accelerationStructure,
            long descriptorGeneration
    ) {
        private RetiredWorldTlas {
            accelerationStructure = Objects.requireNonNull(accelerationStructure, "accelerationStructure");
            if (descriptorGeneration < -1L) {
                throw new IllegalArgumentException("descriptorGeneration must be -1 or non-negative");
            }
        }

        private RetiredWorldTlas withDescriptorGeneration(long generation) {
            if (generation < 0L) {
                throw new IllegalArgumentException("generation must not be negative");
            }
            return new RetiredWorldTlas(accelerationStructure, generation);
        }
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
            long sectionRevision,
            long sectionResourceRevision,
            RendererViewState viewState,
            long dynamicRevision,
            long dynamicTopologyRevision,
            long dynamicGeometryRevision,
            DynamicRenderScene dynamicScene,
            int instanceTopologyHash,
            Set<SectionKey> sectionKeys,
            java.util.Map<SectionKey, Long> sectionContentRevisions,
            int instanceCount,
            int sectionInstanceCount,
            int dynamicInstanceCount,
            RtSceneMaterialTable.Snapshot materialSnapshot,
            boolean submittedWithPendingBacklog
    ) implements AutoCloseable {
        private PendingWorldTlasBuild {
            submission = Objects.requireNonNull(submission, "submission");
            materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            dynamicScene = Objects.requireNonNull(dynamicScene, "dynamicScene");
            viewState = Objects.requireNonNull(viewState, "viewState");
            sectionKeys = Set.copyOf(sectionKeys);
            sectionContentRevisions = java.util.Map.copyOf(Objects.requireNonNull(sectionContentRevisions, "sectionContentRevisions"));
            if (!sectionContentRevisions.keySet().equals(sectionKeys)) {
                throw new IllegalArgumentException("pending TLAS section revisions must exactly cover section keys");
            }
            if (revision < 0L) {
                throw new IllegalArgumentException("pending TLAS revision must not be negative");
            }
            if (sectionRevision < 0L || sectionResourceRevision < 0L || dynamicRevision < 0L
                    || dynamicTopologyRevision < 0L
                    || dynamicGeometryRevision < 0L) {
                throw new IllegalArgumentException("pending TLAS stream revisions must not be negative");
            }
            if (instanceCount <= 0) {
                throw new IllegalArgumentException("pending TLAS instance count must be positive");
            }
            if (sectionInstanceCount < 0 || dynamicInstanceCount < 0) {
                throw new IllegalArgumentException("pending TLAS split instance counts must not be negative");
            }
            if ((long) sectionInstanceCount + dynamicInstanceCount != instanceCount) {
                throw new IllegalArgumentException("pending TLAS instance count must equal section plus dynamic instances");
            }
            if (materialSnapshot.sectionCount() < instanceCount) {
                throw new IllegalArgumentException("pending TLAS material slots must cover active instances");
            }
        }

        @Override
        public void close() {
            submission.close();
        }
    }

    private record SceneTlasBuildStats(
            long revision,
            long sectionRevision,
            long sectionResourceRevision,
            long sectionMaterialRevision,
            long dynamicRevision,
            long dynamicTopologyRevision,
            long dynamicGeometryRevision,
            long dynamicSceneRevision,
            int instances,
            int sectionInstances,
            int dynamicInstances,
            int pendingSectionBuilds,
            boolean pendingDynamicBuild,
            long pendingTriangles,
            long cachedTriangles,
            long dynamicPrimitives,
            long dynamicFaces,
            long dynamicTriangles
    ) {
        private SceneTlasBuildStats {
            if (revision < 0L || sectionRevision < 0L || sectionResourceRevision < 0L
                    || sectionMaterialRevision < 0L
                    || dynamicRevision < 0L || dynamicTopologyRevision < 0L
                    || dynamicGeometryRevision < 0L || dynamicSceneRevision < 0L) {
                throw new IllegalArgumentException("scene TLAS stats revisions must not be negative");
            }
            if (instances < 0 || sectionInstances < 0 || dynamicInstances < 0 || pendingSectionBuilds < 0) {
                throw new IllegalArgumentException("scene TLAS stats counts must not be negative");
            }
            if (pendingTriangles < 0L || cachedTriangles < 0L
                    || dynamicPrimitives < 0L || dynamicFaces < 0L || dynamicTriangles < 0L) {
                throw new IllegalArgumentException("scene TLAS stats triangle counts must not be negative");
            }
        }

        static SceneTlasBuildStats from(
                RtSectionBlasCache.TlasBuildStats sectionStats,
                RtDynamicBlasCache.TlasBuildStats dynamicStats
        ) {
            Objects.requireNonNull(sectionStats, "sectionStats");
            Objects.requireNonNull(dynamicStats, "dynamicStats");
            long revision = combinedRevision(sectionStats.revision(), dynamicStats.revision());
            return new SceneTlasBuildStats(
                    revision,
                    sectionStats.revision(),
                    sectionStats.resourceRevision(),
                    sectionStats.materialRevision(),
                    dynamicStats.revision(),
                    dynamicStats.topologyRevision(),
                    dynamicStats.geometryRevision(),
                    dynamicStats.latestSceneRevision(),
                    sectionStats.instances() + dynamicStats.instances(),
                    sectionStats.instances(),
                    dynamicStats.instances(),
                    sectionStats.pendingSectionBuilds(),
                    dynamicStats.pendingBuild(),
                    sectionStats.pendingTriangles(),
                    sectionStats.cachedTriangles() + dynamicStats.triangleCount(),
                    dynamicStats.primitiveCount(),
                    dynamicStats.faceCount(),
                    dynamicStats.triangleCount()
            );
        }

        boolean hasPendingSectionBuilds() {
            return pendingSectionBuilds > 0;
        }
    }

    private record SceneTlasBuildInput(
            long revision,
            long sectionRevision,
            long sectionResourceRevision,
            RendererViewState viewState,
            long dynamicRevision,
            long dynamicTopologyRevision,
            long dynamicGeometryRevision,
            DynamicRenderScene dynamicScene,
            int instanceTopologyHash,
            List<SectionKey> sectionKeys,
            java.util.Map<SectionKey, Long> sectionContentRevisions,
            List<RtAccelerationStructure.TlasInstance> instances,
            int sectionInstanceCount,
            int dynamicInstanceCount,
            RtSceneMaterialTable.Snapshot materialSnapshot,
            int pendingSectionBuilds,
            boolean pendingDynamicBuild,
            long pendingTriangles,
            long cachedTriangles
    ) {
        private SceneTlasBuildInput {
            instances = List.copyOf(instances);
            sectionKeys = List.copyOf(sectionKeys);
            sectionContentRevisions = java.util.Map.copyOf(Objects.requireNonNull(
                    sectionContentRevisions,
                    "sectionContentRevisions"
            ));
            if (!sectionContentRevisions.keySet().equals(Set.copyOf(sectionKeys))) {
                throw new IllegalArgumentException("scene TLAS section revisions must exactly cover section keys");
            }
            materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            dynamicScene = Objects.requireNonNull(dynamicScene, "dynamicScene");
            viewState = Objects.requireNonNull(viewState, "viewState");
            if (revision < 0L || sectionRevision < 0L
                    || sectionResourceRevision < 0L || dynamicRevision < 0L
                    || dynamicTopologyRevision < 0L || dynamicGeometryRevision < 0L) {
                throw new IllegalArgumentException("scene TLAS input revisions must not be negative");
            }
            if (!instances.isEmpty() && materialSnapshot.sectionCount() == 0) {
                throw new IllegalArgumentException("scene TLAS input instances require material slots");
            }
            if (sectionInstanceCount < 0 || dynamicInstanceCount < 0) {
                throw new IllegalArgumentException("scene TLAS input split instance counts must not be negative");
            }
            if ((long) sectionInstanceCount + dynamicInstanceCount != instances.size()) {
                throw new IllegalArgumentException("scene TLAS input instance count must equal section plus dynamic instances");
            }
            for (RtAccelerationStructure.TlasInstance instance : instances) {
                if (instance.customIndex() >= materialSnapshot.sectionCount()) {
                    throw new IllegalArgumentException("scene TLAS instance custom index exceeds material slots");
                }
            }
            if (pendingSectionBuilds < 0 || pendingTriangles < 0L || cachedTriangles < 0L) {
                throw new IllegalArgumentException("scene TLAS input pending counts must not be negative");
            }
        }

        boolean hasPendingSectionBuilds() {
            return pendingSectionBuilds > 0;
        }
    }

    private static long combinedRevision(long sectionRevision, long dynamicRevision) {
        if (sectionRevision < 0L || dynamicRevision < 0L) {
            throw new IllegalArgumentException("combined revision inputs must not be negative");
        }
        return sectionRevision + dynamicRevision;
    }

    static int instanceLayoutHash(List<RtAccelerationStructure.TlasInstance> instances) {
        Objects.requireNonNull(instances, "instances");
        int result = 1;
        for (int index = 0; index < instances.size(); index++) {
            RtAccelerationStructure.TlasInstance instance = instances.get(index);
            result = 31 * result + index;
            result = 31 * result + instance.customIndex();
            result = 31 * result + Long.hashCode(instance.blasDeviceAddress());
        }
        return result;
    }

    static boolean shouldUpdateWorldTlas(
            boolean currentTlasAvailable,
            int boundInstanceTopologyHash,
            int candidateInstanceTopologyHash
    ) {
        return currentTlasAvailable && boundInstanceTopologyHash == candidateInstanceTopologyHash;
    }

    static int instanceTopologyHash(List<RtAccelerationStructure.TlasInstance> instances) {
        Objects.requireNonNull(instances, "instances");
        int result = 1;
        for (RtAccelerationStructure.TlasInstance instance : instances) {
            result = 31 * result + Long.hashCode(instance.blasDeviceAddress());
            result = 31 * result + instance.customIndex();
        }
        return result;
    }
}
