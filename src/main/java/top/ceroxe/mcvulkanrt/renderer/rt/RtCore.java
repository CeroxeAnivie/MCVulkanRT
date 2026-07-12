package top.ceroxe.mcvulkanrt.renderer.rt;

import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public interface RtCore extends AutoCloseable {
    void acceptCapability(VulkanRtCapabilityProbe.Result capability);

    void acceptViewState(RendererViewState viewState);

    void acceptFrameUpdate(RendererFrameUpdate update);

    RtFrameSnapshot latestFrameSnapshot();

    long latestSharedFrameSequence();

    Set<SectionKey> latestSharedFrameSectionKeys();

    default SharedFrameState latestSharedFrameState() {
        long sequence = latestSharedFrameSequence();
        return sequence < 0L ? SharedFrameState.unavailable() : new SharedFrameState(
                sequence,
                latestSharedFrameSectionKeys()
        );
    }

    SharedFrameImage exportLatestSharedFrameImage();

    default SharedFrameImage exportSharedFrameImage(long requiredFrameStateSequence) {
        if (requiredFrameStateSequence < 0L) {
            throw new IllegalArgumentException("requiredFrameStateSequence must not be negative");
        }
        SharedFrameImage image = exportLatestSharedFrameImage();
        if (image == null || image.frameStateSequence() == requiredFrameStateSequence) {
            return image;
        }
        image.close();
        return null;
    }

    boolean acknowledgeSharedFramePresented(long frameStateSequence, long vulkanImage);

    RuntimeActivity runtimeActivity();

    /** Latest native accept-frame breakdown; values are non-blocking observations. */
    default NativeFrameTiming nativeFrameTiming() {
        return NativeFrameTiming.unavailable();
    }

    /** Latest native world-frame production decision used by smoke flight recording. */
    default NativeDispatchDecision nativeDispatchDecision() {
        return NativeDispatchDecision.unavailable();
    }

    /** Smoke-only snapshot proving which dynamic-scene generation can reach dispatch. */
    default DynamicGenerationState dynamicGenerationState() {
        return DynamicGenerationState.unavailable();
    }

    default NativeTerrainOwnership nativeTerrainOwnership() {
        return NativeTerrainOwnership.unavailable();
    }

    RtSceneReadiness sceneReadiness();

    OpenGlExternalMemoryInteropProbe probeOpenGlExternalMemoryInterop();

    OpenGlExternalSemaphoreInteropProbe probeOpenGlExternalSemaphoreInterop();

    State state();

    Summary summary();

    @Override
    void close();

    enum State {
        WAITING_FOR_CAPABILITY,
        INITIALIZING_BACKEND,
        READY_FOR_SCENE_UPDATES,
        DISABLED_UNSUPPORTED,
        DISABLED_BACKEND_FAILURE,
        CLOSED
    }

    record SharedFrameState(
            long frameStateSequence,
            Set<SectionKey> sectionKeys,
            RendererViewState viewState,
            Map<SectionKey, Long> sectionContentRevisions
    ) {
        private static final SharedFrameState UNAVAILABLE =
                new SharedFrameState(-1L, Set.of(), RendererViewState.allResident(), Map.of());

        public SharedFrameState(long frameStateSequence, Set<SectionKey> sectionKeys) {
            this(frameStateSequence, sectionKeys, RendererViewState.allResident(), zeroRevisions(sectionKeys));
        }

        public SharedFrameState(long frameStateSequence, Set<SectionKey> sectionKeys, RendererViewState viewState) {
            this(frameStateSequence, sectionKeys, viewState, zeroRevisions(sectionKeys));
        }

        public SharedFrameState {
            if (frameStateSequence < -1L) {
                throw new IllegalArgumentException("frameStateSequence must be -1 or greater");
            }
            sectionKeys = Set.copyOf(sectionKeys);
            viewState = java.util.Objects.requireNonNull(viewState, "viewState");
            sectionContentRevisions = stableRevisions(sectionContentRevisions, sectionKeys);
            if (frameStateSequence < 0L && !sectionKeys.isEmpty()) {
                throw new IllegalArgumentException("unavailable shared frame must not retain section coverage");
            }
            if (frameStateSequence < 0L && !viewState.equals(RendererViewState.allResident())) {
                throw new IllegalArgumentException("unavailable shared frame must not retain a view generation");
            }
        }

        public static SharedFrameState unavailable() {
            return UNAVAILABLE;
        }

        public boolean available() {
            return frameStateSequence >= 0L;
        }

        private static Map<SectionKey, Long> zeroRevisions(Set<SectionKey> keys) {
            Map<SectionKey, Long> result = new LinkedHashMap<>();
            for (SectionKey key : keys) {
                result.put(key, 0L);
            }
            return result;
        }

        private static Map<SectionKey, Long> stableRevisions(Map<SectionKey, Long> revisions, Set<SectionKey> keys) {
            if (!java.util.Objects.requireNonNull(revisions, "sectionContentRevisions").keySet().equals(keys)) {
                throw new IllegalArgumentException("shared-frame section revisions must exactly cover section keys");
            }
            Map<SectionKey, Long> result = new LinkedHashMap<>();
            for (SectionKey key : keys) {
                Long revision = revisions.get(key);
                if (revision == null || revision < 0L) {
                    throw new IllegalArgumentException("shared-frame section revision must be non-negative");
                }
                result.put(key, revision);
            }
            return Map.copyOf(result);
        }
    }

    record SharedFrameImage(
            long frameStateSequence,
            int width,
            int height,
            int vulkanFormat,
            int glInternalFormat,
            long vulkanImage,
            long vulkanMemory,
            long allocationSize,
            int memoryTypeIndex,
            boolean dedicatedAllocation,
            long win32Handle,
            long syncWin32Handle,
            int syncHandleType
    ) implements AutoCloseable {
        public SharedFrameImage {
            if (frameStateSequence < 0L) {
                throw new IllegalArgumentException("frameStateSequence must not be negative");
            }
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("shared frame dimensions must be positive");
            }
            if (vulkanImage == 0L) {
                throw new IllegalArgumentException("vulkanImage must not be null");
            }
            if (vulkanMemory == 0L) {
                throw new IllegalArgumentException("vulkanMemory must not be null");
            }
            if (allocationSize <= 0L) {
                throw new IllegalArgumentException("allocationSize must be positive");
            }
            if (memoryTypeIndex < 0) {
                throw new IllegalArgumentException("memoryTypeIndex must not be negative");
            }
            if (win32Handle == 0L) {
                throw new IllegalArgumentException("win32Handle must not be null");
            }
            if (syncWin32Handle != 0L && syncHandleType == 0) {
                throw new IllegalArgumentException("syncHandleType must be set when syncWin32Handle is present");
            }
        }

        @Override
        public void close() {
            /*
             * The shared image memory handle is owned by the Vulkan output image
             * and reused across frames. Per-frame callers only own the optional
             * exported synchronization handle.
             */
            if (syncWin32Handle != 0L) {
                Win32HandleSupport.close(syncWin32Handle);
            }
        }

        public String asLogFragment() {
            return "sharedFrameImage{seq=" + frameStateSequence
                    + ", extent=" + width + "x" + height
                    + ", vulkanFormat=" + vulkanFormat
                    + ", glInternalFormat=0x" + Integer.toHexString(glInternalFormat)
                    + ", vulkanImage=0x" + Long.toHexString(vulkanImage)
                    + ", vulkanMemory=0x" + Long.toHexString(vulkanMemory)
                    + ", allocationSize=" + allocationSize
                    + ", memoryTypeIndex=" + memoryTypeIndex
                    + ", dedicatedAllocation=" + dedicatedAllocation
                    + ", win32Handle=0x" + Long.toHexString(win32Handle)
                    + ", syncWin32Handle=0x" + Long.toHexString(syncWin32Handle)
                    + ", syncHandleType=0x" + Integer.toHexString(syncHandleType)
                    + "}";
        }
    }

    record RuntimeActivity(
            long frameDispatches,
            long frameReadbacks,
            long latestFrameReadbackSequence,
            boolean pendingFrame,
            long pendingFrameSequence,
            long pendingFrameAgeMillis,
            long pendingFramePolls,
            long pendingFrameObservedLag,
            long latestCompletedFrameDispatch,
            long latestCompletedFrameStateSequence
    ) {
        private static final long UNAVAILABLE_SEQUENCE = -1L;
        private static final RuntimeActivity UNAVAILABLE = new RuntimeActivity(0L, 0L, UNAVAILABLE_SEQUENCE);

        public RuntimeActivity(
                long frameDispatches,
                long frameReadbacks,
                long latestFrameReadbackSequence
        ) {
            this(
                    frameDispatches,
                    frameReadbacks,
                    latestFrameReadbackSequence,
                    false,
                    UNAVAILABLE_SEQUENCE,
                    0L,
                    0L,
                    0L,
                    0L,
                    UNAVAILABLE_SEQUENCE
            );
        }

        public RuntimeActivity {
            if (frameDispatches < 0L) {
                throw new IllegalArgumentException("frameDispatches must not be negative");
            }
            if (frameReadbacks < 0L) {
                throw new IllegalArgumentException("frameReadbacks must not be negative");
            }
            if (latestFrameReadbackSequence < UNAVAILABLE_SEQUENCE) {
                throw new IllegalArgumentException("latestFrameReadbackSequence must be -1 or greater");
            }
            if (frameReadbacks == 0L && latestFrameReadbackSequence != UNAVAILABLE_SEQUENCE) {
                throw new IllegalArgumentException("readback sequence requires at least one frame readback");
            }
            if (pendingFrameSequence < UNAVAILABLE_SEQUENCE) {
                throw new IllegalArgumentException("pendingFrameSequence must be -1 or greater");
            }
            if (pendingFrameAgeMillis < 0L) {
                throw new IllegalArgumentException("pendingFrameAgeMillis must not be negative");
            }
            if (pendingFramePolls < 0L) {
                throw new IllegalArgumentException("pendingFramePolls must not be negative");
            }
            if (pendingFrameObservedLag < 0L) {
                throw new IllegalArgumentException("pendingFrameObservedLag must not be negative");
            }
            if (latestCompletedFrameDispatch < 0L) {
                throw new IllegalArgumentException("latestCompletedFrameDispatch must not be negative");
            }
            if (latestCompletedFrameStateSequence < UNAVAILABLE_SEQUENCE) {
                throw new IllegalArgumentException("latestCompletedFrameStateSequence must be -1 or greater");
            }
            if (!pendingFrame && pendingFrameSequence != UNAVAILABLE_SEQUENCE) {
                throw new IllegalArgumentException("pendingFrameSequence requires a pending frame");
            }
            if (pendingFrame && pendingFrameSequence == UNAVAILABLE_SEQUENCE) {
                throw new IllegalArgumentException("pending frame requires a sequence");
            }
        }

        public static RuntimeActivity unavailable() {
            return UNAVAILABLE;
        }

        public boolean hasFrameDispatch() {
            return frameDispatches > 0L;
        }

        public String asLogFragment() {
            return "rtRuntimeActivity{frameDispatches=" + frameDispatches
                    + ", frameReadbacks=" + frameReadbacks
                    + ", latestFrameReadbackSequence=" + latestFrameReadbackSequence
                    + ", pendingFrame=" + pendingFrame
                    + ", pendingFrameSequence=" + pendingFrameSequence
                    + ", pendingFrameAgeMillis=" + pendingFrameAgeMillis
                    + ", pendingFramePolls=" + pendingFramePolls
                    + ", pendingFrameObservedLag=" + pendingFrameObservedLag
                    + ", latestCompletedFrameDispatch=" + latestCompletedFrameDispatch
                    + ", latestCompletedFrameStateSequence=" + latestCompletedFrameStateSequence
                    + "}";
        }
    }

    record NativeFrameTiming(
            long totalMicros,
            long ingestMicros,
            long preBuildMicros,
            long buildBudgetMicros,
            long postBuildMicros,
            long worldTlasMicros,
            long dispatchMicros
    ) {
        private static final NativeFrameTiming UNAVAILABLE = new NativeFrameTiming(0L, 0L, 0L, 0L, 0L, 0L, 0L);

        public NativeFrameTiming {
            if (totalMicros < 0L || ingestMicros < 0L || preBuildMicros < 0L || buildBudgetMicros < 0L
                    || postBuildMicros < 0L || worldTlasMicros < 0L || dispatchMicros < 0L) {
                throw new IllegalArgumentException("native frame timing values must not be negative");
            }
        }

        public static NativeFrameTiming unavailable() {
            return UNAVAILABLE;
        }

        public String asLogFragment() {
            return "native{totalUs=" + totalMicros
                    + ", ingestUs=" + ingestMicros
                    + ", preBuildUs=" + preBuildMicros
                    + ", buildBudgetUs=" + buildBudgetMicros
                    + ", postBuildUs=" + postBuildMicros
                    + ", tlasUs=" + worldTlasMicros
                    + ", dispatchUs=" + dispatchMicros
                    + "}";
        }
    }

    /**
     * Records why the latest world frame did or did not reach a Vulkan
     * submission. This is observability only and never controls scheduling.
     */
    record NativeDispatchDecision(
            long frameStateSequence,
            boolean dispatched,
            String stage,
            String reason,
            int pendingSubmissions,
            int frameSlots,
            int maxPendingSubmissions,
            long frameDispatches,
            long latestCompletedFrameStateSequence,
            long pendingFrameStateSequence,
            long observedFrameStates,
            long skippedPresentationGateFrames,
            long skippedUnavailableFrameStates,
            long skippedIntervalFrames,
            long skippedPendingAsyncFrames,
            long skippedNoFrameSlots
    ) {
        private static final NativeDispatchDecision UNAVAILABLE = new NativeDispatchDecision(
                -1L, false, "unavailable", "unavailable", 0, 0, 0,
                0L, -1L, -1L, 0L, 0L, 0L, 0L, 0L, 0L
        );

        public NativeDispatchDecision {
            if (frameStateSequence < -1L || pendingSubmissions < 0 || frameSlots < 0
                    || maxPendingSubmissions < 0 || frameDispatches < 0L
                    || latestCompletedFrameStateSequence < -1L || pendingFrameStateSequence < -1L
                    || observedFrameStates < 0L || skippedPresentationGateFrames < 0L
                    || skippedUnavailableFrameStates < 0L || skippedIntervalFrames < 0L
                    || skippedPendingAsyncFrames < 0L || skippedNoFrameSlots < 0L) {
                throw new IllegalArgumentException("native dispatch decision values must be valid");
            }
            stage = java.util.Objects.requireNonNull(stage, "stage");
            reason = java.util.Objects.requireNonNull(reason, "reason");
        }

        public static NativeDispatchDecision unavailable() {
            return UNAVAILABLE;
        }

        public String asLogFragment() {
            return "nativeDispatch{frameSeq=" + frameStateSequence
                    + ", dispatched=" + dispatched
                    + ", stage=" + stage
                    + ", reason=" + reason
                    + ", pending=" + pendingSubmissions + "/" + maxPendingSubmissions
                    + ", slots=" + frameSlots
                    + ", dispatches=" + frameDispatches
                    + ", completedSeq=" + latestCompletedFrameStateSequence
                    + ", pendingSeq=" + pendingFrameStateSequence
                    + ", observed=" + observedFrameStates
                    + ", skipped=gate:" + skippedPresentationGateFrames
                    + ",unavailable:" + skippedUnavailableFrameStates
                    + ",interval:" + skippedIntervalFrames
                    + ",pending:" + skippedPendingAsyncFrames
                    + ",noSlot:" + skippedNoFrameSlots
                    + "}";
        }
    }

    record DynamicGenerationState(
            long observedSceneRevision,
            long activeBlasRevision,
            long activeTopologyRevision,
            long activeGeometryRevision,
            boolean pendingBlasBuild,
            long boundTlasRevision,
            long boundTlasTopologyRevision,
            long boundTlasGeometryRevision,
            long descriptorGeneration,
            long pipelineSceneRevision,
            long dispatchedSceneRevision,
            long completedSceneRevision
    ) {
        private static final DynamicGenerationState UNAVAILABLE = new DynamicGenerationState(
                -1L, -1L, -1L, -1L, false, -1L, -1L, -1L, -1L, -1L, -1L, -1L
        );

        public DynamicGenerationState {
            if (observedSceneRevision < -1L || activeBlasRevision < -1L
                    || activeTopologyRevision < -1L || activeGeometryRevision < -1L
                    || boundTlasRevision < -1L || boundTlasTopologyRevision < -1L
                    || boundTlasGeometryRevision < -1L || descriptorGeneration < -1L
                    || pipelineSceneRevision < -1L || dispatchedSceneRevision < -1L
                    || completedSceneRevision < -1L) {
                throw new IllegalArgumentException("dynamic generation revisions must be -1 or greater");
            }
        }

        public static DynamicGenerationState unavailable() {
            return UNAVAILABLE;
        }

        public String asLogFragment() {
            return "dynamicGeneration{observedScene=" + observedSceneRevision
                    + ", activeBlas=" + activeBlasRevision
                    + ", activeTopology=" + activeTopologyRevision
                    + ", activeGeometry=" + activeGeometryRevision
                    + ", pendingBuild=" + pendingBlasBuild
                    + ", boundTlas=" + boundTlasRevision
                    + ", boundTopology=" + boundTlasTopologyRevision
                    + ", boundGeometry=" + boundTlasGeometryRevision
                    + ", descriptor=" + descriptorGeneration
                    + ", pipelineScene=" + pipelineSceneRevision
                    + ", dispatchedScene=" + dispatchedSceneRevision
                    + ", completedScene=" + completedSceneRevision
                    + "}";
        }
    }

    record NativeTerrainOwnership(
            Set<SectionKey> sourceSectionKeys,
            Set<SectionKey> queuedSectionKeys,
            Set<SectionKey> recordingSectionKeys,
            Set<SectionKey> gpuInFlightSectionKeys,
            Set<SectionKey> activeSectionKeys,
            Set<SectionKey> boundSectionKeys,
            Set<SectionKey> authoritativeForegroundSectionKeys
    ) {
        private static final NativeTerrainOwnership UNAVAILABLE = new NativeTerrainOwnership(
                Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of()
        );

        public NativeTerrainOwnership {
            sourceSectionKeys = Set.copyOf(sourceSectionKeys);
            queuedSectionKeys = Set.copyOf(queuedSectionKeys);
            recordingSectionKeys = Set.copyOf(recordingSectionKeys);
            gpuInFlightSectionKeys = Set.copyOf(gpuInFlightSectionKeys);
            activeSectionKeys = Set.copyOf(activeSectionKeys);
            boundSectionKeys = Set.copyOf(boundSectionKeys);
            authoritativeForegroundSectionKeys = Set.copyOf(authoritativeForegroundSectionKeys);
        }

        public static NativeTerrainOwnership unavailable() {
            return UNAVAILABLE;
        }
    }

    record Summary(
            State state,
            long acceptedCapabilities,
            long acceptedFrameUpdates,
            long observedMeshSections,
            long observedRemovedSections,
            long observedDynamicFrames,
            long observedDynamicElements,
            long lastMeshBatchBytes,
            long totalMeshBatchBytes,
            String backendSummary
    ) {
        public Summary {
            backendSummary = backendSummary == null ? "" : backendSummary;
        }

        public String asLogFragment() {
            return "rtCoreState=" + state
                    + ", rtCapabilities=" + acceptedCapabilities
                    + ", rtFrameUpdates=" + acceptedFrameUpdates
                    + ", rtMeshSections=" + observedMeshSections
                    + ", rtRemovedSections=" + observedRemovedSections
                    + ", rtDynamicFrames=" + observedDynamicFrames
                    + ", rtDynamicElements=" + observedDynamicElements
                    + ", rtLastMeshBatchBytes=" + lastMeshBatchBytes
                    + ", rtTotalMeshBatchBytes=" + totalMeshBatchBytes
                    + (backendSummary.isBlank() ? "" : ", " + backendSummary);
        }
    }

    record OpenGlExternalMemoryInteropProbe(
            boolean attempted,
            boolean successful,
            int width,
            int height,
            int vulkanFormat,
            int glInternalFormat,
            long allocationSize,
            int memoryTypeIndex,
            boolean dedicatedAllocation,
            boolean memoryObjectCreated,
            boolean memoryImported,
            boolean win32HandleClosed,
            boolean textureCreated,
            boolean textureStorageCreated,
            int glError,
            String reason
    ) {
        public OpenGlExternalMemoryInteropProbe {
            reason = reason == null ? "" : reason;
        }

        public static OpenGlExternalMemoryInteropProbe skipped(String reason) {
            return new OpenGlExternalMemoryInteropProbe(
                    false,
                    false,
                    0,
                    0,
                    0,
                    0,
                    0L,
                    -1,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    0,
                    reason
            );
        }

        public static OpenGlExternalMemoryInteropProbe failed(
                String reason,
                int width,
                int height,
                int vulkanFormat,
                int glInternalFormat,
                long allocationSize,
                int memoryTypeIndex,
                boolean dedicatedAllocation,
                boolean memoryObjectCreated,
                boolean memoryImported,
                boolean win32HandleClosed,
                boolean textureCreated,
                boolean textureStorageCreated,
                int glError
        ) {
            return new OpenGlExternalMemoryInteropProbe(
                    true,
                    false,
                    width,
                    height,
                    vulkanFormat,
                    glInternalFormat,
                    allocationSize,
                    memoryTypeIndex,
                    dedicatedAllocation,
                    memoryObjectCreated,
                    memoryImported,
                    win32HandleClosed,
                    textureCreated,
                    textureStorageCreated,
                    glError,
                    reason
            );
        }

        public static OpenGlExternalMemoryInteropProbe success(
                int width,
                int height,
                int vulkanFormat,
                int glInternalFormat,
                long allocationSize,
                int memoryTypeIndex,
                boolean dedicatedAllocation
        ) {
            return new OpenGlExternalMemoryInteropProbe(
                    true,
                    true,
                    width,
                    height,
                    vulkanFormat,
                    glInternalFormat,
                    allocationSize,
                    memoryTypeIndex,
                    dedicatedAllocation,
                    true,
                    true,
                    true,
                    true,
                    true,
                    0,
                    "ready"
            );
        }

        public String asLogFragment() {
            return "openGlExternalMemoryInteropProbe{attempted=" + attempted
                    + ", successful=" + successful
                    + ", extent=" + width + "x" + height
                    + ", vulkanFormat=" + vulkanFormat
                    + ", glInternalFormat=0x" + Integer.toHexString(glInternalFormat)
                    + ", allocationSize=" + allocationSize
                    + ", memoryTypeIndex=" + memoryTypeIndex
                    + ", dedicatedAllocation=" + dedicatedAllocation
                    + ", memoryObjectCreated=" + memoryObjectCreated
                    + ", memoryImported=" + memoryImported
                    + ", win32HandleClosed=" + win32HandleClosed
                    + ", textureCreated=" + textureCreated
                    + ", textureStorageCreated=" + textureStorageCreated
                    + ", glError=0x" + Integer.toHexString(glError)
                    + ", reason=" + reason
                    + "}";
        }
    }

    record OpenGlExternalSemaphoreInteropProbe(
            boolean attempted,
            boolean successful,
            int handleType,
            boolean semaphoreCreated,
            boolean semaphoreImported,
            boolean win32HandleClosed,
            int glError,
            String reason
    ) {
        public OpenGlExternalSemaphoreInteropProbe {
            reason = reason == null ? "" : reason;
        }

        public static OpenGlExternalSemaphoreInteropProbe skipped(String reason) {
            return new OpenGlExternalSemaphoreInteropProbe(
                    false,
                    false,
                    0,
                    false,
                    false,
                    false,
                    0,
                    reason
            );
        }

        public static OpenGlExternalSemaphoreInteropProbe failed(
                String reason,
                int handleType,
                boolean semaphoreCreated,
                boolean semaphoreImported,
                boolean win32HandleClosed,
                int glError
        ) {
            return new OpenGlExternalSemaphoreInteropProbe(
                    true,
                    false,
                    handleType,
                    semaphoreCreated,
                    semaphoreImported,
                    win32HandleClosed,
                    glError,
                    reason
            );
        }

        public static OpenGlExternalSemaphoreInteropProbe success(int handleType) {
            return new OpenGlExternalSemaphoreInteropProbe(
                    true,
                    true,
                    handleType,
                    true,
                    true,
                    true,
                    0,
                    "ready"
            );
        }

        public String asLogFragment() {
            return "openGlExternalSemaphoreInteropProbe{attempted=" + attempted
                    + ", successful=" + successful
                    + ", handleType=0x" + Integer.toHexString(handleType)
                    + ", semaphoreCreated=" + semaphoreCreated
                    + ", semaphoreImported=" + semaphoreImported
                    + ", win32HandleClosed=" + win32HandleClosed
                    + ", glError=0x" + Integer.toHexString(glError)
                    + ", reason=" + reason
                    + "}";
        }
    }
}
