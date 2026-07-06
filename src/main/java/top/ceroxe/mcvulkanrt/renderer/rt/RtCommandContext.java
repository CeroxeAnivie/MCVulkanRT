package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSubmitInfo;

import java.nio.LongBuffer;
import java.util.Objects;

/**
 * RT backend 专用 command pool。
 *
 * <p>当前只开放同步的一次性提交，是为了先把 BLAS/TLAS bootstrap 所需的命令录制、
 * 提交和释放纪律固定住。后续帧级 upload/build 可以在这个边界内扩展为 per-frame
 * command buffer，而不把 queue submit 细节散落到每个资源 wrapper。</p>
 */
final class RtCommandContext implements AutoCloseable {
    private final VkDevice device;
    private final VkQueue queue;
    private final long commandPool;
    private long submissions;
    private long lastSubmissionNanos;
    private long maxSubmissionNanos;
    private long totalSubmissionNanos;
    private boolean closed;

    private RtCommandContext(VkDevice device, VkQueue queue, long commandPool) {
        this.device = Objects.requireNonNull(device, "device");
        this.queue = Objects.requireNonNull(queue, "queue");
        this.commandPool = commandPool;
    }

    static RtCommandContext create(VkDevice device, VkQueue queue, int queueFamilyIndex) {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(queue, "queue");
        if (queueFamilyIndex < 0) {
            throw new IllegalArgumentException("queueFamilyIndex must not be negative");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo createInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType$Default()
                    .flags(VK10.VK_COMMAND_POOL_CREATE_TRANSIENT_BIT | VK10.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(queueFamilyIndex);

            LongBuffer poolHandle = stack.longs(0L);
            checkVk(VK10.vkCreateCommandPool(device, createInfo, null, poolHandle), "vkCreateCommandPool");
            return new RtCommandContext(device, queue, poolHandle.get(0));
        }
    }

    synchronized void submitOneTime(CommandRecorder recorder) {
        Objects.requireNonNull(recorder, "recorder");
        if (closed) {
            throw new IllegalStateException("RT command context is already closed");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBuffer commandBuffer = allocatePrimaryCommandBuffer(stack);
            boolean submitted = false;
            try {
                VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                        .sType$Default()
                        .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
                checkVk(VK10.vkBeginCommandBuffer(commandBuffer, beginInfo), "vkBeginCommandBuffer");

                recorder.record(commandBuffer, stack);

                checkVk(VK10.vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer");

                PointerBuffer commandBuffers = stack.pointers(commandBuffer.address());
                VkSubmitInfo.Buffer submitInfo = VkSubmitInfo.calloc(1, stack)
                        .sType$Default()
                        .pCommandBuffers(commandBuffers);
                long submitStart = System.nanoTime();
                checkVk(VK10.vkQueueSubmit(queue, submitInfo, VK10.VK_NULL_HANDLE), "vkQueueSubmit");
                submitted = true;
                checkVk(VK10.vkQueueWaitIdle(queue), "vkQueueWaitIdle");
                recordSubmission(System.nanoTime() - submitStart);
            } finally {
                if (!submitted) {
                    VK10.vkQueueWaitIdle(queue);
                }
                VK10.vkFreeCommandBuffers(device, commandPool, stack.pointers(commandBuffer.address()));
            }
        }
    }

    String summary(String name) {
        return name
                + "{commandPool=0x" + Long.toHexString(commandPool)
                + ", submissions=" + submissions
                + ", lastSubmissionMillis=" + nanosToMillis(lastSubmissionNanos)
                + ", maxSubmissionMillis=" + nanosToMillis(maxSubmissionNanos)
                + ", totalSubmissionMillis=" + nanosToMillis(totalSubmissionNanos)
                + "}";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        VK10.vkQueueWaitIdle(queue);
        VK10.vkDestroyCommandPool(device, commandPool, null);
    }

    private VkCommandBuffer allocatePrimaryCommandBuffer(MemoryStack stack) {
        VkCommandBufferAllocateInfo allocateInfo = VkCommandBufferAllocateInfo.calloc(stack)
                .sType$Default()
                .commandPool(commandPool)
                .level(VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                .commandBufferCount(1);

        PointerBuffer commandBufferHandle = stack.mallocPointer(1);
        checkVk(VK10.vkAllocateCommandBuffers(device, allocateInfo, commandBufferHandle), "vkAllocateCommandBuffers");
        return new VkCommandBuffer(commandBufferHandle.get(0), device);
    }

    private void recordSubmission(long elapsedNanos) {
        submissions++;
        lastSubmissionNanos = elapsedNanos;
        totalSubmissionNanos += elapsedNanos;
        maxSubmissionNanos = Math.max(maxSubmissionNanos, elapsedNanos);
    }

    private static long nanosToMillis(long nanos) {
        return nanos / 1_000_000L;
    }

    private static void checkVk(int result, String stage) {
        if (result != VK10.VK_SUCCESS) {
            throw new IllegalStateException(stage + " failed: " + vkResultName(result));
        }
    }

    private static String vkResultName(int result) {
        return switch (result) {
            case VK10.VK_SUCCESS -> "VK_SUCCESS";
            case VK10.VK_ERROR_OUT_OF_HOST_MEMORY -> "VK_ERROR_OUT_OF_HOST_MEMORY";
            case VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY -> "VK_ERROR_OUT_OF_DEVICE_MEMORY";
            case VK10.VK_ERROR_DEVICE_LOST -> "VK_ERROR_DEVICE_LOST";
            default -> Integer.toString(result);
        };
    }

    @FunctionalInterface
    interface CommandRecorder {
        void record(VkCommandBuffer commandBuffer, MemoryStack stack);
    }
}
