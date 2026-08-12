package top.ceroxe.mcvulkanrt.integration.presentation;

import com.mojang.blaze3d.vulkan.VulkanDevice;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferSubmitInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreSubmitInfo;
import org.lwjgl.vulkan.VkSubmitInfo2;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;

import java.nio.LongBuffer;
import java.util.Objects;

/**
 * Minecraft-device Vulkan submission owner for imported RT images.
 *
 * <p>The session mirrors an RHI frame-context ring: command buffers, fences and imported native
 * objects are retired only after GPU completion. Queue-family ownership always returns to
 * {@code VK_QUEUE_FAMILY_EXTERNAL}; presenting a swapchain image is never treated as completion.</p>
 */
final class RtVulkanPresentationSession implements AutoCloseable {
    private static final int FRAME_CONTEXT_COUNT = 4;
    private static final long CONTEXT_WAIT_TIMEOUT_NANOS = 5_000_000_000L;
    private static final long TRANSFER_STAGE = VK10.VK_PIPELINE_STAGE_TRANSFER_BIT;
    private static final long ALL_COMMANDS_STAGE = VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;

    private final VulkanDevice minecraftDevice;
    private final VkDevice device;
    private final int queueFamilyIndex;
    private final FrameContext[] contexts = new FrameContext[FRAME_CONTEXT_COUNT];
    private long commandPool;
    private int nextContext;
    private int inFlightCount;
    private long contextWaits;
    private long contextWaitMaximumNanos;
    private long cpuCompletionReleases;
    private long sessionLeasesClosed;
    private boolean closed;

    RtVulkanPresentationSession(VulkanDevice minecraftDevice) {
        this.minecraftDevice = minecraftDevice;
        device = minecraftDevice.vkDevice();
        queueFamilyIndex = minecraftDevice.graphicsQueue().queueFamilyIndex();
        open();
    }

    boolean owns(VulkanDevice candidate) {
        return minecraftDevice == candidate && device.address() == candidate.vkDevice().address();
    }

    SubmitOutcome submit(
            GpuFrameLease lease,
            RtVulkanImportedImage imported,
            long destinationImage,
            int destinationFormat,
            int destinationWidth,
            int destinationHeight
    ) {
        requireOpen();
        // This method runs from Minecraft's render thread.  A busy context is normal when the
        // RT producer is briefly ahead of the shared graphics queue; waiting here would stall
        // the entire client behind a GPU fence and turn ordinary backpressure into multi-second
        // input/render freezes.  The caller keeps the lease queued and reuses the last history
        // image for this display interval.
        FrameContext context = acquireContext();
        if (context == null) return SubmitOutcome.BUSY;
        RtVulkanSemaphore.ImportedAcquire acquire = null;
        RtVulkanSemaphore.ExportedCompletion completion = null;
        boolean submitted = false;
        // Completion is a two-sided negotiation. The Provider accepting a binary semaphore does
        // not imply that Minecraft enabled Win32 semaphore export on its independently-created
        // VkDevice. Prefer the zero-stall external path only when both sides expose it; otherwise
        // retain the lease in this bounded context ring until the local fence proves completion.
        GpuFrameLease.ConsumerCompletionCapabilities completionCapabilities =
                Objects.requireNonNull(
                        lease.consumerCompletionCapabilities(),
                        "lease consumer completion capabilities"
                );
        SubmitOutcome completionMode = selectCompletionMode(
                device.getCapabilities().vkGetSemaphoreWin32HandleKHR,
                completionCapabilities
        );
        boolean externalCompletion = completionMode == SubmitOutcome.EXTERNAL_SEMAPHORE;
        try {
            if (lease.acquireSignal().isPresent()) {
                acquire = RtVulkanSemaphore.importAcquire(device, lease.acquireSignal().orElseThrow());
            }
            if (externalCompletion) completion = RtVulkanSemaphore.exportCompletion(device);
            RtVulkanCopyRecorder.record(
                    context.commandBuffer, imported, destinationImage, destinationFormat,
                    destinationWidth, destinationHeight, queueFamilyIndex
            );
            submitCommands(context, acquire, completion);
            submitted = true;
            imported.retainGpuUse();
            context.importedImage = imported;
            context.acquireSemaphore = acquire;
            acquire = null;
            context.completionSemaphore = completion;
            completion = null;
            context.inFlight = true;
            inFlightCount++;

            if (externalCompletion) {
                RtVulkanSemaphore.ExportedCompletion signalOwner = context.completionSemaphore;
                try {
                    lease.release(signalOwner.signal());
                } catch (Throwable releaseFailure) {
                    waitAndRetire(context);
                    completeCpuAfterFailedExternalRelease(lease, releaseFailure);
                    throw releaseFailure;
                } finally {
                    signalOwner.closeWin32Handle();
                }
                closeReleasedLease(lease);
                return SubmitOutcome.EXTERNAL_SEMAPHORE;
            }
            context.cpuCompletionLease = lease;
            return SubmitOutcome.CPU_FENCE;
        } catch (Throwable failure) {
            if (!submitted) closeUnsubmittedLease(lease, failure);
            throw failure;
        } finally {
            if (acquire != null) acquire.close();
            if (completion != null) completion.close();
        }
    }

    void retireCompleted() {
        if (closed) return;
        for (FrameContext context : contexts) {
            if (!context.inFlight) continue;
            int status = VK10.vkGetFenceStatus(device, context.fence);
            if (status == VK10.VK_SUCCESS) retire(context);
            else if (status != VK10.VK_NOT_READY) checkVk(status, "vkGetFenceStatus.presentation");
        }
    }

    int inFlightCount() {
        return inFlightCount;
    }

    long contextWaits() {
        return contextWaits;
    }

    long contextWaitMaximumNanos() {
        return contextWaitMaximumNanos;
    }

    long cpuCompletionReleases() {
        return cpuCompletionReleases;
    }

    long sessionLeasesClosed() {
        return sessionLeasesClosed;
    }

    int pendingCpuCompletionLeases() {
        int pending = 0;
        for (FrameContext context : contexts) {
            if (context != null && context.cpuCompletionLease != null) pending++;
        }
        return pending;
    }

    private void open() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType$Default()
                    .flags(VK10.VK_COMMAND_POOL_CREATE_TRANSIENT_BIT
                            | VK10.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(queueFamilyIndex);
            LongBuffer poolResult = stack.longs(0L);
            checkVk(VK10.vkCreateCommandPool(device, poolInfo, null, poolResult),
                    "vkCreateCommandPool.presentation");
            commandPool = poolResult.get(0);

            VkCommandBufferAllocateInfo allocation = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType$Default()
                    .commandPool(commandPool)
                    .level(VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(FRAME_CONTEXT_COUNT);
            PointerBuffer commandBuffers = stack.mallocPointer(FRAME_CONTEXT_COUNT);
            checkVk(VK10.vkAllocateCommandBuffers(device, allocation, commandBuffers),
                    "vkAllocateCommandBuffers.presentation");
            for (int index = 0; index < FRAME_CONTEXT_COUNT; index++) {
                LongBuffer fenceResult = stack.longs(0L);
                checkVk(VK10.vkCreateFence(
                        device,
                        VkFenceCreateInfo.calloc(stack).sType$Default()
                                .flags(VK10.VK_FENCE_CREATE_SIGNALED_BIT),
                        null,
                        fenceResult
                ), "vkCreateFence.presentation");
                contexts[index] = new FrameContext(
                        new VkCommandBuffer(commandBuffers.get(index), device), fenceResult.get(0)
                );
            }
        } catch (Throwable failure) {
            close();
            throw failure;
        }
    }

    private FrameContext acquireContext() {
        retireCompleted();
        // Scan the bounded ring instead of treating the round-robin candidate as the only
        // option.  A completed context may sit behind a still-running one; returning BUSY in
        // that case would add avoidable frame drops while the non-blocking rule is preserved.
        for (int offset = 0; offset < contexts.length; offset++) {
            int index = (nextContext + offset) % contexts.length;
            FrameContext context = contexts[index];
            if (context.inFlight) continue;
            nextContext = (index + 1) % contexts.length;
            checkVk(VK10.vkResetFences(device, context.fence), "vkResetFences.presentation");
            checkVk(VK10.vkResetCommandBuffer(context.commandBuffer, 0),
                    "vkResetCommandBuffer.presentation");
            return context;
        }
        return null;
    }

    private void waitAndRetire(FrameContext context) {
        if (!context.inFlight) return;
        long started = System.nanoTime();
        int waited = VK10.vkWaitForFences(device, context.fence, true, CONTEXT_WAIT_TIMEOUT_NANOS);
        long elapsed = System.nanoTime() - started;
        contextWaits++;
        contextWaitMaximumNanos = Math.max(contextWaitMaximumNanos, elapsed);
        checkVk(waited, "vkWaitForFences.presentation");
        retire(context);
    }

    private void retire(FrameContext context) {
        if (!context.inFlight) return;
        // Keep the exact lease owner attached to this context until both release and close have
        // succeeded. A release callback failure is diagnosable and retryable; dropping the
        // reference here would turn it into an unobservable Provider-slot leak.
        if (context.cpuCompletionLease != null) {
            if (context.cpuCompletionLease.state() == GpuFrameLease.LeaseState.ACTIVE) {
                context.cpuCompletionLease.release(new GpuFrameLease.CpuCompleted());
                cpuCompletionReleases++;
            }
            closeReleasedLease(context.cpuCompletionLease);
            context.cpuCompletionLease = null;
        }
        RuntimeException failure = null;
        try {
            if (context.acquireSemaphore != null) context.acquireSemaphore.close();
        } catch (RuntimeException closeFailure) {
            failure = accumulate(failure, closeFailure);
        }
        context.acquireSemaphore = null;
        try {
            if (context.completionSemaphore != null) context.completionSemaphore.close();
        } catch (RuntimeException closeFailure) {
            failure = accumulate(failure, closeFailure);
        }
        context.completionSemaphore = null;
        if (context.importedImage != null) {
            context.importedImage.releaseGpuUse();
            context.importedImage = null;
        }
        context.inFlight = false;
        inFlightCount--;
        if (inFlightCount < 0) throw new IllegalStateException("presentation context debt underflow");
        if (failure != null) throw failure;
    }

    private void submitCommands(
            FrameContext context,
            RtVulkanSemaphore.ImportedAcquire acquire,
            RtVulkanSemaphore.ExportedCompletion completion
    ) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSemaphoreSubmitInfo.Buffer waits = null;
            if (acquire != null) {
                waits = VkSemaphoreSubmitInfo.calloc(1, stack);
                waits.position(0).sType$Default()
                        .semaphore(acquire.semaphore()).value(acquire.value()).stageMask(TRANSFER_STAGE);
                waits.position(0);
            }

            VkCommandBufferSubmitInfo.Buffer command = VkCommandBufferSubmitInfo.calloc(1, stack);
            command.sType$Default().commandBuffer(context.commandBuffer);
            VkSemaphoreSubmitInfo.Buffer signals = null;
            if (completion != null) {
                signals = VkSemaphoreSubmitInfo.calloc(1, stack);
                signals.position(0).sType$Default()
                        .semaphore(completion.semaphore()).value(0L).stageMask(ALL_COMMANDS_STAGE);
                signals.position(0);
            }

            VkSubmitInfo2.Buffer submit = VkSubmitInfo2.calloc(1, stack);
            submit.sType$Default()
                    .pWaitSemaphoreInfos(waits)
                    .pCommandBufferInfos(command)
                    .pSignalSemaphoreInfos(signals);
            checkVk(KHRSynchronization2.vkQueueSubmit2KHR(
                    minecraftDevice.graphicsQueue().vkQueue(), submit, context.fence
            ), "vkQueueSubmit2KHR.presentation");
        }
    }

    private void closeUnsubmittedLease(GpuFrameLease lease, Throwable original) {
        try {
            if (lease.state() == GpuFrameLease.LeaseState.ACTIVE
                    && lease.memoryHandle().state() == GpuFrameLease.HandleState.IMPORTED) {
                if (!lease.consumerCompletionCapabilities().cpuCompleted()) {
                    throw new IllegalStateException(
                            "imported lease cannot be recovered without CPU completion"
                    );
                }
                lease.release(new GpuFrameLease.CpuCompleted());
                cpuCompletionReleases++;
            }
            lease.close();
            sessionLeasesClosed++;
        } catch (Throwable cleanupFailure) {
            original.addSuppressed(cleanupFailure);
        }
    }

    private void completeCpuAfterFailedExternalRelease(GpuFrameLease lease, Throwable original) {
        try {
            if (lease.state() == GpuFrameLease.LeaseState.ACTIVE) {
                if (!lease.consumerCompletionCapabilities().cpuCompleted()) {
                    throw new IllegalStateException("external release failed and CPU completion is unavailable");
                }
                lease.release(new GpuFrameLease.CpuCompleted());
                cpuCompletionReleases++;
            }
            closeReleasedLease(lease);
        } catch (Throwable cleanupFailure) {
            original.addSuppressed(cleanupFailure);
        }
    }

    private void closeReleasedLease(GpuFrameLease lease) {
        lease.close();
        sessionLeasesClosed++;
    }

    @Override
    public void close() {
        if (closed) return;
        if (commandPool != 0L) {
            for (FrameContext context : contexts) {
                if (context == null || !context.inFlight) continue;
                // Preserve every native owner on timeout. A later close attempt can wait again;
                // destroying a fence/pool while GPU work is live would turn a diagnosable timeout
                // into use-after-free.
                waitAndRetire(context);
            }
            for (FrameContext context : contexts) {
                if (context != null && context.fence != 0L) {
                    VK10.vkDestroyFence(device, context.fence, null);
                    context.fence = 0L;
                }
            }
            VK10.vkDestroyCommandPool(device, commandPool, null);
            commandPool = 0L;
        }
        closed = true;
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("Vulkan presentation session is closed");
    }

    private static void checkVk(int result, String operation) {
        if (result != VK10.VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with VkResult " + result);
        }
    }

    private static RuntimeException accumulate(RuntimeException current, RuntimeException next) {
        if (current == null) return next;
        current.addSuppressed(next);
        return current;
    }

    /**
     * Selects the completion protocol from the intersection of both Vulkan devices' capabilities.
     * The function pointer is the authoritative evidence that Minecraft enabled Win32 semaphore
     * export; the Provider lease advertising binary completion alone is insufficient.
     */
    static SubmitOutcome selectCompletionMode(
            long minecraftExportSemaphoreFunction,
            GpuFrameLease.ConsumerCompletionCapabilities capabilities
    ) {
        Objects.requireNonNull(capabilities, "capabilities");
        if (minecraftExportSemaphoreFunction != 0L
                && capabilities.supports(GpuFrameLease.SemaphoreKind.BINARY)) {
            return SubmitOutcome.EXTERNAL_SEMAPHORE;
        }
        if (capabilities.cpuCompleted()) return SubmitOutcome.CPU_FENCE;
        // Reject an impossible ownership hand-off before importing a handle or submitting GPU
        // work. Once the queue owns the command buffer, the lease may only be returned using
        // completion evidence accepted by the producer.
        throw new UnsupportedOperationException(
                "no mutually supported consumer completion mechanism"
        );
    }

    enum SubmitOutcome {
        EXTERNAL_SEMAPHORE,
        CPU_FENCE,
        /** No presentation context was free; the caller must retain the lease and retry later. */
        BUSY
    }

    private static final class FrameContext {
        private final VkCommandBuffer commandBuffer;
        private long fence;
        private RtVulkanImportedImage importedImage;
        private RtVulkanSemaphore.ImportedAcquire acquireSemaphore;
        private RtVulkanSemaphore.ExportedCompletion completionSemaphore;
        private GpuFrameLease cpuCompletionLease;
        private boolean inFlight;

        private FrameContext(VkCommandBuffer commandBuffer, long fence) {
            this.commandBuffer = commandBuffer;
            this.fence = fence;
        }
    }
}
