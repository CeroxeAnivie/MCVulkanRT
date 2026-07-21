package top.ceroxe.mcvulkanrt.renderer.api;

/**
 * Explicit external-access lease for one renderer-owned Vulkan image.
 *
 * <p>The image and allocation remain renderer-owned. Native memory and
 * synchronization handles belong to this lease and become invalid after close.
 * {@link #markPresented()} acknowledges host consumption; close only releases
 * exported-handle ownership and never silently claims presentation.</p>
 */
public interface GpuFrameLease extends AutoCloseable {
    Descriptor descriptor();

    boolean markPresented();

    boolean presented();

    boolean closed();

    @Override
    void close();

    record Descriptor(
            long frameSequence,
            long sceneRevision,
            int width,
            int height,
            int vulkanFormat,
            long vulkanImage,
            long vulkanMemory,
            long allocationSize,
            int memoryTypeIndex,
            boolean dedicatedAllocation,
            NativeHandle memoryHandle,
            NativeHandle completionHandle
    ) {
        public Descriptor {
            if (frameSequence < 0L || sceneRevision < 0L) {
                throw new IllegalArgumentException("frame descriptor revisions must not be negative");
            }
            if (width <= 0 || height <= 0 || allocationSize <= 0L || memoryTypeIndex < 0) {
                throw new IllegalArgumentException("frame descriptor extent and allocation must be positive");
            }
            if (vulkanImage == 0L || vulkanMemory == 0L) {
                throw new IllegalArgumentException("frame descriptor requires Vulkan image and memory handles");
            }
            memoryHandle = java.util.Objects.requireNonNull(memoryHandle, "memoryHandle");
            completionHandle = java.util.Objects.requireNonNull(completionHandle, "completionHandle");
        }
    }

    record NativeHandle(long value, int vulkanHandleType, Ownership ownership) {
        public NativeHandle {
            if (value == 0L) {
                throw new IllegalArgumentException("native handle value must not be zero");
            }
            if (vulkanHandleType == 0) {
                throw new IllegalArgumentException("Vulkan external handle type must not be zero");
            }
            ownership = java.util.Objects.requireNonNull(ownership, "ownership");
        }
    }

    enum Ownership {
        /** The lease closes the exported handle. */
        LEASE,
        /** Import transfers ownership to the host API according to Vulkan rules. */
        IMPORTING_API
    }
}
