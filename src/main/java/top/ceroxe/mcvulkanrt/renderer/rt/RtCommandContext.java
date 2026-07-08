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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * RT backend 专用 command / fence pool。
 *
 * <p>RT frame dispatch、material upload 和 BLAS/TLAS build 都会频繁提交短命令。
 * UE5 VulkanRHI 的核心纪律不是每次提交都分配/销毁 command buffer 和 fence，
 * 而是让已完成的 GPU work 回到可 reset 的池里复用。这里把这条纪律收敛到一个边界：
 * 调用方只表达“录制一次提交”，资源生命周期由本类统一管理。</p>
 */
final class RtCommandContext implements AutoCloseable {
    private final VkDevice device;
    private final VkQueue queue;
    private final long commandPool;
    private final Deque<PooledCommandBuffer> freeCommandBuffers = new ArrayDeque<>();
    private final Deque<PooledFence> freeFences = new ArrayDeque<>();
    private final List<PooledCommandBuffer> commandBuffers = new ArrayList<>();
    private final List<PooledFence> fences = new ArrayList<>();
    private long syncSubmissions;
    private long asyncSubmissions;
    private long asyncCompletions;
    private long asyncPollsNotReady;
    private long commandBufferAllocations;
    private long commandBufferReuses;
    private long commandBufferReturns;
    private long commandBufferResets;
    private long fenceAllocations;
    private long fenceReuses;
    private long fenceReturns;
    private long fenceResets;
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
                    .flags(VK10.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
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
            PooledCommandBuffer pooledCommandBuffer = acquireCommandBuffer(stack);
            VkCommandBuffer commandBuffer = pooledCommandBuffer.commandBuffer();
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
                releaseCommandBuffer(pooledCommandBuffer);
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
            PooledCommandBuffer pooledCommandBuffer = acquireCommandBuffer(stack);
            VkCommandBuffer commandBuffer = pooledCommandBuffer.commandBuffer();
            PooledFence pooledFence = null;
            boolean submitted = false;
            try {
                VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                        .sType$Default()
                        .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
                checkVk(VK10.vkBeginCommandBuffer(commandBuffer, beginInfo), "vkBeginCommandBuffer.async");

                recorder.record(commandBuffer, stack);

                checkVk(VK10.vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer.async");

                pooledFence = acquireFence(stack);

                VkSubmitInfo.Buffer submitInfo = VkSubmitInfo.calloc(1, stack)
                        .sType$Default()
                        .pCommandBuffers(stack.pointers(commandBuffer.address()));
                if (signalSemaphore != null) {
                    submitInfo.pSignalSemaphores(stack.longs(signalSemaphore.semaphore()));
                }
                long submitStart = System.nanoTime();
                checkVk(VK10.vkQueueSubmit(queue, submitInfo, pooledFence.fence()), "vkQueueSubmit.async");
                submitted = true;
                recordAsyncSubmit(System.nanoTime() - submitStart);
                return new AsyncSubmission(pooledCommandBuffer, pooledFence, submitStart);
            } finally {
                if (!submitted) {
                    if (pooledFence != null) {
                        releaseFence(pooledFence);
                    }
                    releaseCommandBuffer(pooledCommandBuffer);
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
                + ", commandBufferPoolSize=" + commandBuffers.size()
                + ", freeCommandBuffers=" + freeCommandBuffers.size()
                + ", commandBufferAllocations=" + commandBufferAllocations
                + ", commandBufferReuses=" + commandBufferReuses
                + ", commandBufferReturns=" + commandBufferReturns
                + ", commandBufferResets=" + commandBufferResets
                + ", fencePoolSize=" + fences.size()
                + ", freeFences=" + freeFences.size()
                + ", fenceAllocations=" + fenceAllocations
                + ", fenceReuses=" + fenceReuses
                + ", fenceReturns=" + fenceReturns
                + ", fenceResets=" + fenceResets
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
        for (PooledFence fence : fences) {
            fence.destroy(device);
        }
        freeFences.clear();
        fences.clear();
        freeCommandBuffers.clear();
        commandBuffers.clear();
        VK10.vkDestroyCommandPool(device, commandPool, null);
    }

    private PooledCommandBuffer acquireCommandBuffer(MemoryStack stack) {
        PooledCommandBuffer commandBuffer = freeCommandBuffers.pollFirst();
        if (commandBuffer != null) {
            commandBuffer.acquire();
            commandBufferReuses++;
            return commandBuffer;
        }

        VkCommandBufferAllocateInfo allocateInfo = VkCommandBufferAllocateInfo.calloc(stack)
                .sType$Default()
                .commandPool(commandPool)
                .level(VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                .commandBufferCount(1);

        PointerBuffer commandBufferHandle = stack.mallocPointer(1);
        checkVk(VK10.vkAllocateCommandBuffers(device, allocateInfo, commandBufferHandle), "vkAllocateCommandBuffers");
        PooledCommandBuffer allocated = new PooledCommandBuffer(new VkCommandBuffer(commandBufferHandle.get(0), device));
        allocated.acquire();
        commandBuffers.add(allocated);
        commandBufferAllocations++;
        return allocated;
    }

    private PooledFence acquireFence(MemoryStack stack) {
        PooledFence fence = freeFences.pollFirst();
        if (fence != null) {
            fence.acquire();
            fenceReuses++;
            return fence;
        }

        VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack).sType$Default();
        LongBuffer fenceHandle = stack.longs(0L);
        checkVk(VK10.vkCreateFence(device, fenceInfo, null, fenceHandle), "vkCreateFence.async");
        PooledFence allocated = new PooledFence(fenceHandle.get(0));
        allocated.acquire();
        fences.add(allocated);
        fenceAllocations++;
        return allocated;
    }

    private void releaseCommandBuffer(PooledCommandBuffer commandBuffer) {
        Objects.requireNonNull(commandBuffer, "commandBuffer");
        if (closed || commandBuffer.released()) {
            return;
        }
        checkVk(VK10.vkResetCommandBuffer(commandBuffer.commandBuffer(), 0), "vkResetCommandBuffer.reuse");
        commandBuffer.release();
        freeCommandBuffers.addLast(commandBuffer);
        commandBufferReturns++;
        commandBufferResets++;
    }

    private void releaseFence(PooledFence fence) {
        Objects.requireNonNull(fence, "fence");
        if (closed || fence.released()) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            checkVk(VK10.vkResetFences(device, stack.longs(fence.fence())), "vkResetFences.reuse");
        }
        fence.release();
        freeFences.addLast(fence);
        fenceReturns++;
        fenceResets++;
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

    private void releaseCompletedAsyncSubmission(
            PooledCommandBuffer commandBuffer,
            PooledFence fence,
            long completionNanos,
            long submitStartNanos
    ) {
        if (closed) {
            return;
        }
        recordAsyncCompletionLatency(completionNanos - submitStartNanos);
        asyncCompletions++;
        releaseCommandBuffer(commandBuffer);
        releaseFence(fence);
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

    private static final class PooledCommandBuffer {
        private final VkCommandBuffer commandBuffer;
        private boolean released = true;

        private PooledCommandBuffer(VkCommandBuffer commandBuffer) {
            this.commandBuffer = Objects.requireNonNull(commandBuffer, "commandBuffer");
        }

        private VkCommandBuffer commandBuffer() {
            return commandBuffer;
        }

        private void acquire() {
            if (!released) {
                throw new IllegalStateException("RT command buffer is already leased");
            }
            released = false;
        }

        private void release() {
            if (released) {
                throw new IllegalStateException("RT command buffer was already returned");
            }
            released = true;
        }

        private boolean released() {
            return released;
        }
    }

    private static final class PooledFence {
        private long fence;
        private boolean released = true;

        private PooledFence(long fence) {
            if (fence == 0L) {
                throw new IllegalArgumentException("fence must not be null");
            }
            this.fence = fence;
        }

        private long fence() {
            return fence;
        }

        private void acquire() {
            if (!released) {
                throw new IllegalStateException("RT fence is already leased");
            }
            released = false;
        }

        private void release() {
            if (released) {
                throw new IllegalStateException("RT fence was already returned");
            }
            released = true;
        }

        private boolean released() {
            return released;
        }

        private void destroy(VkDevice device) {
            if (fence == 0L) {
                return;
            }
            VK10.vkDestroyFence(device, fence, null);
            fence = 0L;
            released = true;
        }
    }

    final class AsyncSubmission implements AutoCloseable {
        private final PooledCommandBuffer commandBuffer;
        private final PooledFence fence;
        private final long submitStartNanos;
        private boolean released;

        private AsyncSubmission(PooledCommandBuffer commandBuffer, PooledFence fence, long submitStartNanos) {
            this.commandBuffer = Objects.requireNonNull(commandBuffer, "commandBuffer");
            this.fence = Objects.requireNonNull(fence, "fence");
            this.submitStartNanos = submitStartNanos;
        }

        synchronized boolean pollComplete() {
            if (released) {
                return true;
            }
            synchronized (RtCommandContext.this) {
                if (closed) {
                    released = true;
                    return true;
                }
                int status = VK10.vkGetFenceStatus(device, fence.fence());
                if (status == VK10.VK_NOT_READY) {
                    asyncPollsNotReady++;
                    return false;
                }
                checkVk(status, "vkGetFenceStatus.async");
                releaseCompleted(System.nanoTime());
                return true;
            }
        }

        @Override
        public synchronized void close() {
            if (released) {
                return;
            }
            synchronized (RtCommandContext.this) {
                if (closed) {
                    released = true;
                    return;
                }
                checkVk(VK10.vkWaitForFences(device, fence.fence(), true, -1L), "vkWaitForFences.asyncClose");
                releaseCompleted(System.nanoTime());
            }
        }

        private void releaseCompleted(long completionNanos) {
            if (released) {
                return;
            }
            released = true;
            releaseCompletedAsyncSubmission(commandBuffer, fence, completionNanos, submitStartNanos);
        }
    }
}
