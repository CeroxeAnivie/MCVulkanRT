package top.ceroxe.mcvulkanrt.renderer.rt.device;

import top.ceroxe.mcvulkanrt.renderer.RendererForegroundWork;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtAccelerationStructure;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.NativeTerrainOwnership;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicBlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicInstanceSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicInstanceStats;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicResidencyState;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicEntityDebugState;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionDebugState;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtFarFieldBlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionBlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtWorldTlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.device.interop.VulkanWin32ExternalMemoryProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.device.interop.VulkanWin32ExternalSemaphoreProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtSceneMaterialTable;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtRayTracingPipeline;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtRayTracingPipelineProperties;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.GuardedRtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.CommandEncoderBackend;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vulkan.VulkanCommandEncoder;
import com.mojang.blaze3d.vulkan.VulkanGpuTexture;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.KHRExternalMemory;
import org.lwjgl.vulkan.KHRExternalMemoryWin32;
import org.lwjgl.vulkan.KHRExternalSemaphore;
import org.lwjgl.vulkan.KHRExternalSemaphoreWin32;
import org.lwjgl.vulkan.KHRRayTracingPipeline;
import org.lwjgl.vulkan.VK;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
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
import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.diagnostics.VulkanValidationFileLogger;
import top.ceroxe.mcvulkanrt.mixin.accessor.VulkanCommandEncoderAccessor;
import top.ceroxe.mcvulkanrt.mixin.accessor.CommandEncoderAccessor;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCommitPlan;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCausality;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameSubmission;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.DynamicModelIdentity;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererRtDiagnostics;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.SectionLifecycleFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
    private static final long DEFAULT_MAX_CONVERGENCE_VISUAL_STALENESS_MILLIS = 50L;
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
    private static final boolean TAKEOVER_FLIGHT_RECORDER_ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final String MAX_PENDING_FRAME_AGE_BEFORE_BUILD_MILLIS_PROPERTY =
            "mcvulkanrt.rt.scheduler.maxPendingFrameAgeBeforeBuildMillis";
    private static final String MAX_CONVERGENCE_VISUAL_STALENESS_MILLIS_PROPERTY =
            "mcvulkanrt.rt.scheduler.maxConvergenceVisualStalenessMillis";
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
    private final long maxConvergenceVisualStalenessNanos =
            positiveLongProperty(
                    MAX_CONVERGENCE_VISUAL_STALENESS_MILLIS_PROPERTY,
                    DEFAULT_MAX_CONVERGENCE_VISUAL_STALENESS_MILLIS
            ) * 1_000_000L;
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
    private final RtSceneBindState sceneBindState = new RtSceneBindState();
    private RtScenePublication publishedScene;
    private RendererFrameCausality latestTerrainCausality = RendererFrameCausality.untraced(0L);
    private RendererFrameCausality latestDynamicCausality = RendererFrameCausality.untraced(0L);
    private long latestViewRevision = -1L;
    /*
     * Explicit scene-removal provenance survives the asynchronous TLAS build
     * and descriptor-bind boundary. A mere set contraction is never deletion
     * evidence: successor views legitimately omit old front sections while
     * they are still required for fail-closed presentation.
     */
    private long worldCoverageContractionAuthorizationGeneration;
    private long boundWorldCoverageContractionAuthorizationGeneration;
    private long committedFrontInvalidationSectionRevision;
    private long boundCommittedFrontSectionRevision;
    /** Latest nearby block-edit revisions that must become descriptor-visible atomically. */
    private final Map<SectionKey, Long> interactivePresentTargets = new HashMap<>();
    private final Set<SectionKey> interactiveAbsentTargets = new HashSet<>();
    /* Diagnostic-only identities prevent repeated ready events while a descriptor bind is pending. */
    private final Map<SectionKey, Long> recordedInteractiveReadyPresentTargets = new HashMap<>();
    private final Set<SectionKey> recordedInteractiveReadyAbsentTargets = new HashSet<>();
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
    private long loggedWorldTlasBinds;
    private long lastLoggedWorldTlasDispatches;
    private long dynamicWorldTlasDispatchBlocks;
    private long lastObservedBlockMutationMarks;
    private long lastObservedChunkPacketReplacementMarks;
    private long lastObservedChunkSnapshotReplacements;
    private long lastObservedChunkUnloadMarks;
    private long lastObservedSectionSnapshotRemovals;
    private String lastDynamicWorldTlasDispatchBlockReason = "none";
    private long lastSlowPreBuildDiagnosticNanos;
    private long lastSlowPreBuildPolicyDiagnosticNanos;
    private final VulkanAcceptFrameTiming acceptFrameTiming;
    private long minecraftSameDevicePresentationCopies;
    private long minecraftSameDevicePresentationHoldCopies;
    private long minecraftSameDevicePresentationFailures;
    private long minecraftSameDevicePresentationWindowStartNanos;
    private long minecraftSameDevicePresentationWindowCopies;
    private final RendererRtDiagnostics diagnostics;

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
            VulkanWin32ExternalSemaphoreProbe.Result externalSemaphoreProbe,
            RendererRtDiagnostics diagnostics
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
                rayTracingPipeline.activeDescriptorGeneration(),
                diagnostics.causality()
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
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.acceptFrameTiming = new VulkanAcceptFrameTiming(diagnostics.builds());
    }

    public static VulkanRtDeviceContext open(VulkanRtCapabilityProbe.Result capability, RtResourceScope parentScope) {
        return open(capability, parentScope, RendererRtDiagnostics.noop());
    }

    public static VulkanRtDeviceContext open(
            VulkanRtCapabilityProbe.Result capability,
            RtResourceScope parentScope,
            RendererRtDiagnostics diagnostics
    ) {
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(parentScope, "parentScope");
        Objects.requireNonNull(diagnostics, "diagnostics");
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
            RtCommandContext frameCommands = RtCommandContext.create(
                    device, frameQueue, queueLock, queueFamilyIndex, diagnostics.stalls());
            contextScope.retain("borrowed-device RT frame command context", frameCommands);
            RtCommandContext buildCommands = RtCommandContext.create(
                    device, frameQueue, queueLock, queueFamilyIndex, diagnostics.stalls());
            contextScope.retain("borrowed-device RT build command context", buildCommands);
            RtCommandContext sectionCommands = RtCommandContext.create(
                    device, frameQueue, queueLock, queueFamilyIndex, diagnostics.stalls());
            contextScope.retain("borrowed-device RT section command context", sectionCommands);

            RtGpuBuffer bootstrapBuffer = RtGpuBuffer.createDeviceAddressBuffer(
                    device, allocator, BOOTSTRAP_BUFFER_BYTES, bootstrapBufferUsageFlags(), diagnostics.stalls());
            contextScope.retain("borrowed-device RT bootstrap device-address buffer", bootstrapBuffer);
            RtAccelerationStructure bootstrapBlas = RtAccelerationStructure.buildBootstrapTriangleBlas(
                    device, allocator, buildCommands, scratchAlignment);
            contextScope.retain("borrowed-device RT bootstrap blas", bootstrapBlas);
            RtAccelerationStructure bootstrapTlas = RtAccelerationStructure.buildBootstrapTlas(
                    device, allocator, buildCommands, scratchAlignment, bootstrapBlas);
            contextScope.retain("borrowed-device RT bootstrap tlas", bootstrapTlas);
            RtSceneMaterialTable materialTable = new RtSceneMaterialTable(
                    device, allocator, diagnostics.materials(), diagnostics.stalls());
            materialTable.upload(buildCommands, RtSceneMaterialTable.bootstrapSnapshot());
            contextScope.retain("borrowed-device RT scene material table", materialTable);
            RtSectionBlasCache sections = new RtSectionBlasCache(
                    device, allocator, sectionCommands, scratchAlignment, diagnostics);
            contextScope.retain("borrowed-device RT section blas cache", sections);
            RtDynamicBlasCache dynamicBlas = new RtDynamicBlasCache(
                    device, allocator, buildCommands, scratchAlignment,
                    bootstrapBlas.deviceAddress(), diagnostics);
            contextScope.retain("borrowed-device RT dynamic blas cache", dynamicBlas);
            RtDynamicTlasCache dynamicTlas = new RtDynamicTlasCache(
                    device, allocator, buildCommands, scratchAlignment, bootstrapBlas.deviceAddress());
            contextScope.retain("borrowed-device RT dynamic tlas cache", dynamicTlas);
            RtWorldTlasCache worldTlas = new RtWorldTlasCache(
                    device, allocator, buildCommands, scratchAlignment,
                    bootstrapBlas.deviceAddress(), diagnostics);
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
                    pipelineProperties,
                    diagnostics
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
                    VulkanWin32ExternalSemaphoreProbe.Result.skipped("minecraftVulkanSameDevicePresentation"),
                    diagnostics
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
        return openIndependentUnsafe(capability, parentScope, RendererRtDiagnostics.noop());
    }

    public static VulkanRtDeviceContext openIndependentUnsafe(
            VulkanRtCapabilityProbe.Result capability,
            RtResourceScope parentScope,
            RendererRtDiagnostics diagnostics
    ) {
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(parentScope, "parentScope");
        Objects.requireNonNull(diagnostics, "diagnostics");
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
            List<String> enabledExtensions = RtVulkanDeviceCapabilities.requiredDeviceExtensions(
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
                    queueFamily.index(),
                    diagnostics.stalls()
            );
            contextScope.retain("rt frame command context", frameCommandContext);
            RtCommandContext buildCommandContext = RtCommandContext.create(
                    device,
                    buildQueue,
                    buildQueueSubmitLock,
                    queueFamily.index(),
                    diagnostics.stalls()
            );
            contextScope.retain("rt build command context", buildCommandContext);
            RtCommandContext sectionBlasCommandContext = RtCommandContext.create(
                    device,
                    buildQueue,
                    buildQueueSubmitLock,
                    queueFamily.index(),
                    diagnostics.stalls()
            );
            contextScope.retain("rt section BLAS command context", sectionBlasCommandContext);

            RtGpuBuffer bootstrapBuffer = RtGpuBuffer.createDeviceAddressBuffer(
                    device,
                    allocator,
                    BOOTSTRAP_BUFFER_BYTES,
                    bootstrapBufferUsageFlags(),
                    diagnostics.stalls()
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
            RtSceneMaterialTable sceneMaterialTable = new RtSceneMaterialTable(
                    device, allocator, diagnostics.materials(), diagnostics.stalls());
            sceneMaterialTable.upload(buildCommandContext, RtSceneMaterialTable.bootstrapSnapshot());
            contextScope.retain("rt scene material table", sceneMaterialTable);
            RtSectionBlasCache sectionBlasCache = new RtSectionBlasCache(
                    device,
                    allocator,
                    sectionBlasCommandContext,
                    scratchAlignment,
                    diagnostics
            );
            contextScope.retain("rt section blas cache", sectionBlasCache);
            RtDynamicBlasCache dynamicBlasCache = new RtDynamicBlasCache(
                    device,
                    allocator,
                    buildCommandContext,
                    scratchAlignment,
                    bootstrapBlas.deviceAddress(),
                    diagnostics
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
                    bootstrapBlas.deviceAddress(),
                    diagnostics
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
                    rayTracingPipelineProperties,
                    diagnostics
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
                    externalSemaphoreProbe,
                    diagnostics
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
        acceptViewState(viewState, Set.of());
    }

    @Override
    public void acceptViewState(
            RendererViewState viewState,
            Set<SectionKey> retainedPresentationSections
    ) {
        acceptForegroundWork(RendererForegroundWork.untraced(viewState, retainedPresentationSections));
    }

    @Override
    public void acceptForegroundWork(RendererForegroundWork work) {
        RendererForegroundWork acceptedWork = Objects.requireNonNull(work, "work");
        latestViewRevision = acceptedWork.authorityRevision();
        sectionBlasCache.acceptForegroundWork(acceptedWork);
    }

    @Override
    public void acceptFrameUpdate(RendererFrameUpdate update) {
        acceptFrameSubmission(RendererFrameSubmission.untraced(update));
    }

    @Override
    public void acceptFrameSubmission(RendererFrameSubmission submission) {
        Objects.requireNonNull(submission, "submission");
        RendererFrameUpdate update = submission.update();
        RendererFrameCausality causality = submission.causality();
        long acceptStartNanos = System.nanoTime();
        long stageStartNanos = acceptStartNanos;
        long detailStartNanos;
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        boolean invalidatesCommittedFront = RtCommittedFrontPolicy.invalidatesCommittedFront(
                update,
                publishedScene.worldSectionKeys()
        );
        if (commitPlan.fullResyncRequested()) {
            interactivePresentTargets.clear();
            interactiveAbsentTargets.clear();
            recordedInteractiveReadyPresentTargets.clear();
            recordedInteractiveReadyAbsentTargets.clear();
        }
        if (commitPlan.fullResyncRequested()
                || !commitPlan.removedSections().isEmpty()
                || !commitPlan.unloadedChunks().isEmpty()) {
            worldCoverageContractionAuthorizationGeneration = Math.incrementExact(
                    worldCoverageContractionAuthorizationGeneration
            );
        }
        detailStartNanos = System.nanoTime();
        rayTracingPipeline.beginFrameCompletionPoll(update.frameState().sequence());
        acceptFrameTiming.framePoll.record(System.nanoTime() - detailStartNanos);
        if (update.hasDynamicSceneUpdate()) {
            latestDynamicCausality = causality;
            detailStartNanos = System.nanoTime();
            rayTracingPipeline.acceptDynamicSceneUpdate(update.dynamicScene());
            acceptFrameTiming.dynamicPipelineIngest.record(System.nanoTime() - detailStartNanos);
            detailStartNanos = System.nanoTime();
            dynamicBlasCache.acceptDynamicScene(update.dynamicScene(), causality);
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
            latestTerrainCausality = causality;
            detailStartNanos = System.nanoTime();
            sectionBlasCache.enqueue(
                    commitPlan.sectionMeshes(),
                    commitPlan.sectionContentRevisions(),
                    commitPlan.sectionSourceFlags(),
                    commitPlan.removedSections(),
                    commitPlan.fullResyncRequested(),
                    latestTerrainCausality
            );
            captureInteractiveTerrainTargets(update);
            acceptFrameTiming.sectionEnqueue.record(System.nanoTime() - detailStartNanos);
            if (invalidatesCommittedFront) {
                committedFrontInvalidationSectionRevision = Math.max(
                        committedFrontInvalidationSectionRevision,
                        sectionBlasCache.snapshotTlasBuildStats().revision()
                );
            }
        }
        if (shouldPreserveCurrentWorldTlasForAcceptedTerrainUpdateWithConfiguredLimits(update)
                && !hasPendingInteractiveTerrainTargets()) {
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
        detailStartNanos = System.nanoTime();
        completePendingWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
        boolean completedMaterialOnlyThisFrame =
                completePendingMaterialOnlyBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
        completePendingDynamicTlasBindIfReady(worldSceneDescriptorsCanBeUpdated);
        long pendingBindCompletionNanos = System.nanoTime() - detailStartNanos;
        /*
         * A deferred world publication represents terrain work that has already waited behind a
         * descriptor owner. Give it the first opportunity to acquire the now-free commit token.
         * Replenishing the continuously changing dynamic lane first can otherwise starve terrain
         * forever; attempting both transactions is worse because it violates atomic descriptor
         * publication and makes the guarded backend fail closed.
         */
        detailStartNanos = System.nanoTime();
        worldSceneDescriptorsCanBeUpdated = rayTracingPipeline.canUpdateWorldSceneDescriptors();
        submitDeferredWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
        long deferredBindSubmitNanos = System.nanoTime() - detailStartNanos;
        detailStartNanos = System.nanoTime();
        worldSceneDescriptorsCanBeUpdated = rayTracingPipeline.canUpdateWorldSceneDescriptors();
        advanceDynamicTlasLane(
                worldSceneDescriptorsCanBeUpdated,
                RtWorldSceneConvergencePolicy.shouldPrioritizeSceneConvergence(observedSceneReadiness()),
                latestDynamicCausality
        );
        acceptFrameTiming.pendingBindCompletion.record(
                pendingBindCompletionNanos + System.nanoTime() - detailStartNanos
        );
        acceptFrameTiming.deferredBindSubmit.record(deferredBindSubmitNanos);
        if (textureCatalogRevisionOutranBoundMaterialSnapshot(publishedScene.materialSnapshot(), RtTextureCatalog.revision())) {
            detailStartNanos = System.nanoTime();
            submitMaterialOnlyUploadIfNeeded(
                    update,
                    rayTracingPipeline.canUpdateMaterialBuffersInPlace(),
                    causality
            );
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
        boolean stableFastPathDispatched = tryDispatchStableFrameFastPath(update, causality);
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
        boolean dispatchedBeforeBuildBudget = allowPreBuildDispatch
                && dispatchCurrentFrameIfReady(update, causality);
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
            if (dispatchCurrentFrameIfReady(update, causality)) {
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
            finishAcceptWithCommittedFront(
                    update,
                    causality,
                    acceptFrameTiming.buildBudget,
                    stageStartNanos,
                    acceptStartNanos,
                    dispatchedBeforeBuildBudget
            );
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
        promoteBoundWorldViewIfCovered(causality);
        acceptFrameTiming.buildSection.record(System.nanoTime() - detailStartNanos);
        detailStartNanos = System.nanoTime();
        if (foregroundBudgetExhausted(acceptStartNanos) && !shouldContinueForWorldTlasConvergence()) {
            acceptFrameTiming.buildPostSectionPolicy.record(System.nanoTime() - detailStartNanos);
            framePendingBuildBudgetDeferrals++;
            releaseRetiredBlasesThroughProtectedRevisions();
            recordNativeDispatchDecision(update, "accept", "foregroundBudgetExhaustedBeforeDynamicBuild");
            finishAcceptWithCommittedFront(
                    update,
                    causality,
                    acceptFrameTiming.buildBudget,
                    stageStartNanos,
                    acceptStartNanos,
                    dispatchedBeforeBuildBudget
            );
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
            finishAcceptWithCommittedFront(
                    update,
                    causality,
                    acceptFrameTiming.buildBudget,
                    stageStartNanos,
                    acceptStartNanos,
                    dispatchedBeforeBuildBudget
            );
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
                        && !sceneBindState.hasPendingWorld()
                        && !sceneBindState.hasPendingMaterial()
                        && !sceneBindState.hasDeferredWorld();
        boolean interactiveTargetsReady = promoteInteractiveTerrainUrgencyIfReady();
        boolean forceCurrentWorldTlas = consumeWorldTlasUrgency(update);
        if (hasPendingInteractiveTerrainTargets() && !interactiveTargetsReady) {
            /* Never consume interactive urgency with a TLAS that still references pre-edit BLAS ownership. */
            forceCurrentWorldTlas = false;
        }
        if (forceCurrentWorldTlas && update.commitPlan().hasTerrainWork()) {
            pendingInteractiveWorldSceneBindUrgency = true;
            pendingWorldTlasUrgencySource = "consumedInteractiveTerrain";
        }
        boolean forceWorldSceneBind = shouldSubmitUrgentWorldSceneBind(
                forceCurrentWorldTlas,
                pendingInteractiveWorldSceneBindUrgency,
                sceneBindState.hasPendingWorld()
        );
        if (forceWorldSceneBind && sceneBindState.hasDeferredWorld()) {
            submitDeferredWorldSceneBindIfReady(
                    update,
                    rayTracingPipeline.canUpdateWorldSceneDescriptors(),
                    true
            );
            worldSceneDescriptorsCanBeUpdated = rayTracingPipeline.canUpdateWorldSceneDescriptors()
                    && !sceneBindState.hasPendingWorld()
                    && !sceneBindState.hasPendingMaterial()
                    && !sceneBindState.hasDeferredWorld();
        }
        acceptFrameTiming.postBuild.record(System.nanoTime() - stageStartNanos);
        stageStartNanos = System.nanoTime();
        RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas =
                shouldRunWorldTlasScheduler(sceneBindState.hasPendingWorld(), sceneBindState.hasDeferredWorld())
                        ? worldTlasCache.processFrameBudget(
                        sectionBlasCache,
                        dynamicBlasCache,
                        update.backlogSnapshot(),
                        worldSceneDescriptorsCanBeUpdated,
                        forceWorldSceneBind,
                        pendingWorldTlasUrgencySource,
                        worldCoverageContractionAuthorizationGeneration,
                        worldBuildCausality(update, causality)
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
            submitMaterialOnlyUploadIfNeeded(
                    update,
                    rayTracingPipeline.canUpdateMaterialBuffersInPlace(),
                    causality
            );
        }
        acceptFrameTiming.worldTlasBind.record(System.nanoTime() - detailStartNanos);
        acceptFrameTiming.worldTlas.record(System.nanoTime() - stageStartNanos);
        stageStartNanos = System.nanoTime();
        releaseRetiredBlasesThroughProtectedRevisions();

        if (!dispatchedBeforeBuildBudget) {
            dispatchVisibleFrontAfterResourceProgress(update, causality);
        }
        finishAcceptStage(acceptFrameTiming.dispatch, stageStartNanos, acceptStartNanos);
    }

    /**
     * Publishes a completed logical successor without rebuilding an identical
     * persistent terrain TLAS. Coverage and content proof stays in the BLAS
     * owner; this device method owns only the atomic scene-publication swap.
     */
    private void promoteBoundWorldViewIfCovered(RendererFrameCausality causality) {
        if (publishedScene.worldTlas() == null) {
            return;
        }
        RendererViewState promotedView = sectionBlasCache.boundWorldViewPromotion(
                publishedScene.worldSectionKeys(),
                publishedScene.worldSectionContentRevisions(),
                publishedScene.worldViewRevision()
        );
        if (promotedView == null) {
            return;
        }
        publishedScene = publishedScene.promoteWorldView(promotedView, causality);
        diagnostics.edges().edge(
                "worldViewMetadataPromoted",
                "viewRevision=" + promotedView.revision()
                        + ", sections=" + publishedScene.worldSectionKeys().size()
                        + ", worldTlasRevision=" + publishedScene.worldTlasRevision()
        );
    }

    private RendererFrameCausality worldBuildCausality(
            RendererFrameUpdate update,
            RendererFrameCausality currentCausality
    ) {
        if (update.commitPlan().hasTerrainWork()) {
            return latestTerrainCausality;
        }
        if (update.commitPlan().dynamicSceneUpdate()) {
            return latestDynamicCausality;
        }
        return currentCausality;
    }

    private void finishAcceptStage(
            VulkanAcceptNanoTiming stage,
            long stageStartNanos,
            long acceptStartNanos
    ) {
        stage.record(System.nanoTime() - stageStartNanos);
        acceptFrameTiming.total.record(System.nanoTime() - acceptStartNanos);
        acceptFrameTiming.maybeLogSmokeWindow();
    }

    private void finishAcceptWithCommittedFront(
            RendererFrameUpdate update,
            RendererFrameCausality causality,
            VulkanAcceptNanoTiming completedStage,
            long completedStageStartNanos,
            long acceptStartNanos,
            boolean frameAlreadyDispatched
    ) {
        completedStage.record(System.nanoTime() - completedStageStartNanos);
        long dispatchStartNanos = System.nanoTime();
        if (!frameAlreadyDispatched) {
            dispatchVisibleFrontAfterResourceProgress(update, causality);
        }
        finishAcceptStage(acceptFrameTiming.dispatch, dispatchStartNanos, acceptStartNanos);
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
                sceneBindState.hasPendingWorld(),
                sceneBindState.hasPendingMaterial(),
                sceneBindState.hasPendingDynamic(),
                sceneBindState.hasDeferredWorld(),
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
                sceneBindState.hasPendingWorld(),
                sceneBindState.hasDeferredWorld(),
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
        return RtWorldSceneConvergencePolicy.shouldContinue(
                readiness,
                pendingWorldSceneBindPresent,
                deferredWorldSceneBindPresent,
                materialRevisionPending
        );
    }

    static boolean sectionMaterialRevisionOutranBoundSnapshot(
            long sectionMaterialRevision,
            RtSceneMaterialTable.Snapshot boundMaterialSnapshot
    ) {
        return RtWorldSceneConvergencePolicy.sectionMaterialRevisionOutranBoundSnapshot(
                sectionMaterialRevision,
                boundMaterialSnapshot
        );
    }

    static boolean shouldRunWorldTlasScheduler(
            boolean pendingWorldSceneBindPresent,
            boolean deferredWorldSceneBindPresent
    ) {
        return RtWorldSceneConvergencePolicy.shouldRunWorldTlasScheduler(
                pendingWorldSceneBindPresent,
                deferredWorldSceneBindPresent
        );
    }

    static boolean shouldRunDynamicTlasScheduler(boolean pendingDynamicTlasBindPresent) {
        return RtWorldSceneConvergencePolicy.shouldRunDynamicTlasScheduler(pendingDynamicTlasBindPresent);
    }

    static boolean capturedPublicationIsStale(
            RtScenePublication capturedPublication,
            RtScenePublication currentPublication
    ) {
        Objects.requireNonNull(capturedPublication, "capturedPublication");
        Objects.requireNonNull(currentPublication, "currentPublication");
        /*
         * Publication generation alone is a logical history token, not a resource compatibility
         * token. promoteWorldView() may advance it while retaining the exact descriptor resource
         * base. Conversely, a metadata-only material publication can retain the descriptor number
         * while replacing the material authority. Compare the complete descriptor-visible identity
         * tuple so only view-only successors remain compatible.
         */
        return !capturedPublication.hasSameDescriptorResourceBase(currentPublication);
    }

    static boolean capturedDescriptorGenerationIsStale(
            long capturedDescriptorGeneration,
            long currentDescriptorGeneration
    ) {
        if (capturedDescriptorGeneration <= 0L || currentDescriptorGeneration <= 0L) {
            throw new IllegalArgumentException("descriptor generations must be positive");
        }
        return capturedDescriptorGeneration != currentDescriptorGeneration;
    }

    static boolean dynamicTlasCanReuseBoundMaterialSnapshot(
            RtSceneMaterialTable.Snapshot boundSnapshot,
            RtSceneMaterialTable.Snapshot candidateSnapshot
    ) {
        Objects.requireNonNull(boundSnapshot, "boundSnapshot");
        Objects.requireNonNull(candidateSnapshot, "candidateSnapshot");
        return candidateSnapshot.sectionCount() > 0
                && candidateSnapshot.instanceLayoutHash() == boundSnapshot.instanceLayoutHash()
                && candidateSnapshot.signature().equals(boundSnapshot.signature());
    }

    static boolean initialWorldFrontBuildReady(
            boolean currentWorldTlasPresent,
            boolean authoritativeViewEstablished,
            boolean authoritativeForegroundEstablished,
            boolean foregroundCoverageIncomplete
    ) {
        return RtWorldSceneConvergencePolicy.initialWorldFrontBuildReady(
                currentWorldTlasPresent,
                authoritativeViewEstablished,
                authoritativeForegroundEstablished,
                foregroundCoverageIncomplete
        );
    }

    private boolean tryDispatchStableFrameFastPath(
            RendererFrameUpdate update,
            RendererFrameCausality causality
    ) {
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
        if (!dispatchCurrentFrameIfReady(update, causality)) {
            return false;
        }
        stableFrameFastPathDispatches++;
        return true;
    }

    private boolean dispatchVisibleFrontAfterResourceProgress(
            RendererFrameUpdate update,
            RendererFrameCausality causality
    ) {
        /*
         * Resource convergence receives the queue prefix for this frame before
         * this method runs. The immutable front remains a valid read generation,
         * so it must continue rendering current camera/dynamic state while its
         * successor builds. This is the same separation UE keeps between scene
         * updates and rendering from the committed GPUScene generation.
         */
        RtCommittedFrontPolicy.Decision decision = RtCommittedFrontPolicy.classify(
                RtCommittedFrontPolicy.generationIsCurrent(
                        committedFrontInvalidationSectionRevision,
                        boundCommittedFrontSectionRevision
                ),
                publishedScene.worldTlas() != null,
                RtWorldSceneConvergencePolicy.shouldPrioritizeSceneConvergence(observedSceneReadiness())
        );
        if (decision != RtCommittedFrontPolicy.Decision.CONVERGED
                && decision != RtCommittedFrontPolicy.Decision.ELIGIBLE) {
            acceptFrameTiming.recordCommittedFrontDecision(decision);
            return false;
        }
        if (!dispatchCurrentFrameIfReadyAllowingBoundDynamicGeneration(update, causality)) {
            acceptFrameTiming.recordCommittedFrontDecision(RtCommittedFrontPolicy.Decision.DISPATCH_REJECTED);
            return false;
        }
        acceptFrameTiming.recordCommittedFrontDecision(decision);
        if (decision == RtCommittedFrontPolicy.Decision.ELIGIBLE) {
            acceptFrameTiming.recordCommittedFrontDispatch();
        }
        return true;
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
        return RtWorldSceneConvergencePolicy.shouldEvaluateStableFramePath(terrainWork);
    }

    static boolean shouldApplyStableFrameSubmissionBackpressure(
            boolean hasSubmissionCapacity,
            boolean pendingFrame,
            long pendingFrameAgeMillis,
            long maxPendingFrameAgeBeforeBuildMillis
    ) {
        return RtWorldSceneConvergencePolicy.shouldApplyStableFrameSubmissionBackpressure(
                hasSubmissionCapacity,
                pendingFrame,
                pendingFrameAgeMillis,
                maxPendingFrameAgeBeforeBuildMillis
        );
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
                || sceneBindState.hasPendingWorld()
                || sceneBindState.hasPendingMaterial()
                || sceneBindState.hasDeferredWorld()) {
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
        return RtWorldSceneConvergencePolicy.textureCatalogRevisionOutranBoundSnapshot(
                boundMaterialSnapshot,
                textureCatalogRevision
        );
    }

    static boolean shouldDispatchBeforeBuildBudget(RendererFrameUpdate update, RtSceneReadiness readiness) {
        return RtWorldSceneConvergencePolicy.shouldDispatchBeforeBuildBudget(update, readiness);
    }

    private boolean shouldDispatchBeforeBuildBudget(RendererFrameUpdate update) {
        Objects.requireNonNull(update, "update");
        if (!diagnostics.edges().enabled()) {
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
        return RtWorldSceneConvergencePolicy.preBuildDispatchRequiresReadiness(update);
    }

    static boolean isBoundWorldTlasSafeForForegroundStreaming(
            RendererFrameUpdate update,
            RtSceneReadiness readiness
    ) {
        return RtWorldSceneConvergencePolicy.isBoundWorldTlasSafeForForegroundStreaming(update, readiness);
    }

    private void releaseRetiredFrameBoundResourcesIfFrameIdle() {
        long completedDescriptorGeneration = rayTracingPipeline.frameBoundResourceRetirementGeneration();
        worldTlasCache.releaseRetiredWorldTlasesThrough(completedDescriptorGeneration);
        dynamicTlasCache.releaseRetiredThrough(completedDescriptorGeneration);
        sceneMaterialTable.releaseRetiredMaterialBuffersThrough(completedDescriptorGeneration);
    }

    /** Binds only the compact dynamic lane after its async TLAS update completes. */
    private void bindDynamicTlasForRtDispatch(
            RtDynamicTlasCache.Update update,
            long dynamicMaterialRevision
    ) {
        dynamicTlasCache.validateCommitBound(update, publishedScene.descriptorGeneration());
        long nextDescriptorGeneration = Math.addExact(rayTracingPipeline.activeDescriptorGeneration(), 1L);
        RtScenePublication nextPublication = publishedScene.publishDynamic(
                update,
                publishedScene.materialSnapshot(),
                dynamicMaterialRevision,
                nextDescriptorGeneration,
                RtScenePublication.Reason.DYNAMIC_TLAS,
                update.causality()
        );
        RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding = rayTracingPipeline.bindWorldScene(
                publishedScene.worldTlas(),
                update.topLevelAccelerationStructure(),
                sceneMaterialTable,
                publishedScene.terrainMaterialCount(),
                false
        );
        if (!descriptorBinding.advanced()) {
            throw new IllegalStateException("dynamic TLAS bind did not advance the descriptor generation");
        }
        if (descriptorBinding.activeGeneration() != nextPublication.descriptorGeneration()) {
            throw new IllegalStateException("dynamic TLAS descriptor generation diverged from its publication");
        }
        /* The descriptor is now visible; publication must advance before any fallible bookkeeping. */
        publishedScene = nextPublication;
        dynamicTlasCache.commitBound(update, descriptorBinding.previousGeneration());
        worldTlasCache.commitBoundDynamicLane(
                update.revision(),
                update.topologyRevision(),
                update.geometryRevision(),
                update.activeInstances()
        );
        diagnostics.edges().edge(
                "dynamicTlasBound",
                "revision=" + update.revision()
                        + ", transformRevision=" + update.transformRevision()
                        + ", activeInstances=" + update.activeInstances()
                        + ", capacity=" + update.capacity()
        );
    }

    /** Advances completed dynamic-TLAS work before the stable-frame fast path may return. */
    private void advanceDynamicTlasLane(
            boolean descriptorsCanBeUpdated,
            boolean resourceConvergencePending,
            RendererFrameCausality causality
    ) {
        if (!shouldRunDynamicTlasScheduler(sceneBindState.hasPendingDynamic())) {
            diagnostics.edges().edgeOnce(
                    "dynamicTlasAdvanceDeferredForDescriptorOwner",
                    "dynamicTlasAdvanceDeferred",
                    "reason=pendingDescriptorTransaction"
            );
            return;
        }
        RtDynamicInstanceStats instanceStats = dynamicBlasCache.snapshotInstanceStats();
        RtDynamicTlasCache.Update update = dynamicTlasCache.pollCompletedCandidate(instanceStats);
        if (update == null) {
            boolean snapshotRequired = resourceConvergencePending
                    ? dynamicTlasCache.snapshotRequired(instanceStats, maxConvergenceVisualStalenessNanos)
                    : dynamicTlasCache.snapshotRequired(instanceStats);
            if (!snapshotRequired) {
                return;
            }
            RtDynamicInstanceSnapshot snapshot = dynamicBlasCache.snapshotInstanceState();
            update = resourceConvergencePending
                    ? dynamicTlasCache.process(snapshot, maxConvergenceVisualStalenessNanos, causality)
                    : dynamicTlasCache.process(snapshot, causality);
        }
        if (update == null) {
            return;
        }
        if (publishedScene.worldTlas() != null
                && descriptorsCanBeUpdated
                && !sceneBindState.hasPendingWorld()
                && !sceneBindState.hasPendingMaterial()
                && dynamicBlasCache.materialRevision() == publishedScene.dynamicMaterialRevision()) {
            bindDynamicTlasForRtDispatch(update, update.instanceSnapshot().materialRevision());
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
        if (publishedScene.worldTlas() == null
                || sceneBindState.hasPendingDynamic()
                || sceneBindState.hasPendingWorld()
                || sceneBindState.hasPendingMaterial()
                || !descriptorsCanBeUpdated) {
            diagnostics.edges().edgeOnce(
                    "dynamicTlasAtomicSubmitDeferred:" + update.revision(),
                    "dynamicTlasAtomicSubmitDeferred",
                    "revision=" + update.revision()
                            + ", boundWorld=" + (publishedScene.worldTlas() != null)
                            + ", pending=" + sceneBindState.hasPendingDynamic()
                            + ", descriptorTransaction=" + sceneBindState.hasDescriptorTransaction()
                            + ", descriptors=" + descriptorsCanBeUpdated
            );
            return;
        }
        RtScenePublication basePublication = publishedScene;
        RtSceneMaterialTable.Snapshot snapshot =
                worldTlasCache.snapshotBoundTerrainWithDynamic(
                        basePublication.materialSnapshot(),
                        basePublication.terrainMaterialCount(),
                        basePublication.sectionMaterialRevision(),
                        update.instanceSnapshot()
                );
        if (snapshot == null || snapshot.sectionCount() <= 0) {
            diagnostics.edges().edgeOnce(
                    "dynamicTlasAtomicSnapshotRejected:" + update.revision(),
                    "dynamicTlasAtomicSnapshotRejected",
                    "revision=" + update.revision()
                            + ", snapshot=" + (snapshot == null ? "null" : snapshot.revision())
                            + ", sections=" + (snapshot == null ? 0 : snapshot.sectionCount())
                            + ", sameBoundMaterial=" + (snapshot != null
                            && dynamicTlasCanReuseBoundMaterialSnapshot(basePublication.materialSnapshot(), snapshot))
            );
            return;
        }
        if (dynamicTlasCanReuseBoundMaterialSnapshot(basePublication.materialSnapshot(), snapshot)) {
            /*
             * Minecraft may advance a material revision while re-submitting the
             * same material records. The bound descriptor remains compatible,
             * so a no-op upload must not strand the completed TLAS candidate.
             */
            bindDynamicTlasForRtDispatch(update, update.instanceSnapshot().materialRevision());
            diagnostics.edges().edge(
                    "dynamicTlasBoundReusingMaterial",
                    "revision=" + update.revision()
                            + ", materialRevision=" + dynamicBlasCache.materialRevision()
                            + ", layoutHash=0x" + Integer.toHexString(snapshot.instanceLayoutHash())
            );
            return;
        }
        RtSceneMaterialTable.PendingUpload upload = sceneMaterialTable.submitUploadAsync(
                buildCommandContext,
                snapshot,
                RtDescriptorTransactionPolicy.allowInPlaceMaterialUpload(
                        publishedScene.worldTlas() != null,
                        rayTracingPipeline.canUpdateMaterialBuffersInPlace()
                )
        );
        if (upload == null) {
            diagnostics.edges().edgeOnce(
                    "dynamicTlasAtomicUploadDeduplicated:" + update.revision(),
                    "dynamicTlasAtomicUploadDeduplicated",
                    "revision=" + update.revision()
            );
            return;
        }
        sceneBindState.publishPendingDynamic(new PendingDynamicTlasBind(
                basePublication,
                update,
                snapshot,
                upload,
                update.instanceSnapshot().materialRevision()
        ));
        diagnostics.edges().edge(
                "dynamicTlasAtomicBindSubmitted",
                "revision=" + update.revision()
                        + ", materialRevision=" + snapshot.revision()
                        + ", layoutHash=0x" + Integer.toHexString(snapshot.instanceLayoutHash())
        );
    }

    private void completePendingDynamicTlasBindIfReady(boolean descriptorsCanBeUpdated) {
        PendingDynamicTlasBind pending = sceneBindState.pendingDynamic();
        if (pending == null) {
            return;
        }
        /*
         * An async material upload is a transaction against one immutable scene generation.
         * A block edit can publish a successor while this upload is in flight. Combining the old
         * material snapshot with that successor's terrain count would violate custom-index bounds
         * and, more importantly, expose resources from two descriptor generations. This mirrors
         * RDG/GPUScene generation ownership: stale work is retired, never rebased implicitly.
         */
        if (capturedPublicationIsStale(pending.basePublication(), publishedScene)) {
            discardPendingDynamicTlasBind(pending, "staleBasePublication");
            return;
        }
        dynamicTlasCache.validateCommitBound(
                pending.dynamicUpdate(), pending.basePublication().descriptorGeneration()
        );
        if (!descriptorsCanBeUpdated) {
            diagnostics.edges().edgeOnce(
                    "dynamicTlasAtomicCompletionDeferred:" + pending.dynamicUpdate().revision(),
                    "dynamicTlasAtomicCompletionDeferred",
                    "revision=" + pending.dynamicUpdate().revision() + ", reason=descriptorBusy"
            );
            return;
        }
        RtSceneMaterialTable.ActivatedUpload activated = sceneMaterialTable.activateUploadIfReady(pending.materialUpload());
        if (activated == null) {
            diagnostics.edges().edgeOnce(
                    "dynamicTlasAtomicUploadPending:" + pending.dynamicUpdate().revision(),
                    "dynamicTlasAtomicUploadPending",
                    "revision=" + pending.dynamicUpdate().revision()
            );
            return;
        }
        boolean descriptorBound = false;
        try {
            long nextDescriptorGeneration = Math.addExact(rayTracingPipeline.activeDescriptorGeneration(), 1L);
            /*
             * The current publication may be a metadata-only successor of the
             * captured one. Rebase the logical publication on that current
             * successor so world-view metadata never regresses when the async
             * dynamic transaction becomes visible.
             */
            RtScenePublication basePublication = publishedScene;
            RtScenePublication nextPublication = basePublication.publishDynamic(
                    pending.dynamicUpdate(),
                    pending.materialSnapshot(),
                    pending.dynamicMaterialRevision(),
                    nextDescriptorGeneration,
                    RtScenePublication.Reason.DYNAMIC_TLAS_WITH_MATERIAL,
                    pending.dynamicUpdate().causality()
            );
            RtRayTracingPipeline.DescriptorGenerationBinding binding = rayTracingPipeline.bindWorldScene(
                    basePublication.worldTlas(),
                    pending.dynamicUpdate().topLevelAccelerationStructure(),
                    sceneMaterialTable,
                    basePublication.terrainMaterialCount(),
                    activated.materialBuffersChanged()
            );
            if (!binding.advanced()) {
                throw new IllegalStateException("dynamic TLAS atomic bind did not advance descriptor generation");
            }
            if (binding.activeGeneration() != nextPublication.descriptorGeneration()) {
                throw new IllegalStateException("dynamic TLAS descriptor generation diverged from its publication");
            }
            descriptorBound = true;
            /* From this point rollback would destroy resources referenced by the active descriptor. */
            publishedScene = nextPublication;
            activated.commit(binding.previousGeneration());
            dynamicTlasCache.commitBound(pending.dynamicUpdate(), binding.previousGeneration());
            worldTlasCache.commitBoundDynamicLane(
                    pending.dynamicUpdate().revision(),
                    pending.dynamicUpdate().topologyRevision(),
                    pending.dynamicUpdate().geometryRevision(),
                    pending.dynamicUpdate().activeInstances()
            );
            sceneBindState.clearPendingDynamic(pending);
            diagnostics.edges().edge(
                    "dynamicTlasAtomicBound",
                    "revision=" + pending.dynamicUpdate().revision()
                            + ", descriptorGeneration=" + binding.activeGeneration()
                            + ", materialLayoutHash=0x"
                            + Integer.toHexString(pending.materialSnapshot().instanceLayoutHash())
            );
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            sceneBindState.clearPendingDynamic(pending);
            if (!descriptorBound) {
                try {
                    activated.rollback();
                } catch (RuntimeException rollbackFailure) {
                    ex.addSuppressed(rollbackFailure);
                }
                try {
                    dynamicTlasCache.discardUnbound(pending.dynamicUpdate());
                } catch (RuntimeException discardFailure) {
                    ex.addSuppressed(discardFailure);
                }
            }
            throw ex;
        }
    }

    private void discardPendingDynamicTlasBind(PendingDynamicTlasBind pending, String reason) {
        Objects.requireNonNull(pending, "pending");
        Objects.requireNonNull(reason, "reason");
        sceneBindState.clearPendingDynamic(pending);
        RuntimeException failure = null;
        try {
            pending.close();
        } catch (RuntimeException closeFailure) {
            failure = closeFailure;
        }
        try {
            dynamicTlasCache.discardUnbound(pending.dynamicUpdate());
        } catch (RuntimeException discardFailure) {
            if (failure == null) {
                failure = discardFailure;
            } else {
                failure.addSuppressed(discardFailure);
            }
        }
        diagnostics.edges().edge(
                "dynamicTlasAtomicBindDiscarded",
                "revision=" + pending.dynamicUpdate().revision()
                        + ", basePublication=" + pending.basePublication().generation()
                        + ", currentPublication=" + publishedScene.generation()
                        + ", reason=" + reason
        );
        if (failure != null) {
            throw failure;
        }
    }

    private void captureInteractiveTerrainTargets(RendererFrameUpdate update) {
        SceneUpdateBatch batch = update.batch();
        if (!isInteractiveBlockMutationBatch(
                batch,
                update.frameState(),
                interactiveMutationRadiusSections,
                maxInteractiveMutationSections
        )) {
            return;
        }
        RendererFrameCommitPlan plan = update.commitPlan();
        for (Map.Entry<SectionKey, Integer> source : plan.sectionSourceFlags().entrySet()) {
            if ((source.getValue() & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) == 0) {
                continue;
            }
            SectionKey key = source.getKey();
            recordedInteractiveReadyPresentTargets.remove(key);
            recordedInteractiveReadyAbsentTargets.remove(key);
            SectionTriangleMesh mesh = plan.sectionMeshes().get(key);
            boolean removed = plan.removedSections().contains(key);
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_INTERACTIVE_TARGET_CAPTURED,
                    SectionLifecycleFlightRecorder.SOURCE_BLOCK_MUTATION,
                    mesh != null || removed
                            ? SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED
                            : SectionLifecycleFlightRecorder.OUTCOME_RETRY_REQUIRED,
                    key,
                    0,
                    batch.totalBlockMutationMarks(),
                    plan.sectionContentRevisions().getOrDefault(key, -1L),
                    -1L,
                    source.getValue(),
                    interactivePresentTargets.size() + interactiveAbsentTargets.size(),
                    mesh == null ? -1L : mesh.triangleCount()
            );
            if (mesh == null) {
                continue;
            }
            if (mesh.triangleCount() == 0) {
                interactivePresentTargets.remove(key);
                interactiveAbsentTargets.add(key);
            } else {
                Long contentRevision = plan.sectionContentRevisions().get(key);
                if (contentRevision == null) {
                    throw new IllegalStateException("interactive terrain mesh has no content revision: " + key);
                }
                interactiveAbsentTargets.remove(key);
                interactivePresentTargets.put(key, contentRevision);
            }
        }
        for (SectionKey key : plan.removedSections()) {
            if ((batch.sourceFlagsForSection(key) & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0) {
                interactivePresentTargets.remove(key);
                interactiveAbsentTargets.add(key);
            }
        }
    }

    private boolean hasPendingInteractiveTerrainTargets() {
        return !interactivePresentTargets.isEmpty() || !interactiveAbsentTargets.isEmpty();
    }

    private boolean promoteInteractiveTerrainUrgencyIfReady() {
        if (!hasPendingInteractiveTerrainTargets()) {
            return false;
        }
        boolean ready = sectionBlasCache.matchesActiveContentTargets(
                interactivePresentTargets,
                interactiveAbsentTargets
        );
        if (ready) {
            int pendingTargets = interactivePresentTargets.size() + interactiveAbsentTargets.size();
            for (Map.Entry<SectionKey, Long> entry : interactivePresentTargets.entrySet()) {
                Long recordedRevision = recordedInteractiveReadyPresentTargets.get(entry.getKey());
                if (recordedRevision != null && recordedRevision.longValue() == entry.getValue()) {
                    continue;
                }
                SectionLifecycleFlightRecorder.record(
                        SectionLifecycleFlightRecorder.STAGE_INTERACTIVE_ACTIVE_READY,
                        SectionLifecycleFlightRecorder.SOURCE_BLOCK_MUTATION,
                        SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                        entry.getKey(), 0, -1L, entry.getValue(), publishedScene.generation(),
                        SceneUpdateBatch.SOURCE_BLOCK_MUTATION, pendingTargets, 1L
                );
                recordedInteractiveReadyPresentTargets.put(entry.getKey(), entry.getValue());
            }
            for (SectionKey key : interactiveAbsentTargets) {
                if (!recordedInteractiveReadyAbsentTargets.add(key)) {
                    continue;
                }
                SectionLifecycleFlightRecorder.record(
                        SectionLifecycleFlightRecorder.STAGE_INTERACTIVE_ACTIVE_READY,
                        SectionLifecycleFlightRecorder.SOURCE_BLOCK_MUTATION,
                        SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                        key, 0, -1L, -1L, publishedScene.generation(),
                        SceneUpdateBatch.SOURCE_BLOCK_MUTATION, pendingTargets, 0L
                );
            }
            pendingInteractiveWorldSceneBindUrgency = true;
            pendingWorldTlasUrgencySource = "interactiveTerrainTargetsReady";
        }
        return ready;
    }

    private void settlePublishedInteractiveTerrainTargets() {
        Map<SectionKey, Long> boundContent = publishedScene.worldSectionContentRevisions();
        int pendingTargets = interactivePresentTargets.size() + interactiveAbsentTargets.size();
        var presentIterator = interactivePresentTargets.entrySet().iterator();
        while (presentIterator.hasNext()) {
            Map.Entry<SectionKey, Long> entry = presentIterator.next();
            if (boundContent.getOrDefault(entry.getKey(), -1L) < entry.getValue()) {
                continue;
            }
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_INTERACTIVE_PRESENTED,
                    SectionLifecycleFlightRecorder.SOURCE_BLOCK_MUTATION,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    entry.getKey(),
                    0,
                    publishedScene.generation(),
                    entry.getValue(),
                    publishedScene.worldViewRevision(),
                    SceneUpdateBatch.SOURCE_BLOCK_MUTATION,
                    pendingTargets,
                    publishedScene.worldSectionKeys().size()
            );
            recordedInteractiveReadyPresentTargets.remove(entry.getKey());
            presentIterator.remove();
        }
        var absentIterator = interactiveAbsentTargets.iterator();
        while (absentIterator.hasNext()) {
            SectionKey key = absentIterator.next();
            if (publishedScene.worldSectionKeys().contains(key)) {
                continue;
            }
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_INTERACTIVE_PRESENTED,
                    SectionLifecycleFlightRecorder.SOURCE_BLOCK_MUTATION,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    key,
                    0,
                    publishedScene.generation(),
                    -1L,
                    publishedScene.worldViewRevision(),
                    SceneUpdateBatch.SOURCE_BLOCK_MUTATION,
                    pendingTargets,
                    publishedScene.worldSectionKeys().size()
            );
            recordedInteractiveReadyAbsentTargets.remove(key);
            absentIterator.remove();
        }
        if (!hasPendingInteractiveTerrainTargets()) {
            pendingInteractiveWorldSceneBindUrgency = false;
        }
    }

    private boolean consumeWorldTlasUrgency(RendererFrameUpdate update) {
        if (!update.commitPlan().hasTerrainWork()) {
            /* Dynamic geometry owns an independent TLAS and descriptor lane. */
            return false;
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
        boolean blockMutationSource = batch.hasBatchBlockMutationSource();
        boolean chunkStreamingSource = batch.hasBatchChunkStreamingSource();
        boolean removalSource = batch.hasBatchSectionRemovalSource() || !batch.removedSections().isEmpty();
        boolean terrainTopologyChanged = blockMutationSource || removalSource;
        if (!terrainTopologyChanged) {
            return false;
        }
        /*
         * Minecraft may merge a direct block edit and unrelated chunk streaming
         * into one frame batch. The persistent interactive target owner already
         * fences the exact edited section revision, so batch-wide streaming must
         * not demote that section after its own BLAS is ready. Pure streaming and
         * far/oversized mutation bursts still remain on the coalesced lane.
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
            return false;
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
        if (!terrainTopologyChanged) {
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
                chunkStreamingSource,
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
        if (blockMutationSource) {
            /*
             * Interactive readiness is fenced by interactivePresentTargets and
             * interactiveAbsentTargets before this predicate is consumed. Global
             * streaming backlog is therefore unrelated ownership and must not
             * starve an already-ready player edit.
             */
            if (interactiveBlockMutation) {
                return true;
            }
            return false;
        }
        if (rendererBacklog.hasPendingRendererWork()) {
            return false;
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

    private boolean dispatchCurrentFrameIfReady(
            RendererFrameUpdate update,
            RendererFrameCausality causality
    ) {
        /*
         * The active world TLAS is an immutable scene generation. Dynamic
         * collection commonly starts its successor every Minecraft frame, so
         * requiring that successor before dispatching the active generation
         * starves first presentation indefinitely.
         */
        return dispatchCurrentFrameIfReady(update, causality, true);
    }

    private boolean dispatchCurrentFrameIfReadyAllowingBoundDynamicGeneration(
            RendererFrameUpdate update,
            RendererFrameCausality causality
    ) {
        return dispatchCurrentFrameIfReady(update, causality, true);
    }

    private boolean dispatchCurrentFrameIfReady(
            RendererFrameUpdate update,
            RendererFrameCausality causality,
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
                ? dynamicWorldTlasCommittedFrontBlockReason()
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
                causality,
                publishedScene.snapshot(),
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
        diagnostics.causality().firstFrontFrame(
                "nativeDispatchAttempt",
                update.frameState().sequence(),
                "boundWorldScene=" + (publishedScene.worldTlas() != null)
                        + ", sections=" + publishedScene.worldSectionKeys().size()
                        + ", submitted=" + (dispatchesAfterAttempt > previousDispatches)
        );
        diagnostics.causality().frame(
                top.ceroxe.mcvulkanrt.renderer.RtCausalitySink.Stage.GPU_DISPATCH,
                update.frameState().sequence(),
                publishedScene.worldViewRevision(),
                publishedScene.worldSectionKeys().size(),
                dispatchesAfterAttempt > previousDispatches ? 1 : 0
        );
        diagnostics.causality().dispatch(
                latestTerrainCausality,
                update.frameState().sequence(),
                publishedScene.generation(),
                publishedScene.descriptorGeneration(),
                dispatchesAfterAttempt,
                dispatchesAfterAttempt > previousDispatches
                        ? top.ceroxe.mcvulkanrt.renderer.RtCausalitySink.Reason.SUBMITTED
                        : top.ceroxe.mcvulkanrt.renderer.RtCausalitySink.Reason.NONE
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

    private String dynamicWorldTlasCommittedFrontBlockReason() {
        if (publishedScene.worldTlas() == null) {
            return "worldTlasNotBound";
        }
        /*
         * A dynamic scene publication is not sufficient evidence that the
         * world TLAS contains its geometry lane. The first world build can
         * legitimately finish while dynamic BLAS/TLAS work is still queued;
         * publishing that frame would render the SSBO facts against a
         * static-only acceleration structure. Keep the committed front until
         * the bound TLAS reports at least one dynamic instance.
         */
        if (publishedScene.dynamicScene().hasTlasGeometryContent()
                && worldTlasCache.publishedReadiness().builtDynamicInstances() <= 0) {
            return RtSceneReadiness.RT_DYNAMIC_BUILD_PENDING_REASON;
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
                !sceneBindState.hasPendingWorld()
                        || sceneBindState.pendingWorld().materialUpload().materialBuffersChanged(),
                !sceneBindState.hasPendingMaterial()
                        || sceneBindState.pendingMaterial().materialUpload().materialBuffersChanged(),
                !sceneBindState.hasPendingDynamic()
                        || sceneBindState.pendingDynamic().materialUpload().materialBuffersChanged()
        );
    }

    static boolean descriptorGenerationCanDispatch(
            boolean hasBoundWorldScene,
            boolean pendingWorldUploadIsCopyOnWrite,
            boolean pendingMaterialUploadIsCopyOnWrite
    ) {
        return descriptorGenerationCanDispatch(
                hasBoundWorldScene,
                pendingWorldUploadIsCopyOnWrite,
                pendingMaterialUploadIsCopyOnWrite,
                true
        );
    }

    static boolean descriptorGenerationCanDispatch(
            boolean hasBoundWorldScene,
            boolean pendingWorldUploadIsCopyOnWrite,
            boolean pendingMaterialUploadIsCopyOnWrite,
            boolean pendingDynamicUploadIsCopyOnWrite
    ) {
        return hasBoundWorldScene
                && pendingWorldUploadIsCopyOnWrite
                && pendingMaterialUploadIsCopyOnWrite
                && pendingDynamicUploadIsCopyOnWrite;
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
        PendingWorldSceneBind pending = sceneBindState.pendingWorld();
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
        if (dynamicBlasCache.activeSceneHasTlasGeometryContent()
                && worldTlasCache.publishedReadiness().builtDynamicInstances() <= 0) {
            return RtSceneReadiness.RT_DYNAMIC_BUILD_PENDING_REASON;
        }
        return dynamicWorldTlasDispatchBlockReason(
                publishedScene.worldTlas() != null,
                worldTlasCache.hasBoundDynamicLane(),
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
            boolean targetGenerationHasTlasGeometry,
            boolean boundRevisionCurrent,
            boolean boundStructureCurrent
    ) {
        return RtDynamicSceneDispatchPolicy.canDispatch(
                hasBoundWorldScene,
                hasBoundDynamicLane,
                targetGenerationHasTlasGeometry,
                boundRevisionCurrent,
                boundStructureCurrent
        );
    }

    static String dynamicWorldTlasDispatchBlockReason(
            boolean hasBoundWorldScene,
            boolean hasBoundDynamicLane,
            boolean targetGenerationHasTlasGeometry,
            boolean boundRevisionCurrent,
            boolean boundStructureCurrent
    ) {
        return RtDynamicSceneDispatchPolicy.blockReason(
                hasBoundWorldScene,
                hasBoundDynamicLane,
                targetGenerationHasTlasGeometry,
                boundRevisionCurrent,
                boundStructureCurrent
        );
    }

    private void bindWorldTlasForRtDispatch(
            RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas,
            RendererFrameUpdate update,
            boolean forceCurrentWorldTlas,
            boolean worldSceneDescriptorsCanBeUpdated
    ) {
        boolean hasExplicitWorldRemoval = coverageContractionAuthorized(
                updatedWorldTlas.coverageContractionAuthorizationGeneration(),
                boundWorldCoverageContractionAuthorizationGeneration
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
        if (sceneBindState.hasPendingDynamic()) {
            deferWorldSceneBind(updatedWorldTlas, "dynamicDescriptorBindPending");
            return;
        }
        if (isTransformOnlyWorldTlasUpdate(
                updatedWorldTlas,
                publishedScene.worldTlas(),
                publishedScene.worldSectionKeys(),
                publishedScene.materialSnapshot()
        )) {
            if (sceneBindState.hasPendingMaterial()) {
                deferWorldSceneBind(updatedWorldTlas, "dynamicTransformMaterialBindPending");
                return;
            }
            bindTransformOnlyWorldScene(updatedWorldTlas);
            return;
        }
        if (!worldSceneDescriptorsCanBeUpdated || sceneBindState.hasPendingMaterial()) {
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
                sceneBindState.hasPendingWorld(),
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

    static boolean coverageContractionAuthorized(long candidateGeneration, long boundGeneration) {
        if (candidateGeneration < 0L || boundGeneration < 0L) {
            throw new IllegalArgumentException("coverage contraction generations must not be negative");
        }
        return candidateGeneration > boundGeneration;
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
        if (sceneBindState.hasPendingDynamic()) {
            diagnostics.materials().materialBindDeferred(
                    "worldScene",
                    "dynamicDescriptorBindPending",
                    updatedWorldTlas.materialSnapshot().revision(),
                    updatedWorldTlas.materialSnapshot().textureSnapshot().revision()
            );
            deferWorldSceneBind(updatedWorldTlas, bindReason);
            return;
        }
        if (sceneBindState.hasPendingMaterial()) {
            diagnostics.materials().materialBindDeferred(
                    "worldScene",
                    "materialOnlyBindPending",
                    updatedWorldTlas.materialSnapshot().revision(),
                    updatedWorldTlas.materialSnapshot().textureSnapshot().revision()
            );
            deferWorldSceneBind(updatedWorldTlas, bindReason);
            return;
        }
        RtSceneMaterialTable.Snapshot targetMaterialSnapshot;
        long targetDynamicMaterialRevision;
        RtSceneMaterialTable.PendingUpload materialUpload;
        try {
            targetDynamicMaterialRevision = publishedScene.dynamicMaterialRevision() >= 0L
                    ? publishedScene.dynamicMaterialRevision()
                    : updatedWorldTlas.dynamicMaterialRevision();
            targetMaterialSnapshot =
                    worldTlasCache.rebaseWorldMaterialSnapshot(
                            updatedWorldTlas,
                            publishedScene.materialSnapshot(),
                            publishedScene.terrainMaterialCount(),
                            publishedScene.dynamicMaterialRevision()
                    );
            materialUpload =
                    sceneMaterialTable.submitUploadAsync(
                            buildCommandContext,
                            targetMaterialSnapshot,
                            RtDescriptorTransactionPolicy.allowInPlaceMaterialUpload(
                                    publishedScene.worldTlas() != null,
                                    rayTracingPipeline.canUpdateMaterialBuffersInPlace()
                            )
                    );
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            worldTlasCache.rollbackUnboundWorldTlas(updatedWorldTlas, ex);
            recordWorldSceneMaterialFailure(updatedWorldTlas, "submitWorldSceneMaterialUpload", ex);
            throw ex;
        }

        if (materialUpload == null) {
            try {
                diagnostics.materials().materialOnlyDecision(
                        "worldSceneUploadDeduplicated",
                        publishedScene.materialSnapshot().revision(),
                        targetMaterialSnapshot.revision(),
                        publishedScene.materialSnapshot().textureSnapshot().revision(),
                        targetMaterialSnapshot.textureSnapshot().revision()
                );
            } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
                worldTlasCache.rollbackUnboundWorldTlas(updatedWorldTlas, ex);
                recordWorldSceneMaterialFailure(updatedWorldTlas, "deduplicatedWorldScenePreflight", ex);
                throw ex;
            }
            /* This method owns rollback on pre-commit failure and forbids it after visibility. */
            bindWorldSceneDescriptors(
                    updatedWorldTlas,
                    targetMaterialSnapshot,
                    targetDynamicMaterialRevision,
                    false,
                    bindReason
            );
            if (urgentWorldSceneBind) {
                pendingInteractiveWorldSceneBindUrgency = false;
            }
            return;
        }

        try {
            PendingWorldSceneBind pending = new PendingWorldSceneBind(
                    publishedScene,
                    updatedWorldTlas,
                    targetMaterialSnapshot,
                    targetDynamicMaterialRevision,
                    materialUpload,
                    bindReason,
                    urgentWorldSceneBind
            );
            /* Emit fallible telemetry before transferring ownership into the descriptor state. */
            diagnostics.edges().edge(
                    "materialUploadSubmitted",
                    "worldTlasRevision=" + updatedWorldTlas.revision()
                            + ", materialRevision=" + targetMaterialSnapshot.revision()
                            + ", textureRevision=" + targetMaterialSnapshot.textureSnapshot().revision()
                            + ", instances=" + updatedWorldTlas.instanceCount()
            );
            replacePendingWorldSceneBind(pending, "replacedByNewWorldScene");
            if (urgentWorldSceneBind) {
                pendingInteractiveWorldSceneBindUrgency = false;
            }
            asyncSceneBindSubmissions++;
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            try {
                materialUpload.close();
            } catch (RuntimeException closeFailure) {
                ex.addSuppressed(closeFailure);
            }
            worldTlasCache.rollbackUnboundWorldTlas(updatedWorldTlas, ex);
            recordWorldSceneMaterialFailure(updatedWorldTlas, "publishPendingWorldSceneBind", ex);
            throw ex;
        }
    }

    private void recordWorldSceneMaterialFailure(
            RtWorldTlasCache.WorldTlasUpdate update,
            String stage,
            Throwable failure
    ) {
        try {
            diagnostics.materials().materialFailure(
                    stage,
                    update.materialSnapshot().revision(),
                    update.materialSnapshot().textureSnapshot().revision(),
                    failure.getClass().getSimpleName()
            );
        } catch (RuntimeException | LinkageError | OutOfMemoryError diagnosticFailure) {
            failure.addSuppressed(diagnosticFailure);
        }
    }

    private void submitMaterialOnlyUploadIfNeeded(
            RendererFrameUpdate update,
            boolean allowInPlaceMaterialUpdate,
            RendererFrameCausality causality
    ) {
        Objects.requireNonNull(update, "update");
        if (sceneBindState.hasPendingDynamic()) {
            diagnostics.materials().materialBindDeferred(
                    "materialOnly",
                    "dynamicDescriptorBindPending",
                    publishedScene.materialSnapshot().revision(),
                    publishedScene.materialSnapshot().textureSnapshot().revision()
            );
            return;
        }
        if (sceneBindState.hasPendingMaterial()) {
            diagnostics.materials().materialBindDeferred(
                    "materialOnly",
                    "materialOnlyBindAlreadyPending",
                    publishedScene.materialSnapshot().revision(),
                    publishedScene.materialSnapshot().textureSnapshot().revision()
            );
            return;
        }
        if (sceneBindState.hasPendingWorld() || sceneBindState.hasDeferredWorld()) {
            asyncMaterialOnlySkippedPendingWorldBind++;
            diagnostics.materials().materialBindDeferred(
                    "materialOnly",
                    "worldSceneBindPending",
                    publishedScene.materialSnapshot().revision(),
                    publishedScene.materialSnapshot().textureSnapshot().revision()
            );
            return;
        }
        if (publishedScene.worldTlas() == null || publishedScene.materialSnapshot().sectionCount() <= 0) {
            asyncMaterialOnlySkippedNoBoundWorld++;
            diagnostics.materials().materialOnlyDecision(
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
            diagnostics.materials().materialOnlyDecision(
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
                diagnostics.materials().materialOnlyDecision(
                        "deferredForTlasLayoutChange",
                        publishedScene.materialSnapshot().revision(),
                        nextMaterialSnapshot.revision(),
                        publishedScene.materialSnapshot().textureSnapshot().revision(),
                        nextMaterialSnapshot.textureSnapshot().revision()
                );
                asyncMaterialOnlySkippedUnchanged++;
                return;
            }
            diagnostics.materials().materialOnlyDecision(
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
                    RtScenePublication.Reason.MATERIAL_METADATA_ONLY,
                    causality
            );
            asyncMaterialOnlySkippedUnchanged++;
            return;
        }

        RtSceneMaterialTable.PendingUpload materialUpload =
                sceneMaterialTable.submitUploadAsync(
                        buildCommandContext,
                        nextMaterialSnapshot,
                        RtDescriptorTransactionPolicy.allowInPlaceMaterialUpload(
                                publishedScene.worldTlas() != null,
                                allowInPlaceMaterialUpdate
                        )
                );
        if (materialUpload == null) {
            diagnostics.materials().materialOnlyDecision(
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
                    RtScenePublication.Reason.MATERIAL_UPLOAD_DEDUPLICATED,
                    causality
            );
            asyncMaterialOnlySkippedUnchanged++;
            return;
        }
        sceneBindState.publishPendingMaterial(new PendingMaterialOnlyBind(
                publishedScene,
                nextMaterialSnapshot,
                materialUpload,
                sectionMaterialRevision,
                dynamicMaterialRevision,
                causality
        ));
        asyncMaterialOnlySubmissions++;
        diagnostics.materials().materialOnlyDecision(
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
        sceneBindState.publishDeferredWorld(new DeferredWorldSceneBind(updatedWorldTlas, bindReason, 0L));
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
        DeferredWorldSceneBind deferred = sceneBindState.deferredWorld();
        if (deferred == null) {
            return;
        }
        if (isTransformOnlyWorldTlasUpdate(
                deferred.worldTlasUpdate(),
                publishedScene.worldTlas(),
                publishedScene.worldSectionKeys(),
                publishedScene.materialSnapshot()
        )) {
            if (sceneBindState.hasDescriptorTransaction()) {
                asyncSceneBindDescriptorDeferrals++;
                return;
            }
            sceneBindState.takeDeferredWorld();
            submittedDeferredWorldSceneBinds++;
            bindTransformOnlyWorldScene(deferred.worldTlasUpdate());
            return;
        }
        if (!worldSceneDescriptorsCanBeUpdated || sceneBindState.hasDescriptorTransaction()) {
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
            sceneBindState.replaceDeferredWorld(deferred, deferred.withAdditionalDeferral());
            return;
        }

        sceneBindState.takeDeferredWorld();
        submittedDeferredWorldSceneBinds++;
        rememberStreamingSceneBindWindow(streamingWorldSceneUpdate);
        submitWorldSceneMaterialUpload(deferred.worldTlasUpdate(), deferred.bindReason(update), forceCurrentWorldTlas);
    }

    private void bindTransformOnlyWorldScene(RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas) {
        long nextDescriptorGeneration = Math.addExact(rayTracingPipeline.activeDescriptorGeneration(), 1L);
        RtScenePublication nextPublication = publishedScene.publishWorld(
                updatedWorldTlas,
                nextDescriptorGeneration,
                RtScenePublication.Reason.WORLD_TRANSFORM_REFIT,
                updatedWorldTlas.causality()
        );
        RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding =
                rayTracingPipeline.bindWorldSceneLazily(
                        updatedWorldTlas.topLevelAccelerationStructure(),
                        publishedScene.dynamicTlas(),
                        sceneMaterialTable,
                        updatedWorldTlas.terrainMaterialCount()
                );
        if (!descriptorBinding.advanced()) {
            throw new IllegalStateException("transform-only TLAS bind did not advance the descriptor generation");
        }
        if (descriptorBinding.activeGeneration() != nextPublication.descriptorGeneration()) {
            throw new IllegalStateException("transform-only descriptor generation diverged from its publication");
        }
        publishedScene = nextPublication;
        worldTlasCache.commitBoundWorldTlas(
                updatedWorldTlas,
                RtSceneReadiness.READY_REASON,
                descriptorBinding.previousGeneration()
        );
        rememberBoundCoverageContractionAuthorization(updatedWorldTlas);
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
        PendingWorldSceneBind pending = sceneBindState.pendingWorld();
        if (pending == null) {
            return;
        }
        if (capturedPublicationIsStale(pending.basePublication(), publishedScene)) {
            discardPendingWorldSceneBind(pending, "staleBasePublication");
            return;
        }
        if (!worldSceneDescriptorsCanBeUpdated) {
            asyncSceneBindDescriptorDeferrals++;
            diagnostics.materials().materialBindDeferred(
                    "worldScene",
                    "descriptorGenerationBusy",
                    pending.materialSnapshot().revision(),
                    pending.materialSnapshot().textureSnapshot().revision()
            );
            return;
        }

        RtSceneMaterialTable.ActivatedUpload activatedUpload =
                sceneMaterialTable.activateUploadIfReady(pending.materialUpload());
        if (activatedUpload == null) {
            asyncSceneBindPollsNotReady++;
            diagnostics.edges().edgeOnce(
                    "materialUploadNotReady:" + pending.worldTlasUpdate().revision(),
                    "materialUploadPollNotReady",
                    "worldTlasRevision=" + pending.worldTlasUpdate().revision()
                            + ", materialRevision=" + pending.materialSnapshot().revision()
                            + ", pollsNotReady=" + asyncSceneBindPollsNotReady
            );
            diagnostics.materials().materialUploadAwaiting(
                    "worldScene",
                    pending.materialSnapshot().revision(),
                    pending.materialSnapshot().textureSnapshot().revision()
            );
            return;
        }

        boolean descriptorBound = false;
        try {
            long nextDescriptorGeneration = Math.addExact(rayTracingPipeline.activeDescriptorGeneration(), 1L);
            worldTlasCache.validateCommitBoundWorldTlas(
                    pending.worldTlasUpdate(),
                    pending.bindReason(update),
                    rayTracingPipeline.activeDescriptorGeneration()
            );
            RtScenePublication nextPublication = publishedScene.publishWorld(
                    pending.worldTlasUpdate(),
                    pending.materialSnapshot(),
                    pending.dynamicMaterialRevision(),
                    nextDescriptorGeneration,
                    RtScenePublication.Reason.WORLD_TLAS,
                    pending.worldTlasUpdate().causality()
            );
            RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding = rayTracingPipeline.bindWorldScene(
                    pending.worldTlasUpdate().topLevelAccelerationStructure(),
                    publishedScene.dynamicTlas(),
                    sceneMaterialTable,
                    pending.worldTlasUpdate().terrainMaterialCount(),
                    activatedUpload.materialBuffersChanged()
            );
            if (!descriptorBinding.advanced()) {
                throw new IllegalStateException("world TLAS bind did not advance the descriptor generation");
            }
            if (descriptorBinding.activeGeneration() != nextPublication.descriptorGeneration()) {
                throw new IllegalStateException("world TLAS descriptor generation diverged from its publication");
            }
            descriptorBound = true;
            /* Descriptor activation is the irreversible resource/publication boundary. */
            publishedScene = nextPublication;
            activatedUpload.commit(descriptorBinding.previousGeneration());
            worldTlasCache.commitBoundWorldTlas(
                    pending.worldTlasUpdate(),
                    pending.bindReason(update),
                    descriptorBinding.previousGeneration()
            );
            rememberBoundCoverageContractionAuthorization(pending.worldTlasUpdate());
            settlePublishedInteractiveTerrainTargets();
            sceneBindState.clearPendingWorld(pending);
            asyncSceneBindCompletions++;
            diagnostics.edges().edge(
                    "worldSceneBound",
                    "worldTlasRevision=" + pending.worldTlasUpdate().revision()
                            + ", materialRevision=" + pending.materialSnapshot().revision()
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
            sceneBindState.clearPendingWorld(pending);
            diagnostics.materials().materialFailure(
                    "completePendingWorldSceneBind",
                    pending.materialSnapshot().revision(),
                    pending.materialSnapshot().textureSnapshot().revision(),
                    ex.getClass().getSimpleName()
            );
            if (!descriptorBound) {
                try {
                    activatedUpload.rollback();
                } catch (RuntimeException rollbackFailure) {
                    ex.addSuppressed(rollbackFailure);
                }
                worldTlasCache.rollbackUnboundWorldTlas(pending.worldTlasUpdate(), ex);
            }
            throw ex;
        }
    }

    private boolean completePendingMaterialOnlyBindIfReady(
            RendererFrameUpdate update,
            boolean worldSceneDescriptorsCanBeUpdated
    ) {
        Objects.requireNonNull(update, "update");
        PendingMaterialOnlyBind pending = sceneBindState.pendingMaterial();
        if (pending == null) {
            return false;
        }
        if (capturedPublicationIsStale(pending.basePublication(), publishedScene)) {
            discardPendingMaterialOnlyBind(pending, "staleBasePublication");
            return false;
        }
        if (!worldSceneDescriptorsCanBeUpdated) {
            asyncMaterialOnlyDescriptorDeferrals++;
            diagnostics.materials().materialBindDeferred(
                    "materialOnly",
                    "descriptorGenerationBusy",
                    pending.materialSnapshot().revision(),
                    pending.materialSnapshot().textureSnapshot().revision()
            );
            return false;
        }

        boolean materialBuffersChanged = pending.materialUpload().materialBuffersChanged();
        if (materialBuffersChanged && publishedScene.worldTlas() == null) {
            throw new IllegalStateException("cannot refresh material descriptors before a world TLAS is bound");
        }
        long nextDescriptorGeneration = materialBuffersChanged
                ? Math.addExact(rayTracingPipeline.activeDescriptorGeneration(), 1L)
                : rayTracingPipeline.activeDescriptorGeneration();
        RtScenePublication nextPublication = publishedScene.publishMaterial(
                pending.materialSnapshot(),
                pending.sectionMaterialRevision(),
                pending.dynamicMaterialRevision(),
                nextDescriptorGeneration,
                RtScenePublication.Reason.MATERIAL_ONLY,
                pending.causality()
        );
        RtSceneMaterialTable.ActivatedUpload activatedUpload =
                sceneMaterialTable.activateUploadIfReady(pending.materialUpload());
        if (activatedUpload == null) {
            asyncMaterialOnlyPollsNotReady++;
            diagnostics.materials().materialUploadAwaiting(
                    "materialOnly",
                    pending.materialSnapshot().revision(),
                    pending.materialSnapshot().textureSnapshot().revision()
            );
            return false;
        }

        boolean publicationVisible = false;
        try {
            long retiredDescriptorGeneration = 0L;
            if (materialBuffersChanged) {
                RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding =
                        rayTracingPipeline.bindWorldScene(
                                publishedScene.worldTlas(),
                                publishedScene.dynamicTlas(),
                                sceneMaterialTable,
                                publishedScene.terrainMaterialCount(),
                                true
                        );
                if (!descriptorBinding.advanced()) {
                    throw new IllegalStateException("material bind did not advance the descriptor generation");
                }
                retiredDescriptorGeneration = descriptorBinding.previousGeneration();
                if (descriptorBinding.activeGeneration() != nextPublication.descriptorGeneration()) {
                    throw new IllegalStateException("material descriptor generation diverged from its publication");
                }
            }
            /*
             * An in-place upload is already visible to the next dispatch; a COW upload becomes
             * visible at descriptor bind. Neither case may be rolled back after this publication.
             */
            publishedScene = nextPublication;
            publicationVisible = true;
            activatedUpload.commit(retiredDescriptorGeneration);
            sceneBindState.clearPendingMaterial(pending);
            if (pendingInteractiveWorldSceneBindUrgency
                    && materialOnlyBindSettlesInteractiveUrgency(
                    sceneReadiness(),
                    sceneBindState.hasPendingWorld(),
                    sceneBindState.hasDeferredWorld(),
                    sectionBlasCache.snapshotTlasBuildStats().materialRevision(),
                    publishedScene.materialSnapshot().revision()
            )) {
                pendingInteractiveWorldSceneBindUrgency = false;
            }
            asyncMaterialOnlyCompletions++;
            diagnostics.materials().materialOnlyDecision(
                    "bindCompleted",
                    publishedScene.materialSnapshot().revision(),
                    pending.materialSnapshot().revision(),
                    publishedScene.materialSnapshot().textureSnapshot().revision(),
                    pending.materialSnapshot().textureSnapshot().revision()
            );
            return true;
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            sceneBindState.clearPendingMaterial(pending);
            diagnostics.materials().materialFailure(
                    "completePendingMaterialOnlyBind",
                    pending.materialSnapshot().revision(),
                    pending.materialSnapshot().textureSnapshot().revision(),
                    ex.getClass().getSimpleName()
            );
            if (!publicationVisible) {
                try {
                    activatedUpload.rollback();
                } catch (RuntimeException rollbackFailure) {
                    ex.addSuppressed(rollbackFailure);
                }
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
            RtSceneMaterialTable.Snapshot materialSnapshot,
            long dynamicMaterialRevision,
            boolean materialBuffersChanged,
            String bindReason
    ) {
        boolean descriptorBound = false;
        try {
            long previousDescriptorGeneration = rayTracingPipeline.activeDescriptorGeneration();
            long nextDescriptorGeneration = Math.addExact(previousDescriptorGeneration, 1L);
            worldTlasCache.validateCommitBoundWorldTlas(
                    updatedWorldTlas,
                    bindReason,
                    previousDescriptorGeneration
            );
            RtScenePublication nextPublication = publishedScene.publishWorld(
                    updatedWorldTlas,
                    materialSnapshot,
                    dynamicMaterialRevision,
                    nextDescriptorGeneration,
                    RtScenePublication.Reason.WORLD_TLAS,
                    updatedWorldTlas.causality()
            );
            RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding = rayTracingPipeline.bindWorldScene(
                    updatedWorldTlas.topLevelAccelerationStructure(),
                    publishedScene.dynamicTlas(),
                    sceneMaterialTable,
                    updatedWorldTlas.terrainMaterialCount(),
                    materialBuffersChanged
            );
            if (!descriptorBinding.advanced()) {
                throw new IllegalStateException("world TLAS bind did not advance the descriptor generation");
            }
            if (descriptorBinding.activeGeneration() != nextPublication.descriptorGeneration()) {
                throw new IllegalStateException("world TLAS descriptor generation diverged from its publication");
            }
            descriptorBound = true;
            publishedScene = nextPublication;
            worldTlasCache.commitBoundWorldTlas(
                    updatedWorldTlas,
                    bindReason,
                    descriptorBinding.previousGeneration()
            );
            rememberBoundCoverageContractionAuthorization(updatedWorldTlas);
            settlePublishedInteractiveTerrainTargets();
            recordBoundWorldTlas(updatedWorldTlas);
            maybeLogWorldTlasBound(updatedWorldTlas.revision(), updatedWorldTlas.instanceCount(), bindReason);
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            if (!descriptorBound) {
                worldTlasCache.rollbackUnboundWorldTlas(updatedWorldTlas, ex);
            }
            throw ex;
        }
    }

    private void recordBoundWorldTlas(RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas) {
        diagnostics.causality().firstFrontWorld(
                "worldTlasBound",
                updatedWorldTlas.revision(),
                "sections=" + publishedScene.worldSectionKeys().size()
                        + ", viewRevision=" + publishedScene.worldViewRevision()
        );
        diagnostics.causality().world(
                updatedWorldTlas.revision(),
                publishedScene.worldSectionKeys().size(),
                publishedScene.worldViewRevision(),
                0
        );
        for (SectionKey key : publishedScene.worldSectionKeys()) {
            long contentRevision = publishedScene.worldSectionContentRevisions().getOrDefault(key, -1L);
            diagnostics.causality().section(
                    top.ceroxe.mcvulkanrt.renderer.RtCausalitySink.Stage.SECTION_TLAS_BOUND,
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

    private void rememberBoundCoverageContractionAuthorization(
            RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas
    ) {
        boundWorldCoverageContractionAuthorizationGeneration = Math.max(
                boundWorldCoverageContractionAuthorizationGeneration,
                updatedWorldTlas.coverageContractionAuthorizationGeneration()
        );
        boundCommittedFrontSectionRevision = Math.max(
                boundCommittedFrontSectionRevision,
                updatedWorldTlas.sectionRevision()
        );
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
        Objects.requireNonNull(replacement, "replacement");
        PendingWorldSceneBind previous = sceneBindState.takePendingWorld();
        if (previous != null) {
            asyncSceneBindReplacements++;
            RuntimeException failure = null;
            try {
                previous.close();
            } catch (RuntimeException closeFailure) {
                failure = closeFailure;
            }
            try {
                worldTlasCache.discardUnboundWorldTlas(previous.worldTlasUpdate(), reason);
            } catch (RuntimeException discardFailure) {
                if (failure == null) {
                    failure = discardFailure;
                } else {
                    failure.addSuppressed(discardFailure);
                }
            }
            if (failure != null) {
                throw failure;
            }
        }
        /* Ownership transfers only after the superseded transaction is fully retired. */
        sceneBindState.replacePendingWorld(replacement);
    }

    private void discardPendingWorldSceneBind(PendingWorldSceneBind pending, String reason) {
        Objects.requireNonNull(pending, "pending");
        Objects.requireNonNull(reason, "reason");
        sceneBindState.clearPendingWorld(pending);
        RuntimeException failure = null;
        try {
            pending.close();
        } catch (RuntimeException closeFailure) {
            failure = closeFailure;
        }
        try {
            worldTlasCache.discardUnboundWorldTlas(pending.worldTlasUpdate(), reason);
        } catch (RuntimeException discardFailure) {
            if (failure == null) {
                failure = discardFailure;
            } else {
                failure.addSuppressed(discardFailure);
            }
        }
        diagnostics.edges().edge(
                "worldSceneBindDiscarded",
                "worldTlasRevision=" + pending.worldTlasUpdate().revision()
                        + ", basePublication=" + pending.basePublication().generation()
                        + ", currentPublication=" + publishedScene.generation()
                        + ", reason=" + reason
        );
        if (failure != null) {
            throw failure;
        }
    }

    private long protectedSectionRevision() {
        long protectedRevision = worldTlasCache.protectedSectionRevision();
        PendingWorldSceneBind pending = sceneBindState.pendingWorld();
        if (pending != null) {
            protectedRevision = Math.min(
                    protectedRevision,
                    pending.worldTlasUpdate().previousSectionResourceRevision()
            );
        }
        DeferredWorldSceneBind deferred = sceneBindState.deferredWorld();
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
        PendingWorldSceneBind pending = sceneBindState.pendingWorld();
        if (pending != null) {
            protectedRevision = Math.min(protectedRevision, pending.worldTlasUpdate().previousDynamicRevision());
        }
        DeferredWorldSceneBind deferred = sceneBindState.deferredWorld();
        if (deferred != null) {
            protectedRevision = Math.min(protectedRevision, deferred.worldTlasUpdate().previousDynamicRevision());
        }
        return protectedRevision;
    }

    private long protectedSectionSceneRevision() {
        long protectedRevision = worldTlasCache.protectedSectionSceneRevision();
        PendingWorldSceneBind pending = sceneBindState.pendingWorld();
        if (pending != null) {
            protectedRevision = Math.min(
                    protectedRevision,
                    pending.worldTlasUpdate().previousSectionRevision()
            );
        }
        DeferredWorldSceneBind deferred = sceneBindState.deferredWorld();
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
        PendingWorldSceneBind pending = sceneBindState.takePendingWorld();
        if (pending == null) {
            return;
        }
        pending.close();
    }

    private void closePendingMaterialOnlyBind() {
        PendingMaterialOnlyBind pending = sceneBindState.takePendingMaterial();
        if (pending == null) {
            return;
        }
        pending.close();
    }

    private void discardPendingMaterialOnlyBind(PendingMaterialOnlyBind pending, String reason) {
        Objects.requireNonNull(pending, "pending");
        Objects.requireNonNull(reason, "reason");
        sceneBindState.clearPendingMaterial(pending);
        pending.close();
        diagnostics.edges().edge(
                "materialOnlyBindDiscarded",
                "materialRevision=" + pending.materialSnapshot().revision()
                        + ", basePublication=" + pending.basePublication().generation()
                        + ", currentPublication=" + publishedScene.generation()
                        + ", reason=" + reason
        );
    }

    private void closePendingDynamicTlasBind() {
        PendingDynamicTlasBind pending = sceneBindState.pendingDynamic();
        if (pending != null) {
            discardPendingDynamicTlasBind(pending, "contextClosed");
        }
    }

    private void discardDeferredWorldSceneBind(String reason) {
        DeferredWorldSceneBind deferred = sceneBindState.takeDeferredWorld();
        if (deferred == null) {
            return;
        }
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
    public boolean requestGBufferCapture() {
        return rayTracingPipeline.requestGBufferCapture();
    }

    @Override
    public RtGBufferSnapshot latestGBufferSnapshot() {
        return rayTracingPipeline.latestGBufferSnapshot();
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
        RtRayTracingPipeline.DirectCopySource source =
                rayTracingPipeline.completedOutputForMinecraftPresentation(frameStateSequence);
        return copyToMinecraftVulkanTarget(mainTarget, source, false);
    }

    @Override
    public boolean presentLastPresentedToMinecraftVulkanTarget(RenderTarget mainTarget) {
        return copyToMinecraftVulkanTarget(
                mainTarget,
                rayTracingPipeline.presentedOutputForMinecraftPresentation(),
                true
        );
    }

    private boolean copyToMinecraftVulkanTarget(
            RenderTarget mainTarget,
            RtRayTracingPipeline.DirectCopySource source,
            boolean visualHold
    ) {
        if (!(Objects.requireNonNull(mainTarget, "mainTarget").getColorTexture() instanceof VulkanGpuTexture target)
                || source == null) {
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
            if (!rayTracingPipeline.acknowledgeSharedFramePresented(
                    source.frameStateSequence(),
                    source.image().image()
            )) {
                throw new IllegalStateException("direct-copy source slot acknowledgement rejected");
            }
            long copyOrdinal = ++minecraftSameDevicePresentationCopies;
            if (visualHold) {
                minecraftSameDevicePresentationHoldCopies++;
            }
            recordMinecraftSameDevicePresentation(copyOrdinal);
            if (copyOrdinal <= 4L) {
                MCVulkanRT.LOGGER.info(
                        "rt same-device presentation copy: ordinal={}, sequence={}, source={}x{} "
                                + "srcOffsets=(0,0)->({},{}) target={}x{} dstOffsets=(0,{})->({},0); "
                                + "mainTargetToSwapchainOwnsFinalYFlip=true",
                        copyOrdinal,
                        source.frameStateSequence(),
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
            if (visualHold && (copyOrdinal <= 4L || copyOrdinal % 128L == 0L)) {
                MCVulkanRT.LOGGER.info(
                        "rt same-device presentation hold: ordinal={}, sequence={}, target={}x{}",
                        copyOrdinal,
                        source.frameStateSequence(),
                        target.getWidth(0),
                        target.getHeight(0)
                );
            }
            return true;
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            minecraftSameDevicePresentationFailures++;
            MCVulkanRT.LOGGER.error(
                    "rt same-device Vulkan presentation failed: sequence={}, source=0x{}, target=0x{}",
                    source.frameStateSequence(),
                    Long.toHexString(source.image().image()),
                    Long.toHexString(target.vkImage()),
                    ex
            );
            return false;
        }
    }

    private void recordMinecraftSameDevicePresentation(long copyOrdinal) {
        if (!diagnostics.builds().enabled()) {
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
        diagnostics.builds().aggregate(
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
                        + ", heldCopies=" + minecraftSameDevicePresentationHoldCopies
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
        RtDynamicResidencyState residency = dynamicBlasCache.snapshotResidencyState();
        return new RtCore.DynamicGenerationState(
                dynamicBlasCache.latestObservedSceneRevision(),
                dynamicBlasCache.revision(),
                dynamicBlasCache.topologyRevision(),
                dynamicBlasCache.geometryRevision(),
                dynamicBlasCache.latestCausality(),
                residency.pendingAssetBuilds(),
                residency.queuedAssetBuilds(),
                residency.inactiveAssetSlots(),
                residency.replacementAssetSlots(),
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
    public RtCore.SectionGenerationState sectionGenerationState(SectionKey key) {
        Objects.requireNonNull(key, "key");
        RtSectionDebugState cache = sectionBlasCache.snapshotSectionDebugState(key);
        long publishedRevision = publishedScene.worldSectionContentRevisions().getOrDefault(key, -1L);
        boolean published = publishedRevision >= 0L && publishedScene.worldSectionKeys().contains(key);
        RtCore.FrameGenerationProgress progress = published
                ? rayTracingPipeline.sectionFrameProgress(key, publishedRevision)
                : RtCore.FrameGenerationProgress.unavailable();
        return new RtCore.SectionGenerationState(
                key,
                cache.desiredContentRevision(),
                cache.activeContentRevision(),
                publishedRevision,
                cache.geometryGeneration(),
                cache.materialGeneration(),
                cache.buildSequence(),
                cache.queued(),
                cache.recording(),
                cache.gpuInFlight(),
                cache.active(),
                published,
                published,
                published ? publishedScene.worldTlasRevision() : -1L,
                published ? publishedScene.generation() : -1L,
                progress,
                cache.causality(),
                published ? publishedScene.worldSectionCausality(key) : RendererFrameCausality.untraced(0L)
        );
    }

    @Override
    public RtCore.DynamicEntityGenerationState dynamicEntityGenerationState(long entityId) {
        RtDynamicEntityDebugState cache = dynamicBlasCache.snapshotEntityDebugState(entityId);
        int publishedPrimitiveCount = 0;
        long publishedNewestAssetRevision = -1L;
        for (DynamicRenderScene.DynamicModelInstance instance : publishedScene.dynamicScene().modelInstances()) {
            if (DynamicModelIdentity.entityIdFromPrimitiveId(instance.id()) == entityId) {
                publishedPrimitiveCount++;
                publishedNewestAssetRevision = Math.max(
                        publishedNewestAssetRevision,
                        instance.asset().revision()
                );
            }
        }
        boolean published = publishedPrimitiveCount > 0;
        if (!cache.observed() && !published) {
            return RtCore.DynamicEntityGenerationState.unavailable(entityId);
        }
        long publishedSceneRevision = published ? publishedScene.dynamicScene().revision() : -1L;
        RtCore.FrameGenerationProgress progress = published
                ? rayTracingPipeline.dynamicFrameProgress(publishedSceneRevision)
                : RtCore.FrameGenerationProgress.unavailable();
        return new RtCore.DynamicEntityGenerationState(
                entityId,
                cache.sceneRevision(),
                cache.primitiveCount(),
                cache.assetCount(),
                cache.queuedAssetCount(),
                cache.pendingAssetCount(),
                cache.residentAssetCount(),
                cache.newestAssetRevision(),
                cache.observed() ? dynamicBlasCache.revision() : -1L,
                worldTlasCache.boundDynamicRevision(),
                published,
                publishedPrimitiveCount,
                publishedNewestAssetRevision,
                published ? publishedScene.generation() : -1L,
                published ? publishedScene.dynamicTlasRevision() : -1L,
                publishedSceneRevision,
                progress,
                cache.causality(),
                published ? publishedScene.causality() : RendererFrameCausality.untraced(0L)
        );
    }

    @Override
    public RtCore.ScenePublicationState scenePublicationState() {
        return publishedScene.snapshot();
    }

    @Override
    public NativeTerrainOwnership nativeTerrainOwnership() {
        return sectionBlasCache.terrainOwnership(
                publishedScene.worldSectionKeys(),
                publishedScene.worldTlasRevision()
        );
    }

    @Override
    public long nativeTerrainOwnershipGeneration() {
        return sectionBlasCache.terrainOwnershipGeneration(publishedScene.worldTlasRevision());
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
        PendingWorldSceneBind pending = sceneBindState.pendingWorld();
        if (pending != null) {
            return unboundWorldSceneReadiness(readiness, pending.worldTlasUpdate());
        }
        DeferredWorldSceneBind deferred = sceneBindState.deferredWorld();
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
        return RtExternalInteropProbeOrchestrator.probeMemory(
                physicalDevice,
                device,
                externalInteropSupport.gpuInteropCandidate(),
                externalInteropSupport.reason(),
                externalMemoryProbe.successful(),
                externalMemoryProbe.reason(),
                externalInteropSupport.dedicatedOnly()
        );
    }

    @Override
    public RtCore.OpenGlExternalSemaphoreInteropProbe probeOpenGlExternalSemaphoreInterop() {
        return RtExternalInteropProbeOrchestrator.probeSemaphore(
                device,
                externalInteropSupport.gpuInteropCandidate(),
                externalInteropSupport.reason(),
                externalSemaphoreProbe.successful(),
                externalSemaphoreProbe.reason()
        );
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
                + ", sameDevicePresentationHoldCopies=" + minecraftSameDevicePresentationHoldCopies
                + ", sameDevicePresentationFailures=" + minecraftSameDevicePresentationFailures
                + ", gpuSharedReady=" + sharedPresentationReady()
                + ", pendingWorldSceneBind=" + sceneBindState.hasPendingWorld()
                + ", pendingWorldSceneBindRevision=" + (!sceneBindState.hasPendingWorld()
                ? -1L
                : sceneBindState.pendingWorld().worldTlasUpdate().revision())
                + ", pendingMaterialOnlyBind=" + sceneBindState.hasPendingMaterial()
                + ", pendingDynamicTlasBind=" + sceneBindState.hasPendingDynamic()
                + ", boundDynamicTlas=" + (publishedScene.dynamicTlas() != null)
                + ", latestViewRevision=" + latestViewRevision
                + ", publishedWorldViewRevision=" + publishedScene.worldViewRevision()
                + ", boundMaterialRevision=" + publishedScene.materialSnapshot().revision()
                + ", boundMaterialTextureRevision=" + publishedScene.materialSnapshot().textureSnapshot().revision()
                + ", deferredWorldSceneBind=" + sceneBindState.hasDeferredWorld()
                + ", deferredWorldSceneBindRevision=" + (!sceneBindState.hasDeferredWorld()
                ? -1L
                : sceneBindState.deferredWorld().worldTlasUpdate().revision())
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
                + ", interactivePresentTargets=" + interactivePresentTargets.size()
                + ", interactiveAbsentTargets=" + interactiveAbsentTargets.size()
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
                + ", maxConvergenceVisualStalenessMillis="
                + maxConvergenceVisualStalenessNanos / 1_000_000L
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
                Set<String> extensions = RtVulkanDeviceCapabilities.enumerateDeviceExtensions(deviceStack, device);
                RtVulkanDeviceCapabilities.FeatureFlags features =
                        RtVulkanDeviceCapabilities.queryRtFeatures(deviceStack, device, properties.apiVersion());
                if (!RtVulkanDeviceCapabilities.hardwareRtReady(properties.apiVersion(), extensions, features)) {
                    continue;
                }

                SelectedPhysicalDevice candidate = new SelectedPhysicalDevice(
                        device,
                        RtVulkanDeviceCapabilities.copyProperties(properties),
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
            RtVulkanDeviceCapabilities.StablePhysicalDeviceProperties properties,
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

}
