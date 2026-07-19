package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtScenePresentationGate;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtVisualOutputGate;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.NativeTerrainOwnership;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

/**
 * Smoke-only in-memory causality recorder for RT replacement decisions.
 *
 * <p>The normal renderer must not log every presentation decision: I/O changes
 * scheduling and can hide the timing defect being investigated. This recorder
 * therefore writes primitive state into a fixed ring and emits it only when a
 * visual hold crosses the deterministic sequence-freshness limit.</p>
 */
public final class RtTakeoverFlightRecorder {
    static final String ENABLED_PROPERTY = "mcvulkanrt.takeoverFlightRecorder.enabled";
    private static final int DEFAULT_CAPACITY = 64;

    private final boolean enabled;
    private final Entry[] entries;
    private long nextSequence;
    private int nextSlot;
    private long lastDumpedStaleHoldCount;
    private boolean firstFreshPresentationDumped;

    public RtTakeoverFlightRecorder() {
        this(Boolean.getBoolean(ENABLED_PROPERTY), DEFAULT_CAPACITY);
    }

    RtTakeoverFlightRecorder(boolean enabled, int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.enabled = enabled;
        this.entries = enabled ? entries(capacity) : new Entry[0];
    }

    public void reset() {
        if (!enabled) {
            return;
        }
        nextSequence = 0L;
        nextSlot = 0;
        lastDumpedStaleHoldCount = 0L;
        firstFreshPresentationDumped = false;
        for (Entry entry : entries) {
            entry.clear();
        }
    }

    public long begin(
            RendererFrameState currentFrameState,
            RtCore.SharedFrameState sharedFrameState,
            RtFrameSnapshot snapshot,
            boolean committedFront,
            long acceptedReplacementFrames,
            MinecraftRenderFrameTiming.FrameSummary minecraftFrame,
            RtTakeoverBridgeTelemetry.Snapshot bridgeFrame,
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog,
            RtCore.NativeFrameTiming nativeFrame,
            RtCore.NativeDispatchDecision nativeDispatchDecision,
            RtCore.DynamicGenerationState dynamicGenerationState,
            RtCore.RuntimeActivity runtimeActivity,
            RtPresentationBridge.PresentationSummary presentation
    ) {
        if (!enabled) {
            return -1L;
        }
        Entry entry = entries[nextSlot];
        nextSlot = (nextSlot + 1) % entries.length;
        long sequence = ++nextSequence;
        entry.begin(
                sequence,
                currentFrameState,
                sharedFrameState,
                snapshot,
                committedFront,
                acceptedReplacementFrames,
                minecraftFrame,
                bridgeFrame,
                sceneReadiness,
                rendererBacklog,
                nativeFrame,
                nativeDispatchDecision,
                dynamicGenerationState,
                runtimeActivity,
                presentation
        );
        return sequence;
    }

    public void recordVisualDecision(long sequence, RtVisualOutputGate.Decision decision) {
        Entry entry = entry(sequence);
        if (entry == null || decision == null) {
            return;
        }
        entry.visualAccepted = decision.accepted();
        entry.visualReason = decision.reason();
        entry.sceneAccepted = decision.sceneDecision().accepted();
        entry.sceneReason = decision.sceneDecision().reason();
        entry.foregroundCoverage = decision.sceneDecision().foregroundCoverage();
        RtVisualStabilityTracker.Decision stability = decision.stabilityDecision();
        if (stability != null) {
            entry.stabilityAccepted = stability.accepted();
            entry.stabilityReason = stability.reason();
            entry.stableFrames = stability.stableFrames();
            entry.requiredStableFrames = stability.requiredStableFrames();
        }
    }

    /**
     * Captures the exact section ownership at a committed-front rejection. The
     * string is built only for a rejected generation and retained in the ring;
     * it reaches the log only if the later hold proves stale, avoiding per-frame
     * logging on the render thread.
     */
    public void recordForegroundDiagnostic(
            long sequence,
            RtForegroundSectionEpoch.CommittedFrontDiagnostic diagnostic,
            NativeTerrainOwnership terrainOwnership
    ) {
        Entry entry = entry(sequence);
        if (entry == null || diagnostic == null || !diagnostic.available()) {
            return;
        }
        entry.foregroundDiagnostic = formatForegroundDiagnostic(diagnostic, terrainOwnership);
    }

    public void recordRefreshDecision(
            long sequence,
            RtScenePresentationGate.Decision completedFrameDecision,
            boolean completedForegroundCompatible,
            boolean refreshAllowed
    ) {
        Entry entry = entry(sequence);
        if (entry == null || completedFrameDecision == null) {
            return;
        }
        entry.refreshEvaluated = true;
        entry.completedForegroundAccepted = completedFrameDecision.accepted();
        entry.completedForegroundReason = completedFrameDecision.reason();
        entry.completedForegroundCoverage = completedFrameDecision.foregroundCoverage();
        entry.completedForegroundCompatible = completedForegroundCompatible;
        entry.refreshAllowed = refreshAllowed;
    }

    public void finish(
            long sequence,
            String action,
            boolean success,
            String resultReason,
            RtPresentationBridge.PresentationSummary presentation
    ) {
        Entry entry = entry(sequence);
        if (entry == null || presentation == null) {
            return;
        }
        entry.action = action == null ? "" : action;
        entry.success = success;
        entry.resultReason = resultReason == null ? "" : resultReason;
        entry.capturePresentationAfter(presentation);
        if (shouldDumpFirstFreshPresentation(entry.action, success)) {
            dump(entry, "firstFreshPresentation");
        }
        if (entry.visualHeldStaleBlitsAfter > entry.visualHeldStaleBlitsBefore
                && entry.visualHeldStaleBlitsAfter > lastDumpedStaleHoldCount) {
            lastDumpedStaleHoldCount = entry.visualHeldStaleBlitsAfter;
            dump(entry, "staleVisualHold");
        }
    }

    boolean shouldDumpFirstFreshPresentation(String action, boolean success) {
        if (!enabled || firstFreshPresentationDumped || !success) {
            return false;
        }
        if (!"presentFreshFrame".equals(action) && !"refreshFreshSharedFrame".equals(action)) {
            return false;
        }
        firstFreshPresentationDumped = true;
        return true;
    }

    public boolean enabled() {
        return enabled;
    }

    static int ringSlot(long sequence, int capacity) {
        if (sequence <= 0L || capacity <= 0) {
            throw new IllegalArgumentException("sequence and capacity must be positive");
        }
        return (int) ((sequence - 1L) % capacity);
    }

    private Entry entry(long sequence) {
        if (!enabled || sequence <= 0L) {
            return null;
        }
        Entry entry = entries[ringSlot(sequence, entries.length)];
        return entry.sequence == sequence ? entry : null;
    }

    private void dump(Entry trigger, String cause) {
        MCVulkanRT.LOGGER.warn(
                "rt takeover flight recorder dump: cause={}, trigger={}, retainedEvents={}, capacity={}",
                cause,
                trigger.sequence,
                Math.min(nextSequence, (long) entries.length),
                entries.length
        );
        long first = Math.max(1L, nextSequence - entries.length + 1L);
        for (long sequence = first; sequence <= nextSequence; sequence++) {
            Entry entry = entry(sequence);
            if (entry != null) {
                MCVulkanRT.LOGGER.warn("rt takeover flight recorder event: {}", entry.asLogFragment());
            }
        }
    }

    private static Entry[] entries(int capacity) {
        Entry[] entries = new Entry[capacity];
        for (int index = 0; index < entries.length; index++) {
            entries[index] = new Entry();
        }
        return entries;
    }

    private static String formatForegroundDiagnostic(
            RtForegroundSectionEpoch.CommittedFrontDiagnostic diagnostic,
            NativeTerrainOwnership terrainOwnership
    ) {
        NativeTerrainOwnership ownership = terrainOwnership == null
                ? NativeTerrainOwnership.unavailable()
                : terrainOwnership;
        StringBuilder result = new StringBuilder(384);
        result.append("frontDiag{edge=").append(diagnostic.edge())
                .append(", committedView=").append(diagnostic.committedViewRevision())
                .append(", candidateView=").append(diagnostic.candidateViewRevision())
                .append(", committed=").append(diagnostic.committedSections().size())
                .append(", required=").append(diagnostic.requiredSections().size())
                .append(", missing=").append(diagnostic.missingSections().size())
                .append(", renderable=").append(diagnostic.renderableSections().size())
                .append(", keys=[");
        int emitted = 0;
        for (SectionKey key : diagnostic.missingSections()) {
            if (emitted++ == 8) {
                result.append("...");
                break;
            }
            if (emitted > 1) {
                result.append(';');
            }
            result.append(key)
                    .append("{mesh=").append(diagnostic.renderableSections().contains(key))
                    .append(", shared=").append(diagnostic.sharedRevisions().containsKey(key))
                    .append(", committedRev=").append(diagnostic.committedRevisions().getOrDefault(key, Long.MIN_VALUE))
                    .append(", sharedRev=").append(diagnostic.sharedRevisions().getOrDefault(key, Long.MIN_VALUE))
                    .append(", source=").append(ownership.sourceSectionKeys().contains(key))
                    .append(", queued=").append(ownership.queuedSectionKeys().contains(key))
                    .append(", recording=").append(ownership.recordingSectionKeys().contains(key))
                    .append(", gpu=").append(ownership.gpuInFlightSectionKeys().contains(key))
                    .append(", active=").append(ownership.activeSectionKeys().contains(key))
                    .append(", bound=").append(ownership.boundSectionKeys().contains(key))
                    .append('}');
        }
        return result.append("]}").toString();
    }

    private static final class Entry {
        private long sequence;
        private long capturedNanos;
        private long minecraftSequence;
        private long minecraftTotalMicros;
        private long minecraftGameRenderMicros;
        private long minecraftWorldMicros;
        private long bridgeSequence;
        private long bridgePrepareMicros;
        private long bridgeResidentFlushMicros;
        private int bridgeResidentChunksDrained;
        private int bridgeResidentChunksPending;
        private long expectedFrameSequence;
        private long currentFrameSequence;
        private boolean currentFrameValid;
        private long sharedFrameSequence;
        private int sharedSectionCount;
        private long sharedViewRevision;
        private long snapshotFrameSequence;
        private boolean committedFront;
        private long acceptedReplacementFrames;
        private boolean visualAccepted;
        private String visualReason = "";
        private boolean sceneAccepted;
        private String sceneReason = "";
        private float foregroundCoverage;
        private boolean stabilityAccepted;
        private String stabilityReason = "";
        private int stableFrames;
        private int requiredStableFrames;
        private boolean refreshEvaluated;
        private boolean completedForegroundAccepted;
        private String completedForegroundReason = "";
        private float completedForegroundCoverage;
        private boolean completedForegroundCompatible;
        private boolean refreshAllowed;
        private boolean worldTlasReady;
        private int observedRtInstances;
        private int builtRtSections;
        private int pendingRtSectionBuilds;
        private long builtRtRevision;
        private long latestRtRevision;
        private int pendingSceneSections;
        private int pendingCpuBuilds;
        private int completedCpuBuildsWaiting;
        private int cachedMeshSections;
        private int knownRenderableMeshSections;
        private long nativeTotalMicros;
        private long nativeBuildBudgetMicros;
        private long nativeTlasMicros;
        private long nativeDispatchMicros;
        private boolean nativeDispatchSubmitted;
        private String nativeDispatchStage = "";
        private String nativeDispatchReason = "";
        private int nativeDispatchPending;
        private int nativeDispatchMaxPending;
        private int nativeDispatchSlots;
        private long nativeDispatchCompletedSequence;
        private long nativeDispatchPendingSequence;
        private long dynamicObservedSceneRevision;
        private long dynamicActiveBlasRevision;
        private long dynamicActiveTopologyRevision;
        private long dynamicActiveGeometryRevision;
        private int dynamicPendingAssetBuilds;
        private int dynamicQueuedAssetBuilds;
        private int dynamicInactiveAssetSlots;
        private int dynamicReplacementAssetSlots;
        private long dynamicBoundTlasRevision;
        private long dynamicBoundTlasTopologyRevision;
        private long dynamicBoundTlasGeometryRevision;
        private long dynamicDescriptorGeneration;
        private long dynamicPipelineSceneRevision;
        private long dynamicDispatchedSceneRevision;
        private long dynamicCompletedSceneRevision;
        private long runtimeDispatches;
        private boolean runtimePendingFrame;
        private long runtimePendingSequence;
        private long runtimeCompletedSequence;
        private long visualHeldStaleBlitsBefore;
        private long visualHeldStaleBlitsAfter;
        private long visualHeldBlitsBefore;
        private long visualHeldBlitsAfter;
        private long sharedCachedBlitsBefore;
        private long sharedCachedBlitsAfter;
        private long sharedSequenceBefore;
        private long sharedSequenceAfter;
        private long sharedExpectedBefore;
        private long sharedExpectedAfter;
        private long sharedWaitedBefore;
        private long sharedWaitedAfter;
        private String lastSharedLagAfter = "";
        private String foregroundDiagnostic = "";
        private String action = "";
        private boolean success;
        private String resultReason = "";

        private void begin(
                long sequence,
                RendererFrameState currentFrameState,
                RtCore.SharedFrameState sharedFrameState,
                RtFrameSnapshot snapshot,
                boolean committedFront,
                long acceptedReplacementFrames,
                MinecraftRenderFrameTiming.FrameSummary minecraftFrame,
                RtTakeoverBridgeTelemetry.Snapshot bridgeFrame,
                RtSceneReadiness sceneReadiness,
                RendererUpdateLoop.BacklogSnapshot rendererBacklog,
                RtCore.NativeFrameTiming nativeFrame,
                RtCore.NativeDispatchDecision nativeDispatchDecision,
                RtCore.DynamicGenerationState dynamicGenerationState,
                RtCore.RuntimeActivity runtimeActivity,
                RtPresentationBridge.PresentationSummary presentation
        ) {
            clear();
            this.sequence = sequence;
            capturedNanos = System.nanoTime();
            currentFrameValid = currentFrameState != null && currentFrameState.valid();
            currentFrameSequence = currentFrameValid ? currentFrameState.sequence() : -1L;
            expectedFrameSequence = currentFrameSequence;
            sharedFrameSequence = sharedFrameState == null ? -1L : sharedFrameState.frameStateSequence();
            sharedSectionCount = sharedFrameState == null ? 0 : sharedFrameState.sectionKeys().size();
            sharedViewRevision = sharedFrameState == null ? -1L : sharedFrameState.viewState().revision();
            snapshotFrameSequence = snapshot == null ? -1L : snapshot.frameStateSequence();
            this.committedFront = committedFront;
            this.acceptedReplacementFrames = acceptedReplacementFrames;
            if (minecraftFrame != null && minecraftFrame.valid()) {
                minecraftSequence = minecraftFrame.frameSequence();
                minecraftTotalMicros = minecraftFrame.totalMicros();
                minecraftGameRenderMicros = minecraftFrame.stageNanos(MinecraftRenderFrameTiming.Stage.GAME_RENDER) / 1_000L;
                minecraftWorldMicros = minecraftFrame.stageNanos(MinecraftRenderFrameTiming.Stage.GAME_LEVEL_WORLD) / 1_000L;
            }
            if (bridgeFrame != null) {
                bridgeSequence = bridgeFrame.frameSequence();
                bridgePrepareMicros = bridgeFrame.terrainPrepareMicros();
                bridgeResidentFlushMicros = bridgeFrame.residentChunkFlushMicros();
                bridgeResidentChunksDrained = bridgeFrame.residentChunksDrained();
                bridgeResidentChunksPending = bridgeFrame.residentChunksPending();
            }
            if (sceneReadiness != null) {
                worldTlasReady = sceneReadiness.worldTlasReady();
                observedRtInstances = sceneReadiness.observedInstances();
                builtRtSections = sceneReadiness.builtSectionInstances();
                pendingRtSectionBuilds = sceneReadiness.pendingRtSectionBuilds();
                builtRtRevision = sceneReadiness.builtRevision();
                latestRtRevision = sceneReadiness.latestRevision();
            }
            if (rendererBacklog != null) {
                pendingSceneSections = rendererBacklog.pendingSceneSections();
                pendingCpuBuilds = rendererBacklog.pendingCpuBuilds();
                completedCpuBuildsWaiting = rendererBacklog.completedCpuBuildsWaiting();
                cachedMeshSections = rendererBacklog.cachedMeshSections();
                knownRenderableMeshSections = rendererBacklog.knownRenderableMeshSections();
            }
            if (nativeFrame != null) {
                nativeTotalMicros = nativeFrame.totalMicros();
                nativeBuildBudgetMicros = nativeFrame.buildBudgetMicros();
                nativeTlasMicros = nativeFrame.worldTlasMicros();
                nativeDispatchMicros = nativeFrame.dispatchMicros();
            }
            if (nativeDispatchDecision != null) {
                nativeDispatchSubmitted = nativeDispatchDecision.dispatched();
                nativeDispatchStage = nativeDispatchDecision.stage();
                nativeDispatchReason = nativeDispatchDecision.reason();
                nativeDispatchPending = nativeDispatchDecision.pendingSubmissions();
                nativeDispatchMaxPending = nativeDispatchDecision.maxPendingSubmissions();
                nativeDispatchSlots = nativeDispatchDecision.frameSlots();
                nativeDispatchCompletedSequence = nativeDispatchDecision.latestCompletedFrameStateSequence();
                nativeDispatchPendingSequence = nativeDispatchDecision.pendingFrameStateSequence();
            }
            if (dynamicGenerationState != null) {
                dynamicObservedSceneRevision = dynamicGenerationState.observedSceneRevision();
                dynamicActiveBlasRevision = dynamicGenerationState.activeBlasRevision();
                dynamicActiveTopologyRevision = dynamicGenerationState.activeTopologyRevision();
                dynamicActiveGeometryRevision = dynamicGenerationState.activeGeometryRevision();
                dynamicPendingAssetBuilds = dynamicGenerationState.pendingAssetBuilds();
                dynamicQueuedAssetBuilds = dynamicGenerationState.queuedAssetBuilds();
                dynamicInactiveAssetSlots = dynamicGenerationState.inactiveAssetSlots();
                dynamicReplacementAssetSlots = dynamicGenerationState.replacementAssetSlots();
                dynamicBoundTlasRevision = dynamicGenerationState.boundTlasRevision();
                dynamicBoundTlasTopologyRevision = dynamicGenerationState.boundTlasTopologyRevision();
                dynamicBoundTlasGeometryRevision = dynamicGenerationState.boundTlasGeometryRevision();
                dynamicDescriptorGeneration = dynamicGenerationState.descriptorGeneration();
                dynamicPipelineSceneRevision = dynamicGenerationState.pipelineSceneRevision();
                dynamicDispatchedSceneRevision = dynamicGenerationState.dispatchedSceneRevision();
                dynamicCompletedSceneRevision = dynamicGenerationState.completedSceneRevision();
            }
            if (runtimeActivity != null) {
                runtimeDispatches = runtimeActivity.frameDispatches();
                runtimePendingFrame = runtimeActivity.pendingFrame();
                runtimePendingSequence = runtimeActivity.pendingFrameSequence();
                runtimeCompletedSequence = runtimeActivity.latestCompletedFrameStateSequence();
            }
            capturePresentationBefore(presentation);
        }

        private void capturePresentationBefore(RtPresentationBridge.PresentationSummary presentation) {
            if (presentation == null) {
                return;
            }
            visualHeldStaleBlitsBefore = presentation.visualHeldStaleBlits();
            visualHeldBlitsBefore = presentation.visualHeldBlits();
            sharedCachedBlitsBefore = presentation.sharedCachedBlits();
            sharedSequenceBefore = presentation.lastSharedSequence();
            sharedExpectedBefore = presentation.lastExpectedFrameStateSequence();
            sharedWaitedBefore = presentation.lastSharedWaitedSequence();
        }

        private void capturePresentationAfter(RtPresentationBridge.PresentationSummary presentation) {
            visualHeldStaleBlitsAfter = presentation.visualHeldStaleBlits();
            visualHeldBlitsAfter = presentation.visualHeldBlits();
            sharedCachedBlitsAfter = presentation.sharedCachedBlits();
            sharedSequenceAfter = presentation.lastSharedSequence();
            sharedExpectedAfter = presentation.lastExpectedFrameStateSequence();
            sharedWaitedAfter = presentation.lastSharedWaitedSequence();
            lastSharedLagAfter = presentation.lastSharedLag();
        }

        private String asLogFragment() {
            return "event=" + sequence
                    + ", capturedUs=" + capturedNanos / 1_000L
                    + ", action=" + action
                    + ", success=" + success
                    + ", result=" + resultReason
                    + ", frame{expected=" + expectedFrameSequence + ", current=" + currentFrameSequence
                    + ", valid=" + currentFrameValid + ", committed=" + committedFront
                    + ", acceptedReplacementFrames=" + acceptedReplacementFrames + "}"
                    + ", mc{seq=" + minecraftSequence + ", totalUs=" + minecraftTotalMicros
                    + ", gameRenderUs=" + minecraftGameRenderMicros + ", worldUs=" + minecraftWorldMicros + "}"
                    + ", bridge{seq=" + bridgeSequence + ", prepareUs=" + bridgePrepareMicros
                    + ", residentFlushUs=" + bridgeResidentFlushMicros + ", residentDrained=" + bridgeResidentChunksDrained
                    + ", residentPending=" + bridgeResidentChunksPending + "}"
                    + ", source{sharedSeq=" + sharedFrameSequence + ", sharedSections=" + sharedSectionCount
                    + ", sharedViewRevision=" + sharedViewRevision + ", snapshotSeq=" + snapshotFrameSequence + "}"
                    + (foregroundDiagnostic.isEmpty() ? "" : ", " + foregroundDiagnostic)
                    + ", visual{accepted=" + visualAccepted + ", reason=" + visualReason
                    + ", sceneAccepted=" + sceneAccepted + ", sceneReason=" + sceneReason
                    + ", coverage=" + foregroundCoverage + ", stabilityAccepted=" + stabilityAccepted
                    + ", stabilityReason=" + stabilityReason + ", stable=" + stableFrames + "/" + requiredStableFrames + "}"
                    + ", refresh{evaluated=" + refreshEvaluated + ", completedAccepted=" + completedForegroundAccepted
                    + ", completedReason=" + completedForegroundReason + ", completedCoverage=" + completedForegroundCoverage
                    + ", compatible=" + completedForegroundCompatible + ", allowed=" + refreshAllowed + "}"
                    + ", rt{tlasReady=" + worldTlasReady + ", observed=" + observedRtInstances
                    + ", builtSections=" + builtRtSections + ", pendingSections=" + pendingRtSectionBuilds
                    + ", revision=" + builtRtRevision + "/" + latestRtRevision + "}"
                    + ", backlog{scene=" + pendingSceneSections + ", cpu=" + pendingCpuBuilds
                    + ", completed=" + completedCpuBuildsWaiting + ", mesh=" + cachedMeshSections + "/" + knownRenderableMeshSections + "}"
                    + ", native{totalUs=" + nativeTotalMicros + ", buildUs=" + nativeBuildBudgetMicros
                    + ", tlasUs=" + nativeTlasMicros + ", dispatchUs=" + nativeDispatchMicros + "}"
                    + ", nativeDispatch{submitted=" + nativeDispatchSubmitted + ", stage=" + nativeDispatchStage
                    + ", reason=" + nativeDispatchReason + ", pending=" + nativeDispatchPending + "/" + nativeDispatchMaxPending
                    + ", slots=" + nativeDispatchSlots + ", completedSeq=" + nativeDispatchCompletedSequence
                    + ", pendingSeq=" + nativeDispatchPendingSequence + "}"
                    + ", dynamicGeneration{observedScene=" + dynamicObservedSceneRevision
                    + ", activeBlas=" + dynamicActiveBlasRevision
                    + ", activeTopology=" + dynamicActiveTopologyRevision
                    + ", activeGeometry=" + dynamicActiveGeometryRevision
                    + ", residency={pending=" + dynamicPendingAssetBuilds
                    + ", queued=" + dynamicQueuedAssetBuilds
                    + ", inactiveSlots=" + dynamicInactiveAssetSlots
                    + ", replacementSlots=" + dynamicReplacementAssetSlots + "}"
                    + ", boundTlas=" + dynamicBoundTlasRevision
                    + ", boundTopology=" + dynamicBoundTlasTopologyRevision
                    + ", boundGeometry=" + dynamicBoundTlasGeometryRevision
                    + ", descriptor=" + dynamicDescriptorGeneration
                    + ", pipelineScene=" + dynamicPipelineSceneRevision
                    + ", dispatchedScene=" + dynamicDispatchedSceneRevision
                    + ", completedScene=" + dynamicCompletedSceneRevision + "}"
                    + ", runtime{dispatches=" + runtimeDispatches + ", pending=" + runtimePendingFrame
                    + ", pendingSeq=" + runtimePendingSequence + ", completedSeq=" + runtimeCompletedSequence + "}"
                    + ", presentation{stale=" + visualHeldStaleBlitsBefore + "->" + visualHeldStaleBlitsAfter
                    + ", visualHold=" + visualHeldBlitsBefore + "->" + visualHeldBlitsAfter
                    + ", cached=" + sharedCachedBlitsBefore + "->" + sharedCachedBlitsAfter
                    + ", sharedSeq=" + sharedSequenceBefore + "->" + sharedSequenceAfter
                    + ", expectedSeq=" + sharedExpectedBefore + "->" + sharedExpectedAfter
                    + ", waitedSeq=" + sharedWaitedBefore + "->" + sharedWaitedAfter
                    + ", lag=" + lastSharedLagAfter + "}";
        }

        private void clear() {
            sequence = 0L;
            capturedNanos = 0L;
            minecraftSequence = 0L;
            minecraftTotalMicros = 0L;
            minecraftGameRenderMicros = 0L;
            minecraftWorldMicros = 0L;
            bridgeSequence = 0L;
            bridgePrepareMicros = 0L;
            bridgeResidentFlushMicros = 0L;
            bridgeResidentChunksDrained = 0;
            bridgeResidentChunksPending = 0;
            expectedFrameSequence = -1L;
            currentFrameSequence = -1L;
            currentFrameValid = false;
            sharedFrameSequence = -1L;
            sharedSectionCount = 0;
            sharedViewRevision = -1L;
            snapshotFrameSequence = -1L;
            committedFront = false;
            acceptedReplacementFrames = 0L;
            visualAccepted = false;
            visualReason = "";
            sceneAccepted = false;
            sceneReason = "";
            foregroundCoverage = 0.0F;
            stabilityAccepted = false;
            stabilityReason = "";
            stableFrames = 0;
            requiredStableFrames = 0;
            refreshEvaluated = false;
            completedForegroundAccepted = false;
            completedForegroundReason = "";
            completedForegroundCoverage = 0.0F;
            completedForegroundCompatible = false;
            refreshAllowed = false;
            worldTlasReady = false;
            observedRtInstances = 0;
            builtRtSections = 0;
            pendingRtSectionBuilds = 0;
            builtRtRevision = -1L;
            latestRtRevision = -1L;
            pendingSceneSections = 0;
            pendingCpuBuilds = 0;
            completedCpuBuildsWaiting = 0;
            cachedMeshSections = 0;
            knownRenderableMeshSections = 0;
            nativeTotalMicros = 0L;
            nativeBuildBudgetMicros = 0L;
            nativeTlasMicros = 0L;
            nativeDispatchMicros = 0L;
            nativeDispatchSubmitted = false;
            nativeDispatchStage = "";
            nativeDispatchReason = "";
            nativeDispatchPending = 0;
            nativeDispatchMaxPending = 0;
            nativeDispatchSlots = 0;
            nativeDispatchCompletedSequence = -1L;
            nativeDispatchPendingSequence = -1L;
            dynamicObservedSceneRevision = -1L;
            dynamicActiveBlasRevision = -1L;
            dynamicActiveTopologyRevision = -1L;
            dynamicActiveGeometryRevision = -1L;
            dynamicPendingAssetBuilds = 0;
            dynamicQueuedAssetBuilds = 0;
            dynamicInactiveAssetSlots = 0;
            dynamicReplacementAssetSlots = 0;
            dynamicBoundTlasRevision = -1L;
            dynamicBoundTlasTopologyRevision = -1L;
            dynamicBoundTlasGeometryRevision = -1L;
            dynamicDescriptorGeneration = -1L;
            dynamicPipelineSceneRevision = -1L;
            dynamicDispatchedSceneRevision = -1L;
            dynamicCompletedSceneRevision = -1L;
            runtimeDispatches = 0L;
            runtimePendingFrame = false;
            runtimePendingSequence = -1L;
            runtimeCompletedSequence = -1L;
            visualHeldStaleBlitsBefore = 0L;
            visualHeldStaleBlitsAfter = 0L;
            visualHeldBlitsBefore = 0L;
            visualHeldBlitsAfter = 0L;
            sharedCachedBlitsBefore = 0L;
            sharedCachedBlitsAfter = 0L;
            sharedSequenceBefore = -1L;
            sharedSequenceAfter = -1L;
            sharedExpectedBefore = -1L;
            sharedExpectedAfter = -1L;
            sharedWaitedBefore = -1L;
            sharedWaitedAfter = -1L;
            lastSharedLagAfter = "";
            foregroundDiagnostic = "";
            action = "";
            success = false;
            resultReason = "";
        }
    }
}
