package top.ceroxe.mcvulkanrt.bridge.runtime;

import top.ceroxe.mcvulkanrt.renderer.api.GpuFrameLease;

import java.util.Objects;

/**
 * Bridge-owned presentation lease with exact-once consumer completion accounting.
 *
 * <p>A Vulkan presentation adapter must import the exported handles, submit its copy, wait for or
 * export real consumer completion, call {@link #release(GpuFrameLease.ConsumerCompletion)}, and
 * finally close this wrapper. Closing an imported lease without release remains a renderer contract
 * error; this wrapper intentionally does not hide it.</p>
 */
public final class PresentedFrame implements AutoCloseable {
    private final GpuFrameLease lease;
    private final Runnable onClose;
    private boolean closed;

    PresentedFrame(GpuFrameLease lease, Runnable onClose) {
        this.lease = Objects.requireNonNull(lease, "lease");
        this.onClose = Objects.requireNonNull(onClose, "onClose");
    }

    public GpuFrameLease.FrameDescriptor descriptor() {
        return lease.descriptor();
    }

    public GpuFrameLease.ExportedNativeHandle memoryHandle() {
        return lease.memoryHandle();
    }

    public java.util.Optional<GpuFrameLease.AcquireSignal> acquireSignal() {
        return lease.acquireSignal();
    }

    public void release(GpuFrameLease.ConsumerCompletion completion) {
        requireOpen();
        lease.release(Objects.requireNonNull(completion, "completion"));
    }

    public boolean released() {
        return lease.released();
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        // Mark closed only after the delegate accepts closure. A contract failure (for example an
        // imported but unreleased image) remains retryable after the caller supplies completion.
        lease.close();
        closed = true;
        onClose.run();
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("presented frame is closed");
        }
    }
}
