package top.ceroxe.mcvulkanrt.renderer.rt.runtime;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCommitPlan;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.rt.device.RtResourceScope;
import top.ceroxe.mcvulkanrt.renderer.rt.device.VulkanRtDeviceContext;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;
import com.mojang.blaze3d.pipeline.RenderTarget;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * RTCore 的第一层安全门。
 *
 * <p>它是真正 backend 的调用边界。只有 capability gate 确认硬件 RT extension 和
 * feature bit 都满足后，生产路径才会打开 native Vulkan backend，并开始接收帧末
 * mesh/removal update。这样可以把 unsupported hardware 和 backend failure 明确隔离。</p>
 */
public final class GuardedRtCore implements RtCore {
    private static final long BACKEND_SUMMARY_SAFETY_REFRESH_INTERVAL = 4_096L;

    private final AtomicReference<State> state = new AtomicReference<>(State.WAITING_FOR_CAPABILITY);
    private final RtResourceScope resourceScope = new RtResourceScope();
    private final NativeBackendFactory nativeBackendFactory;
    private final AtomicReference<NativeBackend> nativeBackend = new AtomicReference<>(NoopNativeBackend.INSTANCE);
    private final AtomicReference<String> backendSummary = new AtomicReference<>(NoopNativeBackend.INSTANCE.summary());
    private final AtomicLong lastBackendSummaryRefreshPump = new AtomicLong(-1L);
    private final AtomicReference<RtFrameSnapshot> latestFrameSnapshot = new AtomicReference<>();
    private final AtomicReference<RuntimeActivity> runtimeActivity =
            new AtomicReference<>(RuntimeActivity.unavailable());
    private final AtomicReference<RtSceneReadiness> sceneReadiness =
            new AtomicReference<>(RtSceneReadiness.unavailable());
    private final AtomicReference<RendererViewState> latestViewState =
            new AtomicReference<>(RendererViewState.allResident());
    private final AtomicLong acceptedCapabilities = new AtomicLong();
    private final AtomicLong acceptedFrameUpdates = new AtomicLong();
    private final AtomicLong observedMeshSections = new AtomicLong();
    private final AtomicLong observedRemovedSections = new AtomicLong();
    private final AtomicLong observedDynamicFrames = new AtomicLong();
    private final AtomicLong observedDynamicElements = new AtomicLong();
    private final AtomicLong lastMeshBatchBytes = new AtomicLong();
    private final AtomicLong totalMeshBatchBytes = new AtomicLong();
    private final AtomicLong backendPumps = new AtomicLong();

    public GuardedRtCore() {
        this((capability, scope) -> NoopNativeBackend.INSTANCE);
    }

    public static GuardedRtCore production() {
        return new GuardedRtCore(VulkanRtDeviceContext::open);
    }

    /**
     * Opens the isolated Vulkan device used only by MC-free hardware gates.
     * Production must borrow Minecraft's device so its RT output can enter the
     * same Vulkan presentation graph; native stress tests have no Minecraft
     * device to borrow and therefore own their complete test device lifetime.
     */
    static GuardedRtCore isolatedHardwareTest() {
        return new GuardedRtCore(VulkanRtDeviceContext::openIndependentUnsafe);
    }

    GuardedRtCore(NativeBackendFactory nativeBackendFactory) {
        this.nativeBackendFactory = Objects.requireNonNull(nativeBackendFactory, "nativeBackendFactory");
    }

    @Override
    public void acceptCapability(VulkanRtCapabilityProbe.Result capability) {
        Objects.requireNonNull(capability, "capability");
        acceptedCapabilities.incrementAndGet();
        if (state.get() != State.WAITING_FOR_CAPABILITY) {
            return;
        }
        if (!capability.hardwareRayTracingReady()) {
            state.compareAndSet(State.WAITING_FOR_CAPABILITY, State.DISABLED_UNSUPPORTED);
            backendSummary.set("nativeBackend=unsupported");
            sceneReadiness.set(RtSceneReadiness.unavailable());
            return;
        }
        if (!state.compareAndSet(State.WAITING_FOR_CAPABILITY, State.INITIALIZING_BACKEND)) {
            return;
        }

        try {
            NativeBackend openedBackend = nativeBackendFactory.open(capability, resourceScope);
            openedBackend.acceptViewState(latestViewState.get());
            nativeBackend.set(Objects.requireNonNull(openedBackend, "openedBackend"));
            backendSummary.set(openedBackend.summary());
            sceneReadiness.set(openedBackend.sceneReadiness());
            if (!state.compareAndSet(State.INITIALIZING_BACKEND, State.READY_FOR_SCENE_UPDATES)) {
                closeResourceScopeAfterBackendFailure(new IllegalStateException("RTCore state changed during backend initialization"));
            }
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendFailure=" + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            sceneReadiness.set(RtSceneReadiness.unavailable());
            MCVulkanRT.LOGGER.error(
                    "native Vulkan RT backend failed during initialization after acceptedCapabilities={}",
                    acceptedCapabilities.get(),
                    ex
            );
            state.compareAndSet(State.INITIALIZING_BACKEND, State.DISABLED_BACKEND_FAILURE);
        }
    }

    @Override
    public void acceptViewState(RendererViewState viewState) {
        RendererViewState immutableView = Objects.requireNonNull(viewState, "viewState");
        latestViewState.set(immutableView);
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return;
        }
        try {
            nativeBackend.get().acceptViewState(immutableView);
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendViewFailure="
                    + ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""));
            throw ex;
        }
    }

    @Override
    public void acceptFrameUpdate(RendererFrameUpdate update) {
        Objects.requireNonNull(update, "update");
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return;
        }

        try {
            NativeBackend backend = nativeBackend.get();
            backend.acceptFrameUpdate(update);
            latestFrameSnapshot.set(backend.latestFrameSnapshot());
            runtimeActivity.set(backend.runtimeActivity());
            sceneReadiness.set(backend.sceneReadiness());
            long pumps = backendPumps.incrementAndGet();
            if (shouldRefreshBackendSummary(pumps)) {
                refreshBackendSummary(backend, pumps);
            }
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendFailure=" + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            sceneReadiness.set(RtSceneReadiness.unavailable());
            if (state.compareAndSet(State.READY_FOR_SCENE_UPDATES, State.DISABLED_BACKEND_FAILURE)) {
                MCVulkanRT.LOGGER.error(
                        "native Vulkan RT backend failed while accepting frame update: acceptedFrameUpdates={}, observedMeshSections={}, observedRemovedSections={}, observedDynamicFrames={}, observedDynamicElements={}, updateHasChanges={}, updateHasTerrainChanges={}, updateHasDynamicContent={}, commitPlan={}, dynamicScene={}, frameState={}, backlog={}",
                        acceptedFrameUpdates.get(),
                        observedMeshSections.get(),
                        observedRemovedSections.get(),
                        observedDynamicFrames.get(),
                        observedDynamicElements.get(),
                        update.hasChanges(),
                        update.commitPlan().hasTerrainWork(),
                        update.hasDynamicContent(),
                        update.commitPlan().asLogFragment(),
                        update.dynamicScene().asLogFragment(),
                        update.frameState().asLogFragment(),
                        update.backlogSnapshot().asLogFragment(),
                        ex
                );
                closeResourceScopeAfterBackendFailure(ex);
            }
            return;
        }

        if (!update.hasChanges()) {
            return;
        }
        acceptedFrameUpdates.incrementAndGet();
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        if (commitPlan.hasTerrainWork()) {
            observedMeshSections.addAndGet(commitPlan.sectionMeshCount());
            observedRemovedSections.addAndGet(commitPlan.removedSectionCount());
            lastMeshBatchBytes.set(commitPlan.sectionMeshBytes());
            totalMeshBatchBytes.addAndGet(commitPlan.sectionMeshBytes());
        }
        if (update.hasDynamicSceneUpdate()) {
            observedDynamicFrames.incrementAndGet();
            observedDynamicElements.addAndGet(update.dynamicScene().totalElements());
        }
    }

    private static boolean shouldRefreshBackendSummary(long backendPumps) {
        return backendPumps <= 4L || backendPumps % BACKEND_SUMMARY_SAFETY_REFRESH_INTERVAL == 0L;
    }

    private void refreshBackendSummary(NativeBackend backend, long backendPumps) {
        if (lastBackendSummaryRefreshPump.get() == backendPumps) {
            return;
        }
        String refreshed = Objects.requireNonNull(backend.summary(), "backend summary");
        backendSummary.set(refreshed);
        lastBackendSummaryRefreshPump.set(backendPumps);
    }

    @Override
    public State state() {
        return state.get();
    }

    @Override
    public RtFrameSnapshot latestFrameSnapshot() {
        return latestFrameSnapshot.get();
    }

    @Override
    public long latestSharedFrameSequence() {
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return -1L;
        }
        try {
            return nativeBackend.get().latestSharedFrameSequence();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendSharedFrameSequenceFailure="
                    + ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""));
            return -1L;
        }
    }

    @Override
    public Set<SectionKey> latestSharedFrameSectionKeys() {
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return Set.of();
        }
        try {
            return nativeBackend.get().latestSharedFrameSectionKeys();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendSharedFrameSectionKeysFailure="
                    + ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""));
            return Set.of();
        }
    }

    @Override
    public SharedFrameState latestSharedFrameState() {
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return SharedFrameState.unavailable();
        }
        try {
            return nativeBackend.get().latestSharedFrameState();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendSharedFrameStateFailure="
                    + ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""));
            return SharedFrameState.unavailable();
        }
    }

    @Override
    public SharedFrameImage exportLatestSharedFrameImage() {
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return null;
        }
        try {
            return nativeBackend.get().exportLatestSharedFrameImage();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendSharedFrameExportFailure="
                    + ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""));
            return null;
        }
    }

    @Override
    public SharedFrameImage exportSharedFrameImage(long requiredFrameStateSequence) {
        if (requiredFrameStateSequence < 0L) {
            throw new IllegalArgumentException("requiredFrameStateSequence must not be negative");
        }
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return null;
        }
        try {
            return nativeBackend.get().exportSharedFrameImage(requiredFrameStateSequence);
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendSharedFrameExportFailure="
                    + ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""));
            return null;
        }
    }

    @Override
    public boolean acknowledgeSharedFramePresented(long frameStateSequence, long vulkanImage) {
        if (frameStateSequence < 0L) {
            throw new IllegalArgumentException("frameStateSequence must not be negative");
        }
        if (vulkanImage == 0L) {
            throw new IllegalArgumentException("vulkanImage must not be null");
        }
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return false;
        }
        try {
            return nativeBackend.get().acknowledgeSharedFramePresented(frameStateSequence, vulkanImage);
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendSharedFramePresentationAckFailure="
                    + ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""));
            return false;
        }
    }

    @Override
    public boolean deferMinecraftVulkanPresentation(long frameStateSequence) {
        if (state.get() != State.READY_FOR_SCENE_UPDATES || frameStateSequence < 0L) {
            return false;
        }
        try {
            return nativeBackend.get().deferMinecraftVulkanPresentation(frameStateSequence);
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendDeferredPresentationFailure="
                    + ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""));
            return false;
        }
    }

    @Override
    public void discardDeferredMinecraftVulkanPresentation() {
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return;
        }
        try {
            nativeBackend.get().discardDeferredMinecraftVulkanPresentation();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendDeferredPresentationDiscardFailure="
                    + ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""));
        }
    }

    @Override
    public boolean presentToMinecraftVulkanTarget(RenderTarget mainTarget, long frameStateSequence) {
        if (state.get() != State.READY_FOR_SCENE_UPDATES || frameStateSequence < 0L) {
            return false;
        }
        try {
            return nativeBackend.get().presentToMinecraftVulkanTarget(mainTarget, frameStateSequence);
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendSameDevicePresentationFailure="
                    + ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""));
            return false;
        }
    }

    @Override
    public RuntimeActivity runtimeActivity() {
        return runtimeActivity.get();
    }

    @Override
    public NativeFrameTiming nativeFrameTiming() {
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return NativeFrameTiming.unavailable();
        }
        try {
            return nativeBackend.get().nativeFrameTiming();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ignored) {
            return NativeFrameTiming.unavailable();
        }
    }

    @Override
    public NativeDispatchDecision nativeDispatchDecision() {
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return NativeDispatchDecision.unavailable();
        }
        try {
            return nativeBackend.get().nativeDispatchDecision();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ignored) {
            return NativeDispatchDecision.unavailable();
        }
    }

    @Override
    public DynamicGenerationState dynamicGenerationState() {
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return DynamicGenerationState.unavailable();
        }
        try {
            return nativeBackend.get().dynamicGenerationState();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ignored) {
            return DynamicGenerationState.unavailable();
        }
    }

    @Override
    public NativeTerrainOwnership nativeTerrainOwnership() {
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return NativeTerrainOwnership.unavailable();
        }
        try {
            return nativeBackend.get().nativeTerrainOwnership();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ignored) {
            return NativeTerrainOwnership.unavailable();
        }
    }

    @Override
    public RtSceneReadiness sceneReadiness() {
        return sceneReadiness.get();
    }

    @Override
    public OpenGlExternalMemoryInteropProbe probeOpenGlExternalMemoryInterop() {
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return OpenGlExternalMemoryInteropProbe.skipped("rtCoreNotReady:" + state.get());
        }
        try {
            return nativeBackend.get().probeOpenGlExternalMemoryInterop();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            return OpenGlExternalMemoryInteropProbe.failed(
                    ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""),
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
                    0
            );
        }
    }

    @Override
    public OpenGlExternalSemaphoreInteropProbe probeOpenGlExternalSemaphoreInterop() {
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return OpenGlExternalSemaphoreInteropProbe.skipped("rtCoreNotReady:" + state.get());
        }
        try {
            return nativeBackend.get().probeOpenGlExternalSemaphoreInterop();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            return OpenGlExternalSemaphoreInteropProbe.failed(
                    ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""),
                    0,
                    false,
                    false,
                    false,
                    0
            );
        }
    }

    @Override
    public void refreshDiagnosticSummary() {
        if (state.get() != State.READY_FOR_SCENE_UPDATES) {
            return;
        }
        try {
            refreshBackendSummary(nativeBackend.get(), backendPumps.get());
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendSummaryFailure="
                    + ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""));
        }
    }

    @Override
    public Summary summary() {
        return new Summary(
                state(),
                acceptedCapabilities.get(),
                acceptedFrameUpdates.get(),
                observedMeshSections.get(),
                observedRemovedSections.get(),
                observedDynamicFrames.get(),
                observedDynamicElements.get(),
                lastMeshBatchBytes.get(),
                totalMeshBatchBytes.get(),
                backendSummary.get()
        );
    }

    @Override
    public void close() {
        try {
            resourceScope.close();
        } finally {
            state.set(State.CLOSED);
        }
    }

    private void closeResourceScopeAfterBackendFailure(Throwable failure) {
        try {
            resourceScope.close();
        } catch (RuntimeException closeFailure) {
            failure.addSuppressed(closeFailure);
            backendSummary.set(backendSummary.get()
                    + ", nativeBackendCloseFailure=" + closeFailure.getClass().getSimpleName()
                    + ": " + closeFailure.getMessage());
        }
    }

    @FunctionalInterface
    interface NativeBackendFactory {
        NativeBackend open(VulkanRtCapabilityProbe.Result capability, RtResourceScope scope);
    }

    public interface NativeBackend {
        default void acceptViewState(RendererViewState viewState) {
            Objects.requireNonNull(viewState, "viewState");
        }

        void acceptFrameUpdate(RendererFrameUpdate update);

        default RtFrameSnapshot latestFrameSnapshot() {
            return null;
        }

        default long latestSharedFrameSequence() {
            return -1L;
        }

        default Set<SectionKey> latestSharedFrameSectionKeys() {
            return Set.of();
        }

        default SharedFrameState latestSharedFrameState() {
            long sequence = latestSharedFrameSequence();
            return sequence < 0L ? SharedFrameState.unavailable() : new SharedFrameState(
                    sequence,
                    latestSharedFrameSectionKeys()
            );
        }

        default SharedFrameImage exportLatestSharedFrameImage() {
            return null;
        }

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

        default boolean acknowledgeSharedFramePresented(long frameStateSequence, long vulkanImage) {
            if (frameStateSequence < 0L) {
                throw new IllegalArgumentException("frameStateSequence must not be negative");
            }
            if (vulkanImage == 0L) {
                throw new IllegalArgumentException("vulkanImage must not be null");
            }
            return false;
        }

        default boolean deferMinecraftVulkanPresentation(long frameStateSequence) {
            return false;
        }

        default void discardDeferredMinecraftVulkanPresentation() {
        }

        default boolean presentToMinecraftVulkanTarget(RenderTarget mainTarget, long frameStateSequence) {
            return false;
        }

        default RuntimeActivity runtimeActivity() {
            return RuntimeActivity.unavailable();
        }

        default NativeFrameTiming nativeFrameTiming() {
            return NativeFrameTiming.unavailable();
        }

        default NativeDispatchDecision nativeDispatchDecision() {
            return NativeDispatchDecision.unavailable();
        }

        default DynamicGenerationState dynamicGenerationState() {
            return DynamicGenerationState.unavailable();
        }

        default NativeTerrainOwnership nativeTerrainOwnership() {
            return NativeTerrainOwnership.unavailable();
        }

        default RtSceneReadiness sceneReadiness() {
            return RtSceneReadiness.unavailable();
        }

        default OpenGlExternalMemoryInteropProbe probeOpenGlExternalMemoryInterop() {
            return OpenGlExternalMemoryInteropProbe.skipped("nativeBackendDoesNotSupportOpenGlInteropProbe");
        }

        default OpenGlExternalSemaphoreInteropProbe probeOpenGlExternalSemaphoreInterop() {
            return OpenGlExternalSemaphoreInteropProbe.skipped("nativeBackendDoesNotSupportOpenGlInteropProbe");
        }

        String summary();
    }

    private enum NoopNativeBackend implements NativeBackend {
        INSTANCE;

        @Override
        public void acceptFrameUpdate(RendererFrameUpdate update) {
            Objects.requireNonNull(update, "update");
        }

        @Override
        public String summary() {
            return "nativeBackend=none";
        }
    }
}
