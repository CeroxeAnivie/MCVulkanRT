package top.ceroxe.mcvulkanrt.renderer.rt;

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
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCommitPlan;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.RtFirstFrontCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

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
 * <p>This context creates the independent Vulkan instance, logical device,
 * queues, VMA allocator and first RT resources after the capability gate has
 * proved the hardware path. It owns the RT pipeline, descriptors, storage
 * images and SBT, while presentation into Minecraft is still mediated by the
 * renderer bridge and explicit interop probes.</p>
 */
final class VulkanRtDeviceContext implements GuardedRtCore.NativeBackend {
    private static final String APPLICATION_NAME = "MCVulkanRT";
    private static final String ENGINE_NAME = "MCVulkanRT-RTCore";
    private static final long BOOTSTRAP_BUFFER_BYTES = 4096L;
    private static final long INITIAL_WORLD_TLAS_BIND_LOGS = 4L;
    private static final long WORLD_TLAS_BIND_LOG_INTERVAL = 128L;
    private static final long INITIAL_WORLD_TLAS_DISPATCH_LOGS = 4L;
    private static final long WORLD_TLAS_DISPATCH_LOG_INTERVAL = 128L;
    private static final long DEFAULT_MAX_PENDING_FRAME_AGE_BEFORE_BUILD_MILLIS = 32L;
    private static final long DEFAULT_MIN_STREAMING_SCENE_BIND_INTERVAL_MILLIS = 16L;
    private static final long DEFAULT_MAX_STREAMING_SCENE_BIND_DEFERRALS = 4L;
    private static final long DEFAULT_IMMEDIATE_STREAMING_BIND_MAX_FACES = 100_000L;
    private static final long DEFAULT_INTERACTIVE_MUTATION_RADIUS_SECTIONS = 2L;
    private static final long DEFAULT_MAX_INTERACTIVE_MUTATION_SECTIONS = 12L;
    private static final long DEFAULT_FOREGROUND_FRAME_BUDGET_MICROS = 500L;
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
    private PendingWorldSceneBind pendingWorldSceneBind;
    private PendingMaterialOnlyBind pendingMaterialOnlyBind;
    private DeferredWorldSceneBind deferredWorldSceneBind;
    private RtAccelerationStructure boundWorldSceneTlas;
    private Set<SectionKey> boundWorldSectionKeys = Set.of();
    private java.util.Map<SectionKey, Long> boundWorldSectionContentRevisions = java.util.Map.of();
    private RendererViewState boundWorldViewState = RendererViewState.allResident();
    private long latestViewRevision = -1L;
    private long boundWorldViewRevision = -1L;
    private RtSceneMaterialTable.Snapshot boundWorldMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
    private DynamicRenderScene boundDynamicScene = DynamicRenderScene.empty();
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
    private long lastObservedDynamicTopologyRevision;
    private long lastObservedDynamicGeometryRevision;
    private String lastDynamicWorldTlasDispatchBlockReason = "none";
    private final AcceptFrameTiming acceptFrameTiming = new AcceptFrameTiming();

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
        this.worldTlasCache = Objects.requireNonNull(worldTlasCache, "worldTlasCache");
        this.rayTracingPipelineProperties = Objects.requireNonNull(rayTracingPipelineProperties, "rayTracingPipelineProperties");
        this.rayTracingPipeline = Objects.requireNonNull(rayTracingPipeline, "rayTracingPipeline");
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

    static VulkanRtDeviceContext open(VulkanRtCapabilityProbe.Result capability, RtResourceScope parentScope) {
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(parentScope, "parentScope");
        VulkanRtCapabilityProbe.DeviceReport preferred = capability.preferredDevice();
        if (preferred == null) {
            throw new IllegalStateException("capability result does not contain a hardware RT ready device");
        }

        RtResourceScope contextScope = new RtResourceScope();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkInstance instance = createInstance(stack);
            contextScope.retain("vulkan instance", () -> VK10.vkDestroyInstance(instance, null));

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
                    scratchAlignment
            );
            contextScope.retain("rt dynamic blas cache", dynamicBlasCache);
            RtWorldTlasCache worldTlasCache = new RtWorldTlasCache(
                    device,
                    allocator,
                    buildCommandContext,
                    scratchAlignment
            );
            contextScope.retain("rt world tlas cache", worldTlasCache);
            RtRayTracingPipeline rayTracingPipeline = RtRayTracingPipeline.create(
                    device,
                    physicalDevice.device(),
                    allocator,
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
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        if (update.hasDynamicSceneUpdate()) {
            rayTracingPipeline.acceptDynamicSceneUpdate(update.dynamicScene());
            dynamicBlasCache.acceptDynamicScene(update.dynamicScene());
        }
        if (commitPlan.hasTerrainWork()) {
            sectionBlasCache.enqueue(
                    commitPlan.sectionMeshes(),
                    commitPlan.sectionContentRevisions(),
                    commitPlan.sectionSourceFlags(),
                    commitPlan.removedSections(),
                    commitPlan.fullResyncRequested()
            );
        }
        if (shouldPreserveCurrentWorldTlasForAcceptedTerrainUpdateWithConfiguredLimits(update)) {
            pendingInteractiveWorldSceneBindUrgency = true;
            pendingWorldTlasUrgencySource = "acceptedInteractiveTerrain";
        }
        acceptFrameTiming.ingest.record(System.nanoTime() - stageStartNanos);
        stageStartNanos = System.nanoTime();
        boolean worldSceneDescriptorsCanBeUpdated = rayTracingPipeline.canUpdateWorldSceneDescriptors();
        releaseRetiredFrameBoundResourcesIfFrameIdle();
        completePendingWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
        boolean completedMaterialOnlyThisFrame =
                completePendingMaterialOnlyBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
        submitDeferredWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
        if (textureCatalogRevisionOutranBoundMaterialSnapshot(boundWorldMaterialSnapshot, RtTextureCatalog.revision())) {
            submitMaterialOnlyUploadIfNeeded(update, rayTracingPipeline.canUpdateMaterialBuffersInPlace());
            completedMaterialOnlyThisFrame |= completePendingMaterialOnlyBindIfReady(
                    update,
                    rayTracingPipeline.canUpdateWorldSceneDescriptors()
            );
        }
        releaseRetiredFrameBoundResourcesIfFrameIdle();
        if (shouldSkipStableFrameWhileGpuFramePending(update)) {
            recordNativeDispatchDecision(update, "accept", "stableFrameGpuBackpressure");
            finishAcceptStage(acceptFrameTiming.preBuild, stageStartNanos, acceptStartNanos);
            return;
        }
        if (tryDispatchStableFrameFastPath(update)) {
            finishAcceptStage(acceptFrameTiming.preBuild, stageStartNanos, acceptStartNanos);
            return;
        }
        boolean allowPreBuildDispatch = shouldDispatchBeforeBuildBudget(update, sceneReadiness());
        boolean dispatchedBeforeBuildBudget = allowPreBuildDispatch && dispatchCurrentFrameIfReady(update);
        if (dispatchedBeforeBuildBudget) {
            foregroundFrameFirstDispatches++;
        } else if (!allowPreBuildDispatch) {
            foregroundFrameCoverageDeferrals++;
        }

        if (allowPreBuildDispatch && !worldSceneDescriptorsCanBeUpdated && !dispatchedBeforeBuildBudget) {
            worldSceneDescriptorsCanBeUpdated = rayTracingPipeline.canUpdateWorldSceneDescriptors();
            completePendingWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
            completedMaterialOnlyThisFrame |=
                    completePendingMaterialOnlyBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
            submitDeferredWorldSceneBindIfReady(update, worldSceneDescriptorsCanBeUpdated);
            if (dispatchCurrentFrameIfReady(update)) {
                dispatchedBeforeBuildBudget = true;
            }
        }
        acceptFrameTiming.preBuild.record(System.nanoTime() - stageStartNanos);
        stageStartNanos = System.nanoTime();

        if (shouldDeferBackgroundConvergence(update, acceptStartNanos, dispatchedBeforeBuildBudget)) {
            framePendingBuildBudgetDeferrals++;
            releaseRetiredBlasesThroughProtectedRevisions();
            recordNativeDispatchDecision(update, "accept", "backgroundConvergenceDeferred");
            finishAcceptStage(acceptFrameTiming.buildBudget, stageStartNanos, acceptStartNanos);
            return;
        }

        long remainingForegroundBudgetNanos = remainingForegroundBudgetNanos(acceptStartNanos);
        sectionBlasCache.recordFirstFrontProgress(
                boundWorldSectionKeys,
                rayTracingPipeline.runtimeActivity()
        );
        boolean firstWorldFrontPending =
                !sectionBlasCache.boundFrontCoversAuthoritativeForeground(boundWorldSectionKeys);
        sectionBlasCache.processFrameBudget(
                remainingForegroundBudgetNanos,
                firstWorldFrontPending
        );
        if (foregroundBudgetExhausted(acceptStartNanos) && !shouldContinueForWorldTlasConvergence()) {
            framePendingBuildBudgetDeferrals++;
            releaseRetiredBlasesThroughProtectedRevisions();
            recordNativeDispatchDecision(update, "accept", "foregroundBudgetExhaustedBeforeDynamicBuild");
            finishAcceptStage(acceptFrameTiming.buildBudget, stageStartNanos, acceptStartNanos);
            return;
        }
        dynamicBlasCache.processFrameBudget();
        if (foregroundBudgetExhausted(acceptStartNanos)
                && !update.commitPlan().dynamicTlasGeometryContent()
                && !shouldContinueForWorldTlasConvergence()) {
            framePendingBuildBudgetDeferrals++;
            releaseRetiredBlasesThroughProtectedRevisions();
            recordNativeDispatchDecision(update, "accept", "foregroundBudgetExhaustedAfterDynamicBuild");
            finishAcceptStage(acceptFrameTiming.buildBudget, stageStartNanos, acceptStartNanos);
            return;
        }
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
        RtSceneReadiness readiness = sceneReadiness();
        return shouldContinueForWorldTlasConvergence(
                readiness,
                pendingWorldSceneBind != null,
                deferredWorldSceneBind != null,
                sectionMaterialRevisionOutranBoundSnapshot(
                        sectionBlasCache.snapshotTlasBuildStats().materialRevision(),
                        boundWorldMaterialSnapshot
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
        if (!isStableFrameFastPathEligible(update, sceneReadiness())) {
            return false;
        }
        if (!dispatchCurrentFrameIfReady(update)) {
            return false;
        }
        stableFrameFastPathDispatches++;
        return true;
    }

    private boolean shouldSkipStableFrameWhileGpuFramePending(RendererFrameUpdate update) {
        /*
         * Mirror UE's bounded RHI-frame overlap: pending work is normal until
         * the configured submission window or resident output ring is full.
         * Only a genuinely saturated queue may bypass the full scene scheduler.
         */
        if (!isStableFrameFastPathEligible(update, sceneReadiness())) {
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
                boundWorldMaterialSnapshot
        ) || textureCatalogRevisionOutranBoundMaterialSnapshot(
                boundWorldMaterialSnapshot,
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
        sceneMaterialTable.releaseRetiredMaterialBuffersThrough(completedDescriptorGeneration);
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
        if (pendingInteractiveWorldSceneBindUrgency
                || sectionMaterialRevisionOutranBoundSnapshot(
                sectionBlasCache.snapshotTlasBuildStats().materialRevision(),
                boundWorldMaterialSnapshot
        )) {
            return false;
        }
        RtCore.RuntimeActivity activity = rayTracingPipeline.runtimeActivity();
        RtSceneReadiness readiness = sceneReadiness();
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
        RtSceneReadiness readiness = sceneReadiness();
        /*
         * A staged descriptor generation is a write-side concern. The active
         * generation remains immutable and valid until every frame that uses it
         * retires, so a streaming material/TLAS upload must not stall dispatch
         * through that already-bound scene. This mirrors UE's RDG/RHI lifetime:
         * stage the next resource generation independently while the current
         * generation continues producing frames from its bounded output ring.
         */
        if (!rayTracingPipeline.hasFrameSubmissionCapacity()) {
            recordNativeDispatchDecision(update, "context", "frameSubmissionCapacity");
            return false;
        }
        if (!currentDescriptorGenerationCanDispatch()) {
            recordNativeDispatchDecision(update, "context", "descriptorGenerationNotCurrent");
            return false;
        }
        String readinessBlockReason = readiness.frameProductionBlockReason(update.backlogSnapshot());
        if (!RtSceneReadiness.READY_REASON.equals(readinessBlockReason)) {
            dynamicWorldTlasDispatchBlocks++;
            lastDynamicWorldTlasDispatchBlockReason = readinessBlockReason;
            recordNativeDispatchDecision(update, "context", "frameProduction:" + readinessBlockReason);
            return false;
        }
        String dynamicBlockReason = dynamicWorldTlasDispatchBlockReason();
        if (!RtSceneReadiness.READY_REASON.equals(dynamicBlockReason)) {
            dynamicWorldTlasDispatchBlocks++;
            lastDynamicWorldTlasDispatchBlockReason = dynamicBlockReason;
            recordNativeDispatchDecision(update, "context", "dynamicWorldTlas:" + dynamicBlockReason);
            return false;
        }
        if (interactiveWorldSceneBindMustBlockDispatch(
                boundWorldSceneTlas != null,
                interactiveWorldSceneBindPending()
        )) {
            recordNativeDispatchDecision(update, "context", "interactiveWorldSceneBindPendingWithoutCommittedFront");
            return false;
        }
        long previousDispatches = rayTracingPipeline.runtimeActivity().frameDispatches();
        rayTracingPipeline.dispatchFrameIfDue(
                frameCommandContext,
                update.frameState(),
                update.dynamicScene(),
                boundDynamicScene.revision(),
                boundWorldSectionKeys,
                boundWorldSectionContentRevisions,
                boundWorldViewState,
                true
        );
        maybeLogWorldTlasDispatch(previousDispatches, true, readiness);
        long dispatchesAfterAttempt = rayTracingPipeline.runtimeActivity().frameDispatches();
        RtFirstFrontCausalityRecorder.recordFrame(
                "nativeDispatchAttempt",
                update.frameState().sequence(),
                "boundWorldScene=" + (boundWorldSceneTlas != null)
                        + ", sections=" + boundWorldSectionKeys.size()
                        + ", submitted=" + (dispatchesAfterAttempt > previousDispatches)
        );
        return dispatchesAfterAttempt > previousDispatches;
    }

    private boolean currentDescriptorGenerationCanDispatch() {
        return descriptorGenerationCanDispatch(
                boundWorldSceneTlas != null,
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
                boundWorldSceneTlas != null,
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
            boolean nextGenerationPending,
            boolean targetGenerationHasTlasGeometry,
            boolean boundStructureCurrent
    ) {
        return RtSceneReadiness.READY_REASON.equals(dynamicWorldTlasDispatchBlockReason(
                hasBoundWorldScene,
                nextGenerationPending,
                targetGenerationHasTlasGeometry,
                false,
                boundStructureCurrent
        ));
    }

    static String dynamicWorldTlasDispatchBlockReason(
            boolean hasBoundWorldScene,
            boolean nextGenerationPending,
            boolean targetGenerationHasTlasGeometry,
            boolean boundRevisionCurrent,
            boolean boundStructureCurrent
    ) {
        if (hasBoundWorldScene && (targetGenerationHasTlasGeometry || boundStructureCurrent)) {
            return RtSceneReadiness.READY_REASON;
        }
        if (nextGenerationPending) {
            return "dynamicBlasBuildPending";
        }
        if (boundRevisionCurrent) {
            return RtSceneReadiness.READY_REASON;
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
                boundWorldSectionKeys,
                updatedWorldTlas.sectionKeys()
        );
        if (shouldProtectBoundWorldSceneCoverage(
                boundWorldSceneTlas != null,
                latestViewRevision,
                boundWorldViewRevision,
                boundWorldSectionKeys,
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
                boundWorldSceneTlas,
                boundWorldSectionKeys,
                boundWorldMaterialSnapshot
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
            long boundWorldViewRevision,
            Set<SectionKey> boundSectionKeys,
            Set<SectionKey> candidateSectionKeys,
            List<SectionKey> candidateViewSectionKeys,
            boolean hasExplicitWorldRemoval
    ) {
        Objects.requireNonNull(boundSectionKeys, "boundSectionKeys");
        Objects.requireNonNull(candidateSectionKeys, "candidateSectionKeys");
        Objects.requireNonNull(candidateViewSectionKeys, "candidateViewSectionKeys");
        if (!hasBoundWorldScene
                || boundSectionKeys.isEmpty()
                || hasExplicitWorldRemoval
                || latestViewRevision < 0L
                || boundWorldViewRevision < 0L
                || candidateSectionKeys.containsAll(boundSectionKeys)) {
            return false;
        }
        return candidateViewSectionKeys.isEmpty()
                || !candidateSectionKeys.containsAll(candidateViewSectionKeys);
    }

    static boolean hasResolvedWorldCoverageContraction(
            boolean submittedWithPendingBacklog,
            Set<SectionKey> boundSectionKeys,
            Set<SectionKey> candidateSectionKeys
    ) {
        Objects.requireNonNull(boundSectionKeys, "boundSectionKeys");
        Objects.requireNonNull(candidateSectionKeys, "candidateSectionKeys");
        return !submittedWithPendingBacklog
                && !boundSectionKeys.isEmpty()
                && !candidateSectionKeys.containsAll(boundSectionKeys);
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
                        boundWorldMaterialSnapshot.revision(),
                        updatedWorldTlas.materialSnapshot().revision(),
                        boundWorldMaterialSnapshot.textureSnapshot().revision(),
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
                    boundWorldMaterialSnapshot.revision(),
                    boundWorldMaterialSnapshot.textureSnapshot().revision()
            );
            return;
        }
        if (pendingWorldSceneBind != null || deferredWorldSceneBind != null) {
            asyncMaterialOnlySkippedPendingWorldBind++;
            RtMaterialDiagnostics.materialBindDeferred(
                    "materialOnly",
                    "worldSceneBindPending",
                    boundWorldMaterialSnapshot.revision(),
                    boundWorldMaterialSnapshot.textureSnapshot().revision()
            );
            return;
        }
        if (boundWorldSceneTlas == null || boundWorldMaterialSnapshot.sectionCount() <= 0) {
            asyncMaterialOnlySkippedNoBoundWorld++;
            RtMaterialDiagnostics.materialOnlyDecision(
                    "skippedNoBoundWorld",
                    boundWorldMaterialSnapshot.revision(),
                    boundWorldMaterialSnapshot.revision(),
                    boundWorldMaterialSnapshot.textureSnapshot().revision(),
                    boundWorldMaterialSnapshot.textureSnapshot().revision()
            );
            return;
        }
        RtSceneMaterialTable.Snapshot nextMaterialSnapshot =
                worldTlasCache.snapshotBuiltMaterialForCurrentGeometry(sectionBlasCache, dynamicBlasCache);
        if (nextMaterialSnapshot == null) {
            asyncMaterialOnlySkippedUnchanged++;
            RtMaterialDiagnostics.materialOnlyDecision(
                    "skippedNoGeometryMaterialChange",
                    boundWorldMaterialSnapshot.revision(),
                    boundWorldMaterialSnapshot.revision(),
                    boundWorldMaterialSnapshot.textureSnapshot().revision(),
                    RtTextureCatalog.revision()
            );
            return;
        }
        nextMaterialSnapshot = nextMaterialSnapshot.withCurrentTextureSnapshot();
        if (!shouldSubmitMaterialOnlyUpload(boundWorldMaterialSnapshot, nextMaterialSnapshot)) {
            RtMaterialDiagnostics.materialOnlyDecision(
                    "skippedSignatureOrLayoutUnchanged",
                    boundWorldMaterialSnapshot.revision(),
                    nextMaterialSnapshot.revision(),
                    boundWorldMaterialSnapshot.textureSnapshot().revision(),
                    nextMaterialSnapshot.textureSnapshot().revision()
            );
            boundWorldMaterialSnapshot = nextMaterialSnapshot;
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
                    boundWorldMaterialSnapshot.revision(),
                    nextMaterialSnapshot.revision(),
                    boundWorldMaterialSnapshot.textureSnapshot().revision(),
                    nextMaterialSnapshot.textureSnapshot().revision()
            );
            boundWorldMaterialSnapshot = nextMaterialSnapshot;
            asyncMaterialOnlySkippedUnchanged++;
            return;
        }
        pendingMaterialOnlyBind = new PendingMaterialOnlyBind(nextMaterialSnapshot, materialUpload);
        asyncMaterialOnlySubmissions++;
        RtMaterialDiagnostics.materialOnlyDecision(
                "uploadSubmitted",
                boundWorldMaterialSnapshot.revision(),
                nextMaterialSnapshot.revision(),
                boundWorldMaterialSnapshot.textureSnapshot().revision(),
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
                boundWorldSceneTlas,
                boundWorldSectionKeys,
                boundWorldMaterialSnapshot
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
        RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding =
                rayTracingPipeline.bindWorldSceneLazily(
                        updatedWorldTlas.topLevelAccelerationStructure(),
                        sceneMaterialTable
                );
        if (!descriptorBinding.advanced()) {
            throw new IllegalStateException("transform-only TLAS bind did not advance the descriptor generation");
        }
        boundWorldSceneTlas = updatedWorldTlas.topLevelAccelerationStructure();
        boundWorldSectionKeys = updatedWorldTlas.sectionKeys();
        boundWorldSectionContentRevisions = updatedWorldTlas.sectionContentRevisions();
        boundWorldViewState = updatedWorldTlas.viewState();
        boundWorldViewRevision = boundWorldViewState.revision();
        boundWorldMaterialSnapshot = updatedWorldTlas.materialSnapshot();
        worldTlasCache.commitBoundWorldTlas(
                updatedWorldTlas,
                RtSceneReadiness.READY_REASON,
                descriptorBinding.previousGeneration()
        );
        recordBoundWorldTlas(updatedWorldTlas);
        maybeLogWorldTlasBound(
                updatedWorldTlas.revision(),
                updatedWorldTlas.instanceCount(),
                "dynamicTransformRefit"
        );
    }

    static boolean isTransformOnlyWorldTlasUpdate(
            RtWorldTlasCache.WorldTlasUpdate update,
            RtAccelerationStructure boundWorldSceneTlas,
            Set<SectionKey> boundSectionKeys,
            RtSceneMaterialTable.Snapshot boundMaterialSnapshot
    ) {
        Objects.requireNonNull(update, "update");
        Objects.requireNonNull(boundSectionKeys, "boundSectionKeys");
        Objects.requireNonNull(boundMaterialSnapshot, "boundMaterialSnapshot");
        return boundWorldSceneTlas != null
                && update.previousTopLevelAccelerationStructure() == boundWorldSceneTlas
                && update.sectionRevision() == update.previousSectionRevision()
                && update.sectionResourceRevision() == update.previousSectionResourceRevision()
                && update.dynamicRevision() > update.previousDynamicRevision()
                && update.dynamicTopologyRevision() == update.previousDynamicTopologyRevision()
                && update.dynamicGeometryRevision() == update.previousDynamicGeometryRevision()
                && update.instanceTopologyHash() == update.previousInstanceTopologyHash()
                && update.instanceCount() == update.previousInstanceCount()
                && update.sectionInstanceCount() == update.previousSectionInstanceCount()
                && update.dynamicInstanceCount() == update.previousDynamicInstanceCount()
                && update.sectionKeys().equals(boundSectionKeys)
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
            RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding = rayTracingPipeline.bindWorldScene(
                    pending.worldTlasUpdate().topLevelAccelerationStructure(),
                    sceneMaterialTable,
                    activatedUpload.materialBuffersChanged()
            );
            if (!descriptorBinding.advanced()) {
                throw new IllegalStateException("world TLAS bind did not advance the descriptor generation");
            }
            activatedUpload.commit(descriptorBinding.previousGeneration());
            boundWorldSceneTlas = pending.worldTlasUpdate().topLevelAccelerationStructure();
            boundWorldSectionKeys = pending.worldTlasUpdate().sectionKeys();
            boundWorldSectionContentRevisions = pending.worldTlasUpdate().sectionContentRevisions();
            boundWorldViewState = pending.worldTlasUpdate().viewState();
            boundWorldViewRevision = boundWorldViewState.revision();
            boundWorldMaterialSnapshot = pending.worldTlasUpdate().materialSnapshot();
            boundDynamicScene = pending.worldTlasUpdate().dynamicScene();
            pendingWorldSceneBind = null;
            asyncSceneBindCompletions++;
            RtTakeoverTimeline.logEdge(
                    "worldSceneBound",
                    "worldTlasRevision=" + pending.worldTlasUpdate().revision()
                            + ", materialRevision=" + pending.worldTlasUpdate().materialSnapshot().revision()
                            + ", descriptorGeneration=" + descriptorBinding.activeGeneration()
                            + ", sections=" + boundWorldSectionKeys.size()
            );
            worldTlasCache.commitBoundWorldTlas(
                    pending.worldTlasUpdate(),
                    pending.bindReason(update),
                    descriptorBinding.previousGeneration()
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
            if (activatedUpload.materialBuffersChanged()) {
                if (boundWorldSceneTlas == null) {
                    throw new IllegalStateException("cannot refresh material descriptors before a world TLAS is bound");
                }
                RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding =
                        rayTracingPipeline.bindWorldScene(boundWorldSceneTlas, sceneMaterialTable, true);
                if (!descriptorBinding.advanced()) {
                    throw new IllegalStateException("material bind did not advance the descriptor generation");
                }
                retiredDescriptorGeneration = descriptorBinding.previousGeneration();
            }
            activatedUpload.commit(retiredDescriptorGeneration);
            boundWorldMaterialSnapshot = pending.materialSnapshot();
            pendingMaterialOnlyBind = null;
            if (pendingInteractiveWorldSceneBindUrgency
                    && materialOnlyBindSettlesInteractiveUrgency(
                    sceneReadiness(),
                    pendingWorldSceneBind != null,
                    deferredWorldSceneBind != null,
                    sectionBlasCache.snapshotTlasBuildStats().materialRevision(),
                    boundWorldMaterialSnapshot.revision()
            )) {
                pendingInteractiveWorldSceneBindUrgency = false;
            }
            asyncMaterialOnlyCompletions++;
            RtMaterialDiagnostics.materialOnlyDecision(
                    "bindCompleted",
                    boundWorldMaterialSnapshot.revision(),
                    pending.materialSnapshot().revision(),
                    boundWorldMaterialSnapshot.textureSnapshot().revision(),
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
        RtRayTracingPipeline.DescriptorGenerationBinding descriptorBinding = rayTracingPipeline.bindWorldScene(
                updatedWorldTlas.topLevelAccelerationStructure(),
                sceneMaterialTable,
                materialBuffersChanged
        );
        if (!descriptorBinding.advanced()) {
            throw new IllegalStateException("world TLAS bind did not advance the descriptor generation");
        }
        boundWorldSceneTlas = updatedWorldTlas.topLevelAccelerationStructure();
        boundWorldSectionKeys = updatedWorldTlas.sectionKeys();
        boundWorldSectionContentRevisions = updatedWorldTlas.sectionContentRevisions();
        boundWorldViewState = updatedWorldTlas.viewState();
        boundWorldViewRevision = boundWorldViewState.revision();
        boundWorldMaterialSnapshot = updatedWorldTlas.materialSnapshot();
        worldTlasCache.commitBoundWorldTlas(
                updatedWorldTlas,
                bindReason,
                descriptorBinding.previousGeneration()
        );
        recordBoundWorldTlas(updatedWorldTlas);
        maybeLogWorldTlasBound(updatedWorldTlas.revision(), updatedWorldTlas.instanceCount(), bindReason);
    }

    private void recordBoundWorldTlas(RtWorldTlasCache.WorldTlasUpdate updatedWorldTlas) {
        RtFirstFrontCausalityRecorder.recordWorld(
                "worldTlasBound",
                updatedWorldTlas.revision(),
                "sections=" + boundWorldSectionKeys.size()
                        + ", viewRevision=" + boundWorldViewRevision
        );
    }

    private void maybeLogWorldTlasBound(long revision, int instances, String bindReason) {
        loggedWorldTlasBinds++;
        if (loggedWorldTlasBinds > INITIAL_WORLD_TLAS_BIND_LOGS
                && loggedWorldTlasBinds % WORLD_TLAS_BIND_LOG_INTERVAL != 0L) {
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
                && activity.frameDispatches() % WORLD_TLAS_DISPATCH_LOG_INTERVAL != 0L) {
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
        if (!sharedPresentationReady()) {
            return -1L;
        }
        return rayTracingPipeline.latestSharedFrameSequence();
    }

    @Override
    public RtCore.SharedFrameState latestSharedFrameState() {
        if (!sharedPresentationReady()) {
            return RtCore.SharedFrameState.unavailable();
        }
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
    public RtCore.NativeTerrainOwnership nativeTerrainOwnership() {
        return sectionBlasCache.terrainOwnership(boundWorldSectionKeys);
    }

    @Override
    public RtSceneReadiness sceneReadiness() {
        RtSceneReadiness readiness = worldTlasCache.readiness(sectionBlasCache, dynamicBlasCache);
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
                + ", gpuSharedReady=" + sharedPresentationReady()
                + ", pendingWorldSceneBind=" + (pendingWorldSceneBind != null)
                + ", pendingWorldSceneBindRevision=" + (pendingWorldSceneBind == null
                ? -1L
                : pendingWorldSceneBind.worldTlasUpdate().revision())
                + ", pendingMaterialOnlyBind=" + (pendingMaterialOnlyBind != null)
                + ", latestViewRevision=" + latestViewRevision
                + ", boundWorldViewRevision=" + boundWorldViewRevision
                + ", boundMaterialRevision=" + boundWorldMaterialSnapshot.revision()
                + ", boundMaterialTextureRevision=" + boundWorldMaterialSnapshot.textureSnapshot().revision()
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
        private final NanoTiming dispatch = new NanoTiming("dispatch");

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

    private static VkInstance createInstance(MemoryStack stack) {
        int requestedApiVersion = selectInstanceApiVersion();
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

        PointerBuffer instanceHandle = stack.mallocPointer(1);
        checkVk(VK10.vkCreateInstance(createInfo, null, instanceHandle), "vkCreateInstance");
        return new VkInstance(instanceHandle.get(0), createInfo);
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
            RtSceneMaterialTable.PendingUpload materialUpload
    ) implements AutoCloseable {
        private PendingMaterialOnlyBind {
            materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            materialUpload = Objects.requireNonNull(materialUpload, "materialUpload");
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
