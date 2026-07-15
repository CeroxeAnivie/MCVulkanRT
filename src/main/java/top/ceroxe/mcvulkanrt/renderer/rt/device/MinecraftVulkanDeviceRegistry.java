package top.ceroxe.mcvulkanrt.renderer.rt.device;

import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.GpuDeviceBackend;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanPhysicalDevice;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.KHRBufferDeviceAddress;
import org.lwjgl.vulkan.KHRDeferredHostOperations;
import org.lwjgl.vulkan.KHRPipelineLibrary;
import org.lwjgl.vulkan.KHRRayTracingPipeline;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructureFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceBufferDeviceAddressFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceRayTracingPipelineFeaturesKHR;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocatorCreateInfo;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.mixin.accessor.GpuDeviceAccessor;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;

import java.util.List;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Owns the narrow hand-off from Minecraft's Vulkan bootstrap to the RT backend.
 *
 * <p>Vulkan resources belonging to different logical devices cannot share command
 * buffers, VMA allocations, images, or a swapchain. The old renderer created a
 * second device after Minecraft had already created its own device, which made an
 * OpenGL external-memory bridge the only possible presentation path. This registry
 * instead extends Minecraft's original device-create request and later exposes a
 * borrowed, non-owning view of that exact device to the RT backend.</p>
 */
public final class MinecraftVulkanDeviceRegistry {
    private static final List<String> REQUIRED_RT_EXTENSIONS = List.of(
            KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME,
            KHRRayTracingPipeline.VK_KHR_RAY_TRACING_PIPELINE_EXTENSION_NAME,
            KHRDeferredHostOperations.VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME,
            KHRPipelineLibrary.VK_KHR_PIPELINE_LIBRARY_EXTENSION_NAME,
            KHRBufferDeviceAddress.VK_KHR_BUFFER_DEVICE_ADDRESS_EXTENSION_NAME
    );
    private static final AtomicReference<CreatePlan> CREATE_PLAN = new AtomicReference<>();
    private static final AtomicReference<BorrowedDevice> BORROWED_DEVICE = new AtomicReference<>();

    private MinecraftVulkanDeviceRegistry() {
    }

    /** Called from the Minecraft {@code vkCreateDevice} argument hook. */
    public static VkDeviceCreateInfo extendDeviceCreateInfo(
            VkPhysicalDevice physicalDevice,
            VulkanPhysicalDevice minecraftPhysicalDevice,
            VkDeviceCreateInfo createInfo
    ) {
        Objects.requireNonNull(physicalDevice, "physicalDevice");
        Objects.requireNonNull(minecraftPhysicalDevice, "minecraftPhysicalDevice");
        Objects.requireNonNull(createInfo, "createInfo");
        /*
         * This hook executes inside VulkanBackend.createDevice's outer stack
         * frame. The extension-name array and pNext feature structs are read by
         * vkCreateDevice after this handler returns, so allocating them in a
         * nested push/pop frame would leave createInfo with dangling addresses.
         */
        MemoryStack stack = MemoryStack.stackGet();
        try {
            List<String> missing = REQUIRED_RT_EXTENSIONS.stream()
                    .filter(extension -> !minecraftPhysicalDevice.hasDeviceExtension(extension))
                    .toList();
            if (!missing.isEmpty()) {
                CREATE_PLAN.set(CreatePlan.rejected("missingExtensions=" + missing));
                return createInfo;
            }

            FeatureSupport support = queryFeatureSupport(stack, physicalDevice);
            if (!support.complete()) {
                CREATE_PLAN.set(CreatePlan.rejected("missingFeatures=" + support));
                return createInfo;
            }

            appendExtensions(stack, createInfo, REQUIRED_RT_EXTENSIONS);
            appendEnabledFeatureChain(stack, createInfo);
            DedicatedPresentQueue presentQueue = MinecraftFramePacingPolicy.asyncVulkanPresentEnabled()
                    ? appendDedicatedPresentQueue(stack, physicalDevice, minecraftPhysicalDevice, createInfo)
                    : DedicatedPresentQueue.unavailable("experimentalAsyncPresentDisabled");
            CreatePlan plan = CreatePlan.enabled(
                    physicalDevice.address(),
                    REQUIRED_RT_EXTENSIONS,
                    presentQueue
            );
            CREATE_PLAN.set(plan);
            MCVulkanRT.LOGGER.info("rt MC Vulkan device-create extension enabled: {}", plan.asLogFragment());
            return createInfo;
        } catch (RuntimeException | LinkageError ex) {
            CREATE_PLAN.set(CreatePlan.rejected(ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), "")));
            MCVulkanRT.LOGGER.error("rt MC Vulkan device-create extension rejected", ex);
            return createInfo;
        }
    }

    /** Called only after Minecraft's original {@code vkCreateDevice} has succeeded. */
    public static void recordMinecraftDevice(VkDevice device) {
        Objects.requireNonNull(device, "device");
        CreatePlan plan = CREATE_PLAN.get();
        if (plan == null || !plan.enabled() || plan.physicalDeviceAddress() != device.getPhysicalDevice().address()) {
            return;
        }
        MCVulkanRT.LOGGER.info(
                "rt MC Vulkan logical device created: deviceHandle=0x{}, physicalDevice=0x{}, extensions={}",
                Long.toHexString(device.address()),
                Long.toHexString(device.getPhysicalDevice().address()),
                plan.extensions()
        );
    }

    /** Keeps Minecraft's VMA allocator compatible with RT device-address buffers. */
    public static VmaAllocatorCreateInfo extendVmaAllocatorCreateInfo(VmaAllocatorCreateInfo createInfo) {
        Objects.requireNonNull(createInfo, "createInfo");
        CreatePlan plan = CREATE_PLAN.get();
        if (plan != null && plan.enabled()) {
            createInfo.flags(createInfo.flags() | Vma.VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT);
        }
        return createInfo;
    }

    /**
     * Returns the live Minecraft device only when it is the device extended by
     * the creation hook. The returned handles are borrowed: this class never
     * closes the device, its VMA allocator, or its queues.
     */
    public static BorrowedDevice requireBorrowedDevice() {
        BorrowedDevice existing = BORROWED_DEVICE.get();
        if (existing != null) {
            return existing;
        }
        CreatePlan plan = CREATE_PLAN.get();
        if (plan == null || !plan.enabled()) {
            throw new IllegalStateException("Minecraft Vulkan RT device was not enabled at vkCreateDevice: "
                    + (plan == null ? "noCreateHookEvidence" : plan.reason()));
        }
        GpuDevice gpuDevice = RenderSystem.tryGetDevice();
        if (gpuDevice == null) {
            throw new IllegalStateException("Minecraft RenderSystem device is not initialized");
        }
        GpuDeviceBackend backend = ((GpuDeviceAccessor) (Object) gpuDevice).mcvulkanrt$backend();
        if (!(backend instanceof VulkanDevice vulkanDevice)) {
            throw new IllegalStateException("Minecraft backend is not Vulkan: " + backend.getClass().getName());
        }
        VkDevice device = vulkanDevice.vkDevice();
        if (device.getPhysicalDevice().address() != plan.physicalDeviceAddress()) {
            throw new IllegalStateException("Minecraft Vulkan device physical-device mismatch: expected=0x"
                    + Long.toHexString(plan.physicalDeviceAddress()) + ", actual=0x"
                    + Long.toHexString(device.getPhysicalDevice().address()));
        }
        BorrowedDevice captured = new BorrowedDevice(
                device,
                device.getPhysicalDevice(),
                vulkanDevice.graphicsQueue().vkQueue(),
                vulkanDevice.graphicsQueue().queueFamilyIndex(),
                dedicatedPresentQueue(device, plan),
                plan.presentQueue().queueFamilyIndex(),
                vulkanDevice.computeQueue().vkQueue(),
                vulkanDevice.computeQueue().queueFamilyIndex(),
                vulkanDevice.vma(),
                api12OrNewer(device.getPhysicalDevice()),
                plan.extensions()
        );
        if (!BORROWED_DEVICE.compareAndSet(null, captured)) {
            return Objects.requireNonNull(BORROWED_DEVICE.get(), "borrowed device");
        }
        MCVulkanRT.LOGGER.info("rt borrowed Minecraft Vulkan ownership established: {}", captured.asLogFragment());
        return captured;
    }

    /** Returns the optional WSI-only queue created alongside Minecraft's graphics queue. */
    public static VkQueue dedicatedPresentQueue(VulkanDevice minecraftDevice) {
        Objects.requireNonNull(minecraftDevice, "minecraftDevice");
        CreatePlan plan = CREATE_PLAN.get();
        if (plan == null || !plan.enabled()
                || plan.physicalDeviceAddress() != minecraftDevice.vkDevice().getPhysicalDevice().address()) {
            return null;
        }
        return dedicatedPresentQueue(minecraftDevice.vkDevice(), plan);
    }

    /**
     * Returns whether device creation reserved a second queue for WSI.  This
     * is deliberately cheaper than retrieving a queue handle and is safe on
     * every render frame while deciding whether delayed acquire is legal.
     */
    public static boolean hasDedicatedPresentQueue(VulkanDevice minecraftDevice) {
        Objects.requireNonNull(minecraftDevice, "minecraftDevice");
        CreatePlan plan = CREATE_PLAN.get();
        return plan != null
                && plan.enabled()
                && plan.physicalDeviceAddress() == minecraftDevice.vkDevice().getPhysicalDevice().address()
                && plan.presentQueue().enabled();
    }

    private static FeatureSupport queryFeatureSupport(MemoryStack stack, VkPhysicalDevice physicalDevice) {
        VkPhysicalDeviceAccelerationStructureFeaturesKHR acceleration =
                VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(stack).sType$Default();
        VkPhysicalDeviceRayTracingPipelineFeaturesKHR rayTracing =
                VkPhysicalDeviceRayTracingPipelineFeaturesKHR.calloc(stack).sType$Default();
        VkPhysicalDeviceBufferDeviceAddressFeatures deviceAddress =
                VkPhysicalDeviceBufferDeviceAddressFeatures.calloc(stack).sType$Default();
        VkPhysicalDeviceFeatures2 features = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default();
        features.pNext(acceleration.address());
        acceleration.pNext(rayTracing.address());
        rayTracing.pNext(deviceAddress.address());
        VK11.vkGetPhysicalDeviceFeatures2(physicalDevice, features);
        return new FeatureSupport(
                acceleration.accelerationStructure(),
                rayTracing.rayTracingPipeline(),
                deviceAddress.bufferDeviceAddress()
        );
    }

    /**
     * Adds one WSI-only queue to Minecraft's existing graphics family.
     *
     * <p>Vulkan queues need external synchronization individually, not per
     * family. Minecraft's graphics submission remains on its original queue;
     * this extra same-family queue may wait on the completed per-image binary
     * semaphore and call {@code vkQueuePresentKHR} without stalling the render
     * thread. A different family would require image ownership transfers and
     * is deliberately not considered here.</p>
     */
    private static DedicatedPresentQueue appendDedicatedPresentQueue(
            MemoryStack stack,
            VkPhysicalDevice physicalDevice,
            VulkanPhysicalDevice minecraftPhysicalDevice,
            VkDeviceCreateInfo createInfo
    ) {
        var graphics = minecraftPhysicalDevice.graphicsQueueFamilyAndIndex();
        if (graphics == null) {
            return DedicatedPresentQueue.unavailable("minecraftHasNoGraphicsPresentQueue");
        }
        VkDeviceQueueCreateInfo.Buffer queues = createInfo.pQueueCreateInfos();
        if (queues == null) {
            return DedicatedPresentQueue.unavailable("missingMinecraftQueueCreateInfos");
        }
        VkDeviceQueueCreateInfo graphicsCreateInfo = null;
        for (int index = queues.position(); index < queues.limit(); index++) {
            VkDeviceQueueCreateInfo candidate = queues.get(index);
            if (candidate.queueFamilyIndex() == graphics.leftInt()) {
                graphicsCreateInfo = candidate;
                break;
            }
        }
        if (graphicsCreateInfo == null) {
            return DedicatedPresentQueue.unavailable("minecraftGraphicsFamilyNotRequested");
        }

        int familyCapacity = queueFamilyCapacity(stack, physicalDevice, graphics.leftInt());
        int requestedCount = graphicsCreateInfo.queueCount();
        if (requestedCount <= graphics.rightInt()) {
            return DedicatedPresentQueue.unavailable("minecraftGraphicsQueueIndexOutsideRequest");
        }
        if (requestedCount >= familyCapacity) {
            return DedicatedPresentQueue.unavailable(
                    "noFreeGraphicsQueue requested=" + requestedCount + ",capacity=" + familyCapacity
            );
        }

        java.nio.FloatBuffer priorities = stack.callocFloat(requestedCount + 1);
        for (int index = 0; index < requestedCount + 1; index++) {
            priorities.put(index, 1.0F);
        }
        /*
         * VkDeviceQueueCreateInfo is the ownership declaration, not merely a
         * priority-array descriptor.  vkGetDeviceQueue may only retrieve an
         * index that was included in this count.  Keeping the old count here
         * would make the later index-1 present queue outside the logical
         * device contract even though the priority buffer has room for it.
         */
        VkDeviceQueueCreateInfo.nqueueCount(graphicsCreateInfo.address(), requestedCount + 1);
        graphicsCreateInfo.pQueuePriorities(priorities);
        return DedicatedPresentQueue.enabled(graphics.leftInt(), requestedCount, familyCapacity);
    }

    private static int queueFamilyCapacity(MemoryStack stack, VkPhysicalDevice physicalDevice, int familyIndex) {
        java.nio.IntBuffer count = stack.callocInt(1);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physicalDevice, count, null);
        int families = count.get(0);
        if (familyIndex < 0 || familyIndex >= families) {
            throw new IllegalArgumentException("graphics queue family is outside physical-device properties: " + familyIndex);
        }
        VkQueueFamilyProperties.Buffer properties = VkQueueFamilyProperties.calloc(families, stack);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physicalDevice, count, properties);
        return properties.get(familyIndex).queueCount();
    }

    private static VkQueue dedicatedPresentQueue(VkDevice device, CreatePlan plan) {
        DedicatedPresentQueue requested = plan.presentQueue();
        if (!requested.enabled()) {
            return null;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer handle = stack.mallocPointer(1);
            VK10.vkGetDeviceQueue(device, requested.queueFamilyIndex(), requested.queueIndex(), handle);
            long address = handle.get(0);
            if (address == 0L) {
                throw new IllegalStateException("vkGetDeviceQueue returned null dedicated present queue");
            }
            return new VkQueue(address, device);
        }
    }

    private static boolean api12OrNewer(VkPhysicalDevice physicalDevice) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
            VK12.vkGetPhysicalDeviceProperties(physicalDevice, properties);
            return properties.apiVersion() >= VK12.VK_API_VERSION_1_2;
        }
    }

    private static void appendExtensions(MemoryStack stack, VkDeviceCreateInfo createInfo, List<String> required) {
        PointerBuffer current = createInfo.ppEnabledExtensionNames();
        int existingCount = current == null ? 0 : current.remaining();
        Set<String> names = new LinkedHashSet<>();
        if (current != null) {
            for (int index = current.position(); index < current.limit(); index++) {
                names.add(org.lwjgl.system.MemoryUtil.memUTF8(current.get(index)));
            }
        }
        names.addAll(required);
        if (names.size() == existingCount) {
            return;
        }
        PointerBuffer replacement = stack.mallocPointer(names.size());
        for (String name : names) {
            replacement.put(stack.UTF8(name));
        }
        replacement.flip();
        createInfo.ppEnabledExtensionNames(replacement);
    }

    private static void appendEnabledFeatureChain(MemoryStack stack, VkDeviceCreateInfo createInfo) {
        VkPhysicalDeviceAccelerationStructureFeaturesKHR acceleration =
                VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(stack).sType$Default().accelerationStructure(true);
        VkPhysicalDeviceRayTracingPipelineFeaturesKHR rayTracing =
                VkPhysicalDeviceRayTracingPipelineFeaturesKHR.calloc(stack).sType$Default().rayTracingPipeline(true);
        VkPhysicalDeviceBufferDeviceAddressFeatures deviceAddress =
                VkPhysicalDeviceBufferDeviceAddressFeatures.calloc(stack).sType$Default().bufferDeviceAddress(true);
        long previous = createInfo.pNext();
        createInfo.pNext(acceleration.address());
        acceleration.pNext(rayTracing.address());
        rayTracing.pNext(deviceAddress.address());
        deviceAddress.pNext(previous);
    }

    private static void check(int result, String operation) {
        if (result != VK12.VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with VkResult=" + result);
        }
    }

    private record FeatureSupport(boolean accelerationStructure, boolean rayTracingPipeline, boolean bufferDeviceAddress) {
        boolean complete() {
            return accelerationStructure && rayTracingPipeline && bufferDeviceAddress;
        }
    }

    private record CreatePlan(
            boolean enabled,
            long physicalDeviceAddress,
            List<String> extensions,
            DedicatedPresentQueue presentQueue,
            String reason
    ) {
        static CreatePlan enabled(
                long physicalDeviceAddress,
                List<String> extensions,
                DedicatedPresentQueue presentQueue
        ) {
            return new CreatePlan(true, physicalDeviceAddress, List.copyOf(extensions), presentQueue, "enabled");
        }

        static CreatePlan rejected(String reason) {
            return new CreatePlan(false, 0L, List.of(), DedicatedPresentQueue.unavailable("createRejected"), reason);
        }

        String asLogFragment() {
            return "mcVulkanRtCreate{enabled=" + enabled + ", physicalDevice=0x"
                    + Long.toHexString(physicalDeviceAddress) + ", extensions=" + extensions
                    + ", dedicatedPresentQueue=" + presentQueue.asLogFragment()
                    + ", reason=" + reason + "}";
        }
    }

    private record DedicatedPresentQueue(
            boolean enabled,
            int queueFamilyIndex,
            int queueIndex,
            int familyCapacity,
            String reason
    ) {
        static DedicatedPresentQueue enabled(int queueFamilyIndex, int queueIndex, int familyCapacity) {
            return new DedicatedPresentQueue(true, queueFamilyIndex, queueIndex, familyCapacity, "enabled");
        }

        static DedicatedPresentQueue unavailable(String reason) {
            return new DedicatedPresentQueue(false, -1, -1, 0, reason);
        }

        String asLogFragment() {
            return "{enabled=" + enabled + ",family=" + queueFamilyIndex + ",index=" + queueIndex
                    + ",capacity=" + familyCapacity + ",reason=" + reason + '}';
        }
    }

    public record BorrowedDevice(
            VkDevice device,
            VkPhysicalDevice physicalDevice,
            org.lwjgl.vulkan.VkQueue graphicsQueue,
            int graphicsQueueFamilyIndex,
            org.lwjgl.vulkan.VkQueue dedicatedPresentQueue,
            int dedicatedPresentQueueFamilyIndex,
            org.lwjgl.vulkan.VkQueue computeQueue,
            int computeQueueFamilyIndex,
            long allocator,
            boolean api12OrNewer,
            List<String> enabledRtExtensions
    ) {
        public BorrowedDevice {
            Objects.requireNonNull(device, "device");
            Objects.requireNonNull(physicalDevice, "physicalDevice");
            Objects.requireNonNull(graphicsQueue, "graphicsQueue");
            Objects.requireNonNull(computeQueue, "computeQueue");
            enabledRtExtensions = List.copyOf(enabledRtExtensions);
            if (allocator == 0L || graphicsQueueFamilyIndex < 0 || computeQueueFamilyIndex < 0
                    || (dedicatedPresentQueue != null && dedicatedPresentQueueFamilyIndex < 0)) {
                throw new IllegalArgumentException("invalid borrowed Minecraft Vulkan ownership");
            }
        }

        String asLogFragment() {
            return "mcVulkanBorrowed{device=0x" + Long.toHexString(device.address())
                    + ", physicalDevice=0x" + Long.toHexString(physicalDevice.address())
                    + ", graphicsQueue=0x" + Long.toHexString(graphicsQueue.address())
                    + ", queueFamily=" + graphicsQueueFamilyIndex
                    + ", dedicatedPresentQueue=" + (dedicatedPresentQueue == null ? "unavailable" : "0x" + Long.toHexString(dedicatedPresentQueue.address()))
                    + ", dedicatedPresentQueueFamily=" + dedicatedPresentQueueFamilyIndex
                    + ", computeQueue=0x" + Long.toHexString(computeQueue.address())
                    + ", computeQueueFamily=" + computeQueueFamilyIndex
                    + ", distinctComputeQueue=" + (graphicsQueue.address() != computeQueue.address())
                    + ", sameQueueFamily=" + (graphicsQueueFamilyIndex == computeQueueFamilyIndex)
                    + ", wsiOwner=" + (dedicatedPresentQueue == null ? "minecraftGraphicsQueue" : "dedicatedSameFamilyQueue")
                    + ", allocator=0x" + Long.toHexString(allocator)
                    + ", api12OrNewer=" + api12OrNewer
                    + ", extensions=" + enabledRtExtensions + "}";
        }
    }
}
