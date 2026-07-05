package top.ceroxe.mcvulkanrt.renderer.rt;

import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * RTCore 的第一层安全门。
 *
 * <p>它是真正 backend 的调用边界，但当前仍不创建 Vulkan device。只有 capability
 * gate 确认硬件 RT extension 和 feature bit 都满足后，它才开始接收帧末 mesh/removal
 * update。这样可以先把调用合同和生命周期固定住，再接入 native handle。</p>
 */
public final class GuardedRtCore implements RtCore {
    private final AtomicReference<RtCoreState> state = new AtomicReference<>(RtCoreState.WAITING_FOR_CAPABILITY);
    private final AtomicLong acceptedCapabilities = new AtomicLong();
    private final AtomicLong acceptedFrameUpdates = new AtomicLong();
    private final AtomicLong observedMeshSections = new AtomicLong();
    private final AtomicLong observedRemovedSections = new AtomicLong();
    private final AtomicLong lastMeshBatchBytes = new AtomicLong();
    private final AtomicLong totalMeshBatchBytes = new AtomicLong();

    @Override
    public void acceptCapability(VulkanRtCapabilityProbe.Result capability) {
        Objects.requireNonNull(capability, "capability");
        acceptedCapabilities.incrementAndGet();
        if (state.get() == RtCoreState.CLOSED) {
            return;
        }
        state.set(capability.hardwareRayTracingReady()
                ? RtCoreState.READY_FOR_SCENE_UPDATES
                : RtCoreState.DISABLED_UNSUPPORTED);
    }

    @Override
    public void acceptFrameUpdate(RendererFrameUpdate update) {
        Objects.requireNonNull(update, "update");
        if (!update.hasChanges() || state.get() != RtCoreState.READY_FOR_SCENE_UPDATES) {
            return;
        }

        acceptedFrameUpdates.incrementAndGet();
        observedMeshSections.addAndGet(update.meshResult().builtInBatch());
        observedRemovedSections.addAndGet(update.batch().removedSectionCount());
        lastMeshBatchBytes.set(update.meshResult().estimatedBytesInBatch());
        totalMeshBatchBytes.addAndGet(update.meshResult().estimatedBytesInBatch());
    }

    @Override
    public RtCoreState state() {
        return state.get();
    }

    @Override
    public RtCoreSummary summary() {
        return new RtCoreSummary(
                state(),
                acceptedCapabilities.get(),
                acceptedFrameUpdates.get(),
                observedMeshSections.get(),
                observedRemovedSections.get(),
                lastMeshBatchBytes.get(),
                totalMeshBatchBytes.get()
        );
    }

    @Override
    public void close() {
        state.set(RtCoreState.CLOSED);
    }
}
