package top.ceroxe.mcvulkanrt.renderer.rt;

import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;

import java.util.Objects;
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
    private final AtomicReference<State> state = new AtomicReference<>(State.WAITING_FOR_CAPABILITY);
    private final RtResourceScope resourceScope = new RtResourceScope();
    private final NativeBackendFactory nativeBackendFactory;
    private final AtomicReference<NativeBackend> nativeBackend = new AtomicReference<>(NoopNativeBackend.INSTANCE);
    private final AtomicReference<String> backendSummary = new AtomicReference<>(NoopNativeBackend.INSTANCE.summary());
    private final AtomicReference<RtFrameSnapshot> latestFrameSnapshot = new AtomicReference<>();
    private final AtomicLong acceptedCapabilities = new AtomicLong();
    private final AtomicLong acceptedFrameUpdates = new AtomicLong();
    private final AtomicLong observedMeshSections = new AtomicLong();
    private final AtomicLong observedRemovedSections = new AtomicLong();
    private final AtomicLong lastMeshBatchBytes = new AtomicLong();
    private final AtomicLong totalMeshBatchBytes = new AtomicLong();

    public GuardedRtCore() {
        this((capability, scope) -> NoopNativeBackend.INSTANCE);
    }

    public static GuardedRtCore production() {
        return new GuardedRtCore(VulkanRtDeviceContext::open);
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
            return;
        }
        if (!state.compareAndSet(State.WAITING_FOR_CAPABILITY, State.INITIALIZING_BACKEND)) {
            return;
        }

        try {
            NativeBackend openedBackend = nativeBackendFactory.open(capability, resourceScope);
            nativeBackend.set(Objects.requireNonNull(openedBackend, "openedBackend"));
            backendSummary.set(openedBackend.summary());
            if (!state.compareAndSet(State.INITIALIZING_BACKEND, State.READY_FOR_SCENE_UPDATES)) {
                closeResourceScopeAfterBackendFailure(new IllegalStateException("RTCore state changed during backend initialization"));
            }
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendFailure=" + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            state.compareAndSet(State.INITIALIZING_BACKEND, State.DISABLED_BACKEND_FAILURE);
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
            backendSummary.set(backend.summary());
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            backendSummary.set("nativeBackendFailure=" + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            if (state.compareAndSet(State.READY_FOR_SCENE_UPDATES, State.DISABLED_BACKEND_FAILURE)) {
                closeResourceScopeAfterBackendFailure(ex);
            }
            return;
        }

        if (!update.hasChanges()) {
            return;
        }
        acceptedFrameUpdates.incrementAndGet();
        observedMeshSections.addAndGet(update.meshResult().builtInBatch());
        observedRemovedSections.addAndGet(update.batch().removedSectionCount());
        lastMeshBatchBytes.set(update.meshResult().estimatedBytesInBatch());
        totalMeshBatchBytes.addAndGet(update.meshResult().estimatedBytesInBatch());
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
    public Summary summary() {
        return new Summary(
                state(),
                acceptedCapabilities.get(),
                acceptedFrameUpdates.get(),
                observedMeshSections.get(),
                observedRemovedSections.get(),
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

    interface NativeBackend {
        void acceptFrameUpdate(RendererFrameUpdate update);

        default RtFrameSnapshot latestFrameSnapshot() {
            return null;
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
