package top.ceroxe.mcvulkanrt.bridge.presentation;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.GpuDeviceBackend;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.vulkan.VulkanCommandEncoder;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanGpuTexture;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.windows.Kernel32;
import org.lwjgl.system.windows.WinBase;
import org.lwjgl.vulkan.KHRExternalMemoryWin32;
import org.lwjgl.vulkan.KHRExternalSemaphoreWin32;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkExportSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkExternalMemoryImageCreateInfo;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImportMemoryWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkImportSemaphoreWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryDedicatedAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreGetWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkSemaphoreTypeCreateInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.mixin.GpuDeviceAccessor;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

import java.nio.LongBuffer;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Imports completed RT images into Minecraft's Vulkan device and replaces only
 * the world-color attachment. Minecraft remains the owner of GUI composition,
 * window-surface blit, queue submission and presentation.
 */
public final class MinecraftVulkanFrameConsumer implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT");
    private static final int OPAQUE_WIN32_MEMORY =
            VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT;
    private static final int OPAQUE_WIN32_SEMAPHORE =
            VK11.VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT;
    private static final int MAIN_TARGET_FORMAT = VK10.VK_FORMAT_R8G8B8A8_UNORM;
    private static final int MAX_CACHED_IMPORTS = 8;
    private static final long DIAGNOSTIC_FREEZE_AFTER_SEQUENCE =
            Long.getLong("mcvulkanrt.diagnostic.freezeFrontAfterSequence", Long.MAX_VALUE);

    private final Thread ownerThread = Thread.currentThread();
    private final VulkanDevice device;
    private final VulkanFrameInterop interop;
    private final LinkedHashMap<Long, ImportedFrame> importedFrames =
            new LinkedHashMap<>(8, 0.75F, true);

    private PendingCompletion pendingCompletion;
    private StableFront stableFront;
    private boolean firstFrameRetired;
    private boolean firstStableReplayLogged;
    private boolean diagnosticFreezeLogged;
    private boolean closed;

    private MinecraftVulkanFrameConsumer(VulkanDevice device, VulkanFrameInterop interop) {
        this.device = Objects.requireNonNull(device, "device");
        this.interop = Objects.requireNonNull(interop, "interop");
    }

    public static MinecraftVulkanFrameConsumer open(RayTracingRenderer renderer) {
        Objects.requireNonNull(renderer, "renderer");
        GpuDeviceBackend backend = ((GpuDeviceAccessor) (Object) RenderSystem.getDevice())
                .mcvulkanrt$getBackend();
        if (!(backend instanceof VulkanDevice vulkanDevice)) {
            throw new IllegalStateException(
                    "MCVulkanRT requires Minecraft's Vulkan backend; active backend is "
                            + backend.getClass().getName()
            );
        }
        VulkanFrameInterop frameInterop = renderer.extension(VulkanFrameInterop.class)
                .orElseThrow(() -> new IllegalStateException(
                        "RTRendererAPI provider does not expose VulkanFrameInterop"
                ));
        return new MinecraftVulkanFrameConsumer(vulkanDevice, frameInterop);
    }

    /**
     * Polls once and appends GPU work to Minecraft's current submission.
     *
     * <p>After the first completed frame, producer backpressure replays the
     * Minecraft-owned stable front instead of exposing the per-frame clear color.
     * A false result is therefore possible only before any RT front exists.</p>
     */
    public boolean presentLatest(RenderTarget target) {
        requireOwnerAndOpen();
        Objects.requireNonNull(target, "target");
        VulkanGpuTexture destination = requireDestination(target);
        retireSubmittedCompletion();
        StableFront currentFront = stableFront;
        if (currentFront != null
                && currentFront.ready
                && currentFront.frameSequence >= DIAGNOSTIC_FREEZE_AFTER_SEQUENCE) {
            if (!diagnosticFreezeLogged) {
                diagnosticFreezeLogged = true;
                LOGGER.warn(
                        "Diagnostic RT front freeze active at sequence={}",
                        currentFront.frameSequence
                );
            }
            return replayStableFront(destination, target.width, target.height);
        }
        VulkanFrameInterop.FramePollResult result = interop.pollLatestFrame();
        if (!(result instanceof VulkanFrameInterop.FrameAvailable available)) {
            return replayStableFront(destination, target.width, target.height);
        }
        consume(available.lease(), destination, target.width, target.height);
        return true;
    }

    private void consume(
            GpuFrameLease lease,
            VulkanGpuTexture destination,
            int destinationWidth,
            int destinationHeight
    ) {
        Objects.requireNonNull(lease, "lease");
        boolean commandsQueued = false;
        StableFront candidate = null;
        boolean candidateOwned = false;
        try {
            GpuFrameLease.FrameDescriptor descriptor = lease.descriptor();
            ImportedFrame imported = importOrReuse(lease);
            candidate = stableFront;
            if (candidate == null || !candidate.matches(descriptor.width(), descriptor.height())) {
                candidate = StableFront.create(device, descriptor.width(), descriptor.height());
                candidateOwned = true;
            }
            VulkanCommandEncoder encoder = device.createCommandEncoder();
            long acquireSemaphore = importAcquireSignal(lease);
            CompletionSemaphore completion = CompletionSemaphore.create(device);
            boolean completionQueued = false;
            boolean completionTransferred = false;
            try {
                VkCommandBuffer commandBuffer = recordNewFrame(
                        imported,
                        descriptor,
                        candidate,
                        destination,
                        destinationWidth,
                        destinationHeight
                );
                if (acquireSemaphore != 0L) {
                    GpuFrameLease.AcquireSignal acquire = lease.acquireSignal().orElseThrow();
                    encoder.waitSemaphore(
                            acquireSemaphore,
                            acquire.timelineValue(),
                            KHRSynchronization2.VK_PIPELINE_STAGE_2_TRANSFER_BIT_KHR
                    );
                }
                encoder.execute(commandBuffer);
                encoder.signalSemaphore(
                        completion.semaphore(),
                        0L,
                        KHRSynchronization2.VK_PIPELINE_STAGE_2_TRANSFER_BIT_KHR
                );
                if (acquireSemaphore != 0L) {
                    long retiredAcquireSemaphore = acquireSemaphore;
                    encoder.queueForDestroy(() -> VK10.vkDestroySemaphore(
                            device.vkDevice(), retiredAcquireSemaphore, null
                    ));
                    acquireSemaphore = 0L;
                }
                long retiredCompletionSemaphore = completion.detachSemaphore();
                encoder.queueForDestroy(() -> VK10.vkDestroySemaphore(
                        device.vkDevice(), retiredCompletionSemaphore, null
                ));
                completionQueued = true;
                commandsQueued = true;

                evictOldImports(imported, encoder);
                if (pendingCompletion != null) {
                    throw new IllegalStateException(
                            "previous RT frame completion was not retired before polling"
                    );
                }
                pendingCompletion = new PendingCompletion(
                        lease, completion, descriptor.frameSequence()
                );
                candidate.frameSequence = descriptor.frameSequence();
                candidate.ready = true;
                if (candidateOwned) {
                    StableFront replaced = stableFront;
                    stableFront = candidate;
                    candidateOwned = false;
                    if (replaced != null) {
                        replaced.close();
                    }
                }
                completionTransferred = true;
            } finally {
                if (acquireSemaphore != 0L) {
                    VK10.vkDestroySemaphore(device.vkDevice(), acquireSemaphore, null);
                }
                if (!completionQueued || !completionTransferred) {
                    completion.close();
                }
            }
        } catch (Throwable failure) {
            recoverLeaseAfterFailure(lease, commandsQueued, failure);
            rethrow(failure);
        } finally {
            if (candidateOwned && candidate != null) {
                candidate.close();
            }
        }
    }

    private boolean replayStableFront(
            VulkanGpuTexture destination,
            int destinationWidth,
            int destinationHeight
    ) {
        StableFront front = stableFront;
        if (front == null || !front.ready) {
            return false;
        }
        VulkanCommandEncoder encoder = device.createCommandEncoder();
        encoder.execute(recordStableFront(
                front, destination, destinationWidth, destinationHeight
        ));
        if (!firstStableReplayLogged) {
            firstStableReplayLogged = true;
            LOGGER.info(
                    "Holding completed RT front through producer backpressure: sequence={}",
                    front.frameSequence
            );
        }
        return true;
    }

    private ImportedFrame importOrReuse(GpuFrameLease lease) {
        GpuFrameLease.FrameDescriptor descriptor = lease.descriptor();
        requireImportable(lease, descriptor);
        FrameSignature signature = FrameSignature.from(descriptor);
        ImportedFrame cached = importedFrames.get(descriptor.resourceId());
        if (cached != null) {
            if (!cached.signature.equals(signature)) {
                throw new IllegalStateException(
                        "external frame resourceId was reused with incompatible metadata: "
                                + descriptor.resourceId()
                );
            }
            return cached;
        }

        ImportedFrame imported = importFrame(descriptor, lease.memoryHandle(), signature);
        ImportedFrame collision = importedFrames.putIfAbsent(descriptor.resourceId(), imported);
        if (collision != null) {
            imported.destroy(device);
            throw new IllegalStateException(
                    "external frame resourceId collided during single-threaded import"
            );
        }
        return imported;
    }

    private ImportedFrame importFrame(
            GpuFrameLease.FrameDescriptor descriptor,
            GpuFrameLease.ExportedNativeHandle<GpuFrameLease.VulkanMemoryHandleType> handle,
            FrameSignature signature
    ) {
        long win32Handle = handle.value();
        if (win32Handle == 0L) {
            throw new IllegalArgumentException("external frame memory handle is null");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkExternalMemoryImageCreateInfo external = VkExternalMemoryImageCreateInfo.calloc(stack)
                    .sType$Default()
                    .handleTypes(handle.handleType().value());
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType$Default()
                    .pNext(external.address())
                    .flags(descriptor.imageCreateFlags().value())
                    .imageType(descriptor.imageType().value())
                    .format(descriptor.format().value())
                    .mipLevels(descriptor.mipLevels())
                    .arrayLayers(descriptor.arrayLayers())
                    .samples(descriptor.sampleCount().value())
                    .tiling(descriptor.imageTiling().value())
                    .usage(descriptor.imageUsage().value())
                    .sharingMode(descriptor.sharingMode().value())
                    .initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().set(descriptor.width(), descriptor.height(), 1);

            LongBuffer imageResult = stack.longs(VK10.VK_NULL_HANDLE);
            checkVk(VK10.vkCreateImage(device.vkDevice(), imageInfo, null, imageResult),
                    "vkCreateImage.importRtFrame");
            long image = imageResult.get(0);
            long memory = VK10.VK_NULL_HANDLE;
            try {
                VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
                VK10.vkGetImageMemoryRequirements(device.vkDevice(), image, requirements);
                int memoryTypeIndex = descriptor.memoryTypeIndex();
                if (memoryTypeIndex >= Integer.SIZE
                        || (requirements.memoryTypeBits() & (1 << memoryTypeIndex)) == 0) {
                    throw new IllegalStateException(
                            "producer memory type is incompatible with Minecraft's imported image"
                    );
                }

                VkImportMemoryWin32HandleInfoKHR importInfo =
                        VkImportMemoryWin32HandleInfoKHR.calloc(stack)
                                .sType$Default()
                                .handleType(handle.handleType().value())
                                .handle(win32Handle);
                VkMemoryAllocateInfo allocation = VkMemoryAllocateInfo.calloc(stack)
                        .sType$Default()
                        .allocationSize(descriptor.allocationSize())
                        .memoryTypeIndex(memoryTypeIndex);
                if (descriptor.dedicatedAllocation()) {
                    VkMemoryDedicatedAllocateInfo dedicated =
                            VkMemoryDedicatedAllocateInfo.calloc(stack)
                                    .sType$Default()
                                    .image(image)
                                    .buffer(VK10.VK_NULL_HANDLE);
                    importInfo.pNext(dedicated.address());
                }
                allocation.pNext(importInfo.address());
                LongBuffer memoryResult = stack.longs(VK10.VK_NULL_HANDLE);
                checkVk(VK10.vkAllocateMemory(device.vkDevice(), allocation, null, memoryResult),
                        "vkAllocateMemory.importRtFrame");
                memory = memoryResult.get(0);
                checkVk(VK10.vkBindImageMemory(
                        device.vkDevice(), image, memory, descriptor.allocationOffset()
                ), "vkBindImageMemory.importRtFrame");
                if (!handle.markImported()) {
                    throw new IllegalStateException("fresh RT frame memory handle was already imported");
                }
                ImportedFrame result = new ImportedFrame(
                        descriptor.resourceId(), signature, image, memory
                );
                image = VK10.VK_NULL_HANDLE;
                memory = VK10.VK_NULL_HANDLE;
                return result;
            } finally {
                if (memory != VK10.VK_NULL_HANDLE) {
                    VK10.vkFreeMemory(device.vkDevice(), memory, null);
                }
                if (image != VK10.VK_NULL_HANDLE) {
                    VK10.vkDestroyImage(device.vkDevice(), image, null);
                }
            }
        }
    }

    private long importAcquireSignal(GpuFrameLease lease) {
        if (lease.acquireSignal().isEmpty()) {
            return VK10.VK_NULL_HANDLE;
        }
        GpuFrameLease.AcquireSignal signal = lease.acquireSignal().orElseThrow();
        if (signal.handle().handleType().value() != OPAQUE_WIN32_SEMAPHORE) {
            throw new UnsupportedOperationException(
                    "RT acquire signal is not OPAQUE_WIN32"
            );
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSemaphoreCreateInfo createInfo = VkSemaphoreCreateInfo.calloc(stack)
                    .sType$Default();
            if (signal.kind() == GpuFrameLease.SemaphoreKind.TIMELINE) {
                VkSemaphoreTypeCreateInfo typeInfo = VkSemaphoreTypeCreateInfo.calloc(stack)
                        .sType$Default()
                        .semaphoreType(VK12.VK_SEMAPHORE_TYPE_TIMELINE)
                        .initialValue(0L);
                createInfo.pNext(typeInfo.address());
            }
            LongBuffer semaphoreResult = stack.longs(VK10.VK_NULL_HANDLE);
            checkVk(VK10.vkCreateSemaphore(
                    device.vkDevice(), createInfo, null, semaphoreResult
            ), "vkCreateSemaphore.importRtAcquire");
            long semaphore = semaphoreResult.get(0);
            try {
                VkImportSemaphoreWin32HandleInfoKHR importInfo =
                        VkImportSemaphoreWin32HandleInfoKHR.calloc(stack)
                                .sType$Default()
                                .semaphore(semaphore)
                                .flags(0)
                                .handleType(signal.handle().handleType().value())
                                .handle(signal.handle().value());
                checkVk(KHRExternalSemaphoreWin32.vkImportSemaphoreWin32HandleKHR(
                        device.vkDevice(), importInfo
                ), "vkImportSemaphoreWin32HandleKHR.rtAcquire");
                if (!signal.handle().markImported()) {
                    throw new IllegalStateException("fresh RT acquire handle was already imported");
                }
                long result = semaphore;
                semaphore = VK10.VK_NULL_HANDLE;
                return result;
            } finally {
                if (semaphore != VK10.VK_NULL_HANDLE) {
                    VK10.vkDestroySemaphore(device.vkDevice(), semaphore, null);
                }
            }
        } finally {
            // The Win32 handle and the imported VkSemaphore are distinct ownership
            // domains. The stateful owner closes caller-retained handles after import
            // and also closes exporter-owned handles when import fails.
            signal.handle().close();
        }
    }

    private VkCommandBuffer recordNewFrame(
            ImportedFrame source,
            GpuFrameLease.FrameDescriptor descriptor,
            StableFront front,
            VulkanGpuTexture destination,
            int destinationWidth,
            int destinationHeight
    ) {
        VulkanCommandEncoder encoder = device.createCommandEncoder();
        VkCommandBuffer commandBuffer = encoder.allocateAndBeginTransientCommandBuffer();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            imageBarrier(
                    stack, commandBuffer, source.image,
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    0,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT,
                    VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK11.VK_QUEUE_FAMILY_EXTERNAL,
                    device.graphicsQueue().queueFamilyIndex()
            );
            imageBarrier(
                    stack, commandBuffer, front.texture.vkImage(),
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK10.VK_ACCESS_MEMORY_READ_BIT | VK10.VK_ACCESS_MEMORY_WRITE_BIT,
                    VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_QUEUE_FAMILY_IGNORED,
                    VK10.VK_QUEUE_FAMILY_IGNORED
            );
            copyOrBlit(
                    stack,
                    commandBuffer,
                    source.image,
                    descriptor.width(),
                    descriptor.height(),
                    front.texture.vkImage(),
                    front.width,
                    front.height
            );
            imageBarrier(
                    stack, commandBuffer, front.texture.vkImage(),
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_QUEUE_FAMILY_IGNORED,
                    VK10.VK_QUEUE_FAMILY_IGNORED
            );
            transitionDestinationToCopy(stack, commandBuffer, destination);
            copyOrBlit(
                    stack,
                    commandBuffer,
                    front.texture.vkImage(),
                    front.width,
                    front.height,
                    destination.vkImage(),
                    destinationWidth,
                    destinationHeight
            );
            transitionDestinationToGeneral(stack, commandBuffer, destination);
            imageBarrier(
                    stack, commandBuffer, front.texture.vkImage(),
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT,
                    VK10.VK_ACCESS_MEMORY_READ_BIT | VK10.VK_ACCESS_MEMORY_WRITE_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                    VK10.VK_QUEUE_FAMILY_IGNORED,
                    VK10.VK_QUEUE_FAMILY_IGNORED
            );
            imageBarrier(
                    stack, commandBuffer, source.image,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT,
                    0,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                    device.graphicsQueue().queueFamilyIndex(),
                    VK11.VK_QUEUE_FAMILY_EXTERNAL
            );
            checkVk(VK10.vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer.updateRtFront");
            return commandBuffer;
        }
    }

    private VkCommandBuffer recordStableFront(
            StableFront front,
            VulkanGpuTexture destination,
            int destinationWidth,
            int destinationHeight
    ) {
        VulkanCommandEncoder encoder = device.createCommandEncoder();
        VkCommandBuffer commandBuffer = encoder.allocateAndBeginTransientCommandBuffer();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            imageBarrier(
                    stack, commandBuffer, front.texture.vkImage(),
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK10.VK_ACCESS_MEMORY_WRITE_BIT,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT,
                    VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_QUEUE_FAMILY_IGNORED,
                    VK10.VK_QUEUE_FAMILY_IGNORED
            );
            transitionDestinationToCopy(stack, commandBuffer, destination);
            copyOrBlit(
                    stack,
                    commandBuffer,
                    front.texture.vkImage(),
                    front.width,
                    front.height,
                    destination.vkImage(),
                    destinationWidth,
                    destinationHeight
            );
            transitionDestinationToGeneral(stack, commandBuffer, destination);
            imageBarrier(
                    stack, commandBuffer, front.texture.vkImage(),
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT,
                    VK10.VK_ACCESS_MEMORY_READ_BIT | VK10.VK_ACCESS_MEMORY_WRITE_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                    VK10.VK_QUEUE_FAMILY_IGNORED,
                    VK10.VK_QUEUE_FAMILY_IGNORED
            );
            checkVk(VK10.vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer.replayRtFront");
            return commandBuffer;
        }
    }

    private static void transitionDestinationToCopy(
            MemoryStack stack,
            VkCommandBuffer commandBuffer,
            VulkanGpuTexture destination
    ) {
        imageBarrier(
                stack, commandBuffer, destination.vkImage(),
                VK10.VK_IMAGE_LAYOUT_GENERAL,
                VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VK10.VK_ACCESS_MEMORY_WRITE_BIT,
                VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK10.VK_QUEUE_FAMILY_IGNORED,
                VK10.VK_QUEUE_FAMILY_IGNORED
        );
    }

    private static void transitionDestinationToGeneral(
            MemoryStack stack,
            VkCommandBuffer commandBuffer,
            VulkanGpuTexture destination
    ) {
        imageBarrier(
                stack, commandBuffer, destination.vkImage(),
                VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VK10.VK_IMAGE_LAYOUT_GENERAL,
                VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                VK10.VK_ACCESS_MEMORY_READ_BIT | VK10.VK_ACCESS_MEMORY_WRITE_BIT,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                VK10.VK_QUEUE_FAMILY_IGNORED,
                VK10.VK_QUEUE_FAMILY_IGNORED
        );
    }

    private static void copyOrBlit(
            MemoryStack stack,
            VkCommandBuffer commandBuffer,
            long source,
            int sourceWidth,
            int sourceHeight,
            long destination,
            int destinationWidth,
            int destinationHeight
    ) {
        if (sourceWidth == destinationWidth && sourceHeight == destinationHeight) {
            VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
            region.srcSubresource()
                    .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0)
                    .baseArrayLayer(0)
                    .layerCount(1);
            region.dstSubresource()
                    .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0)
                    .baseArrayLayer(0)
                    .layerCount(1);
            region.extent().set(destinationWidth, destinationHeight, 1);
            VK10.vkCmdCopyImage(
                    commandBuffer,
                    source,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    destination,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    region
            );
            return;
        }
        VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
        region.srcSubresource()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0)
                .baseArrayLayer(0)
                .layerCount(1);
        region.srcOffsets(0).set(0, 0, 0);
        region.srcOffsets(1).set(sourceWidth, sourceHeight, 1);
        region.dstSubresource()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0)
                .baseArrayLayer(0)
                .layerCount(1);
        region.dstOffsets(0).set(0, 0, 0);
        region.dstOffsets(1).set(destinationWidth, destinationHeight, 1);
        VK10.vkCmdBlitImage(
                commandBuffer,
                source,
                VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                destination,
                VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                region,
                VK10.VK_FILTER_NEAREST
        );
    }

    private static void imageBarrier(
            MemoryStack stack,
            VkCommandBuffer commandBuffer,
            long image,
            int oldLayout,
            int newLayout,
            int sourceAccess,
            int destinationAccess,
            int sourceStage,
            int destinationStage,
            int sourceQueueFamily,
            int destinationQueueFamily
    ) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                .sType$Default()
                .oldLayout(oldLayout)
                .newLayout(newLayout)
                .srcAccessMask(sourceAccess)
                .dstAccessMask(destinationAccess)
                .srcQueueFamilyIndex(sourceQueueFamily)
                .dstQueueFamilyIndex(destinationQueueFamily)
                .image(image);
        barrier.subresourceRange()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(0)
                .levelCount(1)
                .baseArrayLayer(0)
                .layerCount(1);
        VK10.vkCmdPipelineBarrier(
                commandBuffer,
                sourceStage,
                destinationStage,
                0,
                null,
                null,
                barrier
        );
    }

    private void publishCompletion(GpuFrameLease lease, CompletionSemaphore completion) {
        if (!lease.consumerCompletionCapabilities().supports(
                GpuFrameLease.SemaphoreKind.BINARY
        )) {
            throw new UnsupportedOperationException(
                    "RT frame lease does not accept binary external-semaphore completion"
            );
        }
        long handle = completion.handle();
        lease.release(new GpuFrameLease.ExternalSemaphoreSignal(
                handle,
                new GpuFrameLease.VulkanSemaphoreHandleType(OPAQUE_WIN32_SEMAPHORE),
                GpuFrameLease.SemaphoreKind.BINARY,
                0L,
                GpuFrameLease.ImportDisposition.CALLER_RETAINS_HANDLE
        ));
        completion.closeHandle();
    }

    /**
     * Minecraft submits the preceding frame after {@code GameRenderer.render}
     * returns. Retiring here on the next frame guarantees the exported binary
     * signal has entered its consumer queue before the provider submits a wait.
     */
    private void retireSubmittedCompletion() {
        PendingCompletion pending = pendingCompletion;
        if (pending == null) {
            return;
        }
        if (pending.lease.state() == GpuFrameLease.LeaseState.ACTIVE) {
            publishCompletion(pending.lease, pending.completion);
        }
        if (pending.lease.state() != GpuFrameLease.LeaseState.CLOSED) {
            pending.lease.close();
        }
        pending.completion.close();
        pendingCompletion = null;
        if (!firstFrameRetired) {
            firstFrameRetired = true;
            LOGGER.info(
                    "Presented first RT frame through Minecraft Vulkan: sequence={}",
                    pending.frameSequence
            );
        }
    }

    private void recoverLeaseAfterFailure(
            GpuFrameLease lease,
            boolean commandsQueued,
            Throwable originalFailure
    ) {
        try {
            if (lease.state() == GpuFrameLease.LeaseState.ACTIVE
                    && lease.memoryHandle().state() == GpuFrameLease.HandleState.IMPORTED) {
                if (commandsQueued) {
                    device.createCommandEncoder().submit();
                    device.graphicsQueue().waitIdle();
                }
                if (!lease.consumerCompletionCapabilities().cpuCompleted()) {
                    throw new IllegalStateException(
                            "cannot recover imported RT frame lease without CPU completion capability"
                    );
                }
                lease.release(new GpuFrameLease.CpuCompleted());
            }
            if (lease.state() != GpuFrameLease.LeaseState.CLOSED) {
                lease.close();
            }
        } catch (Throwable cleanupFailure) {
            originalFailure.addSuppressed(cleanupFailure);
        }
    }

    private void evictOldImports(ImportedFrame current, VulkanCommandEncoder encoder) {
        Iterator<Map.Entry<Long, ImportedFrame>> iterator = importedFrames.entrySet().iterator();
        while (importedFrames.size() > MAX_CACHED_IMPORTS && iterator.hasNext()) {
            ImportedFrame candidate = iterator.next().getValue();
            if (candidate == current) {
                continue;
            }
            iterator.remove();
            candidate.enqueueDestroy(device, encoder);
        }
    }

    private static VulkanGpuTexture requireDestination(RenderTarget target) {
        if (target.width <= 0 || target.height <= 0) {
            throw new IllegalArgumentException("Minecraft main target has an invalid extent");
        }
        GpuTexture texture = target.getColorTexture();
        if (!(texture instanceof VulkanGpuTexture vulkanTexture)) {
            throw new IllegalStateException("Minecraft main target is not a Vulkan image");
        }
        return vulkanTexture;
    }

    private static void requireImportable(
            GpuFrameLease lease,
            GpuFrameLease.FrameDescriptor descriptor
    ) {
        if (lease.memoryHandle().handleType().value() != OPAQUE_WIN32_MEMORY
                || lease.memoryHandle().importDisposition()
                != GpuFrameLease.ImportDisposition.CALLER_RETAINS_HANDLE) {
            throw new UnsupportedOperationException(
                    "RT frame memory must use caller-retained OPAQUE_WIN32"
            );
        }
        if (descriptor.format().value() != MAIN_TARGET_FORMAT
                || descriptor.imageType().value() != VK10.VK_IMAGE_TYPE_2D
                || descriptor.imageTiling().value() != VK10.VK_IMAGE_TILING_OPTIMAL
                || descriptor.sampleCount().value() != VK10.VK_SAMPLE_COUNT_1_BIT
                || descriptor.sharingMode().value() != VK10.VK_SHARING_MODE_EXCLUSIVE
                || descriptor.imageLayout().value() != VK10.VK_IMAGE_LAYOUT_GENERAL
                || descriptor.mipLevels() != 1
                || descriptor.arrayLayers() != 1) {
            throw new UnsupportedOperationException(
                    "RT frame does not match the canonical SDR Vulkan interop contract"
            );
        }
        if ((descriptor.imageUsage().value() & VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT) == 0) {
            throw new UnsupportedOperationException("RT frame image lacks TRANSFER_SRC usage");
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        requireOwner();
        closed = true;
        device.graphicsQueue().waitIdle();
        RuntimeException failure = null;
        if (pendingCompletion != null) {
            PendingCompletion pending = pendingCompletion;
            try {
                if (pending.lease.state() == GpuFrameLease.LeaseState.ACTIVE) {
                    if (!pending.lease.consumerCompletionCapabilities().cpuCompleted()) {
                        throw new IllegalStateException(
                                "pending RT frame cannot be retired during shutdown"
                        );
                    }
                    pending.lease.release(new GpuFrameLease.CpuCompleted());
                }
                if (pending.lease.state() != GpuFrameLease.LeaseState.CLOSED) {
                    pending.lease.close();
                }
            } catch (RuntimeException pendingFailure) {
                failure = pendingFailure;
            }
            try {
                pending.completion.close();
            } catch (RuntimeException completionFailure) {
                if (failure == null) {
                    failure = completionFailure;
                } else {
                    failure.addSuppressed(completionFailure);
                }
            }
            pendingCompletion = null;
        }
        if (stableFront != null) {
            try {
                stableFront.close();
            } catch (RuntimeException frontFailure) {
                if (failure == null) {
                    failure = frontFailure;
                } else {
                    failure.addSuppressed(frontFailure);
                }
            }
            stableFront = null;
        }
        for (ImportedFrame imported : importedFrames.values()) {
            try {
                imported.destroy(device);
            } catch (RuntimeException destroyFailure) {
                if (failure == null) {
                    failure = destroyFailure;
                } else {
                    failure.addSuppressed(destroyFailure);
                }
            }
        }
        importedFrames.clear();
        if (failure != null) {
            throw failure;
        }
    }

    private void requireOwnerAndOpen() {
        requireOwner();
        if (closed) {
            throw new IllegalStateException("Minecraft Vulkan frame consumer is closed");
        }
    }

    private void requireOwner() {
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException(
                    "Minecraft Vulkan frame consumer is render-thread affine"
            );
        }
    }

    private static void checkVk(int result, String operation) {
        if (result != VK10.VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with VkResult " + result);
        }
    }

    private static void rethrow(Throwable failure) {
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new IllegalStateException("Minecraft Vulkan frame consumption failed", failure);
    }

    private static final class ImportedFrame {
        private final long resourceId;
        private final FrameSignature signature;
        private long image;
        private long memory;

        private ImportedFrame(long resourceId, FrameSignature signature, long image, long memory) {
            this.resourceId = resourceId;
            this.signature = signature;
            this.image = image;
            this.memory = memory;
        }

        private void enqueueDestroy(VulkanDevice device, VulkanCommandEncoder encoder) {
            long retiredImage = image;
            long retiredMemory = memory;
            image = VK10.VK_NULL_HANDLE;
            memory = VK10.VK_NULL_HANDLE;
            encoder.queueForDestroy(() -> {
                if (retiredImage != VK10.VK_NULL_HANDLE) {
                    VK10.vkDestroyImage(device.vkDevice(), retiredImage, null);
                }
                if (retiredMemory != VK10.VK_NULL_HANDLE) {
                    VK10.vkFreeMemory(device.vkDevice(), retiredMemory, null);
                }
            });
        }

        private void destroy(VulkanDevice device) {
            if (image != VK10.VK_NULL_HANDLE) {
                VK10.vkDestroyImage(device.vkDevice(), image, null);
                image = VK10.VK_NULL_HANDLE;
            }
            if (memory != VK10.VK_NULL_HANDLE) {
                VK10.vkFreeMemory(device.vkDevice(), memory, null);
                memory = VK10.VK_NULL_HANDLE;
            }
        }

        @Override
        public String toString() {
            return "ImportedFrame{" + resourceId + '}';
        }
    }

    /**
     * Minecraft-device-owned copy of the last completed RT frame.
     *
     * <p>The exported provider image may be recycled immediately after its lease
     * completion is published. Keeping a separate image is therefore required;
     * retaining only the imported handle would race the provider's next write.</p>
     */
    private static final class StableFront implements AutoCloseable {
        private final VulkanGpuTexture texture;
        private final int width;
        private final int height;
        private long frameSequence = -1L;
        private boolean ready;

        private StableFront(VulkanGpuTexture texture, int width, int height) {
            this.texture = texture;
            this.width = width;
            this.height = height;
        }

        private static StableFront create(VulkanDevice device, int width, int height) {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("stable RT front extent must be positive");
            }
            GpuTexture created = device.createTexture(
                    "MCVulkanRT stable front",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC,
                    GpuFormat.RGBA8_UNORM,
                    width,
                    height,
                    1,
                    1
            );
            if (!(created instanceof VulkanGpuTexture vulkanTexture)) {
                created.close();
                throw new IllegalStateException("stable RT front is not a Vulkan image");
            }
            return new StableFront(vulkanTexture, width, height);
        }

        private boolean matches(int candidateWidth, int candidateHeight) {
            return width == candidateWidth && height == candidateHeight;
        }

        @Override
        public void close() {
            texture.close();
        }
    }

    private record FrameSignature(
            int width,
            int height,
            int format,
            int imageType,
            int tiling,
            int usage,
            int flags,
            int mipLevels,
            int arrayLayers,
            int sampleCount,
            int sharingMode,
            int producerQueueFamily,
            int memoryTypeIndex,
            long allocationSize,
            long allocationOffset,
            boolean dedicated
    ) {
        private static FrameSignature from(GpuFrameLease.FrameDescriptor descriptor) {
            return new FrameSignature(
                    descriptor.width(),
                    descriptor.height(),
                    descriptor.format().value(),
                    descriptor.imageType().value(),
                    descriptor.imageTiling().value(),
                    descriptor.imageUsage().value(),
                    descriptor.imageCreateFlags().value(),
                    descriptor.mipLevels(),
                    descriptor.arrayLayers(),
                    descriptor.sampleCount().value(),
                    descriptor.sharingMode().value(),
                    descriptor.producerQueueFamily().value(),
                    descriptor.memoryTypeIndex(),
                    descriptor.allocationSize(),
                    descriptor.allocationOffset(),
                    descriptor.dedicatedAllocation()
            );
        }
    }

    private record PendingCompletion(
            GpuFrameLease lease,
            CompletionSemaphore completion,
            long frameSequence
    ) {
        private PendingCompletion {
            Objects.requireNonNull(lease, "lease");
            Objects.requireNonNull(completion, "completion");
        }
    }

    private static final class CompletionSemaphore implements AutoCloseable {
        private final VulkanDevice device;
        private long semaphore;
        private long handle;

        private CompletionSemaphore(VulkanDevice device, long semaphore, long handle) {
            this.device = device;
            this.semaphore = semaphore;
            this.handle = handle;
        }

        private static CompletionSemaphore create(VulkanDevice device) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkExportSemaphoreCreateInfo exportInfo =
                        VkExportSemaphoreCreateInfo.calloc(stack)
                                .sType$Default()
                                .handleTypes(OPAQUE_WIN32_SEMAPHORE);
                VkSemaphoreCreateInfo createInfo = VkSemaphoreCreateInfo.calloc(stack)
                        .sType$Default()
                        .pNext(exportInfo.address());
                LongBuffer semaphoreResult = stack.longs(VK10.VK_NULL_HANDLE);
                checkVk(VK10.vkCreateSemaphore(
                        device.vkDevice(), createInfo, null, semaphoreResult
                ), "vkCreateSemaphore.rtCompletion");
                long semaphore = semaphoreResult.get(0);
                long handle = 0L;
                try {
                    VkSemaphoreGetWin32HandleInfoKHR handleInfo =
                            VkSemaphoreGetWin32HandleInfoKHR.calloc(stack)
                                    .sType$Default()
                                    .semaphore(semaphore)
                                    .handleType(OPAQUE_WIN32_SEMAPHORE);
                    PointerBuffer handleResult = stack.mallocPointer(1);
                    checkVk(KHRExternalSemaphoreWin32.vkGetSemaphoreWin32HandleKHR(
                            device.vkDevice(), handleInfo, handleResult
                    ), "vkGetSemaphoreWin32HandleKHR.rtCompletion");
                    handle = handleResult.get(0);
                    if (handle == 0L) {
                        throw new IllegalStateException(
                                "Vulkan exported a null RT completion handle"
                        );
                    }
                    CompletionSemaphore result = new CompletionSemaphore(
                            device, semaphore, handle
                    );
                    semaphore = VK10.VK_NULL_HANDLE;
                    handle = 0L;
                    return result;
                } finally {
                    if (handle != 0L) {
                        Win32Handles.closeChecked(handle, "unowned completion handle");
                    }
                    if (semaphore != VK10.VK_NULL_HANDLE) {
                        VK10.vkDestroySemaphore(device.vkDevice(), semaphore, null);
                    }
                }
            }
        }

        private long semaphore() {
            if (semaphore == VK10.VK_NULL_HANDLE) {
                throw new IllegalStateException("completion semaphore is detached");
            }
            return semaphore;
        }

        private long handle() {
            if (handle == 0L) {
                throw new IllegalStateException("completion handle is closed");
            }
            return handle;
        }

        private long detachSemaphore() {
            long result = semaphore();
            semaphore = VK10.VK_NULL_HANDLE;
            return result;
        }

        private void closeHandle() {
            if (handle == 0L) {
                return;
            }
            Win32Handles.closeChecked(handle, "RT completion handle");
            handle = 0L;
        }

        @Override
        public void close() {
            closeHandle();
            if (semaphore != VK10.VK_NULL_HANDLE) {
                // A non-detached semaphore never entered Minecraft's submission and
                // may therefore be destroyed immediately on the owner thread.
                VK10.vkDestroySemaphore(device.vkDevice(), semaphore, null);
                semaphore = VK10.VK_NULL_HANDLE;
            }
        }
    }

    private static final class Win32Handles {
        private static final long CLOSE_HANDLE =
                Kernel32.getLibrary().getFunctionAddress("CloseHandle");

        private Win32Handles() {
        }

        private static void closeChecked(long handle, String label) {
            if (handle == 0L) {
                return;
            }
            if (CLOSE_HANDLE == 0L || JNI.invokePI(handle, CLOSE_HANDLE) == 0) {
                throw new IllegalStateException(
                        "CloseHandle failed for " + label + ", Win32 error="
                                + WinBase.GetLastError()
                );
            }
        }
    }
}
