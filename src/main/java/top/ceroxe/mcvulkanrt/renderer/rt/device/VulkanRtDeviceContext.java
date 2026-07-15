package top.ceroxe.mcvulkanrt.renderer.rt.device;

import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtAccelerationStructure;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicBlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtFarFieldBlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionBlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtWorldTlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.device.interop.VulkanWin32ExternalMemoryProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.device.interop.VulkanWin32ExternalSemaphoreProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtSceneMaterialTable;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtRayTracingPipeline;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtRayTracingPipelineProperties;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.GuardedRtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.presentation.interop.OpenGlVulkanExternalMemoryProbe;
import top.ceroxe.mcvulkanrt.renderer.presentation.interop.OpenGlVulkanExternalSemaphoreProbe;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.CommandEncoderBackend;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vulkan.VulkanCommandEncoder;
import com.mojang.blaze3d.vulkan.VulkanGpuTexture;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.KHRBufferDeviceAddress;
import org.lwjgl.vulkan.KHRDeferredHostOperations;
import org.lwjgl.vulkan.KHRExternalMemory;
import org.lwjgl.vulkan.KHRExternalMemoryWin32;
import org.lwjgl.vulkan.KHRExternalSemaphore;
import org.lwjgl.vulkan.KHRExternalSemaphoreWin32;
import org.lwjgl.vulkan.KHRPipelineLibrary;
import org.lwjgl.vulkan.KHRRayTracingPipeline;
import org.lwjgl.vulkan.KHRShaderFloatControls;
import org.lwjgl.vulkan.KHRSpirv14;
import org.lwjgl.vulkan.VK;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkExternalImageFormatProperties;
import org.lwjgl.vulkan.VkExternalMemoryProperties;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageFormatProperties2;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceLayers;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkOffset3D;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructurePropertiesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructureFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceBufferDeviceAddressFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceExternalImageFormatInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceImageFormatInfo2;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkPhysicalDeviceRayTracingPipelineFeaturesKHR;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocatorCreateInfo;
import org.lwjgl.util.vma.VmaVulkanFunctions;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.diagnostics.RtMaterialDiagnostics;
import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.diagnostics.VulkanValidationFileLogger;
import top.ceroxe.mcvulkanrt.mixin.accessor.VulkanCommandEncoderAccessor;
import top.ceroxe.mcvulkanrt.mixin.accessor.CommandEncoderAccessor;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCommitPlan;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.SectionLifecycleFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtFirstFrontCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtSceneCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtAccelerationStructure;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicBlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicTlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionBlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtWorldTlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.device.MinecraftVulkanDeviceRegistry;
import top.ceroxe.mcvulkanrt.renderer.rt.device.RtCommandContext;
import top.ceroxe.mcvulkanrt.renderer.rt.device.RtGpuBuffer;
import top.ceroxe.mcvulkanrt.renderer.rt.device.RtGpuImage;
import top.ceroxe.mcvulkanrt.renderer.rt.device.RtResourceScope;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Native Vulkan device context for RTCore.
 *
 * <p>The production path borrows Minecraft's already-created Vulkan device,
 * graphics queue and VMA allocator. It owns only RT child resources. This is
 * required because a Vulkan image can only be copied into Minecraft's render
 * target when both images belong to the same {@code VkDevice}.</p>
 */
public final class VulkanRtDeviceContext implements GuardedRtCore.NativeBackend {
    private static final String APPLICATION_NAME = "MCVulkanRT";
    private static final String ENGINE_NAME = "MCVulkanRT-RTCore";
    private static final long BOOTSTRAP_BUFFER_BYTES = 4096L;
    private static final long INITIAL_WORLD_TLAS_BIND_LOGS = 4L;
    private static final long DEFAULT_WORLD_TLAS_STATUS_LOG_INTERVAL = 10_000L;
    private static final long INITIAL_WORLD_TLAS_DISPATCH_LOGS = 4L;
    private static final long DEFAULT_MAX_PENDING_FRAME_AGE_BEFORE_BUILD_MILLIS = 32L;
    private static final long DEFAULT_MIN_STREAMING_SCENE_BIND_INTERVAL_MILLIS = 16L;
    private static final long DEFAULT_MAX_STREAMING_SCENE_BIND_DEFERRALS = 4L;
    private static final long DEFAULT_IMMEDIATE_STREAMING_BIND_MAX_FACES = 100_000L;
    private static final long DEFAULT_INTERACTIVE_MUTATION_RADIUS_SECTIONS = 2L;
    private static final long DEFAULT_MAX_INTERACTIVE_MUTATION_SECTIONS = 12L;
    private static final long DEFAULT_FOREGROUND_FRAME_BUDGET_MICROS = 500L;
    /* Causality-only diagnostic threshold; normal frames never format this record. */
    private static final long SLOW_PRE_BUILD_DIAGNOSTIC_NANOS = 2_000_000L;
    private static final long SLOW_PRE_BUILD_DIAGNOSTIC_INTERVAL_NANOS = 1_000_000_000L;
    private static final ThreadMXBean THREAD_MX_BEAN = ManagementFactory.getThreadMXBean();
    private static final long DEFAULT_SCENE_CONVERGENCE_INTERVAL_MILLIS = 16L;
    private static final boolean TAKEOVER_FLIGHT_RECORDER_ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final String MAX_PENDING_FRAME_AGE_BEFORE_BUILD_MILLIS_PROPERTY =
            "mcvulkanrt.rt.scheduler.maxPendingFrameAgeBeforeBuildMillis";
    private static final String MIN_STREAMING_SCENE_BIND_INTERVAL_MILLIS_PROPERTY =
            "mcvulkanrt.rt.scheduler.minStreamingSceneBindIntervalMillis";
    private static final String MAX_STREAMING_SCENE_BIND_DEFERRALS_PROPERTY =
            "mcvulkanrt.rt.scheduler.maxStreamingSceneBindDeferrals";
    private static final String IMMEDIATE_STREAMING_BIND_MAX_FACES_PROPERTY =
            "mcvulkanrt.rt.scheduler.immediateStreamingBindMaxFaces";
    private static final String INTERACTIVE_MUTATION_RADIUS_SECTIONS_PROPERTY =
            "mcvulkanrt.rt.scheduler.interactiveMutationRadiusSections";
    private static final String MAX_INTERACTIVE_MUTATION_SECTIONS_PROPERTY =
            "mcvulkanrt.rt.scheduler.maxInteractiveMutationSections";
    private static final String FOREGROUND_FRAME_BUDGET_MICROS_PROPERTY =
            "mcvulkanrt.rt.scheduler.foregroundFrameBudgetMicros";
    private static final String SCENE_CONVERGENCE_INTERVAL_MILLIS_PROPERTY =
            "mcvulkanrt.rt.scheduler.sceneConvergenceIntervalMillis";
    private static final String WORLD_TLAS_STATUS_LOG_INTERVAL_PROPERTY =
            "mcvulkanrt.telemetry.worldTlasStatusLogInterval";
    private static final long WORLD_TLAS_STATUS_LOG_INTERVAL = positiveLongProperty(
            WORLD_TLAS_STATUS_LOG_INTERVAL_PROPERTY,
            DEFAULT_WORLD_TLAS_STATUS_LOG_INTERVAL
    );

    private final VkDevice device;
    private final VkPhysicalDevice physicalDevice;
    private final VkQueue frameQueue;
    private final VkQueue buildQueue;
    private final long allocator;
    private final RtCommandContext frameCommandContext;
    private final RtCommandContext buildCommandContext;
    private final RtCommandContext sectionBlasCommandContext;
    private final RtGpuBuffer bootstrapBuffer;
    private final RtAccelerationStructure bootstrapBlas;
    private final RtAccelerationStructure bootstrapTlas;
    private final RtSceneMaterialTable sceneMaterialTable;
    private final RtSectionBlasCache sectionBlasCache;
    private final RtDynamicBlasCache dynamicBlasCache;
    private final RtDynamicTlasCache dynamicTlasCache;
    private final RtWorldTlasCache worldTlasCache;
    private final RtRayTracingPipelineProperties rayTracingPipelineProperties;
    private final RtRayTracingPipeline rayTracingPipeline;
    private final String deviceName;
    private final int queueFamilyIndex;
    private final int requestedQueueCount;
    private final int accelerationStructureScratchAlignment;
    private final List<String> enabledExtensions;
    private final ExternalInteropSupport externalInteropSupport;
    private final VulkanWin32ExternalMemoryProbe.Result externalMemoryProbe;
    private final VulkanWin32ExternalSemaphoreProbe.Result externalSemaphoreProbe;
    private final long maxPendingFrameAgeBeforeBuildMillis =
            positiveLongProperty(
                    MAX_PENDING_FRAME_AGE_BEFORE_BUILD_MILLIS_PROPERTY,
                    DEFAULT_MAX_PENDING_FRAME_AGE_BEFORE_BUILD_MILLIS
            );
    private final long minStreamingSceneBindIntervalNanos =
            positiveLongProperty(
                    MIN_STREAMING_SCENE_BIND_INTERVAL_MILLIS_PROPERTY,
                    DEFAULT_MIN_STREAMING_SCENE_BIND_INTERVAL_MILLIS
            ) * 1_000_000L;
    private final long maxStreamingSceneBindDeferrals =
            positiveLongProperty(
                    MAX_STREAMING_SCENE_BIND_DEFERRALS_PROPERTY,
                    DEFAULT_MAX_STREAMING_SCENE_BIND_DEFERRALS
            );
    private final long immediateStreamingBindMaxFaces =
            positiveLongProperty(
                    IMMEDIATE_STREAMING_BIND_MAX_FACES_PROPERTY,
                    DEFAULT_IMMEDIATE_STREAMING_BIND_MAX_FACES
            );
    private final long interactiveMutationRadiusSections =
            positiveLongProperty(
                    INTERACTIVE_MUTATION_RADIUS_SECTIONS_PROPERTY,
                    DEFAULT_INTERACTIVE_MUTATION_RADIUS_SECTIONS
            );
    private final long maxInteractiveMutationSections =
            positiveLongProperty(
                    MAX_INTERACTIVE_MUTATION_SECTIONS_PROPERTY,
                    DEFAULT_MAX_INTERACTIVE_MUTATION_SECTIONS
            );
    private final long foregroundFrameBudgetNanos =
            positiveLongProperty(
                    FOREGROUND_FRAME_BUDGET_MICROS_PROPERTY,
                    DEFAULT_FOREGROUND_FRAME_BUDGET_MICROS
            ) * 1_000L;
    private final long sceneConvergenceIntervalNanos =
            positiveLongProperty(
                    SCENE_CONVERGENCE_INTERVAL_MILLIS_PROPERTY,
                    DEFAULT_SCENE_CONVERGENCE_INTERVAL_MILLIS
            ) * 1_000_000L;
    private PendingWorldSceneBind pendingWorldSceneBind;
    private PendingMaterialOnlyBind pendingMaterialOnlyBind;
    private PendingDynamicTlasBind pendingDynamicTlasBind;
    private DeferredWorldSceneBind deferredWorldSceneBind;
    private RtScenePublication publishedScene;
    private long latestViewRevision = -1L;
    private long asyncSceneBindSubmissions;
    private long asyncSceneBindCompletions;
    private long asyncSceneBindPollsNotReady;
    private long asyncSceneBindDescriptorDeferrals;
    private long asyncSceneBindReplacements;
    private long asyncMaterialOnlySubmissions;
    private long asyncMaterialOnlyCompletions;
    private long asyncMaterialOnlyPollsNotReady;
    private long asyncMaterialOnlyDescriptorDeferrals;
    private long asyncMaterialOnlySkippedNoBoundWorld;
    private long asyncMaterialOnlySkippedPendingWorldBind;
    private long asyncMaterialOnlySkippedUnchanged;
    private long deferredWorldSceneBinds;
    private long deferredWorldSceneBindDeferrals;
    private long submittedDeferredWorldSceneBinds;
    private long discardedDeferredWorldSceneBinds;
    private long coverageProtectedWorldSceneDiscards;
    private long streamingSceneBindIntervalDeferrals;
    private long nextStreamingSceneBindNanos;
    private boolean pendingInteractiveWorldSceneBindUrgency;
    private String pendingWorldTlasUrgencySource = "none";
    private long frameFirstBuildBudgetDeferrals;
    private long framePendingBuildBudgetDeferrals;
    private long foregroundFrameBudgetDeferrals;
    private long foregroundFrameFirstDispatches;
    private long foregroundFrameCoverageDeferrals;
    private long stableFrameFastPathDispatches;
    private long stableFramePendingGpuSkips;
    private long displayLaneDispatches;
    private long displayLaneConvergenceDeferrals;
    private long nextSceneConvergenceNanos;
    private long loggedWorldTlasBinds;
    private long lastLoggedWorldTlasDispatches;
    private long dynamicWorldTlasDispatchBlocks;
    private long lastObservedBlockMutationMarks;
    private long lastObservedChunkPacketReplacementMarks;
    private long lastObservedChunkSnapshotReplacements;
    private long lastObservedChunkUnloadMarks;
    private long lastObservedSectionSnapshotRemovals;
    private long lastObservedDynamicTopologyRevision;
    private long lastObservedDynamicGeometryRevision;
    private String lastDynamicWorldTlasDispatchBlockReason = "none";
    private long lastSlowPreBuildDiagnosticNanos;
    private long lastSlowPreBuildPolicyDiagnosticNanos;
    private final AcceptFrameTiming acceptFrameTiming = new AcceptFrameTiming();
    private long minecraftSameDevicePresentationCopies;
    private long minecraftSameDevicePresentationFailures;
    private long minecraftSameDevicePresentationWindowStartNanos;
    private long minecraftSameDevicePresentationWindowCopies;

    private VulkanRtDeviceContext(
            VkDevice device,
            VkPhysicalDevice physicalDevice,
            VkQueue frameQueue,
            VkQueue buildQueue,
            long allocator,
            RtCommandContext frameCommandContext,
            RtCommandContext buildCommandContext,
            RtCommandContext sectionBlasCommandContext,
            RtGpuBuffer bootstrapBuffer,
            RtAccelerationStructure bootstrapBlas,
            RtAccelerationStructure bootstrapTlas,
            RtSceneMaterialTable sceneMaterialTable,
            RtSectionBlasCache sectionBlasCache,
            RtDynamicBlasCache dynamicBlasCache,
            RtDynamicTlasCache dynamicTlasCache,
            RtWorldTlasCache worldTlasCache,
            RtRayTracingPipelineProperties rayTracingPipelineProperties,
            RtRayTracingPipeline rayTracingPipeline,
            String deviceName,
            int queueFamilyIndex,
            int requestedQueueCount,
            int accelerationStructureScratchAlignment,
            List<String> enabledExtensions,
            ExternalInteropSupport externalInteropSupport,
            VulkanWin32ExternalMemoryProbe.Result externalMemoryProbe,
            VulkanWin32ExternalSemaphoreProbe.Result externalSemaphoreProbe
    ) {
        this.device = Objects.requireNonNull(device, "device");
        this.physicalDevice = Objects.requireNonNull(physicalDevice, "physicalDevice");
        this.frameQueue = Objects.requireNonNull(frameQueue, "frameQueue");
        this.buildQueue = Objects.requireNonNull(buildQueue, "buildQueue");
        this.allocator = allocator;
        this.frameCommandContext = Objects.requireNonNull(frameCommandContext, "frameCommandContext");
        this.buildCommandContext = Objects.requireNonNull(buildCommandContext, "buildCommandContext");
        this.sectionBlasCommandContext = Objects.requireNonNull(
                sectionBlasCommandContext,
                "sectionBlasCommandContext"
        );
        this.bootstrapBuffer = Objects.requireNonNull(bootstrapBuffer, "bootstrapBuffer");
        this.bootstrapBlas = Objects.requireNonNull(bootstrapBlas, "bootstrapBlas");
        this.bootstrapTlas = Objects.requireNonNull(bootstrapTlas, "bootstrapTlas");
        this.sceneMaterialTable = Objects.requireNonNull(sceneMaterialTable, "sceneMaterialTable");
        this.sectionBlasCache = Objects.requireNonNull(sectionBlasCache, "sectionBlasCache");
        this.dynamicBlasCache = Objects.requireNonNull(dynamicBlasCache, "dynamicBlasCache");
        this.dynamicTlasCache = Objects.requireNonNull(dynamicTlasCache, "dynamicTlasCache");
        this.worldTlasCache = Objects.requireNonNull(worldTlasCache, "worldTlasCache");
        this.rayTracingPipelineProperties = Objects.requireNonNull(rayTracingPipelineProperties, "rayTracingPipelineProperties");
        this.rayTracingPipeline = Objects.requireNonNull(rayTracingPipeline, "rayTracingPipeline");
        this.publishedScene = RtScenePublication.bootstrap(
                bootstrapTlas,
                rayTracingPipeline.activeDescriptorGeneration()
        );
        this.deviceName = Objects.requireNonNull(deviceName, "deviceName");
        this.queueFamilyIndex = queueFamilyIndex;
        if (requestedQueueCount <= 0) {
            throw new IllegalArgumentException("requestedQueueCount must be positive");
        }
        this.requestedQueueCount = requestedQueueCount;
        this.accelerationStructureScratchAlignment = accelerationStructureScratchAlignment;
        this.enabledExtensions = List.copyOf(enabledExtensions);
        this.externalInteropSupport = Objects.requireNonNull(externalInteropSupport, "externalInteropSupport");
        this.externalMemoryProbe = Objects.requireNonNull(externalMemoryProbe, "externalMemoryProbe");
        this.externalSemaphoreProbe = Objects.requireNonNull(externalSemaphoreProbe, "externalSemaphoreProbe");
    }

    public static VulkanRtDeviceContext open(VulkanRtCapabilityProbe.Result capability, RtResourceScope parentScope) {
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(parentScope, "parentScope");
        MinecraftVulkanDeviceRegistry.BorrowedDevice minecraft =
                MinecraftVulkanDeviceRegistry.requireBorrowedDevice();
        RtResourceScope contextScope = new RtResourceScope();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDevice device = minecraft.device();
            VkPhysicalDevice physicalDevice = minecraft.physicalDevice();
            VkQueue frameQueue = minecraft.graphicsQueue();
            int queueFamilyIndex = minecraft.graphicsQueueFamilyIndex();
            VkQueue minecraftComputeQueue = minecraft.computeQueue();
            int minecraftComputeQueueFamilyIndex = minecraft.computeQueueFamilyIndex();
            long allocator = minecraft.allocator();
            int scratchAlignment = queryAccelerationStructureScratchAlignment(stack, physicalDevice);
            RtRayTracingPipelineProperties pipelineProperties =
                    RtRayTracingPipelineProperties.query(stack, physicalDevice);
            requireBootstrapStorageImageFormat(stack, physicalDevice);

            RtCommandContext.QueueSubmitLock queueLock = RtCommandContext.queueSubmitLock(frameQueue);
            RtCommandContext frameCommands = RtCommandContext.create(device, frameQueue, queueLock, queueFamilyIndex);
            contextScope.retain("borrowed-device RT frame command context", frameCommands);
            RtCommandContext buildCommands = RtCommandContext.create(device, frameQueue, queueLock, queueFamilyIndex);
            contextScope.retain("borrowed-device RT build command context", buildCommands);
            RtCommandContext sectionCommands = RtCommandContext.create(device, frameQueue, queueLock, queueFamilyIndex);
            contextScope.retain("borrowed-device RT section command context", sectionCommands);

            RtGpuBuffer bootstrapBuffer = RtGpuBuffer.createDeviceAddressBuffer(
                    device, allocator, BOOTSTRAP_BUFFER_BYTES, bootstrapBufferUsageFlags());
            contextScope.retain("borrowed-device RT bootstrap device-address buffer", bootstrapBuffer);
            RtAccelerationStructure bootstrapBlas = RtAccelerationStructure.buildBootstrapTriangleBlas(
                    device, allocator, buildCommands, scratchAlignment);
            contextScope.retain("borrowed-device RT bootstrap blas", bootstrapBlas);
            RtAccelerationStructure bootstrapTlas = RtAccelerationStructure.buildBootstrapTlas(
                    device, allocator, buildCommands, scratchAlignment, bootstrapBlas);
            contextScope.retain("borrowed-device RT bootstrap tlas", bootstrapTlas);
            RtSceneMaterialTable materialTable = new RtSceneMaterialTable(device, allocator);
            materialTable.upload(buildCommands, RtSceneMaterialTable.bootstrapSnapshot());
            contextScope.retain("borrowed-device RT scene material table", materialTable);
            RtSectionBlasCache sections = new RtSectionBlasCache(device, allocator, sectionCommands, scratchAlignment);
            contextScope.retain("borrowed-device RT section blas cache", sections);
            RtDynamicBlasCache dynamicBlas = new RtDynamicBlasCache(
                    device, allocator, buildCommands, scratchAlignment, bootstrapBlas.deviceAddress());
            contextScope.retain("borrowed-device RT dynamic blas cache", dynamicBlas);
            RtDynamicTlasCache dynamicTlas = new RtDynamicTlasCache(
                    device, allocator, buildCommands, scratchAlignment, bootstrapBlas.deviceAddress());
            contextScope.retain("borrowed-device RT dynamic tlas cache", dynamicTlas);
            RtWorldTlasCache worldTlas = new RtWorldTlasCache(
                    device, allocator, buildCommands, scratchAlignment, bootstrapBlas.deviceAddress());
            contextScope.retain("borrowed-device RT world tlas cache", worldTlas);
            RtRayTracingPipeline pipeline = RtRayTracingPipeline.create(
                    device,
                    physicalDevice,
                    allocator,
                    false,
                    false,
                    frameCommands,
                    bootstrapTlas,
                    materialTable,
                    pipelineProperties
            );
            contextScope.retain("borrowed-device RT ray tracing pipeline", pipeline);

            ExternalInteropSupport noOpenGlInterop = ExternalInteropSupport.unavailable(
                    false, false, false, false, "minecraftVulkanSameDevicePresentation");
            VulkanRtDeviceContext context = new VulkanRtDeviceContext(
                    device, physicalDevice, frameQueue, frameQueue, allocator,
                    frameCommands, buildCommands, sectionCommands,
                    bootstrapBuffer, bootstrapBlas, bootstrapTlas, materialTable,
                    sections, dynamicBlas, dynamicTlas, worldTlas, pipelineProperties, pipeline,
                    "Minecraft " + device.getPhysicalDevice().address(), queueFamilyIndex, 1, scratchAlignment,
                    minecraft.enabledRtExtensions(), noOpenGlInterop,
                    VulkanWin32ExternalMemoryProbe.Result.skipped("minecraftVulkanSameDevicePresentation"),
                    VulkanWin32ExternalSemaphoreProbe.Result.skipped("minecraftVulkanSameDevicePresentation")
            );
            contextScope.retain("pending world scene bind", context::closePendingWorldSceneBind);
            contextScope.retain("pending material-only bind", context::closePendingMaterialOnlyBind);
            contextScope.retain("pending dynamic TLAS bind", context::closePendingDynamicTlasBind);
            contextScope.retain("deferred world scene bind", context::closeDeferredWorldSceneBind);
            parentScope.retain("borrowed Minecraft Vulkan RT context", contextScope);
            MCVulkanRT.LOGGER.info("rt same-device Vulkan context opened: device=0x{}, queue=0x{}, allocator=0x{}",
                    Long.toHexString(device.address()), Long.toHexString(frameQueue.address()), Long.toHexString(allocator));
            MCVulkanRT.LOGGER.info(
                    "rt queue topology evidence: graphicsQueue=0x{}, graphicsFamily={}, computeQueue=0x{}, "
                            + "computeFamily={}, distinctQueue={}, sameFamily={}, rtDispatchQueue=graphics, "
                            + "crossQueueSync=notEnabled",
                    Long.toHexString(frameQueue.address()),
                    queueFamilyIndex,
                    Long.toHexString(minecraftComputeQueue.address()),
                    minecraftComputeQueueFamilyIndex,
                    frameQueue.address() != minecraftComputeQueue.address(),
                    queueFamilyIndex == minecraftComputeQueueFamilyIndex
            );
            return context;
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            contextScope.close();
            throw ex;
        }
    }

    /** Retained only for isolated diagnostics; production must use {@link #open}. */
    public static VulkanRtDeviceContext openIndependentUnsafe(VulkanRtCapabilityProbe.Result capability, RtResourceScope parentScope) {
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(parentScope, "parentScope");
        VulkanRtCapabilityProbe.DeviceReport preferred = capability.preferredDevice();
        if (preferred == null) {
            throw new IllegalStateException("capability result does not contain a hardware RT ready device");
        }

        RtResourceScope contextScope = new RtResourceScope();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VulkanInstanceHandle instanceHandle = createInstance(stack);
            VkInstance instance = instanceHandle.instance();
            contextScope.retain("vulkan instance", instanceHandle);

            SelectedPhysicalDevice physicalDevice = selectPhysicalDevice(stack, instance, preferred);
            SelectedQueueFamily queueFamily = selectQueueFamily(stack, physicalDevice.device());
            List<String> enabledExtensions = requiredDeviceExtensions(
                    physicalDevice.extensions(),
                    physicalDevice.properties().apiVersion()
            );
            int requestedQueueCount = requestedQueueCount(queueFamily.availableQueues());
            VkDevice device = createDevice(
                    stack,
                    physicalDevice.device(),
                    queueFamily.index(),
                    requestedQueueCount,
                    enabledExtensions
            );
            contextScope.retain("vulkan logical device", () -> closeDevice(device));

            VkQueue frameQueue = getDeviceQueue(stack, device, queueFamily.index(), 0);
            VkQueue buildQueue = requestedQueueCount > 1
                    ? getDeviceQueue(stack, device, queueFamily.index(), 1)
                    : frameQueue;

            int scratchAlignment = queryAccelerationStructureScratchAlignment(stack, physicalDevice.device());
            RtRayTracingPipelineProperties rayTracingPipelineProperties =
                    RtRayTracingPipelineProperties.query(stack, physicalDevice.device());
            requireBootstrapStorageImageFormat(stack, physicalDevice.device());
            ExternalInteropSupport externalInteropSupport = queryExternalInteropSupport(
                    stack,
                    physicalDevice.device(),
                    physicalDevice.properties().apiVersion(),
                    enabledExtensions
            );
            VulkanWin32ExternalMemoryProbe.Result externalMemoryProbe = runExternalMemoryProbe(
                    physicalDevice.device(),
                    device,
                    externalInteropSupport
            );
            VulkanWin32ExternalSemaphoreProbe.Result externalSemaphoreProbe = runExternalSemaphoreProbe(
                    physicalDevice.device(),
                    device,
                    externalInteropSupport
            );

            long allocator = createAllocator(
                    stack,
                    instance,
                    physicalDevice.device(),
                    device,
                    physicalDevice.properties().apiVersion()
            );
            contextScope.retain("vma allocator", () -> Vma.vmaDestroyAllocator(allocator));

            RtCommandContext.QueueSubmitLock frameQueueSubmitLock = RtCommandContext.queueSubmitLock(frameQueue);
            RtCommandContext.QueueSubmitLock buildQueueSubmitLock = buildQueue.address() == frameQueue.address()
                    ? frameQueueSubmitLock
                    : RtCommandContext.queueSubmitLock(buildQueue);
            RtCommandContext frameCommandContext = RtCommandContext.create(
                    device,
                    frameQueue,
                    frameQueueSubmitLock,
                    queueFamily.index()
            );
            contextScope.retain("rt frame command context", frameCommandContext);
            RtCommandContext buildCommandContext = RtCommandContext.create(
                    device,
                    buildQueue,
                    buildQueueSubmitLock,
                    queueFamily.index()
            );
            contextScope.retain("rt build command context", buildCommandContext);
            RtCommandContext sectionBlasCommandContext = RtCommandContext.create(
                    device,
                    buildQueue,
                    buildQueueSubmitLock,
                    queueFamily.index()
            );
            contextScope.retain("rt section BLAS command context", sectionBlasCommandContext);

            RtGpuBuffer bootstrapBuffer = RtGpuBuffer.createDeviceAddressBuffer(
                    device,
                    allocator,
                    BOOTSTRAP_BUFFER_BYTES,
                    bootstrapBufferUsageFlags()
            );
            contextScope.retain("rt bootstrap device-address buffer", bootstrapBuffer);

            RtAccelerationStructure bootstrapBlas = RtAccelerationStructure.buildBootstrapTriangleBlas(
                    device,
                    allocator,
                    buildCommandContext,
                    scratchAlignment
            );
            contextScope.retain("rt bootstrap blas", bootstrapBlas);
            RtAccelerationStructure bootstrapTlas = RtAccelerationStructure.buildBootstrapTlas(
                    device,
                    allocator,
                    buildCommandContext,
                    scratchAlignment,
                    bootstrapBlas
            );
            contextScope.retain("rt bootstrap tlas", bootstrapTlas);
            RtSceneMaterialTable sceneMaterialTable = new RtSceneMaterialTable(device, allocator);
            sceneMaterialTable.upload(buildCommandContext, RtSceneMaterialTable.bootstrapSnapshot());
            contextScope.retain("rt scene material table", sceneMaterialTable);
            RtSectionBlasCache sectionBlasCache = new RtSectionBlasCache(
                    device,
                    allocator,
                    sectionBlasCommandContext,
                    scratchAlignment
            );
            contextScope.retain("rt section blas cache", sectionBlasCache);
            RtDynamicBlasCache dynamicBlasCache = new RtDynamicBlasCache(
                    device,
                    allocator,
                    buildCommandContext,
                    scratchAlignment,
                    bootstrapBlas.deviceAddress()
            );
            contextScope.retain("rt dynamic blas cache", dynamicBlasCache);
            RtDynamicTlasCache dynamicTlasCache = new RtDynamicTlasCache(
                    device,
                    allocator,
                    buildCommandContext,
                    scratchAlignment,
                    bootstrapBlas.deviceAddress()
            );
            contextScope.retain("rt dynamic tlas cache", dynamicTlasCache);
            RtWorldTlasCache worldTlasCache = new RtWorldTlasCache(
                    device,
                    allocator,
                    buildCommandContext,
                    scratchAlignment,
                    bootstrapBlas.deviceAddress()
            );
            contextScope.retain("rt world tlas cache", worldTlasCache);
            RtRayTracingPipeline rayTracingPipeline = RtRayTracingPipeline.create(
                    device,
                    physicalDevice.device(),
                    allocator,
                    sharedPresentationReady(
                            externalInteropSupport.gpuInteropCandidate(),
                            externalMemoryProbe.successful(),
                            externalSemaphoreProbe.successful()
                    ),
                    externalInteropSupport.dedicatedOnly(),
                    frameCommandContext,
                    bootstrapTlas,
                    sceneMaterialTable,
                    rayTracingPipelineProperties
            );
            contextScope.retain("rt ray tracing pipeline", rayTracingPipeline);
            contextScope.retain("rt queues idle before native resource destroy", () -> {
                frameCommandContext.waitQueueIdle("vkQueueWaitIdle.frameCloseBarrier");
                if (buildQueue.address() != frameQueue.address()) {
                    buildCommandContext.waitQueueIdle("vkQueueWaitIdle.buildCloseBarrier");
                }
            });

            VulkanRtDeviceContext context = new VulkanRtDeviceContext(
                    device,
                    physicalDevice.device(),
                    frameQueue,
                    buildQueue,
                    allocator,
                    frameCommandContext,
                    buildCommandContext,
                    sectionBlasCommandContext,
                    bootstrapBuffer,
                    bootstrapBlas,
                    bootstrapTlas,
                    sceneMaterialTable,
                    sectionBlasCache,
                    dynamicBlasCache,
                    dynamicTlasCache,
                    worldTlasCache,
                    rayTracingPipelineProperties,
                    rayTracingPipeline,
                    physicalDevice.properties().deviceNameString(),
                    queueFamily.index(),
                    requestedQueueCount,
                    scratchAlignment,
                    enabledExtensions,
                    externalInteropSupport,
                    externalMemoryProbe,
                    externalSemaphoreProbe
            );
            contextScope.retain("pending world scene bind", context::closePendingWorldSceneBind);
            contextScope.retain("pending material-only bind", context::closePendingMaterialOnlyBind);
            contextScope.retain("pending dynamic TLAS bind", context::closePendingDynamicTlasBind);
            contextScope.retain("deferred world scene bind", context::closeDeferredWorldSceneBind);
            parentScope.retain("vulkan RT device context", contextScope);
            return context;
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            contextScope.close();
            throw ex;
        }
    }

    @Override
    public void acceptViewState(RendererViewState viewState) {
        RendererViewState acceptedViewState = Objects.requireNonNull(viewState, "viewState");
        latestViewRevision = acceptedViewState.revision();
        sectionBlasCache.acceptViewState(acceptedViewState);
    }

    @Override
    public void acceptFrameUpdate(RendererFrameUpdate update) {
        Objects.requireNonNull(update, "update");
        long acceptStartNanos = System.nanoTime();
        long stageStartNanos = acceptStartNanos;
        long detailStartNanos;
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        detailStartNanos = System.nanoTime();
        rayTracingPipeline.beginFrameCompletionPoll(update.frameState().sequence());
        acceptFrameTiming.framePoll.record(System.nanoTime() - detailStartNanos);
        if (update.hasDynamicSceneUpdate()) {
            detailStartNanos = System.nanoTime();
            rayTracingPipeline.acceptDynamicSceneUpdate(update.dynamicScene());
            acceptFrameTiming.dynamicPipelineIngest.record(System.nanoTime() - detailStartNanos);
            detailStartNanos = System.nanoTime();
            dynamicBlasCache.acceptDynamicScene(update.dynamicScene());
            acceptFrameTiming.dynamicBlasIngest.record(System.nanoTime() - detailStartNanos);
            acceptFrameTiming.recordDynamicLaneShadow(
                    publishedScene.worldTlas() != null,
                    worldTlasCache.boundDynamicRevision(),
                    worldTlasCache.boundDynamicTopologyRevision(),
                    worldTlasCache.boundDynamicGeometryRevision(),
                    dynamicBlasCache.revision(),
                    dynamicBlasCache.topologyRevision(),
                    dynamicBlasCache.geometryRevision()
            );
        }
        if (commitPlan.hasTerrainWork()) {
            detailStartNanos = System.nanoTime();
            sectionBlasCache.enqueue(
                    commitPlan.sectionMeshes(),
                    commitPlan.sectionContentRevisions(),
                    commitPlan.sectionSourceFlags(),
                    commitPlan.removedSections(),
                    commitPlan.fullResyncRequested()
            );
            acceptFrameTiming.sectionEnqueue.record(System.nanoTime() - detailStartNanos);
        }
        if (shouldPreserveCurrentWorldTlasForAcceptedTerrainUpdateWithConfiguredLimits(update)) {
            pendingInteractiveWorldSceneBindUrgency = true;
            pendingWorldTlasUrgencySource = "acceptedInteractiveTerrain";
        }
        acceptFrameTiming.ingest.record(System.nanoTime() - stageStartNanos);
        stageStartNanos = System.nanoTime();
        detailStartNanos = System.nanoTime();
        boolean worldSceneDescriptorsCanBeUpdated = rayTracingPipeline.canUpdateWorldSceneDescriptors();
        acceptFrameTiming.descriptorPoll.record(System.nanoTime() - detailStartNanos);
        detailStartNanos = System.nanoTime();
        releaseRetiredFrameBoundResourcesIfFrameIdle();
        acceptFrameTiming.preBuildRetirement.record(System.nanoTime() - detailStartNanos);
        if (tryDispatchDisplayLaneAndDeferConvergence(update, acceptStartNanos)) {
            finishAcceptStage(acceptFrameTiming.preBuild, stageStartNanos, acceptStartNanos);
            maybeLogSlowPreBuildDiagnostic(update);
            return;
        }
        detailStartNanos = System.nanoTime();
        completePendingWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
        boolean completedMaterialOnlyThisFrame =
                completePendingMaterialOnlyBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
        completePendingDynamicTlasBindIfReady(worldSceneDescriptorsCanBeUpdated);
        advanceDynamicTlasLane(worldSceneDescriptorsCanBeUpdated);
        acceptFrameTiming.pendingBindCompletion.record(System.nanoTime() - detailStartNanos);
        detailStartNanos = System.nanoTime();
        submitDeferredWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
        acceptFrameTiming.deferredBindSubmit.record(System.nanoTime() - detailStartNanos);
        if (textureCatalogRevisionOutranBoundMaterialSnapshot(publishedScene.materialSnapshot(), RtTextureCatalog.revision())) {
            detailStartNanos = System.nanoTime();
            submitMaterialOnlyUploadIfNeeded(update, rayTracingPipeline.canUpdateMaterialBuffersInPlace());
            completedMaterialOnlyThisFrame |= completePendingMaterialOnlyBindIfReady(
                    update,
                    rayTracingPipeline.canUpdateWorldSceneDescriptors()
            );
            acceptFrameTiming.textureCatchUp.record(System.nanoTime() - detailStartNanos);
        }
        detailStartNanos = System.nanoTime();
        releaseRetiredFrameBoundResourcesIfFrameIdle();
        acceptFrameTiming.preBuildRetirement.record(System.nanoTime() - detailStartNanos);
        detailStartNanos = System.nanoTime();
        boolean skipStableFrame = shouldSkipStableFrameWhileGpuFramePending(update);
        acceptFrameTiming.stableBackpressure.record(System.nanoTime() - detailStartNanos);
        if (skipStableFrame) {
            recordNativeDispatchDecision(update, "accept", "stableFrameGpuBackpressure");
            finishAcceptStage(acceptFrameTiming.preBuild, stageStartNanos, acceptStartNanos);
            maybeLogSlowPreBuildDiagnostic(update);
            return;
        }
        detailStartNanos = System.nanoTime();
        boolean stableFastPathDispatched = tryDispatchStableFrameFastPath(update);
        acceptFrameTiming.stableFastPath.record(System.nanoTime() - detailStartNanos);
        if (stableFastPathDispatched) {
            finishAcceptStage(acceptFrameTiming.preBuild, stageStartNanos, acceptStartNanos);
            maybeLogSlowPreBuildDiagnostic(update);
            return;
        }
        detailStartNanos = System.nanoTime();
        boolean allowPreBuildDispatch = shouldDispatchBeforeBuildBudget(update);
        acceptFrameTiming.preBuildPolicy.record(System.nanoTime() - detailStartNanos);
        detailStartNanos = System.nanoTime();
        boolean dispatchedBeforeBuildBudget = allowPreBuildDispatch && dispatchCurrentFrameIfReady(update);
        acceptFrameTiming.preBuildDispatch.record(System.nanoTime() - detailStartNanos);
        if (dispatchedBeforeBuildBudget) {
            foregroundFrameFirstDispatches++;
        } else if (!allowPreBuildDispatch) {
            foregroundFrameCoverageDeferrals++;
        }

        if (allowPreBuildDispatch && !worldSceneDescriptorsCanBeUpdated && !dispatchedBeforeBuildBudget) {
            detailStartNanos = System.nanoTime();
            worldSceneDescriptorsCanBeUpdated = rayTracingPipeline.canUpdateWorldSceneDescriptors();
            completePendingWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
            completedMaterialOnlyThisFrame |=
                    completePendingMaterialOnlyBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
            submitDeferredWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
            if (dispatchCurrentFrameIfReady(update)) {
                dispatchedBeforeBuildBudget = true;
            }
            acceptFrameTiming.preBuildRetry.record(System.nanoTime() - detailStartNanos);
        }
        acceptFrameTiming.preBuild.record(System.nanoTime() - stageStartNanos);
        maybeLogSlowPreBuildDiagnostic(update);
        stageStartNanos = System.nanoTime();

        detailStartNanos = System.nanoTime();
        if (shouldDeferBackgroundConvergence(update, acceptStartNanos, dispatchedBeforeBuildBudget)) {
            acceptFrameTiming.buildDeferPolicy.record(System.nanoTime() - detailStartNanos);
            framePendingBuildBudgetDeferrals++;
            releaseRetiredBlasesThroughProtectedRevisions();
            recordNativeDispatchDecision(update, "accept", "backgroundConvergenceDeferred");
            finishAcceptStage(acceptFrameTiming.buildBudget, stageStartNanos, acceptStartNanos);
            return;
        }
        acceptFrameTiming.buildDeferPolicy.record(System.nanoTime() - detailStartNanos);

        detailStartNanos = System.nanoTime();
        long remainingForegroundBudgetNanos = remainingForegroundBudgetNanos(acceptStartNanos);
        acceptFrameTiming.buildRemainingBudget.record(System.nanoTime() - detailStartNanos);
        detailStartNanos = System.nanoTime();
        sectionBlasCache.recordFirstFrontProgress(
                publishedScene.worldSectionKeys(),
                rayTracingPipeline.runtimeActivity()
        );
        acceptFrameTiming.buildFirstFront.record(System.nanoTime() - detailStartNanos);
        detailStartNanos = System.nanoTime();
        boolean firstWorldFrontPending =
                !sectionBlasCache.boundFrontCoversAuthoritativeForeground(publishedScene.worldSectionKeys());
        acceptFrameTiming.buildCoverage.record(System.nanoTime() - detailStartNanos);
        detailStartNanos = System.nanoTime();
        sectionBlasCache.processFrameBudget(
                remainingForegroundBudgetNanos,
                firstWorldFrontPending
        );
        acceptFrameTiming.buildSection.record(System.nanoTime() - detailStartNanos);
        detailStartNanos = System.nanoTime();
        if (foregroundBudgetExhausted(acceptStartNanos) && !shouldContinueForWorldTlasConvergence()) {
            acceptFrameTiming.buildPostSectionPolicy.record(System.nanoTime() - detailStartNanos);
            framePendingBuildBudgetDeferrals++;
            releaseRetiredBlasesThroughProtectedRevisions();
            recordNativeDispatchDecision(update, "accept", "foregroundBudgetExhaustedBeforeDynamicBuild");
            finishAcceptStage(acceptFrameTiming.buildBudget, stageStartNanos, acceptStartNanos);
            return;
        }
        acceptFrameTiming.buildPostSectionPolicy.record(System.nanoTime() - detailStartNanos);
        detailStartNanos = System.nanoTime();
        dynamicBlasCache.processFrameBudget();
        acceptFrameTiming.buildDynamic.record(System.nanoTime() - detailStartNanos);
        detailStartNanos = System.nanoTime();
        if (foregroundBudgetExhausted(acceptStartNanos)
                && !update.commitPlan().dynamicTlasGeometryContent()
                && !shouldContinueForWorldTlasConvergence()) {
            acceptFrameTiming.buildPostDynamicPolicy.record(System.nanoTime() - detailStartNanos);
            framePendingBuildBudgetDeferrals++;
            releaseRetiredBlasesThroughProtectedRevisions();
            recordNativeDispatchDecision(update, "accept", "foregroundBudgetExhaustedAfterDynamicBuild");
            finishAcceptStage(acceptFrameTiming.buildBudget, stageStartNanos, acceptStartNanos);
            return;
        }
        acceptFrameTiming.buildPostDynamicPolicy.record(System.nanoTime() - detailStartNanos);
        acceptFrameTiming.buildBudget.record(System.nanoTime() - stageStartNanos);
        stageStartNanos = System.nanoTime();
        worldSceneDescriptorsCanBeUpdated = rayTracingPipeline.canUpdateWorldSceneDescriptors();
        releaseRetiredFrameBoundResourcesIfFrameIdle();
        completePendingWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
        completedMaterialOnlyThisFrame |=
                completePendingMaterialOnlyBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
        submitDeferredWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
        releaseRetiredFrameBoundResourcesIfFrameIdle();
        worldSceneDescriptorsCanBeUpdated =
                worldSceneDescriptorsCanBeUpdated
                        && pendingWorldSceneBind == null
                        && pendingMaterialOnlyBind == null
                        && deferredWorldSceneBind == null;
        boolean forceCurrentWorldTlas = consumeWorldTlasUrgency(update);
        if (forceCurrentWorldTlas && update.commitPlan().hasTerrainWork()) {
            pendingInteractiveWorldSceneBindUrgency = true;
            pendingWorldTlasUrgencySource = "consumedInteractiveTerrain";
        }
        boolean forceWorldSceneBind = shouldSubmitUrgentWorldSceneBind(
                forceCurrentWorldTlas,
                pendingInteractiveWorldSceneBindUrgency,
                pendingWorldSceneBind != null
        );
        if (forceWorldSceneBind && deferredWorldSceneBind != null) {
            submitDeferredWorldSceneBindIfReady(
                    update,
                    rayTracingPipeline.canUpdateWorldSceneDescriptors(),
                    true
            );
            worldSceneDescriptorsCanBeUpdated = rayTracingPipeline.canUpdateWorldSceneDescriptors()
                    && pendingWorldSceneBind == null
                    && pendingMaterialOnlyBind == null
                    && deferredWorldSceneBind == null;
        }
        acceptFrameTiming.postBuild.record(System.nanoTime() - stageStartNanos);
        stageStartNanos = System.nanoTime();
        RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas =
                shouldRunWorldTlasScheduler(pendingWorldSceneBind != null, deferredWorldSceneBind != null)
                        ? worldTlasCache.processFrameBudget(
                        sectionBlasCache,
                        dynamicBlasCache,
                        update.backlogSnapshot(),
                        worldSceneDescriptorsCanBeUpdated,
                        forceWorldSceneBind,
                        pendingWorldTlasUrgencySource
                        )
                        : null;
        acceptFrameTiming.worldTlasScheduler.record(System.nanoTime() - stageStartNanos);
        detailStartNanos = System.nanoTime();
        if (updatedWorldTlas != null) {
            bindWorldTlasForRtDispatch(
                    updatedWorldTlas,
                    update,
                    forceWorldSceneBind,
                    worldSceneDescriptorsCanBeUpdated
            );
            releaseRetiredFrameBoundResourcesIfFrameIdle();
        } else if (!completedMaterialOnlyThisFrame) {
            submitMaterialOnlyUploadIfNeeded(update, rayTracingPipeline.canUpdateMaterialBuffersInPlace());
        }
        acceptFrameTiming.worldTlasBind.record(System.nanoTime() - detailStartNanos);
        acceptFrameTiming.worldTlas.record(System.nanoTime() - stageStartNanos);
        stageStartNanos = System.nanoTime();
        releaseRetiredBlasesThroughProtectedRevisions();

        if (!dispatchedBeforeBuildBudget) {
            dispatchCurrentFrameIfReady(update);
        }
        finishAcceptStage(acceptFrameTiming.dispatch, stageStartNanos, acceptStartNanos);
    }

    private void finishAcceptStage(NanoTiming stage, long stageStartNanos, long acceptStartNanos) {
        stage.record(System.nanoTime() - stageStartNanos);
        acceptFrameTiming.total.record(System.nanoTime() - acceptStartNanos);
        acceptFrameTiming.maybeLogSmokeWindow();
    }

    /**
     * Emits one bounded causality vector only after the already-measured
     * pre-build stage breaches its high-FPS budget. This keeps normal frames
     * allocation- and I/O-free while making a real client stall attributable
     * to bind completion, dynamic descriptors, or dispatch policy rather than
     * inferring a cause from an aggregate counter.
     */
    private void maybeLogSlowPreBuildDiagnostic(RendererFrameUpdate update) {
        long preBuildNanos = acceptFrameTiming.preBuild.lastMicros * 1_000L;
        if (preBuildNanos < SLOW_PRE_BUILD_DIAGNOSTIC_NANOS) {
            return;
        }
        long now = System.nanoTime();
        if (now - lastSlowPreBuildDiagnosticNanos < SLOW_PRE_BUILD_DIAGNOSTIC_INTERVAL_NANOS) {
            return;
        }
        lastSlowPreBuildDiagnosticNanos = now;
        RtCore.RuntimeActivity activity = rayTracingPipeline.runtimeActivity();
        RtSceneReadiness readiness = observedSceneReadiness();
        MCVulkanRT.LOGGER.info(
                "rt pre-build budget breach: frameSequence={}, preBuildUs={}, detailUs={pendingBind={}, deferredBind={}, textureCatchUp={}, stableBackpressure={}, stableFastPath={}, policy={}, dispatch={}, retry={}}, pending={world={}, material={}, dynamic={}, deferred={}}, descriptorsReady={}, framePending={}, dynamic={revision={}, topology={}, transform={}, geometry={}, material={}, boundMaterial={}}, scene={builtCurrent={}, pendingSections={}, pendingTriangles={}, observedSections={}, builtSections={}}",
                update.frameState().sequence(),
                acceptFrameTiming.preBuild.lastMicros,
                acceptFrameTiming.pendingBindCompletion.lastMicros,
                acceptFrameTiming.deferredBindSubmit.lastMicros,
                acceptFrameTiming.textureCatchUp.lastMicros,
                acceptFrameTiming.stableBackpressure.lastMicros,
                acceptFrameTiming.stableFastPath.lastMicros,
                acceptFrameTiming.preBuildPolicy.lastMicros,
                acceptFrameTiming.preBuildDispatch.lastMicros,
                acceptFrameTiming.preBuildRetry.lastMicros,
                pendingWorldSceneBind != null,
                pendingMaterialOnlyBind != null,
                pendingDynamicTlasBind != null,
                deferredWorldSceneBind != null,
                rayTracingPipeline.canUpdateWorldSceneDescriptors(),
                activity.pendingFrame(),
                dynamicBlasCache.revision(),
                dynamicBlasCache.topologyRevision(),
                dynamicBlasCache.transformRevision(),
                dynamicBlasCache.geometryRevision(),
                dynamicBlasCache.materialRevision(),
                publishedScene.dynamicMaterialRevision(),
                readiness.builtRevisionIsCurrent(),
                readiness.pendingRtSectionBuilds(),
                readiness.pendingRtTriangles(),
                readiness.observedSectionInstances(),
                readiness.builtSectionInstances()
        );
    }

    private long remainingForegroundBudgetNanos(long acceptStartNanos) {
        long elapsed = System.nanoTime() - acceptStartNanos;
        if (elapsed >= foregroundFrameBudgetNanos) {
            return 1L;
        }
        return foregroundFrameBudgetNanos - elapsed;
    }

    private boolean foregroundBudgetExhausted(long acceptStartNanos) {
        return System.nanoTime() - acceptStartNanos >= foregroundFrameBudgetNanos;
    }

    private boolean shouldContinueForWorldTlasConvergence() {
        RtSceneReadiness readiness = observedSceneReadiness();
        long observedMaterialRevision = worldTlasCache.latestObservedSectionMaterialRevision();
        return shouldContinueForWorldTlasConvergence(
                readiness,
                pendingWorldSceneBind != null,
                deferredWorldSceneBind != null,
                observedMaterialRevision >= 0L
                        && sectionMaterialRevisionOutranBoundSnapshot(
                        observedMaterialRevision,
                        publishedScene.materialSnapshot()
                )
        );
    }

    static boolean shouldContinueForWorldTlasConvergence(
            RtSceneReadiness readiness,
            boolean pendingWorldSceneBindPresent,
            boolean deferredWorldSceneBindPresent
    ) {
        return shouldContinueForWorldTlasConvergence(
                readiness,
                pendingWorldSceneBindPresent,
                deferredWorldSceneBindPresent,
                false
        );
    }

    static boolean shouldContinueForWorldTlasConvergence(
            RtSceneReadiness readiness,
            boolean pendingWorldSceneBindPresent,
            boolean deferredWorldSceneBindPresent,
            boolean materialRevisionPending
    ) {
        Objects.requireNonNull(readiness, "readiness");
        if (pendingWorldSceneBindPresent || deferredWorldSceneBindPresent || materialRevisionPending) {
            return true;
        }
        if (readiness.observedSectionInstances() <= 0) {
            return false;
        }
        if (!readiness.worldTlasReady()) {
            return true;
        }
        if (!readiness.builtRevisionIsCurrent()) {
            return true;
        }
        return readiness.builtSectionInstances() < readiness.observedSectionInstances();
    }

    static boolean sectionMaterialRevisionOutranBoundSnapshot(
            long sectionMaterialRevision,
            RtSceneMaterialTable.Snapshot boundMaterialSnapshot
    ) {
        Objects.requireNonNull(boundMaterialSnapshot, "boundMaterialSnapshot");
        if (sectionMaterialRevision < 0L) {
            throw new IllegalArgumentException("sectionMaterialRevision must not be negative");
        }
        return boundMaterialSnapshot.sectionCount() > 0
                && sectionMaterialRevision > boundMaterialSnapshot.revision();
    }

    static boolean shouldRunWorldTlasScheduler(
            boolean pendingWorldSceneBindPresent,
            boolean deferredWorldSceneBindPresent
    ) {
        return !pendingWorldSceneBindPresent && !deferredWorldSceneBindPresent;
    }

    static boolean shouldRunDynamicTlasScheduler(boolean pendingDynamicTlasBindPresent) {
        return !pendingDynamicTlasBindPresent;
    }

    static boolean initialWorldFrontBuildReady(
            boolean currentWorldTlasPresent,
            boolean authoritativeViewEstablished,
            boolean authoritativeForegroundEstablished,
            boolean foregroundCoverageIncomplete
    ) {
        return currentWorldTlasPresent
                || !authoritativeViewEstablished
                || (authoritativeForegroundEstablished && !foregroundCoverageIncomplete);
    }

    private boolean tryDispatchStableFrameFastPath(RendererFrameUpdate update) {
        /*
         * Once the world scene is current, most high-FPS camera frames only need
         * a fresh frame-state/dynamic SSBO dispatch. Re-entering the BLAS/TLAS
         * scheduler on those frames duplicates work that UE-style GPUScene paths
         * keep behind dirty-resource gates, and it was visible as fixed
         * frame-end CPU cost during camera motion.
         */
        if (!shouldEvaluateStableFramePath(update.commitPlan().hasTerrainWork())
                || !isStableFrameFastPathEligible(update, sceneReadiness())) {
            return false;
        }
        if (!dispatchCurrentFrameIfReady(update)) {
            return false;
        }
        stableFrameFastPathDispatches++;
        return true;
    }

    private boolean tryDispatchDisplayLaneAndDeferConvergence(
            RendererFrameUpdate update,
            long acceptStartNanos
    ) {
        long now = System.nanoTime();
        DisplayLaneDecision decision = classifyDisplayLane(
                displayLaneTerrainSafe(update),
                publishedScene.worldTlas() != null,
                pendingInteractiveWorldSceneBindUrgency,
                pendingWorldSceneBind != null,
                pendingMaterialOnlyBind != null,
                deferredWorldSceneBind != null,
                worldTlasCache.boundDynamicTopologyRevision(),
                dynamicBlasCache.topologyRevision(),
                worldTlasCache.boundDynamicGeometryRevision(),
                dynamicBlasCache.geometryRevision(),
                now,
                nextSceneConvergenceNanos
        );
        if (decision != DisplayLaneDecision.ELIGIBLE) {
            acceptFrameTiming.recordDisplayLaneDecision(decision);
            if (now >= nextSceneConvergenceNanos) {
                nextSceneConvergenceNanos = now + sceneConvergenceIntervalNanos;
            }
            return false;
        }
        if (!dispatchCurrentFrameIfReadyAllowingBoundDynamicGeneration(update)) {
            acceptFrameTiming.recordDisplayLaneDecision(DisplayLaneDecision.DISPATCH_REJECTED);
            return false;
        }
        acceptFrameTiming.recordDisplayLaneDecision(DisplayLaneDecision.ELIGIBLE);
        acceptFrameTiming.recordDisplayLaneDispatchAndDeferral();
        displayLaneDispatches++;
        displayLaneConvergenceDeferrals++;
        acceptFrameTiming.displayLane.record(System.nanoTime() - acceptStartNanos);
        return true;
    }

    static boolean displayLaneEligible(
            boolean terrainSafe,
            boolean hasBoundWorld,
            boolean interactiveUrgency,
            boolean pendingWorldBind,
            boolean pendingMaterialBind,
            boolean deferredWorldBind,
            long boundTopologyRevision,
            long currentTopologyRevision,
            long boundGeometryRevision,
            long currentGeometryRevision,
            long nowNanos,
            long nextConvergenceNanos
    ) {
        return classifyDisplayLane(
                terrainSafe,
                hasBoundWorld,
                interactiveUrgency,
                pendingWorldBind,
                pendingMaterialBind,
                deferredWorldBind,
                boundTopologyRevision,
                currentTopologyRevision,
                boundGeometryRevision,
                currentGeometryRevision,
                nowNanos,
                nextConvergenceNanos
        ) == DisplayLaneDecision.ELIGIBLE;
    }

    static DisplayLaneDecision classifyDisplayLane(
            boolean terrainSafe,
            boolean hasBoundWorld,
            boolean interactiveUrgency,
            boolean pendingWorldBind,
            boolean pendingMaterialBind,
            boolean deferredWorldBind,
            long boundTopologyRevision,
            long currentTopologyRevision,
            long boundGeometryRevision,
            long currentGeometryRevision,
            long nowNanos,
            long nextConvergenceNanos
    ) {
        if (!terrainSafe) {
            return DisplayLaneDecision.TERRAIN_UNSAFE;
        }
        if (!hasBoundWorld) {
            return DisplayLaneDecision.NO_BOUND_WORLD;
        }
        if (interactiveUrgency) {
            return DisplayLaneDecision.INTERACTIVE_URGENCY;
        }
        if (pendingWorldBind || pendingMaterialBind || deferredWorldBind) {
            return DisplayLaneDecision.PENDING_SCENE_BIND;
        }
        if (nowNanos >= nextConvergenceNanos) {
            return DisplayLaneDecision.CADENCE_EXPIRED;
        }
        return DisplayLaneDecision.ELIGIBLE;
    }

    enum DisplayLaneDecision {
        ELIGIBLE,
        TERRAIN_UNSAFE,
        NO_BOUND_WORLD,
        INTERACTIVE_URGENCY,
        PENDING_SCENE_BIND,
        TOPOLOGY_MISMATCH,
        GEOMETRY_MISMATCH,
        CADENCE_EXPIRED,
        DISPATCH_REJECTED
    }

    static boolean displayLaneTerrainSafe(RendererFrameUpdate update) {
        Objects.requireNonNull(update, "update");
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        if (!commitPlan.hasTerrainWork()) {
            return true;
        }
        SceneUpdateBatch batch = update.batch();
        return !commitPlan.fullResyncRequested()
                && commitPlan.removedSections().isEmpty()
                && commitPlan.unloadedChunks().isEmpty()
                && !batch.hasBatchSectionRemovalSource()
                && !batch.hasBatchBlockMutationSource()
                && batch.hasBatchChunkStreamingSource();
    }

    private boolean shouldSkipStableFrameWhileGpuFramePending(RendererFrameUpdate update) {
        /*
         * Mirror UE's bounded RHI-frame overlap: pending work is normal until
         * the configured submission window or resident output ring is full.
         * Only a genuinely saturated queue may bypass the full scene scheduler.
         */
        if (!shouldEvaluateStableFramePath(update.commitPlan().hasTerrainWork())
                || !isStableFrameFastPathEligible(update, sceneReadiness())) {
            return false;
        }
        RtCore.RuntimeActivity activity = rayTracingPipeline.runtimeActivity();
        if (!shouldApplyStableFrameSubmissionBackpressure(
                rayTracingPipeline.hasFrameSubmissionCapacity(),
                activity.pendingFrame(),
                activity.pendingFrameAgeMillis(),
                maxPendingFrameAgeBeforeBuildMillis
        )) {
            return false;
        }
        stableFramePendingGpuSkips++;
        return true;
    }

    /** Dirty terrain frames belong to the scene scheduler, never the stable-frame path. */
    static boolean shouldEvaluateStableFramePath(boolean terrainWork) {
        return !terrainWork;
    }

    static boolean shouldApplyStableFrameSubmissionBackpressure(
            boolean hasSubmissionCapacity,
            boolean pendingFrame,
            long pendingFrameAgeMillis,
            long maxPendingFrameAgeBeforeBuildMillis
    ) {
        if (pendingFrameAgeMillis < 0L || maxPendingFrameAgeBeforeBuildMillis < 0L) {
            throw new IllegalArgumentException("pending frame ages must not be negative");
        }
        return !hasSubmissionCapacity
                && pendingFrame
                && pendingFrameAgeMillis < maxPendingFrameAgeBeforeBuildMillis;
    }

    private boolean isStableFrameFastPathEligible(RendererFrameUpdate update, RtSceneReadiness readiness) {
        Objects.requireNonNull(update, "update");
        Objects.requireNonNull(readiness, "readiness");
        if (update.commitPlan().hasTerrainWork()) {
            return false;
        }
        if (!RtSceneReadiness.READY_REASON.equals(readiness.frameDispatchBlockReason(update.backlogSnapshot()))) {
            return false;
        }
        if (pendingInteractiveWorldSceneBindUrgency
                || pendingWorldSceneBind != null
                || pendingMaterialOnlyBind != null
                || deferredWorldSceneBind != null) {
            return false;
        }
        if (dynamicBlasCache.hasPendingBuild()) {
            return false;
        }
        if (sectionMaterialRevisionOutranBoundSnapshot(
                sectionBlasCache.snapshotTlasBuildStats().materialRevision(),
                publishedScene.materialSnapshot()
        ) || dynamicBlasCache.materialRevision() != publishedScene.dynamicMaterialRevision()
                || textureCatalogRevisionOutranBoundMaterialSnapshot(
                publishedScene.materialSnapshot(),
                RtTextureCatalog.revision()
        )) {
            return false;
        }
        return worldTlasCache.boundDynamicRevisionIsCurrent(dynamicBlasCache.revision())
                && rayTracingPipeline.canUpdateWorldSceneDescriptors();
    }

    static boolean textureCatalogRevisionOutranBoundMaterialSnapshot(
            RtSceneMaterialTable.Snapshot boundMaterialSnapshot,
            long textureCatalogRevision
    ) {
        Objects.requireNonNull(boundMaterialSnapshot, "boundMaterialSnapshot");
        if (textureCatalogRevision < 0L) {
            throw new IllegalArgumentException("textureCatalogRevision must not be negative");
        }
        return boundMaterialSnapshot.sectionCount() > 0
                && textureCatalogRevision > boundMaterialSnapshot.textureSnapshot().revision();
    }

    static boolean shouldDispatchBeforeBuildBudget(RendererFrameUpdate update, RtSceneReadiness readiness) {
        Objects.requireNonNull(update, "update");
        Objects.requireNonNull(readiness, "readiness");
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        if (!commitPlan.hasTerrainWork()) {
            return true;
        }
        SceneUpdateBatch batch = update.batch();
        if (commitPlan.fullResyncRequested()) {
            return false;
        }
        boolean removalOrUnload = !commitPlan.removedSections().isEmpty()
                || !commitPlan.unloadedChunks().isEmpty()
                || batch.hasBatchSectionRemovalSource();
        if (removalOrUnload) {
            return isBoundWorldTlasSafeForForegroundStreaming(update, readiness);
        }
        return !batch.hasBatchBlockMutationSource() || batch.hasBatchChunkStreamingSource();
    }

    private boolean shouldDispatchBeforeBuildBudget(RendererFrameUpdate update) {
        Objects.requireNonNull(update, "update");
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return shouldDispatchBeforeBuildBudgetWithoutDiagnostics(update);
        }

        long wallStartNanos = System.nanoTime();
        long cpuStartNanos = currentThreadCpuTimeNanos();
        boolean requiresReadiness = preBuildDispatchRequiresReadiness(update);
        long preconditionNanos = System.nanoTime();
        if (!requiresReadiness) {
            return shouldDispatchBeforeBuildBudgetWithoutDiagnostics(update);
        }
        RtSceneReadiness readiness = observedSceneReadiness();
        long readinessNanos = System.nanoTime();
        boolean dispatch = shouldDispatchBeforeBuildBudget(update, readiness);
        long decisionNanos = System.nanoTime();
        maybeLogSlowPreBuildPolicyDiagnostic(
                update,
                readiness,
                dispatch,
                preconditionNanos - wallStartNanos,
                readinessNanos - preconditionNanos,
                decisionNanos - readinessNanos,
                decisionNanos - wallStartNanos,
                cpuDurationNanos(cpuStartNanos, currentThreadCpuTimeNanos())
        );
        return dispatch;
    }

    private boolean shouldDispatchBeforeBuildBudgetWithoutDiagnostics(RendererFrameUpdate update) {
        if (!preBuildDispatchRequiresReadiness(update)) {
            RendererFrameCommitPlan commitPlan = update.commitPlan();
            if (!commitPlan.hasTerrainWork()) {
                return true;
            }
            if (commitPlan.fullResyncRequested()) {
                return false;
            }
            SceneUpdateBatch batch = update.batch();
            return !batch.hasBatchBlockMutationSource() || batch.hasBatchChunkStreamingSource();
        }
        /*
         * Removal batches are common while the scheduler snapshots BLAS and
         * material state.  This policy needs the last committed coverage fact,
         * not a synchronous refresh that can contend with that transaction.
        */
        return shouldDispatchBeforeBuildBudget(update, observedSceneReadiness());
    }

    /**
     * A policy decision must be CPU-only and sub-microsecond in the steady
     * state.  When a smoke frame says otherwise, distinguish actual CPU work
     * from a JVM safepoint or OS deschedule before changing renderer logic.
     */
    private void maybeLogSlowPreBuildPolicyDiagnostic(
            RendererFrameUpdate update,
            RtSceneReadiness readiness,
            boolean dispatch,
            long preconditionNanos,
            long readinessNanos,
            long decisionNanos,
            long totalNanos,
            long cpuNanos
    ) {
        if (totalNanos < SLOW_PRE_BUILD_DIAGNOSTIC_NANOS) {
            return;
        }
        long now = System.nanoTime();
        if (now - lastSlowPreBuildPolicyDiagnosticNanos < SLOW_PRE_BUILD_DIAGNOSTIC_INTERVAL_NANOS) {
            return;
        }
        lastSlowPreBuildPolicyDiagnosticNanos = now;
        RendererFrameCommitPlan plan = update.commitPlan();
        SceneUpdateBatch batch = update.batch();
        MCVulkanRT.LOGGER.info(
                "rt pre-build policy causality: frameSequence={}, wallUs={}, cpuUs={}, descheduledUs={}, stagesUs={precondition={}, readiness={}, decision={}}, result={}, plan={terrain={}, fullResync={}, removed={}, unloaded={}, sectionMeshes={}, materialSections={}}, sources={removal={}, streaming={}, mutation={}}, coverage={builtSections={}, pendingRtSections={}, referenceSections={}, gap={}}",
                update.frameState().sequence(),
                totalNanos / 1_000L,
                cpuNanos < 0L ? -1L : cpuNanos / 1_000L,
                cpuNanos < 0L ? -1L : Math.max(0L, totalNanos - cpuNanos) / 1_000L,
                preconditionNanos / 1_000L,
                readinessNanos / 1_000L,
                decisionNanos / 1_000L,
                dispatch,
                plan.hasTerrainWork(),
                plan.fullResyncRequested(),
                plan.removedSectionCount(),
                plan.unloadedChunks().size(),
                plan.sectionMeshCount(),
                plan.materialSectionCount(),
                batch.hasBatchSectionRemovalSource(),
                batch.hasBatchChunkStreamingSource(),
                batch.hasBatchBlockMutationSource(),
                readiness.builtSectionInstances(),
                readiness.pendingRtSectionBuilds(),
                update.backlogSnapshot().rtCoverageReferenceSections(),
                update.backlogSnapshot().hasUnaccountedRtCoverageGap(
                        readiness.builtSectionInstances(),
                        readiness.pendingRtSectionBuilds()
                )
        );
    }

    private static long currentThreadCpuTimeNanos() {
        return THREAD_MX_BEAN.isCurrentThreadCpuTimeSupported()
                && THREAD_MX_BEAN.isThreadCpuTimeEnabled()
                ? THREAD_MX_BEAN.getCurrentThreadCpuTime()
                : -1L;
    }

    private static long cpuDurationNanos(long startNanos, long endNanos) {
        return startNanos < 0L || endNanos < startNanos ? -1L : endNanos - startNanos;
    }

    static boolean preBuildDispatchRequiresReadiness(RendererFrameUpdate update) {
        Objects.requireNonNull(update, "update");
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        if (!commitPlan.hasTerrainWork() || commitPlan.fullResyncRequested()) {
            return false;
        }
        SceneUpdateBatch batch = update.batch();
        return !commitPlan.removedSections().isEmpty()
                || !commitPlan.unloadedChunks().isEmpty()
                || batch.hasBatchSectionRemovalSource();
    }

    static boolean isBoundWorldTlasSafeForForegroundStreaming(
            RendererFrameUpdate update,
            RtSceneReadiness readiness
    ) {
        Objects.requireNonNull(update, "update");
        Objects.requireNonNull(readiness, "readiness");
        return readiness.isWorldTlasDispatchUseful()
                && !update.backlogSnapshot().hasUnaccountedRtCoverageGap(
                readiness.builtSectionInstances(),
                readiness.pendingRtSectionBuilds()
        );
    }

    private void releaseRetiredFrameBoundResourcesIfFrameIdle() {
        long completedDescriptorGeneration = rayTracingPipeline.frameBoundResourceRetirementGeneration();
        worldTlasCache.releaseRetiredWorldTlasesThrough(completedDescriptorGeneration);
        dynamicTlasCache.releaseRetiredThrough(completedDescriptorGeneration);
        sceneMaterialTable.releaseRetiredMaterialBuffersThrough(completedDescriptorGeneration);
    }

    /** Binds only the compact dynamic lane after its async TLAS update completes. */
    private void bindDynamicTlasForRtDispatch(RtDynamicTlasCache.Update update) {
        long nextDescriptorGeneration = Math.addExact(rayTracingPipeline.activeDescriptorGeneration(), 1L);
        RtScenePublication nextPublication = publishedScene.publishDynamic(
                update,
                publishedScene.materialSnapshot(),
                publishedScene.dynamicMaterialRevision(),
                nextDescriptorGeneration,
                RtScenePublication.Reason.DYNAMIC_TLAS
        );
        RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding = rayTracingPipeline.bindWorldScene(
                publishedScene.worldTlas(),
                update.topLevelAccelerationStructure(),
                sceneMaterialTable,
                false
        );
        if (!descriptorBinding.advanced()) {
            throw new IllegalStateException("dynamic TLAS bind did not advance the descriptor generation");
        }
        if (descriptorBinding.activeGeneration() != nextPublication.descriptorGeneration()) {
            throw new IllegalStateException("dynamic TLAS descriptor generation diverged from its publication");
        }
        dynamicTlasCache.commitBound(update, descriptorBinding.previousGeneration());
        worldTlasCache.commitBoundDynamicLane(
                update.revision(),
                update.topologyRevision(),
                update.geometryRevision(),
                update.activeInstances()
        );
        publishedScene = nextPublication;
        RtTakeoverTimeline.logEdge(
                "dynamicTlasBound",
                "revision=" + update.revision()
                        + ", transformRevision=" + update.transformRevision()
                        + ", activeInstances=" + update.activeInstances()
                        + ", capacity=" + update.capacity()
        );
    }

    /** Advances completed dynamic-TLAS work before the stable-frame fast path may return. */
    private void advanceDynamicTlasLane(boolean descriptorsCanBeUpdated) {
        if (!shouldRunDynamicTlasScheduler(pendingDynamicTlasBind != null)) {
            RtTakeoverTimeline.logEdgeOnce(
                    "dynamicTlasAdvanceDeferredForDescriptorOwner",
                    "dynamicTlasAdvanceDeferred",
                    "reason=pendingDescriptorTransaction"
            );
            return;
        }
        RtDynamicTlasCache.Update update = dynamicTlasCache.process(
                dynamicBlasCache.snapshotTlasBuildInput(worldTlasCache.dynamicMaterialOffset())
        );
        if (update == null) {
            return;
        }
        if (publishedScene.worldTlas() != null
                && descriptorsCanBeUpdated
                && pendingWorldSceneBind == null
                && pendingMaterialOnlyBind == null
                && dynamicBlasCache.materialRevision() == publishedScene.dynamicMaterialRevision()) {
            bindDynamicTlasForRtDispatch(update);
            return;
        }
        submitDynamicTlasAtomicBindIfNeeded(update, descriptorsCanBeUpdated);
    }

    /**
     * A topology or material change can alter dynamic custom indices. Publish
     * the matching material table and dynamic TLAS in one descriptor generation
     * so hit shaders never observe a new index against an old SSBO layout.
     */
    private void submitDynamicTlasAtomicBindIfNeeded(
            RtDynamicTlasCache.Update update,
            boolean descriptorsCanBeUpdated
    ) {
        if (publishedScene.worldTlas() == null || pendingDynamicTlasBind != null || !descriptorsCanBeUpdated) {
            RtTakeoverTimeline.logEdgeOnce(
                    "dynamicTlasAtomicSubmitDeferred:" + update.revision(),
                    "dynamicTlasAtomicSubmitDeferred",
                    "revision=" + update.revision()
                            + ", boundWorld=" + (publishedScene.worldTlas() != null)
                            + ", pending=" + (pendingDynamicTlasBind != null)
                            + ", descriptors=" + descriptorsCanBeUpdated
            );
            return;
        }
        RtSceneMaterialTable.Snapshot snapshot =
                worldTlasCache.snapshotBuiltMaterialForCurrentGeometry(sectionBlasCache, dynamicBlasCache);
        if (snapshot == null || snapshot.sectionCount() <= 0
                || snapshot.signature().equals(publishedScene.materialSnapshot().signature())) {
            RtTakeoverTimeline.logEdgeOnce(
                    "dynamicTlasAtomicSnapshotRejected:" + update.revision(),
                    "dynamicTlasAtomicSnapshotRejected",
                    "revision=" + update.revision()
                            + ", snapshot=" + (snapshot == null ? "null" : snapshot.revision())
                            + ", sections=" + (snapshot == null ? 0 : snapshot.sectionCount())
                            + ", sameSignature=" + (snapshot != null
                            && snapshot.signature().equals(publishedScene.materialSnapshot().signature()))
            );
            return;
        }
        RtSceneMaterialTable.PendingUpload upload = sceneMaterialTable.submitUploadAsync(
                buildCommandContext,
                snapshot,
                rayTracingPipeline.canUpdateMaterialBuffersInPlace()
        );
        if (upload == null) {
            RtTakeoverTimeline.logEdgeOnce(
                    "dynamicTlasAtomicUploadDeduplicated:" + update.revision(),
                    "dynamicTlasAtomicUploadDeduplicated",
                    "revision=" + update.revision()
            );
            return;
        }
        pendingDynamicTlasBind = new PendingDynamicTlasBind(
                update,
                snapshot,
                upload,
                dynamicBlasCache.materialRevision()
        );
        RtTakeoverTimeline.logEdge(
                "dynamicTlasAtomicBindSubmitted",
                "revision=" + update.revision()
                        + ", materialRevision=" + snapshot.revision()
                        + ", layoutHash=0x" + Integer.toHexString(snapshot.instanceLayoutHash())
        );
    }

    private void completePendingDynamicTlasBindIfReady(boolean descriptorsCanBeUpdated) {
        PendingDynamicTlasBind pending = pendingDynamicTlasBind;
        if (pending == null) {
            return;
        }
        if (!descriptorsCanBeUpdated) {
            RtTakeoverTimeline.logEdgeOnce(
                    "dynamicTlasAtomicCompletionDeferred:" + pending.dynamicUpdate().revision(),
                    "dynamicTlasAtomicCompletionDeferred",
                    "revision=" + pending.dynamicUpdate().revision() + ", reason=descriptorBusy"
            );
            return;
        }
        RtSceneMaterialTable.ActivatedUpload activated = sceneMaterialTable.activateUploadIfReady(pending.materialUpload());
        if (activated == null) {
            RtTakeoverTimeline.logEdgeOnce(
                    "dynamicTlasAtomicUploadPending:" + pending.dynamicUpdate().revision(),
                    "dynamicTlasAtomicUploadPending",
                    "revision=" + pending.dynamicUpdate().revision()
            );
            return;
        }
        try {
            long nextDescriptorGeneration = Math.addExact(rayTracingPipeline.activeDescriptorGeneration(), 1L);
            RtScenePublication nextPublication = publishedScene.publishDynamic(
                    pending.dynamicUpdate(),
                    pending.materialSnapshot(),
                    pending.dynamicMaterialRevision(),
                    nextDescriptorGeneration,
                    RtScenePublication.Reason.DYNAMIC_TLAS_WITH_MATERIAL
            );
            RtRayTracingPipeline.DescriptorGenerationBinding binding = rayTracingPipeline.bindWorldScene(
                    publishedScene.worldTlas(),
                    pending.dynamicUpdate().topLevelAccelerationStructure(),
                    sceneMaterialTable,
                    activated.materialBuffersChanged()
            );
            if (!binding.advanced()) {
                throw new IllegalStateException("dynamic TLAS atomic bind did not advance descriptor generation");
            }
            if (binding.activeGeneration() != nextPublication.descriptorGeneration()) {
                throw new IllegalStateException("dynamic TLAS descriptor generation diverged from its publication");
            }
            activated.commit(binding.previousGeneration());
            dynamicTlasCache.commitBound(pending.dynamicUpdate(), binding.previousGeneration());
            worldTlasCache.commitBoundDynamicLane(
                    pending.dynamicUpdate().revision(),
                    pending.dynamicUpdate().topologyRevision(),
                    pending.dynamicUpdate().geometryRevision(),
                    pending.dynamicUpdate().activeInstances()
            );
            publishedScene = nextPublication;
            pendingDynamicTlasBind = null;
            RtTakeoverTimeline.logEdge(
                    "dynamicTlasAtomicBound",
                    "revision=" + pending.dynamicUpdate().revision()
                            + ", descriptorGeneration=" + binding.activeGeneration()
                            + ", materialLayoutHash=0x"
                            + Integer.toHexString(pending.materialSnapshot().instanceLayoutHash())
            );
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            pendingDynamicTlasBind = null;
            try {
                activated.rollback();
            } catch (RuntimeException rollbackFailure) {
                ex.addSuppressed(rollbackFailure);
            }
            throw ex;
        }
    }

    private boolean consumeWorldTlasUrgency(RendererFrameUpdate update) {
        if (!update.commitPlan().hasTerrainWork()) {
            return consumeDynamicWorldTlasUrgency(update);
        }
        SceneUpdateBatch batch = update.batch();
        long blockMutationMarks = batch.totalBlockMutationMarks();
        long chunkPacketReplacementMarks = batch.totalChunkPacketReplacementMarks();
        long chunkSnapshotReplacements = batch.totalChunkSnapshotReplacements();
        long chunkUnloadMarks = batch.totalChunkUnloadMarks();
        long sectionSnapshotRemovals = batch.totalSectionSnapshotRemovals();
        lastObservedBlockMutationMarks = Math.max(lastObservedBlockMutationMarks, blockMutationMarks);
        lastObservedChunkPacketReplacementMarks =
                Math.max(lastObservedChunkPacketReplacementMarks, chunkPacketReplacementMarks);
        lastObservedChunkSnapshotReplacements =
                Math.max(lastObservedChunkSnapshotReplacements, chunkSnapshotReplacements);
        lastObservedChunkUnloadMarks = Math.max(lastObservedChunkUnloadMarks, chunkUnloadMarks);
        lastObservedSectionSnapshotRemovals = Math.max(lastObservedSectionSnapshotRemovals, sectionSnapshotRemovals);
        boolean dynamicUrgent = consumeDynamicWorldTlasUrgency(update);
        boolean blockMutationSource = batch.hasBatchBlockMutationSource();
        boolean chunkStreamingSource = batch.hasBatchChunkStreamingSource();
        boolean removalSource = batch.hasBatchSectionRemovalSource() || !batch.removedSections().isEmpty();
        boolean terrainTopologyChanged = blockMutationSource || removalSource;
        if (!terrainTopologyChanged) {
            return dynamicUrgent;
        }
        if (chunkStreamingSource) {
            /*
             * A batch carrying chunk streaming is not an interactive edit batch,
             * even when it also contains block-mutation marks. MC can coalesce
             * neighbor relights, block ticks and chunk packet replacements into
             * one render-frame batch; treating that as a player edit drives the
             * TLAS/material upload path at streaming cadence and stalls input.
             * UE-style render loops keep streamed resource convergence on the
             * coalesced path and reserve the urgent lane for isolated edits.
             */
            return dynamicUrgent;
        }

        /*
         * UE-style renderers keep streaming resource updates out of the urgent
         * interaction path. Source flags are carried per batch, including batches
         * split by CPU build pressure, so a chunk snapshot cannot become a fake
         * block-edit just because its cumulative counter was already observed.
         */
        boolean interactiveBlockMutation = isInteractiveBlockMutationBatch(
                batch,
                update.frameState(),
                interactiveMutationRadiusSections,
                maxInteractiveMutationSections
        );
        if (!shouldForceWorldTlasForTerrainMutation(
                terrainTopologyChanged,
                blockMutationSource,
                chunkStreamingSource,
                interactiveBlockMutation,
                update.backlogSnapshot()
        )) {
            return dynamicUrgent;
        }
        return true;
    }

    static boolean shouldSubmitUrgentWorldSceneBind(
            boolean forceCurrentWorldTlas,
            boolean pendingInteractiveWorldSceneBindUrgency,
            boolean pendingWorldSceneBindPresent
    ) {
        return (forceCurrentWorldTlas || pendingInteractiveWorldSceneBindUrgency) && !pendingWorldSceneBindPresent;
    }

    static boolean shouldPreserveCurrentWorldTlasForAcceptedTerrainUpdate(RendererFrameUpdate update) {
        return shouldPreserveCurrentWorldTlasForAcceptedTerrainUpdate(
                update,
                DEFAULT_INTERACTIVE_MUTATION_RADIUS_SECTIONS,
                DEFAULT_MAX_INTERACTIVE_MUTATION_SECTIONS
        );
    }

    private boolean shouldPreserveCurrentWorldTlasForAcceptedTerrainUpdateWithConfiguredLimits(
            RendererFrameUpdate update
    ) {
        return shouldPreserveCurrentWorldTlasForAcceptedTerrainUpdate(
                update,
                interactiveMutationRadiusSections,
                maxInteractiveMutationSections
        );
    }

    static boolean shouldPreserveCurrentWorldTlasForAcceptedTerrainUpdate(
            RendererFrameUpdate update,
            long interactiveMutationRadiusSections,
            long maxInteractiveMutationSections
    ) {
        Objects.requireNonNull(update, "update");
        if (!update.commitPlan().hasTerrainWork()) {
            return false;
        }
        SceneUpdateBatch batch = update.batch();
        boolean blockMutationSource = batch.hasBatchBlockMutationSource();
        boolean chunkStreamingSource = batch.hasBatchChunkStreamingSource();
        boolean removalSource = batch.hasBatchSectionRemovalSource() || !batch.removedSections().isEmpty();
        boolean terrainTopologyChanged = blockMutationSource || removalSource;
        if (!terrainTopologyChanged || chunkStreamingSource) {
            return false;
        }
        boolean interactiveBlockMutation = isInteractiveBlockMutationBatch(
                batch,
                update.frameState(),
                interactiveMutationRadiusSections,
                maxInteractiveMutationSections
        );
        return shouldForceWorldTlasForTerrainMutation(
                true,
                blockMutationSource,
                false,
                interactiveBlockMutation,
                update.backlogSnapshot()
        );
    }

    static boolean shouldForceWorldTlasForTerrainMutation(
            boolean terrainTopologyChanged,
            boolean blockMutationSource,
            boolean chunkStreamingSource,
            boolean interactiveBlockMutation,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog
    ) {
        Objects.requireNonNull(rendererBacklog, "rendererBacklog");
        if (!terrainTopologyChanged) {
            return false;
        }
        if (rendererBacklog.hasPendingRendererWork()) {
            return false;
        }
        if (chunkStreamingSource) {
            return false;
        }
        if (blockMutationSource) {
            return interactiveBlockMutation;
        }
        return !chunkStreamingSource;
    }

    static boolean isInteractiveBlockMutationBatch(
            SceneUpdateBatch batch,
            RendererFrameState frameState,
            long radiusSections,
            long maxMutationSections
    ) {
        Objects.requireNonNull(batch, "batch");
        RendererFrameState effectiveFrameState =
                frameState == null ? RendererFrameState.unavailable() : frameState;
        if (!batch.hasBatchBlockMutationSource() || !effectiveFrameState.valid()) {
            return false;
        }
        if (radiusSections < 0L || maxMutationSections <= 0L) {
            throw new IllegalArgumentException("interactive mutation limits must be non-negative and non-zero");
        }

        int blockMutationSections = 0;
        boolean hasNearbyMutation = false;
        for (SectionKey key : batch.sectionSourceFlags().keySet()) {
            if ((batch.sourceFlagsForSection(key) & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) == 0) {
                continue;
            }
            blockMutationSections++;
            if (blockMutationSections > maxMutationSections) {
                return false;
            }
            if (sectionWithinCameraRadius(key, effectiveFrameState, radiusSections)) {
                hasNearbyMutation = true;
            }
        }
        return hasNearbyMutation;
    }

    private static boolean sectionWithinCameraRadius(
            SectionKey key,
            RendererFrameState frameState,
            long radiusSections
    ) {
        int cameraSectionX = blockToSection(frameState.cameraX());
        int cameraSectionY = blockToSection(frameState.cameraY());
        int cameraSectionZ = blockToSection(frameState.cameraZ());
        long dx = Math.abs((long) key.x() - cameraSectionX);
        long dy = Math.abs((long) key.y() - cameraSectionY);
        long dz = Math.abs((long) key.z() - cameraSectionZ);
        return dx <= radiusSections && dy <= radiusSections && dz <= radiusSections;
    }

    private static int blockToSection(double blockCoordinate) {
        return Math.floorDiv((int) Math.floor(blockCoordinate), SectionVoxelSnapshot.SECTION_SIZE);
    }

    private boolean consumeDynamicWorldTlasUrgency(RendererFrameUpdate update) {
        if (!update.hasDynamicSceneUpdate()) {
            return false;
        }
        /*
         * Dynamic scene revisions include UE GPUScene-style payload uploads:
         * weather columns, sky/fog constants, lightmap factors, particles, and
         * analytic impostors. Those must keep the raygen SSBO fresh, but they
         * are not world-TLAS topology. Only the dynamic BLAS cache is allowed to
         * promote a dynamic update into TLAS urgency, because it observes the
         * actual MODEL primitive stream and the clear transition from a live
         * dynamic BLAS back to no dynamic geometry.
         */
        long topologyRevision = dynamicBlasCache.topologyRevision();
        long geometryRevision = dynamicBlasCache.geometryRevision();
        long previousTopologyRevision = lastObservedDynamicTopologyRevision;
        long previousGeometryRevision = lastObservedDynamicGeometryRevision;
        boolean topologyAdvanced = topologyRevision > previousTopologyRevision;
        boolean geometryAdvanced = geometryRevision > previousGeometryRevision;
        boolean advanced = shouldForceWorldTlasForDynamicGeometry(
                update.hasDynamicSceneUpdate(),
                topologyRevision,
                lastObservedDynamicTopologyRevision,
                geometryRevision,
                lastObservedDynamicGeometryRevision
        );
        lastObservedDynamicTopologyRevision = Math.max(
                lastObservedDynamicTopologyRevision,
                topologyRevision
        );
        lastObservedDynamicGeometryRevision = Math.max(
                lastObservedDynamicGeometryRevision,
                geometryRevision
        );
        if (advanced) {
            pendingWorldTlasUrgencySource = topologyAdvanced && geometryAdvanced
                    ? "dynamicTopologyAndGeometry"
                    : topologyAdvanced ? "dynamicTopology" : "dynamicGeometry";
            RtTakeoverTimeline.logEdge(
                    "worldTlasUrgency",
                    "source=" + pendingWorldTlasUrgencySource
                            + ", topologyRevision=" + topologyRevision
                            + ", previousTopologyRevision=" + previousTopologyRevision
                            + ", geometryRevision=" + geometryRevision
                            + ", previousGeometryRevision=" + previousGeometryRevision
            );
        }
        return advanced;
    }

    static boolean shouldForceWorldTlasForDynamicGeometry(
            boolean dynamicSceneUpdate,
            long dynamicTopologyRevision,
            long lastObservedDynamicTopologyRevision,
            long dynamicGeometryRevision,
            long lastObservedDynamicGeometryRevision
    ) {
        if (dynamicTopologyRevision < 0L || lastObservedDynamicTopologyRevision < 0L
                || dynamicGeometryRevision < 0L || lastObservedDynamicGeometryRevision < 0L) {
            throw new IllegalArgumentException("dynamic structure revisions must not be negative");
        }
        return dynamicSceneUpdate
                && (dynamicTopologyRevision > lastObservedDynamicTopologyRevision
                || dynamicGeometryRevision > lastObservedDynamicGeometryRevision);
    }

    private boolean shouldDeferBackgroundConvergence(
            RendererFrameUpdate update,
            long acceptStartNanos,
            boolean dispatchedBeforeBuildBudget
    ) {
        Objects.requireNonNull(update, "update");
        long observedMaterialRevision = worldTlasCache.latestObservedSectionMaterialRevision();
        if (pendingInteractiveWorldSceneBindUrgency
                || observedMaterialRevision >= 0L
                && sectionMaterialRevisionOutranBoundSnapshot(
                observedMaterialRevision,
                publishedScene.materialSnapshot()
        )) {
            return false;
        }
        RtCore.RuntimeActivity activity = rayTracingPipeline.runtimeActivity();
        RtSceneReadiness readiness = observedSceneReadiness();
        boolean defer = shouldDeferBackgroundConvergence(
                update,
                readiness,
                dispatchedBeforeBuildBudget,
                activity.pendingFrame(),
                activity.pendingFrameAgeMillis(),
                maxPendingFrameAgeBeforeBuildMillis,
                System.nanoTime() - acceptStartNanos,
                foregroundFrameBudgetNanos
        );
        if (defer) {
            foregroundFrameBudgetDeferrals++;
        }
        return defer;
    }

    static boolean shouldDeferBackgroundConvergence(
            RendererFrameUpdate update,
            RtSceneReadiness readiness,
            boolean dispatchedBeforeBuildBudget,
            boolean pendingFrame,
            long pendingFrameAgeMillis,
            long maxPendingFrameAgeBeforeBuildMillis,
            long elapsedNanos,
            long foregroundFrameBudgetNanos
    ) {
        Objects.requireNonNull(update, "update");
        Objects.requireNonNull(readiness, "readiness");
        if (pendingFrameAgeMillis < 0L) {
            throw new IllegalArgumentException("pendingFrameAgeMillis must not be negative");
        }
        if (maxPendingFrameAgeBeforeBuildMillis < 0L) {
            throw new IllegalArgumentException("maxPendingFrameAgeBeforeBuildMillis must not be negative");
        }
        if (elapsedNanos < 0L) {
            throw new IllegalArgumentException("elapsedNanos must not be negative");
        }
        if (foregroundFrameBudgetNanos < 0L) {
            throw new IllegalArgumentException("foregroundFrameBudgetNanos must not be negative");
        }

        /*
         * A stale streaming TLAS is useful for player-visible continuity, but it
         * is not a reason to starve BLAS/TLAS convergence. The native fluid gate
         * caught the failure mode here: dispatching the same partial 32/96 scene
         * forever kept the probe-visible water section out of the world TLAS.
         *
         * Once the scene is current, foreground pacing may protect an in-flight
         * frame. Before that, every pump must continue feeding bounded background
         * resource work so streaming, block edits and fluid replacements converge.
         */
        if (!readiness.builtRevisionIsCurrent() || readiness.hasPendingRtBuilds()) {
            return false;
        }
        boolean foregroundSensitive = dispatchedBeforeBuildBudget
                || update.backlogSnapshot().hasPresentationBlockingRendererWork()
                || readiness.isFrameDispatchEligible(update.backlogSnapshot());
        if (!foregroundSensitive) {
            return false;
        }
        if (pendingFrame && pendingFrameAgeMillis >= maxPendingFrameAgeBeforeBuildMillis) {
            return true;
        }
        if (pendingFrame) {
            return true;
        }
        return elapsedNanos >= foregroundFrameBudgetNanos;
    }

    private boolean dispatchCurrentFrameIfReady(RendererFrameUpdate update) {
        /*
         * The active world TLAS is an immutable scene generation. Dynamic
         * collection commonly starts its successor every Minecraft frame, so
         * requiring that successor before dispatching the active generation
         * starves first presentation indefinitely.
         */
        return dispatchCurrentFrameIfReady(update, true);
    }

    private boolean dispatchCurrentFrameIfReadyAllowingBoundDynamicGeneration(RendererFrameUpdate update) {
        return dispatchCurrentFrameIfReady(update, true);
    }

    private boolean dispatchCurrentFrameIfReady(
            RendererFrameUpdate update,
            boolean allowBoundDynamicGeneration
    ) {
        acceptFrameTiming.dispatchAttempts++;
        long dispatchStageStartNanos = System.nanoTime();
        RtSceneReadiness readiness = observedSceneReadiness();
        acceptFrameTiming.dispatchReadiness.record(System.nanoTime() - dispatchStageStartNanos);
        /*
         * A staged descriptor generation is a write-side concern. The active
         * generation remains immutable and valid until every frame that uses it
         * retires, so a streaming material/TLAS upload must not stall dispatch
         * through that already-bound scene. This mirrors UE's RDG/RHI lifetime:
         * stage the next resource generation independently while the current
         * generation continues producing frames from its bounded output ring.
         */
        dispatchStageStartNanos = System.nanoTime();
        if (!rayTracingPipeline.hasFrameSubmissionCapacity()) {
            acceptFrameTiming.dispatchCapacityRejects++;
            acceptFrameTiming.dispatchCapacity.record(System.nanoTime() - dispatchStageStartNanos);
            recordNativeDispatchDecision(update, "context", "frameSubmissionCapacity");
            return false;
        }
        acceptFrameTiming.dispatchCapacity.record(System.nanoTime() - dispatchStageStartNanos);
        dispatchStageStartNanos = System.nanoTime();
        if (!currentDescriptorGenerationCanDispatch()) {
            acceptFrameTiming.dispatchDescriptorRejects++;
            acceptFrameTiming.dispatchDescriptor.record(System.nanoTime() - dispatchStageStartNanos);
            recordNativeDispatchDecision(update, "context", "descriptorGenerationNotCurrent");
            return false;
        }
        acceptFrameTiming.dispatchDescriptor.record(System.nanoTime() - dispatchStageStartNanos);
        dispatchStageStartNanos = System.nanoTime();
        String readinessBlockReason = readiness.frameProductionBlockReason(update.backlogSnapshot());
        if (!RtSceneReadiness.READY_REASON.equals(readinessBlockReason)) {
            acceptFrameTiming.dispatchReadinessRejects++;
            acceptFrameTiming.dispatchReadinessPolicy.record(System.nanoTime() - dispatchStageStartNanos);
            dynamicWorldTlasDispatchBlocks++;
            lastDynamicWorldTlasDispatchBlockReason = readinessBlockReason;
            recordNativeDispatchDecision(update, "context", "frameProduction:" + readinessBlockReason);
            return false;
        }
        acceptFrameTiming.dispatchReadinessPolicy.record(System.nanoTime() - dispatchStageStartNanos);
        dispatchStageStartNanos = System.nanoTime();
        String dynamicBlockReason = allowBoundDynamicGeneration
                ? dynamicWorldTlasDisplayLaneBlockReason()
                : dynamicWorldTlasDispatchBlockReason();
        if (!RtSceneReadiness.READY_REASON.equals(dynamicBlockReason)) {
            acceptFrameTiming.dispatchDynamicRejects++;
            acceptFrameTiming.dispatchDynamicPolicy.record(System.nanoTime() - dispatchStageStartNanos);
            dynamicWorldTlasDispatchBlocks++;
            lastDynamicWorldTlasDispatchBlockReason = dynamicBlockReason;
            recordNativeDispatchDecision(update, "context", "dynamicWorldTlas:" + dynamicBlockReason);
            return false;
        }
        acceptFrameTiming.dispatchDynamicPolicy.record(System.nanoTime() - dispatchStageStartNanos);
        dispatchStageStartNanos = System.nanoTime();
        if (interactiveWorldSceneBindMustBlockDispatch(
                publishedScene.worldTlas() != null,
                interactiveWorldSceneBindPending()
        )) {
            acceptFrameTiming.dispatchInteractiveRejects++;
            acceptFrameTiming.dispatchInteractivePolicy.record(System.nanoTime() - dispatchStageStartNanos);
            recordNativeDispatchDecision(update, "context", "interactiveWorldSceneBindPendingWithoutCommittedFront");
            return false;
        }
        acceptFrameTiming.dispatchInteractivePolicy.record(System.nanoTime() - dispatchStageStartNanos);
        long previousDispatches = rayTracingPipeline.runtimeActivity().frameDispatches();
        dispatchStageStartNanos = System.nanoTime();
        DynamicRenderScene dispatchDynamicScene = shouldDispatchCurrentDynamicSsboScene(
                update,
                allowBoundDynamicGeneration
        ) ? update.dynamicScene() : publishedScene.dynamicScene();
        rayTracingPipeline.dispatchFrameIfDue(
                frameCommandContext,
                update.frameState(),
                dispatchDynamicScene,
                publishedScene.dynamicScene().revision(),
                publishedScene.worldSectionKeys(),
                publishedScene.worldSectionContentRevisions(),
                publishedScene.worldViewState(),
                true
        );
        acceptFrameTiming.dispatchPipeline.record(System.nanoTime() - dispatchStageStartNanos);
        dispatchStageStartNanos = System.nanoTime();
        maybeLogWorldTlasDispatch(previousDispatches, true, readiness);
        long dispatchesAfterAttempt = rayTracingPipeline.runtimeActivity().frameDispatches();
        RtFirstFrontCausalityRecorder.recordFrame(
                "nativeDispatchAttempt",
                update.frameState().sequence(),
                "boundWorldScene=" + (publishedScene.worldTlas() != null)
                        + ", sections=" + publishedScene.worldSectionKeys().size()
                        + ", submitted=" + (dispatchesAfterAttempt > previousDispatches)
        );
        RtSceneCausalityRecorder.recordFrame(
                RtSceneCausalityRecorder.GPU_DISPATCH,
                update.frameState().sequence(),
                publishedScene.worldViewRevision(),
                publishedScene.worldSectionKeys().size(),
                dispatchesAfterAttempt > previousDispatches ? 1 : 0
        );
        RtSceneCausalityRecorder.recordDispatch(
                update.frameState().sequence(),
                publishedScene.generation(),
                publishedScene.descriptorGeneration(),
                dispatchesAfterAttempt,
                dispatchesAfterAttempt > previousDispatches
                        ? RtSceneCausalityRecorder.REASON_SUBMITTED
                        : RtSceneCausalityRecorder.REASON_NONE
        );
        acceptFrameTiming.dispatchRecorders.record(System.nanoTime() - dispatchStageStartNanos);
        if (dispatchesAfterAttempt > previousDispatches) {
            acceptFrameTiming.dispatchSubmissions++;
        } else {
            acceptFrameTiming.dispatchPipelineNoSubmits++;
        }
        return dispatchesAfterAttempt > previousDispatches;
    }

    /**
     * The dynamic SSBO is frame-slot-local, while the dynamic TLAS and material
     * table are descriptor-visible generations. Pure analytic primitives,
     * particles, weather, sky, and their clear transition therefore do not
     * need to wait for a descriptor bind. Passing the published scene back to
     * the pipeline in this case would overwrite the update it already accepted
     * at ingress and visibly resurrect stale dynamic content.
     *
     * <p>Once either side contains TLAS geometry, this optimization is forbidden:
     * the published scene remains the sole dispatch source until the matching
     * TLAS/material transaction commits.</p>
     */
    private boolean shouldDispatchCurrentDynamicSsboScene(
            RendererFrameUpdate update,
            boolean allowBoundDynamicGeneration
    ) {
        return allowBoundDynamicGeneration
                && !publishedScene.dynamicScene().hasTlasGeometryContent()
                && !update.commitPlan().dynamicTlasGeometryContent();
    }

    private String dynamicWorldTlasDisplayLaneBlockReason() {
        if (publishedScene.worldTlas() == null) {
            return "worldTlasNotBound";
        }
        /*
         * A newer dynamic generation is a convergence request, not a validity
         * failure of the bound world generation. The caller pairs this TLAS
         * with the published dynamic scene, so its instance records and AS geometry stay
         * generation-consistent until the successor is atomically promoted.
         */
        return RtSceneReadiness.READY_REASON;
    }

    private boolean currentDescriptorGenerationCanDispatch() {
        return descriptorGenerationCanDispatch(
                publishedScene.worldTlas() != null,
                pendingWorldSceneBind == null || pendingWorldSceneBind.materialUpload().materialBuffersChanged(),
                pendingMaterialOnlyBind == null || pendingMaterialOnlyBind.materialUpload().materialBuffersChanged()
        );
    }

    static boolean descriptorGenerationCanDispatch(
            boolean hasBoundWorldScene,
            boolean pendingWorldUploadIsCopyOnWrite,
            boolean pendingMaterialUploadIsCopyOnWrite
    ) {
        return hasBoundWorldScene
                && pendingWorldUploadIsCopyOnWrite
                && pendingMaterialUploadIsCopyOnWrite;
    }

    private void recordNativeDispatchDecision(RendererFrameUpdate update, String stage, String reason) {
        if (!TAKEOVER_FLIGHT_RECORDER_ENABLED) {
            return;
        }
        RendererFrameState frameState = update.frameState();
        rayTracingPipeline.recordExternalDispatchDecision(
                frameState.valid() ? frameState.sequence() : -1L,
                stage,
                reason
        );
    }

    private boolean interactiveWorldSceneBindPending() {
        PendingWorldSceneBind pending = pendingWorldSceneBind;
        return pendingInteractiveWorldSceneBindUrgency
                || (pending != null && pending.urgentWorldSceneBind());
    }

    static boolean interactiveWorldSceneBindMustBlockDispatch(
            boolean hasBoundWorldScene,
            boolean interactiveWorldSceneBindPending
    ) {
        return interactiveWorldSceneBindPending && !hasBoundWorldScene;
    }

    private String dynamicWorldTlasDispatchBlockReason() {
        return dynamicWorldTlasDispatchBlockReason(
                publishedScene.worldTlas() != null,
                worldTlasCache.hasBoundDynamicLane(),
                dynamicBlasCache.hasPendingBuild(),
                dynamicBlasCache.activeSceneHasTlasGeometryContent(),
                worldTlasCache.boundDynamicRevisionIsCurrent(dynamicBlasCache.revision()),
                worldTlasCache.boundDynamicStructureIsCurrent(
                        dynamicBlasCache.topologyRevision(),
                        dynamicBlasCache.geometryRevision()
                )
        );
    }

    static boolean boundDynamicGenerationCanDispatch(
            boolean hasBoundWorldScene,
            boolean hasBoundDynamicLane,
            boolean nextGenerationPending,
            boolean targetGenerationHasTlasGeometry,
            boolean boundRevisionCurrent,
            boolean boundStructureCurrent
    ) {
        return RtSceneReadiness.READY_REASON.equals(dynamicWorldTlasDispatchBlockReason(
                hasBoundWorldScene,
                hasBoundDynamicLane,
                nextGenerationPending,
                targetGenerationHasTlasGeometry,
                boundRevisionCurrent,
                boundStructureCurrent
        ));
    }

    static String dynamicWorldTlasDispatchBlockReason(
            boolean hasBoundWorldScene,
            boolean hasBoundDynamicLane,
            boolean nextGenerationPending,
            boolean targetGenerationHasTlasGeometry,
            boolean boundRevisionCurrent,
            boolean boundStructureCurrent
    ) {
        if (hasBoundWorldScene && !targetGenerationHasTlasGeometry) {
            if (!hasBoundDynamicLane || boundRevisionCurrent) {
                return RtSceneReadiness.READY_REASON;
            }
            return "dynamicClearRevisionNotBound";
        }
        if (hasBoundWorldScene && boundRevisionCurrent) {
            return RtSceneReadiness.READY_REASON;
        }
        if (nextGenerationPending) {
            return "dynamicBlasBuildPending";
        }
        return boundStructureCurrent
                ? "worldTlasDynamicTransformRevisionNotBound"
                : "worldTlasDynamicStructureRevisionNotBound";
    }

    private void bindWorldTlasForRtDispatch(
            RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas,
            RendererFrameUpdate update,
            boolean forceCurrentWorldTlas,
            boolean worldSceneDescriptorsCanBeUpdated
    ) {
        boolean hasExplicitWorldRemoval = !update.commitPlan().removedSections().isEmpty()
                || !update.commitPlan().unloadedChunks().isEmpty();
        hasExplicitWorldRemoval |= hasResolvedWorldCoverageContraction(
                updatedWorldTlas.submittedWithPendingBacklog(),
                publishedScene.worldSectionKeys(),
                updatedWorldTlas.sectionKeys()
        );
        if (shouldProtectBoundWorldSceneCoverage(
                publishedScene.worldTlas() != null,
                latestViewRevision,
                publishedScene.worldViewRevision(),
                publishedScene.worldSectionKeys(),
                updatedWorldTlas.sectionKeys(),
                updatedWorldTlas.viewState().visibleSectionKeys(),
                hasExplicitWorldRemoval
        )) {
            worldTlasCache.discardUnboundWorldTlas(updatedWorldTlas, "frontCoverageIncomplete");
            coverageProtectedWorldSceneDiscards++;
            return;
        }
        if (isTransformOnlyWorldTlasUpdate(
                updatedWorldTlas,
                publishedScene.worldTlas(),
                publishedScene.worldSectionKeys(),
                publishedScene.materialSnapshot()
        )) {
            if (pendingMaterialOnlyBind != null) {
                deferWorldSceneBind(updatedWorldTlas, "dynamicTransformMaterialBindPending");
                return;
            }
            bindTransformOnlyWorldScene(updatedWorldTlas);
            return;
        }
        if (!worldSceneDescriptorsCanBeUpdated || pendingMaterialOnlyBind != null) {
            deferWorldSceneBind(updatedWorldTlas, "worldSceneDescriptorBusy");
            return;
        }
        RtSceneReadiness readiness = worldTlasCache.readiness();
        String bindReason = readiness.frameDispatchBlockReason(update.backlogSnapshot());
        boolean streamingWorldSceneUpdate = isStreamingWorldSceneUpdate(
                updatedWorldTlas,
                bindReason,
                immediateStreamingBindMaxFaces
        );
        if (shouldDeferWorldSceneMaterialUpload(
                forceCurrentWorldTlas || shouldBindStreamingWorldSceneImmediately(updatedWorldTlas),
                streamingWorldSceneUpdate,
                update.backlogSnapshot(),
                pendingWorldSceneBind != null,
                System.nanoTime(),
                nextStreamingSceneBindNanos,
                0L,
                maxStreamingSceneBindDeferrals
        )) {
            if (streamingWorldSceneUpdate) {
                streamingSceneBindIntervalDeferrals++;
            }
            deferWorldSceneBind(updatedWorldTlas, bindReason);
            return;
        }
        rememberStreamingSceneBindWindow(streamingWorldSceneUpdate);
        submitWorldSceneMaterialUpload(updatedWorldTlas, bindReason, forceCurrentWorldTlas);
    }

    static boolean shouldProtectBoundWorldSceneCoverage(
            boolean hasBoundWorldScene,
            long latestViewRevision,
            long publishedWorldViewRevision,
            Set<SectionKey> publishedSectionKeys,
            Set<SectionKey> candidateSectionKeys,
            List<SectionKey> candidateViewSectionKeys,
            boolean hasExplicitWorldRemoval
    ) {
        Objects.requireNonNull(publishedSectionKeys, "publishedSectionKeys");
        Objects.requireNonNull(candidateSectionKeys, "candidateSectionKeys");
        Objects.requireNonNull(candidateViewSectionKeys, "candidateViewSectionKeys");
        if (!hasBoundWorldScene
                || publishedSectionKeys.isEmpty()
                || hasExplicitWorldRemoval
                || latestViewRevision < 0L
                || publishedWorldViewRevision < 0L
                || candidateSectionKeys.containsAll(publishedSectionKeys)) {
            return false;
        }
        return candidateViewSectionKeys.isEmpty()
                || !candidateSectionKeys.containsAll(candidateViewSectionKeys);
    }

    static boolean hasResolvedWorldCoverageContraction(
            boolean submittedWithPendingBacklog,
            Set<SectionKey> publishedSectionKeys,
            Set<SectionKey> candidateSectionKeys
    ) {
        Objects.requireNonNull(publishedSectionKeys, "publishedSectionKeys");
        Objects.requireNonNull(candidateSectionKeys, "candidateSectionKeys");
        return !submittedWithPendingBacklog
                && !publishedSectionKeys.isEmpty()
                && !candidateSectionKeys.containsAll(publishedSectionKeys);
    }

    static boolean isStreamingWorldSceneUpdate(
            RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas,
            String bindReason
    ) {
        Objects.requireNonNull(updatedWorldTlas, "updatedWorldTlas");
        bindReason = Objects.requireNonNull(bindReason, "bindReason");
        return isStreamingWorldSceneUpdate(updatedWorldTlas, bindReason, 0L);
    }

    static boolean isStreamingWorldSceneUpdate(boolean submittedWithPendingBacklog, String bindReason) {
        return isStreamingWorldSceneUpdate(submittedWithPendingBacklog, bindReason, 0, 0L);
    }

    static boolean isStreamingWorldSceneUpdate(
            boolean submittedWithPendingBacklog,
            String bindReason,
            int materialFaceCount,
            long immediateStreamingBindMaxFaces
    ) {
        bindReason = Objects.requireNonNull(bindReason, "bindReason");
        if (submittedWithPendingBacklog || !RtSceneReadiness.READY_REASON.equals(bindReason)) {
            return true;
        }
        if (materialFaceCount < 0) {
            throw new IllegalArgumentException("materialFaceCount must not be negative");
        }
        if (immediateStreamingBindMaxFaces < 0L) {
            throw new IllegalArgumentException("immediateStreamingBindMaxFaces must not be negative");
        }
        return materialFaceCount > immediateStreamingBindMaxFaces;
    }

    private static boolean isStreamingWorldSceneUpdate(
            RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas,
            String bindReason,
            long immediateStreamingBindMaxFaces
    ) {
        Objects.requireNonNull(updatedWorldTlas, "updatedWorldTlas");
        return isStreamingWorldSceneUpdate(
                updatedWorldTlas.submittedWithPendingBacklog(),
                bindReason,
                updatedWorldTlas.materialSnapshot().faceCount(),
                immediateStreamingBindMaxFaces
        );
    }

    static boolean shouldDeferWorldSceneMaterialUpload(
            boolean forceCurrentWorldTlas,
            boolean streamingWorldSceneUpdate,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog,
            boolean pendingWorldSceneBindPresent,
            long nowNanos,
            long nextStreamingSceneBindNanos,
            long deferredPolls,
            long maxDeferredPolls
    ) {
        Objects.requireNonNull(rendererBacklog, "rendererBacklog");
        if (deferredPolls < 0L) {
            throw new IllegalArgumentException("deferredPolls must not be negative");
        }
        if (maxDeferredPolls <= 0L) {
            throw new IllegalArgumentException("maxDeferredPolls must be positive");
        }
        if (forceCurrentWorldTlas) {
            return false;
        }
        if (pendingWorldSceneBindPresent) {
            return true;
        }
        if (deferredPolls >= maxDeferredPolls) {
            return false;
        }
        if (streamingWorldSceneUpdate && nowNanos < nextStreamingSceneBindNanos) {
            return true;
        }
        if (rendererBacklog.hasPendingRendererWork()) {
            return true;
        }
        return false;
    }

    private void rememberStreamingSceneBindWindow(boolean streamingWorldSceneUpdate) {
        if (streamingWorldSceneUpdate && minStreamingSceneBindIntervalNanos > 0L) {
            nextStreamingSceneBindNanos = System.nanoTime() + minStreamingSceneBindIntervalNanos;
        }
    }

    private void submitWorldSceneMaterialUpload(
            RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas,
            String bindReason,
            boolean urgentWorldSceneBind
    ) {
        if (pendingMaterialOnlyBind != null) {
            RtMaterialDiagnostics.materialBindDeferred(
                    "worldScene",
                    "materialOnlyBindPending",
                    updatedWorldTlas.materialSnapshot().revision(),
                    updatedWorldTlas.materialSnapshot().textureSnapshot().revision()
            );
            deferWorldSceneBind(updatedWorldTlas, bindReason);
            return;
        }
        try {
            RtSceneMaterialTable.PendingUpload materialUpload =
                    sceneMaterialTable.submitUploadAsync(
                            buildCommandContext,
                            updatedWorldTlas.materialSnapshot(),
                            rayTracingPipeline.canUpdateMaterialBuffersInPlace()
                    );
            if (materialUpload == null) {
                RtMaterialDiagnostics.materialOnlyDecision(
                        "worldSceneUploadDeduplicated",
                        publishedScene.materialSnapshot().revision(),
                        updatedWorldTlas.materialSnapshot().revision(),
                        publishedScene.materialSnapshot().textureSnapshot().revision(),
                        updatedWorldTlas.materialSnapshot().textureSnapshot().revision()
                );
                bindWorldSceneDescriptors(updatedWorldTlas, false, bindReason);
                if (urgentWorldSceneBind) {
                    pendingInteractiveWorldSceneBindUrgency = false;
                }
                return;
            }
            replacePendingWorldSceneBind(
                    new PendingWorldSceneBind(updatedWorldTlas, materialUpload, bindReason, urgentWorldSceneBind),
                    "replacedByNewWorldScene"
            );
            if (urgentWorldSceneBind) {
                pendingInteractiveWorldSceneBindUrgency = false;
            }
            asyncSceneBindSubmissions++;
            RtTakeoverTimeline.logEdge(
                    "materialUploadSubmitted",
                    "worldTlasRevision=" + updatedWorldTlas.revision()
                            + ", materialRevision=" + updatedWorldTlas.materialSnapshot().revision()
                            + ", textureRevision=" + updatedWorldTlas.materialSnapshot().textureSnapshot().revision()
                            + ", instances=" + updatedWorldTlas.instanceCount()
            );
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            RtMaterialDiagnostics.materialFailure(
                    "submitWorldSceneMaterialUpload",
                    updatedWorldTlas.materialSnapshot().revision(),
                    updatedWorldTlas.materialSnapshot().textureSnapshot().revision(),
                    ex.getClass().getSimpleName()
            );
            worldTlasCache.rollbackUnboundWorldTlas(updatedWorldTlas, ex);
            throw ex;
        }
    }

    private void submitMaterialOnlyUploadIfNeeded(
            RendererFrameUpdate update,
            boolean allowInPlaceMaterialUpdate
    ) {
        Objects.requireNonNull(update, "update");
        if (pendingMaterialOnlyBind != null) {
            RtMaterialDiagnostics.materialBindDeferred(
                    "materialOnly",
                    "materialOnlyBindAlreadyPending",
                    publishedScene.materialSnapshot().revision(),
                    publishedScene.materialSnapshot().textureSnapshot().revision()
            );
            return;
        }
        if (pendingWorldSceneBind != null || deferredWorldSceneBind != null) {
            asyncMaterialOnlySkippedPendingWorldBind++;
            RtMaterialDiagnostics.materialBindDeferred(
                    "materialOnly",
                    "worldSceneBindPending",
                    publishedScene.materialSnapshot().revision(),
                    publishedScene.materialSnapshot().textureSnapshot().revision()
            );
            return;
        }
        if (publishedScene.worldTlas() == null || publishedScene.materialSnapshot().sectionCount() <= 0) {
            asyncMaterialOnlySkippedNoBoundWorld++;
            RtMaterialDiagnostics.materialOnlyDecision(
                    "skippedNoBoundWorld",
                    publishedScene.materialSnapshot().revision(),
                    publishedScene.materialSnapshot().revision(),
                    publishedScene.materialSnapshot().textureSnapshot().revision(),
                    publishedScene.materialSnapshot().textureSnapshot().revision()
            );
            return;
        }
        long sectionMaterialRevision = sectionBlasCache.materialRevision();
        long dynamicMaterialRevision = dynamicBlasCache.materialRevision();
        long textureRevision = RtTextureCatalog.revision();
        if (!materialGenerationIsDirty(
                sectionMaterialRevision,
                dynamicMaterialRevision,
                textureRevision,
                publishedScene.sectionMaterialRevision(),
                publishedScene.dynamicMaterialRevision(),
                publishedScene.materialSnapshot().textureSnapshot().revision()
        )) {
            asyncMaterialOnlySkippedUnchanged++;
            return;
        }
        RtSceneMaterialTable.Snapshot nextMaterialSnapshot =
                worldTlasCache.snapshotBuiltMaterialForCurrentGeometry(sectionBlasCache, dynamicBlasCache);
        if (nextMaterialSnapshot == null) {
            asyncMaterialOnlySkippedUnchanged++;
            RtMaterialDiagnostics.materialOnlyDecision(
                    "skippedNoGeometryMaterialChange",
                    publishedScene.materialSnapshot().revision(),
                    publishedScene.materialSnapshot().revision(),
                    publishedScene.materialSnapshot().textureSnapshot().revision(),
                    RtTextureCatalog.revision()
            );
            return;
        }
        nextMaterialSnapshot = nextMaterialSnapshot.withCurrentTextureSnapshot();
        if (!shouldSubmitMaterialOnlyUpload(publishedScene.materialSnapshot(), nextMaterialSnapshot)) {
            if (!materialGenerationCanAdvanceWithoutUpload(publishedScene.materialSnapshot(), nextMaterialSnapshot)) {
                RtMaterialDiagnostics.materialOnlyDecision(
                        "deferredForTlasLayoutChange",
                        publishedScene.materialSnapshot().revision(),
                        nextMaterialSnapshot.revision(),
                        publishedScene.materialSnapshot().textureSnapshot().revision(),
                        nextMaterialSnapshot.textureSnapshot().revision()
                );
                asyncMaterialOnlySkippedUnchanged++;
                return;
            }
            RtMaterialDiagnostics.materialOnlyDecision(
                    "skippedSignatureOrLayoutUnchanged",
                    publishedScene.materialSnapshot().revision(),
                    nextMaterialSnapshot.revision(),
                    publishedScene.materialSnapshot().textureSnapshot().revision(),
                    nextMaterialSnapshot.textureSnapshot().revision()
            );
            publishedScene = publishedScene.publishMaterial(
                    nextMaterialSnapshot,
                    sectionMaterialRevision,
                    dynamicMaterialRevision,
                    publishedScene.descriptorGeneration(),
                    RtScenePublication.Reason.MATERIAL_METADATA_ONLY
            );
            asyncMaterialOnlySkippedUnchanged++;
            return;
        }

        RtSceneMaterialTable.PendingUpload materialUpload =
                sceneMaterialTable.submitUploadAsync(
                        buildCommandContext,
                        nextMaterialSnapshot,
                        allowInPlaceMaterialUpdate
                );
        if (materialUpload == null) {
            RtMaterialDiagnostics.materialOnlyDecision(
                    "uploadDeduplicated",
                    publishedScene.materialSnapshot().revision(),
                    nextMaterialSnapshot.revision(),
                    publishedScene.materialSnapshot().textureSnapshot().revision(),
                    nextMaterialSnapshot.textureSnapshot().revision()
            );
            publishedScene = publishedScene.publishMaterial(
                    nextMaterialSnapshot,
                    sectionMaterialRevision,
                    dynamicMaterialRevision,
                    publishedScene.descriptorGeneration(),
                    RtScenePublication.Reason.MATERIAL_UPLOAD_DEDUPLICATED
            );
            asyncMaterialOnlySkippedUnchanged++;
            return;
        }
        pendingMaterialOnlyBind = new PendingMaterialOnlyBind(
                nextMaterialSnapshot,
                materialUpload,
                sectionMaterialRevision,
                dynamicMaterialRevision
        );
        asyncMaterialOnlySubmissions++;
        RtMaterialDiagnostics.materialOnlyDecision(
                "uploadSubmitted",
                publishedScene.materialSnapshot().revision(),
                nextMaterialSnapshot.revision(),
                publishedScene.materialSnapshot().textureSnapshot().revision(),
                nextMaterialSnapshot.textureSnapshot().revision()
        );
    }

    static boolean shouldSubmitMaterialOnlyUpload(
            RtSceneMaterialTable.Snapshot boundMaterialSnapshot,
            RtSceneMaterialTable.Snapshot nextMaterialSnapshot
    ) {
        Objects.requireNonNull(boundMaterialSnapshot, "boundMaterialSnapshot");
        Objects.requireNonNull(nextMaterialSnapshot, "nextMaterialSnapshot");
        if (boundMaterialSnapshot.sectionCount() <= 0 || nextMaterialSnapshot.sectionCount() <= 0) {
            return false;
        }
        if (boundMaterialSnapshot.instanceLayoutHash() != nextMaterialSnapshot.instanceLayoutHash()) {
            return false;
        }
        return !nextMaterialSnapshot.signature().equals(boundMaterialSnapshot.signature());
    }

    static boolean materialGenerationCanAdvanceWithoutUpload(
            RtSceneMaterialTable.Snapshot boundMaterialSnapshot,
            RtSceneMaterialTable.Snapshot nextMaterialSnapshot
    ) {
        Objects.requireNonNull(boundMaterialSnapshot, "boundMaterialSnapshot");
        Objects.requireNonNull(nextMaterialSnapshot, "nextMaterialSnapshot");
        return boundMaterialSnapshot.sectionCount() > 0
                && nextMaterialSnapshot.sectionCount() > 0
                && boundMaterialSnapshot.instanceLayoutHash() == nextMaterialSnapshot.instanceLayoutHash()
                && nextMaterialSnapshot.signature().equals(boundMaterialSnapshot.signature());
    }

    static boolean materialGenerationIsDirty(
            long sectionMaterialRevision,
            long dynamicMaterialRevision,
            long textureRevision,
            long publishedSectionMaterialRevision,
            long publishedDynamicMaterialRevision,
            long boundTextureRevision
    ) {
        if (sectionMaterialRevision < 0L || dynamicMaterialRevision < 0L || textureRevision < 0L) {
            throw new IllegalArgumentException("current material revisions must not be negative");
        }
        return sectionMaterialRevision != publishedSectionMaterialRevision
                || dynamicMaterialRevision != publishedDynamicMaterialRevision
                || textureRevision != boundTextureRevision;
    }

    private boolean shouldBindStreamingWorldSceneImmediately(RtWorldTlasCache.WorldTlasUpdate update) {
        Objects.requireNonNull(update, "update");
        return update.submittedWithPendingBacklog()
                && update.materialSnapshot().faceCount() <= immediateStreamingBindMaxFaces;
    }

    private void deferWorldSceneBind(RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas, String bindReason) {
        if (deferredWorldSceneBind != null) {
            throw new IllegalStateException("only one unbound deferred world scene is allowed");
        }
        deferredWorldSceneBind = new DeferredWorldSceneBind(updatedWorldTlas, bindReason, 0L);
        deferredWorldSceneBinds++;
    }

    private void submitDeferredWorldSceneBindIfReady(
            RendererFrameUpdate update,
            boolean worldSceneDescriptorsCanBeUpdated
    ) {
        submitDeferredWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated, false);
    }

    private void submitDeferredWorldSceneBindIfReady(
            RendererFrameUpdate update,
            boolean worldSceneDescriptorsCanBeUpdated,
            boolean forceCurrentWorldTlas
    ) {
        DeferredWorldSceneBind deferred = deferredWorldSceneBind;
        if (deferred == null) {
            return;
        }
        if (isTransformOnlyWorldTlasUpdate(
                deferred.worldTlasUpdate(),
                publishedScene.worldTlas(),
                publishedScene.worldSectionKeys(),
                publishedScene.materialSnapshot()
        )) {
            if (pendingMaterialOnlyBind != null) {
                asyncSceneBindDescriptorDeferrals++;
                return;
            }
            deferredWorldSceneBind = null;
            submittedDeferredWorldSceneBinds++;
            bindTransformOnlyWorldScene(deferred.worldTlasUpdate());
            return;
        }
        if (!worldSceneDescriptorsCanBeUpdated || pendingWorldSceneBind != null || pendingMaterialOnlyBind != null) {
            asyncSceneBindDescriptorDeferrals++;
            return;
        }
        boolean streamingWorldSceneUpdate = isStreamingWorldSceneUpdate(
                deferred.worldTlasUpdate(),
                deferred.bindReason(update),
                immediateStreamingBindMaxFaces
        );
        if (shouldDeferWorldSceneMaterialUpload(
                forceCurrentWorldTlas || shouldBindStreamingWorldSceneImmediately(deferred.worldTlasUpdate()),
                streamingWorldSceneUpdate,
                update.backlogSnapshot(),
                false,
                System.nanoTime(),
                nextStreamingSceneBindNanos,
                deferred.deferrals(),
                maxStreamingSceneBindDeferrals
        )) {
            if (streamingWorldSceneUpdate) {
                streamingSceneBindIntervalDeferrals++;
            }
            deferredWorldSceneBindDeferrals++;
            deferredWorldSceneBind = deferred.withAdditionalDeferral();
            return;
        }

        deferredWorldSceneBind = null;
        submittedDeferredWorldSceneBinds++;
        rememberStreamingSceneBindWindow(streamingWorldSceneUpdate);
        submitWorldSceneMaterialUpload(deferred.worldTlasUpdate(), deferred.bindReason(update), forceCurrentWorldTlas);
    }

    private void bindTransformOnlyWorldScene(RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas) {
        long nextDescriptorGeneration = Math.addExact(rayTracingPipeline.activeDescriptorGeneration(), 1L);
        RtScenePublication nextPublication = publishedScene.publishWorld(
                updatedWorldTlas,
                nextDescriptorGeneration,
                RtScenePublication.Reason.WORLD_TRANSFORM_REFIT
        );
        RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding =
                rayTracingPipeline.bindWorldSceneLazily(
                        updatedWorldTlas.topLevelAccelerationStructure(),
                        publishedScene.dynamicTlas(),
                        sceneMaterialTable
                );
        if (!descriptorBinding.advanced()) {
            throw new IllegalStateException("transform-only TLAS bind did not advance the descriptor generation");
        }
        if (descriptorBinding.activeGeneration() != nextPublication.descriptorGeneration()) {
            throw new IllegalStateException("transform-only descriptor generation diverged from its publication");
        }
        worldTlasCache.commitBoundWorldTlas(
                updatedWorldTlas,
                RtSceneReadiness.READY_REASON,
                descriptorBinding.previousGeneration()
        );
        publishedScene = nextPublication;
        recordBoundWorldTlas(updatedWorldTlas);
        maybeLogWorldTlasBound(
                updatedWorldTlas.revision(),
                updatedWorldTlas.instanceCount(),
                "dynamicTransformRefit"
        );
    }

    static boolean isTransformOnlyWorldTlasUpdate(
            RtWorldTlasCache.WorldTlasUpdate update,
            RtAccelerationStructure publishedWorldTlas,
            Set<SectionKey> publishedSectionKeys,
            RtSceneMaterialTable.Snapshot boundMaterialSnapshot
    ) {
        Objects.requireNonNull(update, "update");
        Objects.requireNonNull(publishedSectionKeys, "publishedSectionKeys");
        Objects.requireNonNull(boundMaterialSnapshot, "boundMaterialSnapshot");
        return publishedWorldTlas != null
                && update.previousTopLevelAccelerationStructure() == publishedWorldTlas
                && update.sectionRevision() == update.previousSectionRevision()
                && update.sectionResourceRevision() == update.previousSectionResourceRevision()
                && update.dynamicRevision() > update.previousDynamicRevision()
                && update.dynamicTopologyRevision() == update.previousDynamicTopologyRevision()
                && update.dynamicGeometryRevision() == update.previousDynamicGeometryRevision()
                && update.instanceTopologyHash() == update.previousInstanceTopologyHash()
                && update.instanceCount() == update.previousInstanceCount()
                && update.sectionInstanceCount() == update.previousSectionInstanceCount()
                && update.dynamicInstanceCount() == update.previousDynamicInstanceCount()
                && update.sectionKeys().equals(publishedSectionKeys)
                && update.materialSnapshot().instanceLayoutHash() == boundMaterialSnapshot.instanceLayoutHash()
                && update.materialSnapshot().signature().equals(boundMaterialSnapshot.signature());
    }

    private void completePendingWorldSceneBindIfReady(
            RendererFrameUpdate update,
            boolean worldSceneDescriptorsCanBeUpdated
    ) {
        PendingWorldSceneBind pending = pendingWorldSceneBind;
        if (pending == null) {
            return;
        }
        if (!worldSceneDescriptorsCanBeUpdated) {
            asyncSceneBindDescriptorDeferrals++;
            RtMaterialDiagnostics.materialBindDeferred(
                    "worldScene",
                    "descriptorGenerationBusy",
                    pending.worldTlasUpdate().materialSnapshot().revision(),
                    pending.worldTlasUpdate().materialSnapshot().textureSnapshot().revision()
            );
            return;
        }

        RtSceneMaterialTable.ActivatedUpload activatedUpload =
                sceneMaterialTable.activateUploadIfReady(pending.materialUpload());
        if (activatedUpload == null) {
            asyncSceneBindPollsNotReady++;
            RtTakeoverTimeline.logEdgeOnce(
                    "materialUploadNotReady:" + pending.worldTlasUpdate().revision(),
                    "materialUploadPollNotReady",
                    "worldTlasRevision=" + pending.worldTlasUpdate().revision()
                            + ", materialRevision=" + pending.worldTlasUpdate().materialSnapshot().revision()
                            + ", pollsNotReady=" + asyncSceneBindPollsNotReady
            );
            RtMaterialDiagnostics.materialUploadAwaiting(
                    "worldScene",
                    pending.worldTlasUpdate().materialSnapshot().revision(),
                    pending.worldTlasUpdate().materialSnapshot().textureSnapshot().revision()
            );
            return;
        }

        try {
            long nextDescriptorGeneration = Math.addExact(rayTracingPipeline.activeDescriptorGeneration(), 1L);
            RtScenePublication nextPublication = publishedScene.publishWorld(
                    pending.worldTlasUpdate(),
                    nextDescriptorGeneration,
                    RtScenePublication.Reason.WORLD_TLAS
            );
            RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding = rayTracingPipeline.bindWorldScene(
                    pending.worldTlasUpdate().topLevelAccelerationStructure(),
                    publishedScene.dynamicTlas(),
                    sceneMaterialTable,
                    activatedUpload.materialBuffersChanged()
            );
            if (!descriptorBinding.advanced()) {
                throw new IllegalStateException("world TLAS bind did not advance the descriptor generation");
            }
            if (descriptorBinding.activeGeneration() != nextPublication.descriptorGeneration()) {
                throw new IllegalStateException("world TLAS descriptor generation diverged from its publication");
            }
            activatedUpload.commit(descriptorBinding.previousGeneration());
            worldTlasCache.commitBoundWorldTlas(
                    pending.worldTlasUpdate(),
                    pending.bindReason(update),
                    descriptorBinding.previousGeneration()
            );
            publishedScene = nextPublication;
            pendingWorldSceneBind = null;
            asyncSceneBindCompletions++;
            RtTakeoverTimeline.logEdge(
                    "worldSceneBound",
                    "worldTlasRevision=" + pending.worldTlasUpdate().revision()
                            + ", materialRevision=" + pending.worldTlasUpdate().materialSnapshot().revision()
                            + ", descriptorGeneration=" + descriptorBinding.activeGeneration()
                            + ", sections=" + publishedScene.worldSectionKeys().size()
            );
            recordBoundWorldTlas(pending.worldTlasUpdate());
            maybeLogWorldTlasBound(
                    pending.worldTlasUpdate().revision(),
                    pending.worldTlasUpdate().instanceCount(),
                    pending.bindReason(update)
            );
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            pendingWorldSceneBind = null;
            RtMaterialDiagnostics.materialFailure(
                    "completePendingWorldSceneBind",
                    pending.worldTlasUpdate().materialSnapshot().revision(),
                    pending.worldTlasUpdate().materialSnapshot().textureSnapshot().revision(),
                    ex.getClass().getSimpleName()
            );
            try {
                activatedUpload.rollback();
            } catch (RuntimeException rollbackFailure) {
                ex.addSuppressed(rollbackFailure);
            }
            worldTlasCache.rollbackUnboundWorldTlas(pending.worldTlasUpdate(), ex);
            throw ex;
        }
    }

    private boolean completePendingMaterialOnlyBindIfReady(
            RendererFrameUpdate update,
            boolean worldSceneDescriptorsCanBeUpdated
    ) {
        Objects.requireNonNull(update, "update");
        PendingMaterialOnlyBind pending = pendingMaterialOnlyBind;
        if (pending == null) {
            return false;
        }
        if (!worldSceneDescriptorsCanBeUpdated) {
            asyncMaterialOnlyDescriptorDeferrals++;
            RtMaterialDiagnostics.materialBindDeferred(
                    "materialOnly",
                    "descriptorGenerationBusy",
                    pending.materialSnapshot().revision(),
                    pending.materialSnapshot().textureSnapshot().revision()
            );
            return false;
        }

        RtSceneMaterialTable.ActivatedUpload activatedUpload =
                sceneMaterialTable.activateUploadIfReady(pending.materialUpload());
        if (activatedUpload == null) {
            asyncMaterialOnlyPollsNotReady++;
            RtMaterialDiagnostics.materialUploadAwaiting(
                    "materialOnly",
                    pending.materialSnapshot().revision(),
                    pending.materialSnapshot().textureSnapshot().revision()
            );
            return false;
        }

        try {
            long retiredDescriptorGeneration = 0L;
            long nextDescriptorGeneration = rayTracingPipeline.activeDescriptorGeneration();
            if (activatedUpload.materialBuffersChanged()) {
                if (publishedScene.worldTlas() == null) {
                    throw new IllegalStateException("cannot refresh material descriptors before a world TLAS is bound");
                }
                RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding =
                        rayTracingPipeline.bindWorldScene(
                                publishedScene.worldTlas(),
                                publishedScene.dynamicTlas(),
                                sceneMaterialTable,
                                true
                        );
                if (!descriptorBinding.advanced()) {
                    throw new IllegalStateException("material bind did not advance the descriptor generation");
                }
                retiredDescriptorGeneration = descriptorBinding.previousGeneration();
                nextDescriptorGeneration = descriptorBinding.activeGeneration();
            }
            RtScenePublication nextPublication = publishedScene.publishMaterial(
                    pending.materialSnapshot(),
                    pending.sectionMaterialRevision(),
                    pending.dynamicMaterialRevision(),
                    nextDescriptorGeneration,
                    RtScenePublication.Reason.MATERIAL_ONLY
            );
            activatedUpload.commit(retiredDescriptorGeneration);
            publishedScene = nextPublication;
            pendingMaterialOnlyBind = null;
            if (pendingInteractiveWorldSceneBindUrgency
                    && materialOnlyBindSettlesInteractiveUrgency(
                    sceneReadiness(),
                    pendingWorldSceneBind != null,
                    deferredWorldSceneBind != null,
                    sectionBlasCache.snapshotTlasBuildStats().materialRevision(),
                    publishedScene.materialSnapshot().revision()
            )) {
                pendingInteractiveWorldSceneBindUrgency = false;
            }
            asyncMaterialOnlyCompletions++;
            RtMaterialDiagnostics.materialOnlyDecision(
                    "bindCompleted",
                    publishedScene.materialSnapshot().revision(),
                    pending.materialSnapshot().revision(),
                    publishedScene.materialSnapshot().textureSnapshot().revision(),
                    pending.materialSnapshot().textureSnapshot().revision()
            );
            return true;
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            pendingMaterialOnlyBind = null;
            RtMaterialDiagnostics.materialFailure(
                    "completePendingMaterialOnlyBind",
                    pending.materialSnapshot().revision(),
                    pending.materialSnapshot().textureSnapshot().revision(),
                    ex.getClass().getSimpleName()
            );
            try {
                activatedUpload.rollback();
            } catch (RuntimeException rollbackFailure) {
                ex.addSuppressed(rollbackFailure);
            }
            throw ex;
        }
    }

    static boolean materialOnlyBindSettlesInteractiveUrgency(
            RtSceneReadiness readiness,
            boolean pendingWorldSceneBindPresent,
            boolean deferredWorldSceneBindPresent,
            long sectionMaterialRevision,
            long boundMaterialRevision
    ) {
        Objects.requireNonNull(readiness, "readiness");
        if (sectionMaterialRevision < 0L || boundMaterialRevision < 0L) {
            throw new IllegalArgumentException("material revisions must not be negative");
        }
        return !pendingWorldSceneBindPresent
                && !deferredWorldSceneBindPresent
                && readiness.worldTlasReady()
                && readiness.builtRevisionIsCurrent()
                && !readiness.hasPendingRtBuilds()
                && boundMaterialRevision >= sectionMaterialRevision;
    }

    private void bindWorldSceneDescriptors(
            RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas,
            boolean materialBuffersChanged,
            String bindReason
    ) {
        long nextDescriptorGeneration = Math.addExact(rayTracingPipeline.activeDescriptorGeneration(), 1L);
        RtScenePublication nextPublication = publishedScene.publishWorld(
                updatedWorldTlas,
                nextDescriptorGeneration,
                RtScenePublication.Reason.WORLD_TLAS
        );
        RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding = rayTracingPipeline.bindWorldScene(
                updatedWorldTlas.topLevelAccelerationStructure(),
                publishedScene.dynamicTlas(),
                sceneMaterialTable,
                materialBuffersChanged
        );
        if (!descriptorBinding.advanced()) {
            throw new IllegalStateException("world TLAS bind did not advance the descriptor generation");
        }
        if (descriptorBinding.activeGeneration() != nextPublication.descriptorGeneration()) {
            throw new IllegalStateException("world TLAS descriptor generation diverged from its publication");
        }
        worldTlasCache.commitBoundWorldTlas(
                updatedWorldTlas,
                bindReason,
                descriptorBinding.previousGeneration()
        );
        publishedScene = nextPublication;
        recordBoundWorldTlas(updatedWorldTlas);
        maybeLogWorldTlasBound(updatedWorldTlas.revision(), updatedWorldTlas.instanceCount(), bindReason);
    }

    private void recordBoundWorldTlas(RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas) {
        RtFirstFrontCausalityRecorder.recordWorld(
                "worldTlasBound",
                updatedWorldTlas.revision(),
                "sections=" + publishedScene.worldSectionKeys().size()
                        + ", viewRevision=" + publishedScene.worldViewRevision()
        );
        RtSceneCausalityRecorder.recordWorld(
                updatedWorldTlas.revision(),
                publishedScene.worldSectionKeys().size(),
                publishedScene.worldViewRevision(),
                0
        );
        for (SectionKey key : publishedScene.worldSectionKeys()) {
            long contentRevision = publishedScene.worldSectionContentRevisions().getOrDefault(key, -1L);
            RtSceneCausalityRecorder.recordSection(
                    RtSceneCausalityRecorder.SECTION_TLAS_BOUND,
                    key,
                    contentRevision,
                    updatedWorldTlas.revision(),
                    publishedScene.worldViewRevision(),
                    0
            );
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_TLAS_BOUND,
                    SectionLifecycleFlightRecorder.SOURCE_UNKNOWN,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    key,
                    0,
                    updatedWorldTlas.revision(),
                    contentRevision,
                    publishedScene.worldViewRevision(),
                    0,
                    publishedScene.worldSectionKeys().size(),
                    publishedScene.generation()
            );
        }
    }

    private void maybeLogWorldTlasBound(long revision, int instances, String bindReason) {
        loggedWorldTlasBinds++;
        if (loggedWorldTlasBinds > INITIAL_WORLD_TLAS_BIND_LOGS
                && loggedWorldTlasBinds % WORLD_TLAS_STATUS_LOG_INTERVAL != 0L) {
            return;
        }
        MCVulkanRT.LOGGER.info(
                "rt world TLAS bound for dispatch: revision={}, instances={}, bindReason={}, {}",
                revision,
                instances,
                bindReason,
                worldTlasCache.readiness().asLogFragment()
        );
    }

    private void replacePendingWorldSceneBind(PendingWorldSceneBind replacement, String reason) {
        PendingWorldSceneBind previous = pendingWorldSceneBind;
        pendingWorldSceneBind = Objects.requireNonNull(replacement, "replacement");
        if (previous == null) {
            return;
        }
        asyncSceneBindReplacements++;
        try {
            previous.close();
        } catch (RuntimeException ex) {
            worldTlasCache.rollbackUnboundWorldTlas(previous.worldTlasUpdate(), ex);
            throw ex;
        }
        worldTlasCache.discardUnboundWorldTlas(previous.worldTlasUpdate(), reason);
    }

    private long protectedSectionRevision() {
        long protectedRevision = worldTlasCache.protectedSectionRevision();
        PendingWorldSceneBind pending = pendingWorldSceneBind;
        if (pending != null) {
            protectedRevision = Math.min(
                    protectedRevision,
                    pending.worldTlasUpdate().previousSectionResourceRevision()
            );
        }
        DeferredWorldSceneBind deferred = deferredWorldSceneBind;
        if (deferred != null) {
            protectedRevision = Math.min(
                    protectedRevision,
                    deferred.worldTlasUpdate().previousSectionResourceRevision()
            );
        }
        return protectedRevision;
    }

    private long protectedDynamicRevision() {
        long protectedRevision = worldTlasCache.protectedDynamicRevision();
        PendingWorldSceneBind pending = pendingWorldSceneBind;
        if (pending != null) {
            protectedRevision = Math.min(protectedRevision, pending.worldTlasUpdate().previousDynamicRevision());
        }
        DeferredWorldSceneBind deferred = deferredWorldSceneBind;
        if (deferred != null) {
            protectedRevision = Math.min(protectedRevision, deferred.worldTlasUpdate().previousDynamicRevision());
        }
        return protectedRevision;
    }

    private long protectedSectionSceneRevision() {
        long protectedRevision = worldTlasCache.protectedSectionSceneRevision();
        PendingWorldSceneBind pending = pendingWorldSceneBind;
        if (pending != null) {
            protectedRevision = Math.min(
                    protectedRevision,
                    pending.worldTlasUpdate().previousSectionRevision()
            );
        }
        DeferredWorldSceneBind deferred = deferredWorldSceneBind;
        if (deferred != null) {
            protectedRevision = Math.min(
                    protectedRevision,
                    deferred.worldTlasUpdate().previousSectionRevision()
            );
        }
        return protectedRevision;
    }

    private void releaseRetiredBlasesThroughProtectedRevisions() {
        sectionBlasCache.releaseRetiredBlasesThrough(
                protectedSectionRevision(),
                protectedSectionSceneRevision()
        );
        dynamicBlasCache.releaseRetiredBlasesThrough(protectedDynamicRevision());
    }

    private void closePendingWorldSceneBind() {
        PendingWorldSceneBind pending = pendingWorldSceneBind;
        if (pending == null) {
            return;
        }
        pendingWorldSceneBind = null;
        pending.close();
    }

    private void closePendingMaterialOnlyBind() {
        PendingMaterialOnlyBind pending = pendingMaterialOnlyBind;
        if (pending == null) {
            return;
        }
        pendingMaterialOnlyBind = null;
        pending.close();
    }

    private void closePendingDynamicTlasBind() {
        PendingDynamicTlasBind pending = pendingDynamicTlasBind;
        pendingDynamicTlasBind = null;
        if (pending != null) {
            pending.close();
        }
    }

    private void discardDeferredWorldSceneBind(String reason) {
        DeferredWorldSceneBind deferred = deferredWorldSceneBind;
        if (deferred == null) {
            return;
        }
        deferredWorldSceneBind = null;
        discardedDeferredWorldSceneBinds++;
        worldTlasCache.discardUnboundWorldTlas(deferred.worldTlasUpdate(), reason);
    }

    private void closeDeferredWorldSceneBind() {
        discardDeferredWorldSceneBind("closed");
    }

    private void maybeLogWorldTlasDispatch(
            long previousDispatches,
            boolean frameDispatchUseful,
            RtSceneReadiness readiness
    ) {
        RtCore.RuntimeActivity activity = rayTracingPipeline.runtimeActivity();
        if (activity.frameDispatches() <= previousDispatches
                || activity.frameDispatches() == lastLoggedWorldTlasDispatches
                || !readiness.worldTlasReady()
                || !frameDispatchUseful) {
            return;
        }
        lastLoggedWorldTlasDispatches = activity.frameDispatches();
        if (activity.frameDispatches() > INITIAL_WORLD_TLAS_DISPATCH_LOGS
                && activity.frameDispatches() % WORLD_TLAS_STATUS_LOG_INTERVAL != 0L) {
            return;
        }
        MCVulkanRT.LOGGER.info(
                "rt world TLAS dispatch active: {}, frameDispatchUseful={}, {}",
                activity.asLogFragment(),
                frameDispatchUseful,
                readiness.asLogFragment()
        );
    }

    @Override
    public RtFrameSnapshot latestFrameSnapshot() {
        return rayTracingPipeline.latestFrameSnapshot();
    }

    @Override
    public long latestSharedFrameSequence() {
        return rayTracingPipeline.latestSharedFrameSequence();
    }

    @Override
    public RtCore.SharedFrameState latestSharedFrameState() {
        return rayTracingPipeline.latestSharedFrameState();
    }

    @Override
    public RtCore.SharedFrameImage exportLatestSharedFrameImage() {
        if (!sharedPresentationReady()) {
            return null;
        }
        return rayTracingPipeline.exportLatestSharedFrameImage();
    }

    @Override
    public RtCore.SharedFrameImage exportSharedFrameImage(long requiredFrameStateSequence) {
        if (!sharedPresentationReady()) {
            return null;
        }
        return rayTracingPipeline.exportSharedFrameImage(requiredFrameStateSequence);
    }

    @Override
    public boolean acknowledgeSharedFramePresented(long frameStateSequence, long vulkanImage) {
        return rayTracingPipeline.acknowledgeSharedFramePresented(frameStateSequence, vulkanImage);
    }

    @Override
    public boolean deferMinecraftVulkanPresentation(long frameStateSequence) {
        return rayTracingPipeline.deferMinecraftVulkanPresentation(frameStateSequence);
    }

    @Override
    public void discardDeferredMinecraftVulkanPresentation() {
        rayTracingPipeline.discardDeferredMinecraftVulkanPresentation();
    }

    @Override
    public boolean presentToMinecraftVulkanTarget(RenderTarget mainTarget, long frameStateSequence) {
        if (!(Objects.requireNonNull(mainTarget, "mainTarget").getColorTexture() instanceof VulkanGpuTexture target)) {
            return false;
        }
        RtRayTracingPipeline.DirectCopySource source =
                rayTracingPipeline.completedOutputForMinecraftPresentation(frameStateSequence);
        if (source == null) {
            return false;
        }
        if (source.image().width() <= 0 || source.image().height() <= 0
                || target.getWidth(0) <= 0 || target.getHeight(0) <= 0) {
            return false;
        }
        try {
            CommandEncoder minecraftEncoder = RenderSystem.getDevice().createCommandEncoder();
            CommandEncoderBackend backend = ((CommandEncoderAccessor) (Object) minecraftEncoder).mcvulkanrt$backend();
            if (!(backend instanceof VulkanCommandEncoder encoder)) {
                return false;
            }
            org.lwjgl.vulkan.VkCommandBuffer commandBuffer =
                    ((VulkanCommandEncoderAccessor) (Object) encoder).mcvulkanrt$currentCommandBuffer();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                recordSameDevicePresentationBlit(commandBuffer, stack, source, target);
            }
            if (!rayTracingPipeline.acknowledgeSharedFramePresented(frameStateSequence, source.image().image())) {
                throw new IllegalStateException("direct-copy source slot acknowledgement rejected");
            }
            long copyOrdinal = ++minecraftSameDevicePresentationCopies;
            recordMinecraftSameDevicePresentation(copyOrdinal);
            if (copyOrdinal <= 4L) {
                MCVulkanRT.LOGGER.info(
                        "rt same-device presentation copy: ordinal={}, sequence={}, source={}x{} "
                                + "srcOffsets=(0,0)->({},{}) target={}x{} dstOffsets=(0,{})->({},0); "
                                + "mainTargetToSwapchainOwnsFinalYFlip=true",
                        copyOrdinal,
                        frameStateSequence,
                        source.image().width(),
                        source.image().height(),
                        source.image().width(),
                        source.image().height(),
                        target.getWidth(0),
                        target.getHeight(0),
                        target.getHeight(0),
                        target.getWidth(0)
                );
            }
            return true;
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            minecraftSameDevicePresentationFailures++;
            MCVulkanRT.LOGGER.error(
                    "rt same-device Vulkan presentation failed: sequence={}, source=0x{}, target=0x{}",
                    frameStateSequence,
                    Long.toHexString(source.image().image()),
                    Long.toHexString(target.vkImage()),
                    ex
            );
            return false;
        }
    }

    private void recordMinecraftSameDevicePresentation(long copyOrdinal) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long nowNanos = System.nanoTime();
        if (minecraftSameDevicePresentationWindowStartNanos == 0L) {
            minecraftSameDevicePresentationWindowStartNanos = nowNanos;
        }
        minecraftSameDevicePresentationWindowCopies++;
        long windowNanos = nowNanos - minecraftSameDevicePresentationWindowStartNanos;
        if (windowNanos < 1_000_000_000L) {
            return;
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "minecraftSameDevicePresentation",
                "windowMs=" + windowNanos / 1_000_000L
                        + ", copies=" + minecraftSameDevicePresentationWindowCopies
                        + ", fps=" + String.format(
                        java.util.Locale.ROOT,
                        "%.1f",
                        minecraftSameDevicePresentationWindowCopies * 1_000_000_000.0D / windowNanos
                )
                        + ", totalCopies=" + copyOrdinal
                        + ", failures=" + minecraftSameDevicePresentationFailures
        );
        minecraftSameDevicePresentationWindowStartNanos = nowNanos;
        minecraftSameDevicePresentationWindowCopies = 0L;
    }

    private static void recordSameDevicePresentationBlit(
            org.lwjgl.vulkan.VkCommandBuffer commandBuffer,
            MemoryStack stack,
            RtRayTracingPipeline.DirectCopySource source,
            VulkanGpuTexture target
    ) {
        RtGpuImage sourceImage = source.image();
        long targetImage = target.vkImage();
        if (source.layout() == VK10.VK_IMAGE_LAYOUT_GENERAL) {
            recordPresentationLayoutTransition(
                    commandBuffer, stack, sourceImage.image(),
                    VK10.VK_IMAGE_LAYOUT_GENERAL, VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK10.VK_ACCESS_SHADER_WRITE_BIT, VK10.VK_ACCESS_TRANSFER_READ_BIT,
                    KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
            );
        }
        recordPresentationLayoutTransition(
                commandBuffer, stack, targetImage,
                VK10.VK_IMAGE_LAYOUT_GENERAL, VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VK10.VK_ACCESS_SHADER_WRITE_BIT, VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
        );
        VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
        region.get(0).srcSubresource().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0).layerCount(1);
        region.get(0).srcOffsets(0).set(0, 0, 0);
        region.get(0).srcOffsets(1).set(sourceImage.width(), sourceImage.height(), 1);
        region.get(0).dstSubresource().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0).layerCount(1);
        /*
         * This writes into Minecraft's main render target, not its swapchain.
         * VulkanGpuSurface later maps main-target (0, 0)->(width, height) to
         * swapchain (0, height)->(width, 0). Mirror that final destination map
         * here so the raygen image's top row remains the displayed top row.
         */
        region.get(0).dstOffsets(0).set(0, target.getHeight(0), 0);
        region.get(0).dstOffsets(1).set(target.getWidth(0), 0, 1);
        VK10.vkCmdBlitImage(
                commandBuffer, sourceImage.image(), VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                targetImage, VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region, VK10.VK_FILTER_NEAREST
        );
        recordPresentationLayoutTransition(
                commandBuffer, stack, targetImage,
                VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK10.VK_IMAGE_LAYOUT_GENERAL,
                VK10.VK_ACCESS_TRANSFER_WRITE_BIT, VK10.VK_ACCESS_SHADER_WRITE_BIT,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT, VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT
        );
        if (source.layout() == VK10.VK_IMAGE_LAYOUT_GENERAL) {
            recordPresentationLayoutTransition(
                    commandBuffer, stack, sourceImage.image(),
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT, VK10.VK_ACCESS_SHADER_WRITE_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT, KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
            );
        }
    }

    private static void recordPresentationLayoutTransition(
            org.lwjgl.vulkan.VkCommandBuffer commandBuffer,
            MemoryStack stack,
            long image,
            int oldLayout,
            int newLayout,
            int sourceAccess,
            int destinationAccess,
            int sourceStage,
            int destinationStage
    ) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default()
                .oldLayout(oldLayout).newLayout(newLayout)
                .srcAccessMask(sourceAccess).dstAccessMask(destinationAccess)
                .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.get(0).subresourceRange().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
        VK10.vkCmdPipelineBarrier(commandBuffer, sourceStage, destinationStage, 0, null, null, barrier);
    }

    @Override
    public RtCore.RuntimeActivity runtimeActivity() {
        return rayTracingPipeline.runtimeActivity();
    }

    @Override
    public RtCore.NativeFrameTiming nativeFrameTiming() {
        return acceptFrameTiming.snapshot();
    }

    @Override
    public RtCore.NativeDispatchDecision nativeDispatchDecision() {
        return rayTracingPipeline.nativeDispatchDecision();
    }

    @Override
    public RtCore.DynamicGenerationState dynamicGenerationState() {
        return new RtCore.DynamicGenerationState(
                dynamicBlasCache.latestObservedSceneRevision(),
                dynamicBlasCache.revision(),
                dynamicBlasCache.topologyRevision(),
                dynamicBlasCache.geometryRevision(),
                dynamicBlasCache.hasPendingBuild(),
                worldTlasCache.boundDynamicRevision(),
                worldTlasCache.boundDynamicTopologyRevision(),
                worldTlasCache.boundDynamicGeometryRevision(),
                rayTracingPipeline.activeDescriptorGeneration(),
                rayTracingPipeline.latestDynamicSceneRevision(),
                rayTracingPipeline.latestDispatchedDynamicSceneRevision(),
                rayTracingPipeline.latestCompletedDynamicSceneRevision()
        );
    }

    @Override
    public RtCore.ScenePublicationState scenePublicationState() {
        return publishedScene.snapshot();
    }

    @Override
    public RtCore.NativeTerrainOwnership nativeTerrainOwnership() {
        return sectionBlasCache.terrainOwnership(publishedScene.worldSectionKeys());
    }

    @Override
    public RtSceneReadiness sceneReadiness() {
        RtSceneReadiness readiness = worldTlasCache.readiness(sectionBlasCache, dynamicBlasCache);
        return applyPendingWorldSceneReadiness(readiness);
    }

    private RtSceneReadiness observedSceneReadiness() {
        return applyPendingWorldSceneReadiness(worldTlasCache.publishedReadiness());
    }

    private RtSceneReadiness applyPendingWorldSceneReadiness(RtSceneReadiness readiness) {
        PendingWorldSceneBind pending = pendingWorldSceneBind;
        if (pending != null) {
            return unboundWorldSceneReadiness(readiness, pending.worldTlasUpdate());
        }
        DeferredWorldSceneBind deferred = deferredWorldSceneBind;
        if (deferred != null) {
            return unboundWorldSceneReadiness(readiness, deferred.worldTlasUpdate());
        }
        return readiness;
    }

    @Override
    public Set<SectionKey> latestSharedFrameSectionKeys() {
        return rayTracingPipeline.latestSharedFrameSectionKeys();
    }

    private static RtSceneReadiness unboundWorldSceneReadiness(
            RtSceneReadiness readiness,
            RtWorldTlasCache.WorldTlasUpdate unboundUpdate
    ) {
        return new RtSceneReadiness(
                unboundUpdate.previousTopLevelAccelerationStructure() != null,
                readiness.observedInstances(),
                readiness.observedSectionInstances(),
                readiness.observedDynamicInstances(),
                unboundUpdate.previousSectionInstanceCount(),
                unboundUpdate.previousDynamicInstanceCount(),
                readiness.pendingRtSectionBuilds(),
                readiness.pendingRtDynamicBuild(),
                readiness.pendingRtTriangles(),
                readiness.cachedRtTriangles(),
                unboundUpdate.previousRevision(),
                readiness.latestRevision(),
                true
        );
    }

    @Override
    public RtCore.OpenGlExternalMemoryInteropProbe probeOpenGlExternalMemoryInterop() {
        if (!externalInteropSupport.gpuInteropCandidate()) {
            return RtCore.OpenGlExternalMemoryInteropProbe.skipped(externalInteropSupport.reason());
        }
        if (!externalMemoryProbe.successful()) {
            return RtCore.OpenGlExternalMemoryInteropProbe.skipped("vulkanExternalMemoryProbeNotReady:"
                    + externalMemoryProbe.reason());
        }
        VulkanWin32ExternalMemoryProbe.ExportedImage exportedImage = null;
        try {
            exportedImage = VulkanWin32ExternalMemoryProbe.exportImage(
                    physicalDevice,
                    device,
                    RtRayTracingPipeline.bootstrapOutputFormat(),
                    externalInteropSupport.dedicatedOnly()
            );
            return OpenGlVulkanExternalMemoryProbe.importExternalImage(exportedImage);
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            return RtCore.OpenGlExternalMemoryInteropProbe.failed(
                    ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""),
                    VulkanWin32ExternalMemoryProbe.PROBE_WIDTH,
                    VulkanWin32ExternalMemoryProbe.PROBE_HEIGHT,
                    RtRayTracingPipeline.bootstrapOutputFormat(),
                    VulkanWin32ExternalMemoryProbe.GL_RGBA8_INTERNAL_FORMAT,
                    exportedImage == null ? 0L : exportedImage.allocationSize(),
                    exportedImage == null ? -1 : exportedImage.memoryTypeIndex(),
                    externalInteropSupport.dedicatedOnly(),
                    false,
                    false,
                    exportedImage != null && exportedImage.handleClosed(),
                    false,
                    false,
                    0
            );
        } finally {
            if (exportedImage != null) {
                exportedImage.close();
            }
        }
    }

    @Override
    public RtCore.OpenGlExternalSemaphoreInteropProbe probeOpenGlExternalSemaphoreInterop() {
        if (!externalInteropSupport.gpuInteropCandidate()) {
            return RtCore.OpenGlExternalSemaphoreInteropProbe.skipped(externalInteropSupport.reason());
        }
        if (!externalSemaphoreProbe.successful()) {
            return RtCore.OpenGlExternalSemaphoreInteropProbe.skipped("vulkanExternalSemaphoreProbeNotReady:"
                    + externalSemaphoreProbe.reason());
        }
        VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore exportedSemaphore = null;
        try {
            exportedSemaphore = VulkanWin32ExternalSemaphoreProbe.exportSemaphore(device);
            return OpenGlVulkanExternalSemaphoreProbe.importExternalSemaphore(exportedSemaphore);
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            return RtCore.OpenGlExternalSemaphoreInteropProbe.failed(
                    ex.getClass().getSimpleName() + ": " + Objects.toString(ex.getMessage(), ""),
                    0,
                    false,
                    false,
                    exportedSemaphore != null && exportedSemaphore.handleClosed(),
                    0
            );
        } finally {
            if (exportedSemaphore != null) {
                exportedSemaphore.close();
            }
        }
    }

    @Override
    public String summary() {
        return "nativeBackend=vulkanDevice"
                + ", device=" + deviceName
                + ", queueFamily=" + queueFamilyIndex
                + ", requestedQueueCount=" + requestedQueueCount
                + ", queueHandle=0x" + Long.toHexString(frameQueue.address())
                + ", frameQueueHandle=0x" + Long.toHexString(frameQueue.address())
                + ", buildQueueHandle=0x" + Long.toHexString(buildQueue.address())
                + ", queuesSeparated=" + (frameQueue.address() != buildQueue.address())
                + ", allocator=0x" + Long.toHexString(allocator)
                + ", presentationOwnership=minecraftVulkanCommandEncoder"
                + ", sameDevicePresentationCopies=" + minecraftSameDevicePresentationCopies
                + ", sameDevicePresentationFailures=" + minecraftSameDevicePresentationFailures
                + ", gpuSharedReady=" + sharedPresentationReady()
                + ", pendingWorldSceneBind=" + (pendingWorldSceneBind != null)
                + ", pendingWorldSceneBindRevision=" + (pendingWorldSceneBind == null
                ? -1L
                : pendingWorldSceneBind.worldTlasUpdate().revision())
                + ", pendingMaterialOnlyBind=" + (pendingMaterialOnlyBind != null)
                + ", pendingDynamicTlasBind=" + (pendingDynamicTlasBind != null)
                + ", boundDynamicTlas=" + (publishedScene.dynamicTlas() != null)
                + ", latestViewRevision=" + latestViewRevision
                + ", publishedWorldViewRevision=" + publishedScene.worldViewRevision()
                + ", boundMaterialRevision=" + publishedScene.materialSnapshot().revision()
                + ", boundMaterialTextureRevision=" + publishedScene.materialSnapshot().textureSnapshot().revision()
                + ", deferredWorldSceneBind=" + (deferredWorldSceneBind != null)
                + ", deferredWorldSceneBindRevision=" + (deferredWorldSceneBind == null
                ? -1L
                : deferredWorldSceneBind.worldTlasUpdate().revision())
                + ", asyncSceneBindSubmissions=" + asyncSceneBindSubmissions
                + ", asyncSceneBindCompletions=" + asyncSceneBindCompletions
                + ", asyncSceneBindPollsNotReady=" + asyncSceneBindPollsNotReady
                + ", asyncSceneBindDescriptorDeferrals=" + asyncSceneBindDescriptorDeferrals
                + ", asyncSceneBindReplacements=" + asyncSceneBindReplacements
                + ", asyncMaterialOnlySubmissions=" + asyncMaterialOnlySubmissions
                + ", asyncMaterialOnlyCompletions=" + asyncMaterialOnlyCompletions
                + ", asyncMaterialOnlyPollsNotReady=" + asyncMaterialOnlyPollsNotReady
                + ", asyncMaterialOnlyDescriptorDeferrals=" + asyncMaterialOnlyDescriptorDeferrals
                + ", asyncMaterialOnlySkippedNoBoundWorld=" + asyncMaterialOnlySkippedNoBoundWorld
                + ", asyncMaterialOnlySkippedPendingWorldBind=" + asyncMaterialOnlySkippedPendingWorldBind
                + ", asyncMaterialOnlySkippedUnchanged=" + asyncMaterialOnlySkippedUnchanged
                + ", deferredWorldSceneBinds=" + deferredWorldSceneBinds
                + ", deferredWorldSceneBindDeferrals=" + deferredWorldSceneBindDeferrals
                + ", submittedDeferredWorldSceneBinds=" + submittedDeferredWorldSceneBinds
                + ", discardedDeferredWorldSceneBinds=" + discardedDeferredWorldSceneBinds
                + ", coverageProtectedWorldSceneDiscards=" + coverageProtectedWorldSceneDiscards
                + ", streamingSceneBindIntervalDeferrals=" + streamingSceneBindIntervalDeferrals
                + ", minStreamingSceneBindIntervalMillis=" + minStreamingSceneBindIntervalNanos / 1_000_000L
                + ", maxStreamingSceneBindDeferrals=" + maxStreamingSceneBindDeferrals
                + ", immediateStreamingBindMaxFaces=" + immediateStreamingBindMaxFaces
                + ", pendingInteractiveWorldSceneBindUrgency=" + pendingInteractiveWorldSceneBindUrgency
                + ", frameFirstBuildBudgetDeferrals=" + frameFirstBuildBudgetDeferrals
                + ", framePendingBuildBudgetDeferrals=" + framePendingBuildBudgetDeferrals
                + ", foregroundFrameBudgetDeferrals=" + foregroundFrameBudgetDeferrals
                + ", foregroundFrameFirstDispatches=" + foregroundFrameFirstDispatches
                + ", foregroundFrameCoverageDeferrals=" + foregroundFrameCoverageDeferrals
                + ", stableFrameFastPathDispatches=" + stableFrameFastPathDispatches
                + ", stableFramePendingGpuSkips=" + stableFramePendingGpuSkips
                + ", dynamicWorldTlasDispatchBlocks=" + dynamicWorldTlasDispatchBlocks
                + ", lastDynamicWorldTlasDispatchBlockReason=" + lastDynamicWorldTlasDispatchBlockReason
                + ", maxPendingFrameAgeBeforeBuildMillis=" + maxPendingFrameAgeBeforeBuildMillis
                + ", foregroundFrameBudgetMicros=" + foregroundFrameBudgetNanos / 1_000L
                + ", " + acceptFrameTiming.summary()
                + ", " + frameCommandContext.summary("commandContext")
                + ", " + buildCommandContext.summary("buildCommandContext")
                + ", " + sectionBlasCommandContext.summary("sectionBlasCommandContext")
                + ", " + bootstrapBuffer.summary("bootstrapBuffer")
                + ", asScratchAlign=" + accelerationStructureScratchAlignment
                + ", " + bootstrapBlas.summary("bootstrapBlas")
                + ", " + bootstrapTlas.summary("bootstrapTlas")
                + ", " + sceneMaterialTable.summary("sceneMaterialTable")
                + ", " + sectionBlasCache.summary("sectionBlasCache")
                + ", " + dynamicBlasCache.summary("dynamicBlasCache")
                + ", " + dynamicTlasCache.summary()
                + ", " + worldTlasCache.summary("worldTlasCache")
                + ", " + rayTracingPipelineProperties.summary("rayTracingPipelineProperties")
                + ", " + rayTracingPipeline.summary("rayTracingPipeline")
                + ", " + externalInteropSupport.summary("externalInterop")
                + ", " + externalMemoryProbe.summary("externalMemoryProbe")
                + ", " + externalSemaphoreProbe.summary("externalSemaphoreProbe")
                + ", enabledExtensions=" + enabledExtensions;
    }

    private boolean sharedPresentationReady() {
        return sharedPresentationReady(
                externalInteropSupport.gpuInteropCandidate(),
                externalMemoryProbe.successful(),
                externalSemaphoreProbe.successful()
        );
    }

    static boolean sharedPresentationReady(
            boolean gpuInteropCandidate,
            boolean externalMemoryProbeSuccessful,
            boolean externalSemaphoreProbeSuccessful
    ) {
        return gpuInteropCandidate && externalMemoryProbeSuccessful && externalSemaphoreProbeSuccessful;
    }

    private static final class AcceptFrameTiming {
        private final NanoTiming total = new NanoTiming("total");
        private final NanoTiming ingest = new NanoTiming("ingest");
        private final NanoTiming preBuild = new NanoTiming("preBuild");
        private final NanoTiming buildBudget = new NanoTiming("buildBudget");
        private final NanoTiming postBuild = new NanoTiming("postBuild");
        private final NanoTiming worldTlas = new NanoTiming("worldTlas");
        private final NanoTiming worldTlasScheduler = new NanoTiming("worldTlasScheduler");
        private final NanoTiming worldTlasBind = new NanoTiming("worldTlasBind");
        private final NanoTiming dispatch = new NanoTiming("dispatch");
        private final NanoTiming framePoll = new NanoTiming("framePoll");
        private final NanoTiming dynamicPipelineIngest = new NanoTiming("dynamicPipelineIngest");
        private final NanoTiming dynamicBlasIngest = new NanoTiming("dynamicBlasIngest");
        private final NanoTiming sectionEnqueue = new NanoTiming("sectionEnqueue");
        private final NanoTiming descriptorPoll = new NanoTiming("descriptorPoll");
        private final NanoTiming preBuildRetirement = new NanoTiming("preBuildRetirement");
        private final NanoTiming pendingBindCompletion = new NanoTiming("pendingBindCompletion");
        private final NanoTiming deferredBindSubmit = new NanoTiming("deferredBindSubmit");
        private final NanoTiming textureCatchUp = new NanoTiming("textureCatchUp");
        private final NanoTiming stableBackpressure = new NanoTiming("stableBackpressure");
        private final NanoTiming stableFastPath = new NanoTiming("stableFastPath");
        private final NanoTiming preBuildPolicy = new NanoTiming("preBuildPolicy");
        private final NanoTiming preBuildDispatch = new NanoTiming("preBuildDispatch");
        private final NanoTiming preBuildRetry = new NanoTiming("preBuildRetry");
        private final NanoTiming buildDeferPolicy = new NanoTiming("buildDeferPolicy");
        private final NanoTiming buildRemainingBudget = new NanoTiming("buildRemainingBudget");
        private final NanoTiming buildFirstFront = new NanoTiming("buildFirstFront");
        private final NanoTiming buildCoverage = new NanoTiming("buildCoverage");
        private final NanoTiming buildSection = new NanoTiming("buildSection");
        private final NanoTiming buildPostSectionPolicy = new NanoTiming("buildPostSectionPolicy");
        private final NanoTiming buildDynamic = new NanoTiming("buildDynamic");
        private final NanoTiming buildPostDynamicPolicy = new NanoTiming("buildPostDynamicPolicy");
        private final NanoTiming dispatchReadiness = new NanoTiming("dispatchReadiness");
        private final NanoTiming dispatchCapacity = new NanoTiming("dispatchCapacity");
        private final NanoTiming dispatchDescriptor = new NanoTiming("dispatchDescriptor");
        private final NanoTiming dispatchReadinessPolicy = new NanoTiming("dispatchReadinessPolicy");
        private final NanoTiming dispatchDynamicPolicy = new NanoTiming("dispatchDynamicPolicy");
        private final NanoTiming dispatchInteractivePolicy = new NanoTiming("dispatchInteractivePolicy");
        private final NanoTiming dispatchPipeline = new NanoTiming("dispatchPipeline");
        private final NanoTiming dispatchRecorders = new NanoTiming("dispatchRecorders");
        private final NanoTiming displayLane = new NanoTiming("displayLane");
        private long smokeWindowStartNanos;
        private long smokeLastSamples;
        private long smokeLastTotalMicros;
        private long smokeLastIngestMicros;
        private long smokeLastPreBuildMicros;
        private long smokeLastBuildBudgetMicros;
        private long smokeLastPostBuildMicros;
        private long smokeLastWorldTlasMicros;
        private long smokeLastWorldTlasSchedulerMicros;
        private long smokeLastWorldTlasBindMicros;
        private long smokeLastDispatchMicros;
        private long smokeLastFramePollMicros;
        private long smokeLastDynamicPipelineIngestMicros;
        private long smokeLastDynamicBlasIngestMicros;
        private long smokeLastSectionEnqueueMicros;
        private long smokeLastDescriptorPollMicros;
        private long smokeLastPreBuildRetirementMicros;
        private long smokeLastPendingBindCompletionMicros;
        private long smokeLastDeferredBindSubmitMicros;
        private long smokeLastTextureCatchUpMicros;
        private long smokeLastStableBackpressureMicros;
        private long smokeLastStableFastPathMicros;
        private long smokeLastPreBuildPolicyMicros;
        private long smokeLastPreBuildDispatchMicros;
        private long smokeLastPreBuildRetryMicros;
        private long smokeLastBuildDeferPolicyMicros;
        private long smokeLastBuildRemainingBudgetMicros;
        private long smokeLastBuildFirstFrontMicros;
        private long smokeLastBuildCoverageMicros;
        private long smokeLastBuildSectionMicros;
        private long smokeLastBuildPostSectionPolicyMicros;
        private long smokeLastBuildDynamicMicros;
        private long smokeLastBuildPostDynamicPolicyMicros;
        private long smokeLastDispatchReadinessMicros;
        private long smokeLastDispatchCapacityMicros;
        private long smokeLastDispatchDescriptorMicros;
        private long smokeLastDispatchReadinessPolicyMicros;
        private long smokeLastDispatchDynamicPolicyMicros;
        private long smokeLastDispatchInteractivePolicyMicros;
        private long smokeLastDispatchPipelineMicros;
        private long smokeLastDispatchRecordersMicros;
        private long smokeLastDisplayLaneMicros;
        private long smokeLastDisplayLaneSamples;
        private long dispatchAttempts;
        private long dispatchCapacityRejects;
        private long dispatchDescriptorRejects;
        private long dispatchReadinessRejects;
        private long dispatchDynamicRejects;
        private long dispatchInteractiveRejects;
        private long dispatchPipelineNoSubmits;
        private long dispatchSubmissions;
        private long dynamicShadowCurrent;
        private long dynamicShadowTransformLagEligible;
        private long dynamicShadowTopologyBlocked;
        private long dynamicShadowGeometryBlocked;
        private long dynamicShadowNoBoundWorld;
        private long dynamicShadowMaxRevisionLag;
        private final long[] displayLaneDecisions = new long[DisplayLaneDecision.values().length];
        private final long[] smokeLastDisplayLaneDecisions = new long[DisplayLaneDecision.values().length];
        private long displayLaneDispatches;
        private long displayLaneConvergenceDeferrals;
        private long smokeLastDisplayLaneDispatches;
        private long smokeLastDisplayLaneConvergenceDeferrals;
        private long smokeLastDispatchAttempts;
        private long smokeLastDispatchCapacityRejects;
        private long smokeLastDispatchDescriptorRejects;
        private long smokeLastDispatchReadinessRejects;
        private long smokeLastDispatchDynamicRejects;
        private long smokeLastDispatchInteractiveRejects;
        private long smokeLastDispatchPipelineNoSubmits;
        private long smokeLastDispatchSubmissions;

        private String summary() {
            return "acceptFrameTiming{" + total.summary()
                    + ", " + ingest.summary()
                    + ", " + preBuild.summary()
                    + ", " + buildBudget.summary()
                    + ", " + postBuild.summary()
                    + ", " + worldTlas.summary()
                    + ", " + dispatch.summary()
                    + "}";
        }

        private RtCore.NativeFrameTiming snapshot() {
            return new RtCore.NativeFrameTiming(
                    total.lastMicros,
                    ingest.lastMicros,
                    preBuild.lastMicros,
                    buildBudget.lastMicros,
                    postBuild.lastMicros,
                    worldTlas.lastMicros,
                    dispatch.lastMicros
            );
        }

        private void maybeLogSmokeWindow() {
            if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
                return;
            }
            long now = System.nanoTime();
            if (smokeWindowStartNanos == 0L) {
                smokeWindowStartNanos = now;
                rememberSmokeTotals();
                return;
            }
            if (now - smokeWindowStartNanos < 1_000_000_000L) {
                return;
            }
            RtTakeoverTimeline.logSmokeAggregate(
                    "nativeAcceptStages",
                    "windowMs=" + (now - smokeWindowStartNanos) / 1_000_000L
                            + ", frames=" + Math.max(0L, total.samples - smokeLastSamples)
                            + ", totalMicros=" + delta(total.totalMicros, smokeLastTotalMicros)
                            + ", ingestMicros=" + delta(ingest.totalMicros, smokeLastIngestMicros)
                            + ", preBuildMicros=" + delta(preBuild.totalMicros, smokeLastPreBuildMicros)
                            + ", buildBudgetMicros=" + delta(buildBudget.totalMicros, smokeLastBuildBudgetMicros)
                            + ", postBuildMicros=" + delta(postBuild.totalMicros, smokeLastPostBuildMicros)
                            + ", worldTlasMicros=" + delta(worldTlas.totalMicros, smokeLastWorldTlasMicros)
                            + ", worldTlasDetail={scheduler="
                            + delta(worldTlasScheduler.totalMicros, smokeLastWorldTlasSchedulerMicros)
                            + ", bind=" + delta(worldTlasBind.totalMicros, smokeLastWorldTlasBindMicros) + "}"
                            + ", dispatchMicros=" + delta(dispatch.totalMicros, smokeLastDispatchMicros)
                            + ", detail={framePoll=" + delta(framePoll.totalMicros, smokeLastFramePollMicros)
                            + ", dynamicPipelineIngest=" + delta(dynamicPipelineIngest.totalMicros, smokeLastDynamicPipelineIngestMicros)
                            + ", dynamicBlasIngest=" + delta(dynamicBlasIngest.totalMicros, smokeLastDynamicBlasIngestMicros)
                            + ", sectionEnqueue=" + delta(sectionEnqueue.totalMicros, smokeLastSectionEnqueueMicros)
                            + ", descriptorPoll=" + delta(descriptorPoll.totalMicros, smokeLastDescriptorPollMicros)
                            + ", preBuildRetirement=" + delta(preBuildRetirement.totalMicros, smokeLastPreBuildRetirementMicros)
                            + ", pendingBindCompletion=" + delta(pendingBindCompletion.totalMicros, smokeLastPendingBindCompletionMicros)
                            + ", deferredBindSubmit=" + delta(deferredBindSubmit.totalMicros, smokeLastDeferredBindSubmitMicros)
                            + ", textureCatchUp=" + delta(textureCatchUp.totalMicros, smokeLastTextureCatchUpMicros) + "}"
                            + ", preBuildDetail={stableBackpressure="
                            + delta(stableBackpressure.totalMicros, smokeLastStableBackpressureMicros)
                            + ", stableFastPath=" + delta(stableFastPath.totalMicros, smokeLastStableFastPathMicros)
                            + ", policy=" + delta(preBuildPolicy.totalMicros, smokeLastPreBuildPolicyMicros)
                            + ", dispatch=" + delta(preBuildDispatch.totalMicros, smokeLastPreBuildDispatchMicros)
                            + ", retry=" + delta(preBuildRetry.totalMicros, smokeLastPreBuildRetryMicros) + "}"
                            + ", buildBudgetDetail={deferPolicy=" + delta(buildDeferPolicy.totalMicros, smokeLastBuildDeferPolicyMicros)
                            + ", remainingBudget=" + delta(buildRemainingBudget.totalMicros, smokeLastBuildRemainingBudgetMicros)
                            + ", firstFront=" + delta(buildFirstFront.totalMicros, smokeLastBuildFirstFrontMicros)
                            + ", coverage=" + delta(buildCoverage.totalMicros, smokeLastBuildCoverageMicros)
                            + ", section=" + delta(buildSection.totalMicros, smokeLastBuildSectionMicros)
                            + ", postSectionPolicy=" + delta(buildPostSectionPolicy.totalMicros, smokeLastBuildPostSectionPolicyMicros)
                            + ", dynamic=" + delta(buildDynamic.totalMicros, smokeLastBuildDynamicMicros)
                            + ", postDynamicPolicy=" + delta(buildPostDynamicPolicy.totalMicros, smokeLastBuildPostDynamicPolicyMicros) + "}"
                            + ", dispatchDetail={readiness="
                            + delta(dispatchReadiness.totalMicros, smokeLastDispatchReadinessMicros)
                            + ", capacity=" + delta(dispatchCapacity.totalMicros, smokeLastDispatchCapacityMicros)
                            + ", descriptor=" + delta(dispatchDescriptor.totalMicros, smokeLastDispatchDescriptorMicros)
                            + ", readinessPolicy=" + delta(dispatchReadinessPolicy.totalMicros, smokeLastDispatchReadinessPolicyMicros)
                            + ", dynamicPolicy=" + delta(dispatchDynamicPolicy.totalMicros, smokeLastDispatchDynamicPolicyMicros)
                            + ", interactivePolicy=" + delta(dispatchInteractivePolicy.totalMicros, smokeLastDispatchInteractivePolicyMicros)
                            + ", pipeline=" + delta(dispatchPipeline.totalMicros, smokeLastDispatchPipelineMicros)
                            + ", recorders=" + delta(dispatchRecorders.totalMicros, smokeLastDispatchRecordersMicros) + "}"
                            + ", dispatchResults={attempts=" + delta(dispatchAttempts, smokeLastDispatchAttempts)
                            + ", capacityRejects=" + delta(dispatchCapacityRejects, smokeLastDispatchCapacityRejects)
                            + ", descriptorRejects=" + delta(dispatchDescriptorRejects, smokeLastDispatchDescriptorRejects)
                            + ", readinessRejects=" + delta(dispatchReadinessRejects, smokeLastDispatchReadinessRejects)
                            + ", dynamicRejects=" + delta(dispatchDynamicRejects, smokeLastDispatchDynamicRejects)
                            + ", interactiveRejects=" + delta(dispatchInteractiveRejects, smokeLastDispatchInteractiveRejects)
                            + ", pipelineNoSubmits=" + delta(dispatchPipelineNoSubmits, smokeLastDispatchPipelineNoSubmits)
                            + ", submissions=" + delta(dispatchSubmissions, smokeLastDispatchSubmissions) + "}"
                            + ", dynamicLaneShadow={current=" + dynamicShadowCurrent
                            + ", transformLagEligible=" + dynamicShadowTransformLagEligible
                            + ", topologyBlocked=" + dynamicShadowTopologyBlocked
                            + ", geometryBlocked=" + dynamicShadowGeometryBlocked
                            + ", noBoundWorld=" + dynamicShadowNoBoundWorld
                            + ", maxRevisionLag=" + dynamicShadowMaxRevisionLag + "}"
                            + ", displayLane={dispatches="
                            + delta(displayLaneDispatches, smokeLastDisplayLaneDispatches)
                            + ", convergenceDeferrals="
                            + delta(displayLaneConvergenceDeferrals, smokeLastDisplayLaneConvergenceDeferrals)
                            + ", decisions=" + displayLaneDecisionWindowSummary()
                            + ", micros=" + delta(displayLane.totalMicros, smokeLastDisplayLaneMicros) + "}"
            );
            smokeWindowStartNanos = now;
            rememberSmokeTotals();
            dynamicShadowCurrent = 0L;
            dynamicShadowTransformLagEligible = 0L;
            dynamicShadowTopologyBlocked = 0L;
            dynamicShadowGeometryBlocked = 0L;
            dynamicShadowNoBoundWorld = 0L;
            dynamicShadowMaxRevisionLag = 0L;
        }

        private void recordDisplayLaneDecision(DisplayLaneDecision decision) {
            displayLaneDecisions[Objects.requireNonNull(decision, "decision").ordinal()]++;
        }

        private void recordDisplayLaneDispatchAndDeferral() {
            displayLaneDispatches++;
            displayLaneConvergenceDeferrals++;
        }

        private String displayLaneDecisionWindowSummary() {
            StringBuilder summary = new StringBuilder("{");
            DisplayLaneDecision[] decisions = DisplayLaneDecision.values();
            for (int index = 0; index < decisions.length; index++) {
                if (index > 0) {
                    summary.append(',');
                }
                summary.append(decisions[index].name().toLowerCase())
                        .append('=')
                        .append(delta(displayLaneDecisions[index], smokeLastDisplayLaneDecisions[index]));
            }
            return summary.append('}').toString();
        }

        private void recordDynamicLaneShadow(
                boolean hasBoundWorld,
                long boundRevision,
                long boundTopologyRevision,
                long boundGeometryRevision,
                long currentRevision,
                long currentTopologyRevision,
                long currentGeometryRevision
        ) {
            if (!hasBoundWorld || boundRevision < 0L) {
                dynamicShadowNoBoundWorld++;
                return;
            }
            if (boundGeometryRevision != currentGeometryRevision) {
                dynamicShadowGeometryBlocked++;
                return;
            }
            if (boundTopologyRevision != currentTopologyRevision) {
                dynamicShadowTopologyBlocked++;
                return;
            }
            long lag = Math.max(0L, currentRevision - boundRevision);
            dynamicShadowMaxRevisionLag = Math.max(dynamicShadowMaxRevisionLag, lag);
            if (lag == 0L) {
                dynamicShadowCurrent++;
            } else {
                dynamicShadowTransformLagEligible++;
            }
        }

        private void rememberSmokeTotals() {
            smokeLastSamples = total.samples;
            smokeLastTotalMicros = total.totalMicros;
            smokeLastIngestMicros = ingest.totalMicros;
            smokeLastPreBuildMicros = preBuild.totalMicros;
            smokeLastBuildBudgetMicros = buildBudget.totalMicros;
            smokeLastPostBuildMicros = postBuild.totalMicros;
            smokeLastWorldTlasMicros = worldTlas.totalMicros;
            smokeLastWorldTlasSchedulerMicros = worldTlasScheduler.totalMicros;
            smokeLastWorldTlasBindMicros = worldTlasBind.totalMicros;
            smokeLastDispatchMicros = dispatch.totalMicros;
            smokeLastFramePollMicros = framePoll.totalMicros;
            smokeLastDynamicPipelineIngestMicros = dynamicPipelineIngest.totalMicros;
            smokeLastDynamicBlasIngestMicros = dynamicBlasIngest.totalMicros;
            smokeLastSectionEnqueueMicros = sectionEnqueue.totalMicros;
            smokeLastDescriptorPollMicros = descriptorPoll.totalMicros;
            smokeLastPreBuildRetirementMicros = preBuildRetirement.totalMicros;
            smokeLastPendingBindCompletionMicros = pendingBindCompletion.totalMicros;
            smokeLastDeferredBindSubmitMicros = deferredBindSubmit.totalMicros;
            smokeLastTextureCatchUpMicros = textureCatchUp.totalMicros;
            smokeLastStableBackpressureMicros = stableBackpressure.totalMicros;
            smokeLastStableFastPathMicros = stableFastPath.totalMicros;
            smokeLastPreBuildPolicyMicros = preBuildPolicy.totalMicros;
            smokeLastPreBuildDispatchMicros = preBuildDispatch.totalMicros;
            smokeLastPreBuildRetryMicros = preBuildRetry.totalMicros;
            smokeLastBuildDeferPolicyMicros = buildDeferPolicy.totalMicros;
            smokeLastBuildRemainingBudgetMicros = buildRemainingBudget.totalMicros;
            smokeLastBuildFirstFrontMicros = buildFirstFront.totalMicros;
            smokeLastBuildCoverageMicros = buildCoverage.totalMicros;
            smokeLastBuildSectionMicros = buildSection.totalMicros;
            smokeLastBuildPostSectionPolicyMicros = buildPostSectionPolicy.totalMicros;
            smokeLastBuildDynamicMicros = buildDynamic.totalMicros;
            smokeLastBuildPostDynamicPolicyMicros = buildPostDynamicPolicy.totalMicros;
            smokeLastDispatchReadinessMicros = dispatchReadiness.totalMicros;
            smokeLastDispatchCapacityMicros = dispatchCapacity.totalMicros;
            smokeLastDispatchDescriptorMicros = dispatchDescriptor.totalMicros;
            smokeLastDispatchReadinessPolicyMicros = dispatchReadinessPolicy.totalMicros;
            smokeLastDispatchDynamicPolicyMicros = dispatchDynamicPolicy.totalMicros;
            smokeLastDispatchInteractivePolicyMicros = dispatchInteractivePolicy.totalMicros;
            smokeLastDispatchPipelineMicros = dispatchPipeline.totalMicros;
            smokeLastDispatchRecordersMicros = dispatchRecorders.totalMicros;
            smokeLastDisplayLaneMicros = displayLane.totalMicros;
            smokeLastDisplayLaneSamples = displayLane.samples;
            smokeLastDisplayLaneDispatches = displayLaneDispatches;
            smokeLastDisplayLaneConvergenceDeferrals = displayLaneConvergenceDeferrals;
            System.arraycopy(
                    displayLaneDecisions,
                    0,
                    smokeLastDisplayLaneDecisions,
                    0,
                    displayLaneDecisions.length
            );
            smokeLastDispatchAttempts = dispatchAttempts;
            smokeLastDispatchCapacityRejects = dispatchCapacityRejects;
            smokeLastDispatchDescriptorRejects = dispatchDescriptorRejects;
            smokeLastDispatchReadinessRejects = dispatchReadinessRejects;
            smokeLastDispatchDynamicRejects = dispatchDynamicRejects;
            smokeLastDispatchInteractiveRejects = dispatchInteractiveRejects;
            smokeLastDispatchPipelineNoSubmits = dispatchPipelineNoSubmits;
            smokeLastDispatchSubmissions = dispatchSubmissions;
        }

        private static long delta(long current, long previous) {
            return Math.max(0L, current - previous);
        }
    }

    private static final class NanoTiming {
        private final String name;
        private long samples;
        private long lastMicros;
        private long maxMicros;
        private long totalMicros;

        private NanoTiming(String name) {
            this.name = Objects.requireNonNull(name, "name");
        }

        private void record(long elapsedNanos) {
            long elapsedMicros = Math.max(0L, elapsedNanos / 1_000L);
            samples++;
            lastMicros = elapsedMicros;
            maxMicros = Math.max(maxMicros, elapsedMicros);
            totalMicros += elapsedMicros;
        }

        private String summary() {
            return name + "{samples=" + samples
                    + ", lastMicros=" + lastMicros
                    + ", maxMicros=" + maxMicros
                    + ", avgMicros=" + (samples == 0L ? 0L : totalMicros / samples)
                    + "}";
        }
    }

    private static long positiveLongProperty(String name, long defaultValue) {
        String raw = System.getProperty(name);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(raw.trim());
            return parsed > 0L ? parsed : defaultValue;
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    private static VulkanInstanceHandle createInstance(MemoryStack stack) {
        VulkanValidationFileLogger validationLogger = VulkanValidationFileLogger.openIfEnabled();
        if (validationLogger != null) {
            MCVulkanRT.LOGGER.info("Vulkan validation enabled; JSONL output={}", validationLogger.logPath());
        }
        int requestedApiVersion = selectInstanceApiVersion();
        VkInstance createdInstance = null;
        try {
            VkApplicationInfo applicationInfo = VkApplicationInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_APPLICATION_INFO)
                    .pApplicationName(stack.UTF8(APPLICATION_NAME))
                    .applicationVersion(VK10.VK_MAKE_VERSION(0, 1, 0))
                    .pEngineName(stack.UTF8(ENGINE_NAME))
                    .engineVersion(VK10.VK_MAKE_VERSION(0, 1, 0))
                    .apiVersion(requestedApiVersion);

            VkInstanceCreateInfo createInfo = VkInstanceCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
                    .pApplicationInfo(applicationInfo);
            if (validationLogger != null) {
                validationLogger.configureInstanceCreateInfo(stack, createInfo);
            }

            PointerBuffer instanceHandle = stack.mallocPointer(1);
            checkVk(VK10.vkCreateInstance(createInfo, null, instanceHandle), "vkCreateInstance");
            VkInstance instance = new VkInstance(instanceHandle.get(0), createInfo);
            createdInstance = instance;
            if (validationLogger != null) {
                validationLogger.createMessenger(stack, instance);
            }
            return new VulkanInstanceHandle(instance, validationLogger);
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            if (createdInstance != null) {
                VK10.vkDestroyInstance(createdInstance, null);
            }
            if (validationLogger != null) {
                validationLogger.close();
            }
            throw ex;
        }
    }

    private record VulkanInstanceHandle(
            VkInstance instance,
            VulkanValidationFileLogger validationLogger
    ) implements AutoCloseable {
        @Override
        public void close() {
            try {
                if (validationLogger != null) {
                    validationLogger.destroyMessenger(instance);
                }
            } finally {
                try {
                    VK10.vkDestroyInstance(instance, null);
                } finally {
                    if (validationLogger != null) {
                        validationLogger.close();
                    }
                }
            }
        }
    }

    private static int selectInstanceApiVersion() {
        try {
            int supported = VK.getInstanceVersionSupported();
            if (supported >= VK12.VK_API_VERSION_1_2) {
                return VK12.VK_API_VERSION_1_2;
            }
        } catch (RuntimeException | LinkageError ignored) {
            /*
             * Keep the backend bootstrap compatible with Vulkan 1.0 loaders. Device
             * selection still refuses RT devices that cannot satisfy the required bits.
             */
        }
        return VK10.VK_API_VERSION_1_0;
    }

    private static SelectedPhysicalDevice selectPhysicalDevice(
            MemoryStack stack,
            VkInstance instance,
            VulkanRtCapabilityProbe.DeviceReport preferred
    ) {
        IntBuffer count = stack.ints(0);
        checkVk(VK10.vkEnumeratePhysicalDevices(instance, count, null), "vkEnumeratePhysicalDevices.count");
        if (count.get(0) == 0) {
            throw new IllegalStateException("Vulkan loader reported no physical devices");
        }

        PointerBuffer devices = stack.mallocPointer(count.get(0));
        checkVk(VK10.vkEnumeratePhysicalDevices(instance, count, devices), "vkEnumeratePhysicalDevices.devices");

        SelectedPhysicalDevice fallbackDiscrete = null;
        for (int index = 0; index < count.get(0); index++) {
            VkPhysicalDevice device = new VkPhysicalDevice(devices.get(index), instance);
            try (MemoryStack deviceStack = MemoryStack.stackPush()) {
                VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(deviceStack);
                VK10.vkGetPhysicalDeviceProperties(device, properties);
                Set<String> extensions = enumerateDeviceExtensions(deviceStack, device);
                FeatureFlags features = queryRtFeatures(deviceStack, device, properties.apiVersion());
                if (!hardwareRtReady(properties.apiVersion(), extensions, features)) {
                    continue;
                }

                SelectedPhysicalDevice candidate = new SelectedPhysicalDevice(
                        device,
                        copyProperties(properties),
                        extensions
                );
                if (matchesPreferred(properties, preferred)) {
                    return candidate;
                }
                if (properties.deviceType() == VK10.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU && fallbackDiscrete == null) {
                    fallbackDiscrete = candidate;
                }
            }
        }

        if (fallbackDiscrete != null) {
            return fallbackDiscrete;
        }
        throw new IllegalStateException("no discrete physical device satisfies Vulkan RT device creation requirements");
    }

    private static boolean matchesPreferred(
            VkPhysicalDeviceProperties properties,
            VulkanRtCapabilityProbe.DeviceReport preferred
    ) {
        return properties.vendorID() == preferred.vendorId()
                && properties.deviceID() == preferred.deviceId()
                && properties.deviceType() == preferred.deviceType();
    }

    private static SelectedQueueFamily selectQueueFamily(MemoryStack stack, VkPhysicalDevice device) {
        IntBuffer count = stack.ints(0);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(device, count, null);
        if (count.get(0) == 0) {
            throw new IllegalStateException("selected physical device reports no queue families");
        }

        VkQueueFamilyProperties.Buffer properties = VkQueueFamilyProperties.malloc(count.get(0), stack);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(device, count, properties);

        int firstCompute = -1;
        int firstComputeQueues = 0;
        int firstGraphics = -1;
        int firstGraphicsQueues = 0;
        for (int index = 0; index < properties.limit(); index++) {
            VkQueueFamilyProperties property = properties.get(index);
            int flags = property.queueFlags();
            boolean graphics = (flags & VK10.VK_QUEUE_GRAPHICS_BIT) != 0;
            boolean compute = (flags & VK10.VK_QUEUE_COMPUTE_BIT) != 0;
            if (graphics && compute) {
                return new SelectedQueueFamily(index, property.queueCount());
            }
            if (compute && firstCompute < 0) {
                firstCompute = index;
                firstComputeQueues = property.queueCount();
            }
            if (graphics && firstGraphics < 0) {
                firstGraphics = index;
                firstGraphicsQueues = property.queueCount();
            }
        }
        if (firstCompute >= 0) {
            return new SelectedQueueFamily(firstCompute, firstComputeQueues);
        }
        if (firstGraphics >= 0) {
            return new SelectedQueueFamily(firstGraphics, firstGraphicsQueues);
        }
        throw new IllegalStateException("selected physical device has no graphics or compute queue family");
    }

    private static VkDevice createDevice(
            MemoryStack stack,
            VkPhysicalDevice physicalDevice,
            int queueFamilyIndex,
            int requestedQueueCount,
            List<String> enabledExtensions
    ) {
        if (requestedQueueCount <= 0) {
            throw new IllegalArgumentException("requestedQueueCount must be positive");
        }
        VkPhysicalDeviceAccelerationStructureFeaturesKHR accelerationStructure =
                VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(stack)
                        .sType$Default()
                        .accelerationStructure(true);
        VkPhysicalDeviceRayTracingPipelineFeaturesKHR rayTracingPipeline =
                VkPhysicalDeviceRayTracingPipelineFeaturesKHR.calloc(stack)
                        .sType$Default()
                        .rayTracingPipeline(true);
        VkPhysicalDeviceBufferDeviceAddressFeatures bufferDeviceAddress =
                VkPhysicalDeviceBufferDeviceAddressFeatures.calloc(stack)
                        .sType$Default()
                        .bufferDeviceAddress(true);
        VkPhysicalDeviceFeatures2 features2 = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default();

        features2.pNext(accelerationStructure.address());
        accelerationStructure.pNext(rayTracingPipeline.address());
        rayTracingPipeline.pNext(bufferDeviceAddress.address());

        VkDeviceQueueCreateInfo.Buffer queueCreateInfo = VkDeviceQueueCreateInfo.calloc(1, stack)
                .sType(VK10.VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO)
                .queueFamilyIndex(queueFamilyIndex)
                .pQueuePriorities(queuePriorities(stack, requestedQueueCount));

        PointerBuffer extensionNames = stack.mallocPointer(enabledExtensions.size());
        for (String extension : enabledExtensions) {
            extensionNames.put(stack.UTF8(extension));
        }
        extensionNames.flip();

        VkDeviceCreateInfo createInfo = VkDeviceCreateInfo.calloc(stack)
                .sType(VK10.VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO)
                .pNext(features2.address())
                .pQueueCreateInfos(queueCreateInfo)
                .ppEnabledExtensionNames(extensionNames);

        PointerBuffer deviceHandle = stack.mallocPointer(1);
        checkVk(VK10.vkCreateDevice(physicalDevice, createInfo, null, deviceHandle), "vkCreateDevice");
        return new VkDevice(deviceHandle.get(0), physicalDevice, createInfo);
    }

    static int requestedQueueCount(int availableQueues) {
        if (availableQueues <= 0) {
            throw new IllegalArgumentException("availableQueues must be positive");
        }
        /*
         * Build products are consumed by frame dispatch through acceleration-
         * structure, descriptor, and material-buffer dependencies. Until those
         * dependencies are represented by explicit cross-queue timeline values,
         * assigning producer and consumer work to different VkQueue instances is
         * invalid: a host-observed fence completion does not create a device-side
         * semaphore dependency for submissions already resident on another queue.
         * Keep one ordered RHI queue and overlap CPU recording plus bounded frame
         * resources instead, matching UE's rule that queue separation only occurs
         * behind an explicit render-graph synchronization contract.
         */
        return 1;
    }

    private static FloatBuffer queuePriorities(MemoryStack stack, int queueCount) {
        FloatBuffer priorities = stack.mallocFloat(queueCount);
        for (int index = 0; index < queueCount; index++) {
            priorities.put(1.0F);
        }
        priorities.flip();
        return priorities;
    }

    private static VkQueue getDeviceQueue(MemoryStack stack, VkDevice device, int queueFamilyIndex, int queueIndex) {
        PointerBuffer queueHandle = stack.mallocPointer(1);
        VK10.vkGetDeviceQueue(device, queueFamilyIndex, queueIndex, queueHandle);
        long address = queueHandle.get(0);
        if (address == 0L) {
            throw new IllegalStateException("vkGetDeviceQueue returned null for queueIndex=" + queueIndex);
        }
        return new VkQueue(address, device);
    }

    private static long createAllocator(
            MemoryStack stack,
            VkInstance instance,
            VkPhysicalDevice physicalDevice,
            VkDevice device,
            int apiVersion
    ) {
        VmaVulkanFunctions functions = VmaVulkanFunctions.calloc(stack).set(instance, device);
        VmaAllocatorCreateInfo createInfo = VmaAllocatorCreateInfo.calloc(stack)
                .flags(Vma.VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT)
                .physicalDevice(physicalDevice)
                .device(device)
                .instance(instance)
                .vulkanApiVersion(apiVersion)
                .pVulkanFunctions(functions);

        PointerBuffer allocatorHandle = stack.mallocPointer(1);
        checkVk(Vma.vmaCreateAllocator(createInfo, allocatorHandle), "vmaCreateAllocator");
        return allocatorHandle.get(0);
    }

    private static int queryAccelerationStructureScratchAlignment(MemoryStack stack, VkPhysicalDevice physicalDevice) {
        VkPhysicalDeviceAccelerationStructurePropertiesKHR accelerationStructureProperties =
                VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(stack)
                        .sType$Default();
        VkPhysicalDeviceProperties2 properties2 = VkPhysicalDeviceProperties2.calloc(stack)
                .sType$Default()
                .pNext(accelerationStructureProperties);

        VK11.vkGetPhysicalDeviceProperties2(physicalDevice, properties2);
        int alignment = accelerationStructureProperties.minAccelerationStructureScratchOffsetAlignment();
        if (alignment <= 0) {
            throw new IllegalStateException("invalid acceleration structure scratch alignment: " + alignment);
        }
        return alignment;
    }

    private static void requireBootstrapStorageImageFormat(MemoryStack stack, VkPhysicalDevice physicalDevice) {
        VkFormatProperties properties = VkFormatProperties.calloc(stack);
        int format = RtRayTracingPipeline.bootstrapOutputFormat();
        VK10.vkGetPhysicalDeviceFormatProperties(physicalDevice, format, properties);
        if ((properties.optimalTilingFeatures() & VK10.VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT) == 0) {
            throw new IllegalStateException("selected physical device does not support storage image format: " + format);
        }
    }

    private static ExternalInteropSupport queryExternalInteropSupport(
            MemoryStack stack,
            VkPhysicalDevice physicalDevice,
            int apiVersion,
            List<String> enabledExtensions
    ) {
        boolean externalMemoryCore = apiVersion >= VK11.VK_API_VERSION_1_1
                || enabledExtensions.contains(KHRExternalMemory.VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME);
        boolean externalSemaphoreCore = apiVersion >= VK11.VK_API_VERSION_1_1
                || enabledExtensions.contains(KHRExternalSemaphore.VK_KHR_EXTERNAL_SEMAPHORE_EXTENSION_NAME);
        boolean win32MemoryEnabled = enabledExtensions.contains(
                KHRExternalMemoryWin32.VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME
        );
        boolean win32SemaphoreEnabled = enabledExtensions.contains(
                KHRExternalSemaphoreWin32.VK_KHR_EXTERNAL_SEMAPHORE_WIN32_EXTENSION_NAME
        );
        if (!externalMemoryCore || !win32MemoryEnabled) {
            return ExternalInteropSupport.unavailable(
                    externalMemoryCore,
                    externalSemaphoreCore,
                    win32MemoryEnabled,
                    win32SemaphoreEnabled,
                    "externalMemoryWin32ExtensionUnavailable"
            );
        }

        int handleType = VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT;
        VkPhysicalDeviceExternalImageFormatInfo externalInfo =
                VkPhysicalDeviceExternalImageFormatInfo.calloc(stack)
                        .sType$Default()
                        .handleType(handleType);
        VkPhysicalDeviceImageFormatInfo2 imageFormatInfo =
                VkPhysicalDeviceImageFormatInfo2.calloc(stack)
                        .sType$Default()
                        .pNext(externalInfo)
                        .format(RtRayTracingPipeline.bootstrapOutputFormat())
                        .type(VK10.VK_IMAGE_TYPE_2D)
                        .tiling(VK10.VK_IMAGE_TILING_OPTIMAL)
                        .usage(VK10.VK_IMAGE_USAGE_STORAGE_BIT | VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
                        .flags(0);
        VkExternalImageFormatProperties externalProperties =
                VkExternalImageFormatProperties.calloc(stack).sType$Default();
        VkImageFormatProperties2 imageFormatProperties =
                VkImageFormatProperties2.calloc(stack)
                        .sType$Default()
                        .pNext(externalProperties);
        int result = VK11.vkGetPhysicalDeviceImageFormatProperties2(
                physicalDevice,
                imageFormatInfo,
                imageFormatProperties
        );
        if (result != VK10.VK_SUCCESS) {
            return ExternalInteropSupport.unavailable(
                    externalMemoryCore,
                    externalSemaphoreCore,
                    win32MemoryEnabled,
                    win32SemaphoreEnabled,
                    "externalImageFormatQueryFailed:" + vkResultName(result)
            );
        }

        VkExternalMemoryProperties memoryProperties = externalProperties.externalMemoryProperties();
        int memoryFeatures = memoryProperties.externalMemoryFeatures();
        int compatibleHandleTypes = memoryProperties.compatibleHandleTypes();
        boolean compatibleOpaqueWin32 = (compatibleHandleTypes & handleType) != 0;
        boolean exportable = (memoryFeatures & VK11.VK_EXTERNAL_MEMORY_FEATURE_EXPORTABLE_BIT) != 0;
        boolean importable = (memoryFeatures & VK11.VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT) != 0;
        boolean dedicatedOnly = (memoryFeatures & VK11.VK_EXTERNAL_MEMORY_FEATURE_DEDICATED_ONLY_BIT) != 0;
        boolean memoryExportReady = compatibleOpaqueWin32 && exportable;
        return new ExternalInteropSupport(
                externalMemoryCore,
                externalSemaphoreCore,
                win32MemoryEnabled,
                win32SemaphoreEnabled,
                true,
                compatibleOpaqueWin32,
                exportable,
                importable,
                dedicatedOnly,
                memoryFeatures,
                compatibleHandleTypes,
                memoryExportReady && externalSemaphoreCore && win32SemaphoreEnabled,
                memoryExportReady ? "ready" : "opaqueWin32StorageImageNotExportable"
        );
    }

    private static VulkanWin32ExternalMemoryProbe.Result runExternalMemoryProbe(
            VkPhysicalDevice physicalDevice,
            VkDevice device,
            ExternalInteropSupport externalInteropSupport
    ) {
        if (!externalInteropSupport.gpuInteropCandidate()) {
            return VulkanWin32ExternalMemoryProbe.Result.skipped(externalInteropSupport.reason());
        }
        return VulkanWin32ExternalMemoryProbe.run(
                physicalDevice,
                device,
                RtRayTracingPipeline.bootstrapOutputFormat(),
                externalInteropSupport.dedicatedOnly()
        );
    }

    private static VulkanWin32ExternalSemaphoreProbe.Result runExternalSemaphoreProbe(
            VkPhysicalDevice physicalDevice,
            VkDevice device,
            ExternalInteropSupport externalInteropSupport
    ) {
        if (!externalInteropSupport.gpuInteropCandidate()) {
            return VulkanWin32ExternalSemaphoreProbe.Result.skipped(externalInteropSupport.reason());
        }
        return VulkanWin32ExternalSemaphoreProbe.run(physicalDevice, device);
    }

    private static int bootstrapBufferUsageFlags() {
        return VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT
                | VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
    }

    private static List<String> requiredDeviceExtensions(Set<String> extensions, int apiVersion) {
        List<String> enabled = new ArrayList<>();
        requireExtension(enabled, extensions, KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME);
        requireExtension(enabled, extensions, KHRRayTracingPipeline.VK_KHR_RAY_TRACING_PIPELINE_EXTENSION_NAME);
        requireExtension(enabled, extensions, KHRDeferredHostOperations.VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME);
        requireExtension(enabled, extensions, KHRPipelineLibrary.VK_KHR_PIPELINE_LIBRARY_EXTENSION_NAME);

        if (extensions.contains(KHRBufferDeviceAddress.VK_KHR_BUFFER_DEVICE_ADDRESS_EXTENSION_NAME)) {
            enabled.add(KHRBufferDeviceAddress.VK_KHR_BUFFER_DEVICE_ADDRESS_EXTENSION_NAME);
        } else if (apiVersion < VK12.VK_API_VERSION_1_2) {
            throw new IllegalStateException("missing required extension: "
                    + KHRBufferDeviceAddress.VK_KHR_BUFFER_DEVICE_ADDRESS_EXTENSION_NAME);
        }

        if (apiVersion < VK12.VK_API_VERSION_1_2) {
            requireExtension(enabled, extensions, KHRSpirv14.VK_KHR_SPIRV_1_4_EXTENSION_NAME);
            requireExtension(enabled, extensions, KHRShaderFloatControls.VK_KHR_SHADER_FLOAT_CONTROLS_EXTENSION_NAME);
        }
        addOptionalExternalInteropExtensions(enabled, extensions, apiVersion);
        return enabled;
    }

    private static void requireExtension(List<String> enabled, Set<String> extensions, String extension) {
        if (!extensions.contains(extension)) {
            throw new IllegalStateException("missing required extension: " + extension);
        }
        enabled.add(extension);
    }

    private static void addOptionalExternalInteropExtensions(
            List<String> enabled,
            Set<String> extensions,
            int apiVersion
    ) {
        boolean externalMemoryCore = apiVersion >= VK11.VK_API_VERSION_1_1
                || extensions.contains(KHRExternalMemory.VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME);
        boolean externalSemaphoreCore = apiVersion >= VK11.VK_API_VERSION_1_1
                || extensions.contains(KHRExternalSemaphore.VK_KHR_EXTERNAL_SEMAPHORE_EXTENSION_NAME);
        if (apiVersion < VK11.VK_API_VERSION_1_1) {
            addOptionalExtension(enabled, extensions, KHRExternalMemory.VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME);
            addOptionalExtension(enabled, extensions, KHRExternalSemaphore.VK_KHR_EXTERNAL_SEMAPHORE_EXTENSION_NAME);
        }
        if (externalMemoryCore) {
            addOptionalExtension(enabled, extensions, KHRExternalMemoryWin32.VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME);
        }
        if (externalSemaphoreCore) {
            addOptionalExtension(enabled, extensions, KHRExternalSemaphoreWin32.VK_KHR_EXTERNAL_SEMAPHORE_WIN32_EXTENSION_NAME);
        }
    }

    private static void addOptionalExtension(List<String> enabled, Set<String> extensions, String extension) {
        if (extensions.contains(extension) && !enabled.contains(extension)) {
            enabled.add(extension);
        }
    }

    private static boolean hardwareRtReady(int apiVersion, Set<String> extensions, FeatureFlags features) {
        boolean accelerationStructure = extensions.contains(KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME);
        boolean rayTracingPipeline = extensions.contains(KHRRayTracingPipeline.VK_KHR_RAY_TRACING_PIPELINE_EXTENSION_NAME);
        boolean deferredHostOperations = extensions.contains(KHRDeferredHostOperations.VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME);
        boolean pipelineLibrary = extensions.contains(KHRPipelineLibrary.VK_KHR_PIPELINE_LIBRARY_EXTENSION_NAME);
        boolean api12OrNewer = apiVersion >= VK12.VK_API_VERSION_1_2;
        boolean bufferDeviceAddress = api12OrNewer || extensions.contains(KHRBufferDeviceAddress.VK_KHR_BUFFER_DEVICE_ADDRESS_EXTENSION_NAME);
        boolean spirv14 = api12OrNewer || extensions.contains(KHRSpirv14.VK_KHR_SPIRV_1_4_EXTENSION_NAME);
        boolean shaderFloatControls = api12OrNewer || extensions.contains(KHRShaderFloatControls.VK_KHR_SHADER_FLOAT_CONTROLS_EXTENSION_NAME);

        return accelerationStructure
                && features.accelerationStructure()
                && rayTracingPipeline
                && features.rayTracingPipeline()
                && deferredHostOperations
                && pipelineLibrary
                && bufferDeviceAddress
                && features.bufferDeviceAddress()
                && spirv14
                && shaderFloatControls;
    }

    private static FeatureFlags queryRtFeatures(MemoryStack stack, VkPhysicalDevice device, int apiVersion) {
        if (apiVersion < VK11.VK_API_VERSION_1_1) {
            return FeatureFlags.UNAVAILABLE;
        }

        VkPhysicalDeviceAccelerationStructureFeaturesKHR accelerationStructure =
                VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(stack).sType$Default();
        VkPhysicalDeviceRayTracingPipelineFeaturesKHR rayTracingPipeline =
                VkPhysicalDeviceRayTracingPipelineFeaturesKHR.calloc(stack).sType$Default();
        VkPhysicalDeviceBufferDeviceAddressFeatures bufferDeviceAddress =
                VkPhysicalDeviceBufferDeviceAddressFeatures.calloc(stack).sType$Default();
        VkPhysicalDeviceFeatures2 features2 = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default();

        features2.pNext(accelerationStructure.address());
        accelerationStructure.pNext(rayTracingPipeline.address());
        rayTracingPipeline.pNext(bufferDeviceAddress.address());

        VK11.vkGetPhysicalDeviceFeatures2(device, features2);
        return new FeatureFlags(
                accelerationStructure.accelerationStructure(),
                rayTracingPipeline.rayTracingPipeline(),
                bufferDeviceAddress.bufferDeviceAddress()
        );
    }

    private static Set<String> enumerateDeviceExtensions(MemoryStack stack, VkPhysicalDevice device) {
        IntBuffer count = stack.ints(0);
        int countResult = VK10.vkEnumerateDeviceExtensionProperties(device, (String) null, count, null);
        if (countResult != VK10.VK_SUCCESS || count.get(0) == 0) {
            return Set.of();
        }

        VkExtensionProperties.Buffer properties = VkExtensionProperties.calloc(count.get(0));
        try {
            int enumerateResult = VK10.vkEnumerateDeviceExtensionProperties(device, (String) null, count, properties);
            if (enumerateResult != VK10.VK_SUCCESS) {
                return Set.of();
            }

            Set<String> extensions = new HashSet<>(properties.remaining());
            for (int index = 0; index < properties.limit(); index++) {
                extensions.add(properties.get(index).extensionNameString());
            }
            return extensions;
        } finally {
            properties.free();
        }
    }

    private static StablePhysicalDeviceProperties copyProperties(VkPhysicalDeviceProperties properties) {
        return new StablePhysicalDeviceProperties(
                properties.deviceNameString(),
                properties.vendorID(),
                properties.deviceID(),
                properties.deviceType(),
                properties.apiVersion()
        );
    }

    private static void closeDevice(VkDevice device) {
        int idleResult = VK10.vkDeviceWaitIdle(device);
        VK10.vkDestroyDevice(device, null);
        checkVk(idleResult, "vkDeviceWaitIdle");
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
            case VK10.VK_TIMEOUT -> "VK_TIMEOUT";
            case VK10.VK_ERROR_OUT_OF_HOST_MEMORY -> "VK_ERROR_OUT_OF_HOST_MEMORY";
            case VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY -> "VK_ERROR_OUT_OF_DEVICE_MEMORY";
            case VK10.VK_ERROR_INITIALIZATION_FAILED -> "VK_ERROR_INITIALIZATION_FAILED";
            case VK10.VK_ERROR_EXTENSION_NOT_PRESENT -> "VK_ERROR_EXTENSION_NOT_PRESENT";
            case VK10.VK_ERROR_FEATURE_NOT_PRESENT -> "VK_ERROR_FEATURE_NOT_PRESENT";
            case VK10.VK_ERROR_INCOMPATIBLE_DRIVER -> "VK_ERROR_INCOMPATIBLE_DRIVER";
            default -> Integer.toString(result);
        };
    }

    private record SelectedPhysicalDevice(
            VkPhysicalDevice device,
            StablePhysicalDeviceProperties properties,
            Set<String> extensions
    ) {
    }

    private record SelectedQueueFamily(int index, int availableQueues) {
        private SelectedQueueFamily {
            if (index < 0) {
                throw new IllegalArgumentException("queue family index must not be negative");
            }
            if (availableQueues <= 0) {
                throw new IllegalArgumentException("availableQueues must be positive");
            }
        }
    }

    private record StablePhysicalDeviceProperties(
            String deviceNameString,
            int vendorID,
            int deviceID,
            int deviceType,
            int apiVersion
    ) {
    }

    private record FeatureFlags(
            boolean accelerationStructure,
            boolean rayTracingPipeline,
            boolean bufferDeviceAddress
    ) {
        private static final FeatureFlags UNAVAILABLE = new FeatureFlags(false, false, false);
    }

    private record ExternalInteropSupport(
            boolean externalMemoryCore,
            boolean externalSemaphoreCore,
            boolean win32MemoryEnabled,
            boolean win32SemaphoreEnabled,
            boolean outputImageFormatQueried,
            boolean compatibleOpaqueWin32,
            boolean exportable,
            boolean importable,
            boolean dedicatedOnly,
            int externalMemoryFeatures,
            int compatibleHandleTypes,
            boolean gpuInteropCandidate,
            String reason
    ) {
        private ExternalInteropSupport {
            reason = reason == null ? "" : reason;
        }

        static ExternalInteropSupport unavailable(
                boolean externalMemoryCore,
                boolean externalSemaphoreCore,
                boolean win32MemoryEnabled,
                boolean win32SemaphoreEnabled,
                String reason
        ) {
            return new ExternalInteropSupport(
                    externalMemoryCore,
                    externalSemaphoreCore,
                    win32MemoryEnabled,
                    win32SemaphoreEnabled,
                    false,
                    false,
                    false,
                    false,
                    false,
                    0,
                    0,
                    false,
                    reason
            );
        }

        String summary(String name) {
            return name
                    + "{externalMemoryCore=" + externalMemoryCore
                    + ", externalSemaphoreCore=" + externalSemaphoreCore
                    + ", win32MemoryEnabled=" + win32MemoryEnabled
                    + ", win32SemaphoreEnabled=" + win32SemaphoreEnabled
                    + ", outputImageFormatQueried=" + outputImageFormatQueried
                    + ", compatibleOpaqueWin32=" + compatibleOpaqueWin32
                    + ", exportable=" + exportable
                    + ", importable=" + importable
                    + ", dedicatedOnly=" + dedicatedOnly
                    + ", externalMemoryFeatures=0x" + Integer.toHexString(externalMemoryFeatures)
                    + ", compatibleHandleTypes=0x" + Integer.toHexString(compatibleHandleTypes)
                    + ", gpuInteropCandidate=" + gpuInteropCandidate
                    + ", reason=" + reason
                    + "}";
        }
    }

    private record PendingWorldSceneBind(
            RtWorldTlasCache.WorldTlasUpdate worldTlasUpdate,
            RtSceneMaterialTable.PendingUpload materialUpload,
            String bindReason,
            boolean urgentWorldSceneBind
    ) implements AutoCloseable {
        private PendingWorldSceneBind {
            worldTlasUpdate = Objects.requireNonNull(worldTlasUpdate, "worldTlasUpdate");
            materialUpload = Objects.requireNonNull(materialUpload, "materialUpload");
            bindReason = Objects.requireNonNull(bindReason, "bindReason");
        }

        private String bindReason(RendererFrameUpdate update) {
            Objects.requireNonNull(update, "update");
            return bindReason;
        }

        @Override
        public void close() {
            materialUpload.close();
        }
    }

    private record PendingMaterialOnlyBind(
            RtSceneMaterialTable.Snapshot materialSnapshot,
            RtSceneMaterialTable.PendingUpload materialUpload,
            long sectionMaterialRevision,
            long dynamicMaterialRevision
    ) implements AutoCloseable {
        private PendingMaterialOnlyBind {
            materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            materialUpload = Objects.requireNonNull(materialUpload, "materialUpload");
            if (sectionMaterialRevision < 0L || dynamicMaterialRevision < 0L) {
                throw new IllegalArgumentException("material revisions must not be negative");
            }
        }

        @Override
        public void close() {
            materialUpload.close();
        }
    }

    /** Couples an async material upload to the dynamic TLAS whose custom indices it describes. */
    private record PendingDynamicTlasBind(
            RtDynamicTlasCache.Update dynamicUpdate,
            RtSceneMaterialTable.Snapshot materialSnapshot,
            RtSceneMaterialTable.PendingUpload materialUpload,
            long dynamicMaterialRevision
    ) implements AutoCloseable {
        private PendingDynamicTlasBind {
            dynamicUpdate = Objects.requireNonNull(dynamicUpdate, "dynamicUpdate");
            materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            materialUpload = Objects.requireNonNull(materialUpload, "materialUpload");
            if (dynamicMaterialRevision < 0L) {
                throw new IllegalArgumentException("dynamic material revision must not be negative");
            }
        }

        @Override
        public void close() {
            materialUpload.close();
        }
    }

    private record DeferredWorldSceneBind(
            RtWorldTlasCache.WorldTlasUpdate worldTlasUpdate,
            String bindReason,
            long deferrals
    ) {
        private DeferredWorldSceneBind {
            worldTlasUpdate = Objects.requireNonNull(worldTlasUpdate, "worldTlasUpdate");
            bindReason = Objects.requireNonNull(bindReason, "bindReason");
            if (deferrals < 0L) {
                throw new IllegalArgumentException("deferrals must not be negative");
            }
        }

        private String bindReason(RendererFrameUpdate update) {
            Objects.requireNonNull(update, "update");
            return bindReason;
        }

        private DeferredWorldSceneBind withAdditionalDeferral() {
            return new DeferredWorldSceneBind(worldTlasUpdate, bindReason, deferrals + 1L);
        }
    }
}
