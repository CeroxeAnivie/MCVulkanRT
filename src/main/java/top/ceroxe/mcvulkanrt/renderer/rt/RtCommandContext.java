package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFenceCreateInfo;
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
    private long syncSubmissions;
    private long asyncSubmissions;
    private long asyncCompletions;
    private long asyncPollsNotReady;
    private long lastSyncSubmissionNanos;
    private long maxSyncSubmissionNanos;
    private long totalSyncSubmissionNanos;
    private long lastAsyncSubmitNanos;
    private long maxAsyncSubmitNanos;
    private long totalAsyncSubmitNanos;
    private long lastAsyncLatencyNanos;
    private long maxAsyncLatencyNanos;
    private long totalAsyncLatencyNanos;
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
                recordSyncSubmission(System.nanoTime() - submitStart);
            } finally {
                if (!submitted) {
                    VK10.vkQueueWaitIdle(queue);
                }
                VK10.vkFreeCommandBuffers(device, commandPool, stack.pointers(commandBuffer.address()));
            }
        }
    }

    synchronized AsyncSubmission submitOneTimeAsync(CommandRecorder recorder) {
        return submitOneTimeAsync(recorder, null);
    }

    synchronized AsyncSubmission submitOneTimeAsync(
            CommandRecorder recorder,
            VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore signalSemaphore
    ) {
        Objects.requireNonNull(recorder, "recorder");
        if (closed) {
            throw new IllegalStateException("RT command context is already closed");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBuffer commandBuffer = allocatePrimaryCommandBuffer(stack);
            long fence = 0L;
            boolean submitted = false;
            try {
                VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                        .sType$Default()
                        .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
                checkVk(VK10.vkBeginCommandBuffer(commandBuffer, beginInfo), "vkBeginCommandBuffer.async");

                recorder.record(commandBuffer, stack);

                checkVk(VK10.vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer.async");

                VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack).sType$Default();
                LongBuffer fenceHandle = stack.longs(0L);
                checkVk(VK10.vkCreateFence(device, fenceInfo, null, fenceHandle), "vkCreateFence.async");
                fence = fenceHandle.get(0);

                VkSubmitInfo.Buffer submitInfo = VkSubmitInfo.calloc(1, stack)
                        .sType$Default()
                        .pCommandBuffers(stack.pointers(commandBuffer.address()));
                if (signalSemaphore != null) {
                    submitInfo.pSignalSemaphores(stack.longs(signalSemaphore.semaphore()));
                }
                long submitStart = System.nanoTime();
                checkVk(VK10.vkQueueSubmit(queue, submitInfo, fence), "vkQueueSubmit.async");
                submitted = true;
                recordAsyncSubmit(System.nanoTime() - submitStart);
                return new AsyncSubmission(commandBuffer, fence, submitStart);
            } finally {
                if (!submitted) {
                    if (fence != 0L) {
                        VK10.vkDestroyFence(device, fence, null);
                    }
                    VK10.vkFreeCommandBuffers(device, commandPool, stack.pointers(commandBuffer.address()));
                }
            }
        }
    }

    String summary(String name) {
        return name
                + "{commandPool=0x" + Long.toHexString(commandPool)
                + ", submissions=" + syncSubmissions
                + ", syncSubmissions=" + syncSubmissions
                + ", asyncSubmissions=" + asyncSubmissions
                + ", asyncCompletions=" + asyncCompletions
                + ", asyncPollsNotReady=" + asyncPollsNotReady
                + ", lastSubmissionMillis=" + nanosToMillis(lastSyncSubmissionNanos)
                + ", maxSubmissionMillis=" + nanosToMillis(maxSyncSubmissionNanos)
                + ", totalSubmissionMillis=" + nanosToMillis(totalSyncSubmissionNanos)
                + ", lastSyncSubmissionMillis=" + nanosToMillis(lastSyncSubmissionNanos)
                + ", maxSyncSubmissionMillis=" + nanosToMillis(maxSyncSubmissionNanos)
                + ", totalSyncSubmissionMillis=" + nanosToMillis(totalSyncSubmissionNanos)
                + ", lastAsyncSubmitMillis=" + nanosToMillis(lastAsyncSubmitNanos)
                + ", maxAsyncSubmitMillis=" + nanosToMillis(maxAsyncSubmitNanos)
                + ", totalAsyncSubmitMillis=" + nanosToMillis(totalAsyncSubmitNanos)
                + ", lastAsyncLatencyMillis=" + nanosToMillis(lastAsyncLatencyNanos)
                + ", maxAsyncLatencyMillis=" + nanosToMillis(maxAsyncLatencyNanos)
                + ", totalAsyncLatencyMillis=" + nanosToMillis(totalAsyncLatencyNanos)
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

    private void recordSyncSubmission(long elapsedNanos) {
        syncSubmissions++;
        lastSyncSubmissionNanos = elapsedNanos;
        totalSyncSubmissionNanos += elapsedNanos;
        maxSyncSubmissionNanos = Math.max(maxSyncSubmissionNanos, elapsedNanos);
    }

    private void recordAsyncSubmit(long elapsedNanos) {
        asyncSubmissions++;
        lastAsyncSubmitNanos = elapsedNanos;
        totalAsyncSubmitNanos += elapsedNanos;
        maxAsyncSubmitNanos = Math.max(maxAsyncSubmitNanos, elapsedNanos);
    }

    private void recordAsyncCompletionLatency(long elapsedNanos) {
        lastAsyncLatencyNanos = elapsedNanos;
        totalAsyncLatencyNanos += elapsedNanos;
        maxAsyncLatencyNanos = Math.max(maxAsyncLatencyNanos, elapsedNanos);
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
            case VK10.VK_NOT_READY -> "VK_NOT_READY";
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

    final class AsyncSubmission implements AutoCloseable {
        private final VkCommandBuffer commandBuffer;
        private final long fence;
        private final long submitStartNanos;
        private boolean released;

        private AsyncSubmission(VkCommandBuffer commandBuffer, long fence, long submitStartNanos) {
            this.commandBuffer = Objects.requireNonNull(commandBuffer, "commandBuffer");
            if (fence == 0L) {
                throw new IllegalArgumentException("fence must not be null");
            }
            this.fence = fence;
            this.submitStartNanos = submitStartNanos;
        }

        synchronized boolean pollComplete() {
            if (released) {
                return true;
            }
            int status = VK10.vkGetFenceStatus(device, fence);
            if (status == VK10.VK_NOT_READY) {
                asyncPollsNotReady++;
                return false;
            }
            checkVk(status, "vkGetFenceStatus.async");
            releaseCompleted(System.nanoTime());
            return true;
        }

        @Override
        public synchronized void close() {
            if (released) {
                return;
            }
            checkVk(VK10.vkWaitForFences(device, fence, true, -1L), "vkWaitForFences.asyncClose");
            releaseCompleted(System.nanoTime());
        }

        private void releaseCompleted(long completionNanos) {
            if (released) {
                return;
            }
            released = true;
            recordAsyncCompletionLatency(completionNanos - submitStartNanos);
            asyncCompletions++;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VK10.vkFreeCommandBuffers(device, commandPool, stack.pointers(commandBuffer.address()));
            } finally {
                VK10.vkDestroyFence(device, fence, null);
            }
        }
    }
}
