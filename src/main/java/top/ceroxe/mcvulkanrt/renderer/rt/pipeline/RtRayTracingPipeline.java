package top.ceroxe.mcvulkanrt.renderer.rt.pipeline;

import top.ceroxe.mcvulkanrt.renderer.rt.material.RtSceneMaterialTable;
import top.ceroxe.mcvulkanrt.renderer.rt.device.interop.VulkanWin32ExternalSemaphoreProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.device.interop.VulkanWin32ExternalMemoryProbe;
import top.ceroxe.mcvulkanrt.renderer.rt.device.interop.Win32HandleSupport;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.KHRRayTracingPipeline;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkRayTracingPipelineCreateInfoKHR;
import org.lwjgl.vulkan.VkRayTracingShaderGroupCreateInfoKHR;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkStridedDeviceAddressRegionKHR;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkWriteDescriptorSetAccelerationStructureKHR;
import top.ceroxe.mcvulkanrt.renderer.RendererRtDiagnostics;
import top.ceroxe.mcvulkanrt.renderer.RendererCausalityEvidence;
import top.ceroxe.mcvulkanrt.renderer.RtCausalitySink;
import top.ceroxe.mcvulkanrt.renderer.RtStallTelemetrySink;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.renderer.CameraRayMath;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.RendererCore;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameEnvironment;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCausality;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.SectionRevisionSnapshot;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;
import top.ceroxe.mcvulkanrt.renderer.oracle.RtGBufferCaptureRequests;
import top.ceroxe.mcvulkanrt.renderer.oracle.RtGBufferArtifactWriter;
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapLut;
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtAccelerationStructure;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicBlasCache;
import top.ceroxe.mcvulkanrt.renderer.rt.device.RtCommandContext;
import top.ceroxe.mcvulkanrt.renderer.rt.device.RtGpuBuffer;
import top.ceroxe.mcvulkanrt.renderer.rt.device.RtGpuImage;

import java.util.Set;

/**
 * Minimal ray tracing pipeline bootstrap.
 *
 * <p>The bootstrap owns a tiny descriptor set and storage image on purpose: a
 * pipeline that only gets created can still hide broken SBT regions, descriptor
 * layout drift, or shader write hazards. This path submits one real
 * {@code vkCmdTraceRaysKHR}, copies the shader output back through a staging
 * buffer, and validates deterministic pixels before the backend advertises RT
 * pipeline readiness.</p>
 */
public final class RtRayTracingPipeline implements AutoCloseable {
    private static final int RAYGEN_STAGE = 0;
    private static final int MISS_STAGE = 1;
    private static final int CLOSEST_HIT_STAGE = 2;
    private static final int ANY_HIT_STAGE = 3;
    private static final int RAYGEN_GROUPS = 1;
    private static final int MISS_GROUPS = 1;
    /*
     * The current material system is descriptor-backed, not local-root-backed:
     * hit shaders recover section/material data through gl_InstanceCustomIndexEXT,
     * gl_GeometryIndexEXT, and SSBO tables. That matches UE4's "default hit group"
     * mode more closely than allocating duplicate SBT records per segment. Raygen
     * therefore traces with hitSbtRecordStride = 0 so every geometry segment uses
     * this single hit record while gl_GeometryIndexEXT still identifies the segment.
     */
    private static final int HIT_GROUPS = 1;
    private static final int CALLABLE_GROUPS = 0;
    private static final int GROUP_COUNT = RAYGEN_GROUPS + MISS_GROUPS + HIT_GROUPS + CALLABLE_GROUPS;
    private static final int MIN_FRAME_RESOURCE_RING_SIZE =
            RtFrameDispatchPolicy.MIN_FRAME_RESOURCE_RING_SIZE;
    private static final int DESCRIPTOR_SETS_PER_FRAME_SLOT =
            RtFrameDispatchPolicy.DESCRIPTOR_SETS_PER_FRAME_SLOT;
    private static final int MAX_UPDATE_BUFFER_BYTES = 65_536;
    private static final int BOOTSTRAP_OUTPUT_WIDTH = 64;
    private static final int BOOTSTRAP_OUTPUT_HEIGHT = 64;
    private static final int DEFAULT_FRAME_OUTPUT_WIDTH = RtFrameDispatchPolicy.DEFAULT_FRAME_OUTPUT_WIDTH;
    private static final int DEFAULT_FRAME_OUTPUT_HEIGHT = RtFrameDispatchPolicy.DEFAULT_FRAME_OUTPUT_HEIGHT;
    private static final int DEFAULT_VISIBLE_FRAME_OUTPUT_WIDTH =
            RtFrameDispatchPolicy.DEFAULT_VISIBLE_FRAME_OUTPUT_WIDTH;
    private static final int DEFAULT_VISIBLE_FRAME_OUTPUT_HEIGHT =
            RtFrameDispatchPolicy.DEFAULT_VISIBLE_FRAME_OUTPUT_HEIGHT;
    private static final int DEFAULT_FRAME_MAX_PIXELS = RtFrameDispatchPolicy.DEFAULT_FRAME_MAX_PIXELS;
    private static final int DEFAULT_BACKGROUND_PRIMARY_RAY_UPSCALE_FACTOR =
            RtFrameDispatchPolicy.DEFAULT_BACKGROUND_PRIMARY_RAY_UPSCALE_FACTOR;
    private static final int DEFAULT_VISIBLE_PRIMARY_RAY_UPSCALE_FACTOR =
            RtFrameDispatchPolicy.DEFAULT_VISIBLE_PRIMARY_RAY_UPSCALE_FACTOR;
    private static final int MAX_PRIMARY_RAY_UPSCALE_FACTOR =
            RtFrameDispatchPolicy.MAX_PRIMARY_RAY_UPSCALE_FACTOR;
    /*
     * The shared presentation target and visible primary rays must have the
     * same extent. Upscaling a quarter-resolution trace makes the RT takeover
     * visibly blurry even when Vulkan/OpenGL interop is otherwise correct.
     */
    static final int DEFAULT_FRAME_DISPATCH_INTERVAL = RtFrameDispatchPolicy.DEFAULT_FRAME_DISPATCH_INTERVAL;
    static final int DEFAULT_VISUAL_EXPERIMENT_FRAME_DISPATCH_INTERVAL =
            RtFrameDispatchPolicy.DEFAULT_VISUAL_EXPERIMENT_FRAME_DISPATCH_INTERVAL;
    static final int DEFAULT_GPU_SHARED_PRESENTATION_FRAME_DISPATCH_INTERVAL =
            RtFrameDispatchPolicy.DEFAULT_GPU_SHARED_PRESENTATION_FRAME_DISPATCH_INTERVAL;
    static final int DEFAULT_GPU_SHARED_PRESENTATION_MAX_PENDING_FRAMES =
            RtFrameDispatchPolicy.DEFAULT_GPU_SHARED_PRESENTATION_MAX_PENDING_FRAMES;
    static final int DEFAULT_EXPLICIT_FRAME_READBACK_INTERVAL =
            RtFrameDispatchPolicy.DEFAULT_EXPLICIT_FRAME_READBACK_INTERVAL;
    static final int DEFAULT_PRESENTATION_DIAGNOSTIC_READBACK_INTERVAL =
            RtFrameDispatchPolicy.DEFAULT_PRESENTATION_DIAGNOSTIC_READBACK_INTERVAL;
    static final int DEFAULT_VISUAL_EXPERIMENT_READBACK_INTERVAL =
            RtFrameDispatchPolicy.DEFAULT_VISUAL_EXPERIMENT_READBACK_INTERVAL;
    static final int DEFAULT_GPU_SHARED_VISUAL_DIAGNOSTIC_READBACK_INTERVAL =
            RtFrameDispatchPolicy.DEFAULT_GPU_SHARED_VISUAL_DIAGNOSTIC_READBACK_INTERVAL;
    private static final int PRESENTATION_GATE_PROBE_INTERVAL = 60;
    private static final boolean TAKEOVER_FLIGHT_RECORDER_ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final String SMOKE_DISABLE_DYNAMIC_ANALYTIC_LOOP_PROPERTY =
            "mcvulkanrt.smoke.causality.disableDynamicAnalyticLoop";
    /**
     * Creates a separate descriptor ABI and per-slot buffers.  It is deliberately
     * fixed at pipeline creation: changing a descriptor layout under in-flight
     * RT work would invalidate both descriptor generations.
     */
    private static final String DIAGNOSTIC_GBUFFER_ENABLED_PROPERTY = "mcvulkanrt.oracleGBuffer.enabled";
    private static final String DIAGNOSTIC_GBUFFER_DIRECTORY_PROPERTY = "mcvulkanrt.oracleGBuffer.outputDirectory";
    private static final int BOOTSTRAP_OUTPUT_FORMAT = VK10.VK_FORMAT_R8G8B8A8_UNORM;
    static final String FRAME_OUTPUT_WIDTH_PROPERTY = "mcvulkanrt.rt.output.width";
    static final String FRAME_OUTPUT_HEIGHT_PROPERTY = "mcvulkanrt.rt.output.height";
    static final String FRAME_OUTPUT_MAX_PIXELS_PROPERTY = "mcvulkanrt.rt.output.maxPixels";
    static final String PRIMARY_RAY_UPSCALE_FACTOR_PROPERTY = "mcvulkanrt.rt.primaryRays.upscaleFactor";
    static final String FRAME_DISPATCH_INTERVAL_PROPERTY = "mcvulkanrt.rt.output.dispatchInterval";
    static final String FRAME_READBACK_INTERVAL_PROPERTY = "mcvulkanrt.rt.output.readback.interval";
    static final String FRAME_RESOURCE_RING_SIZE_PROPERTY = "mcvulkanrt.rt.output.frameResourceRingSize";
    static final String FRAME_MAX_PENDING_SUBMISSIONS_PROPERTY = "mcvulkanrt.rt.output.maxPendingFrames";
    private static final String FRAME_READBACK_ENABLED_PROPERTY = "mcvulkanrt.rt.output.readback.enabled";
    static final String FRAME_EXTERNAL_SEMAPHORE_ENABLED_PROPERTY =
            "mcvulkanrt.rt.output.externalSemaphore.enabled";
    private static final String VISUAL_OUTPUT_EXPERIMENTAL_ENABLED_PROPERTY =
            "mcvulkanrt.visualOutput.experimental.enabled";
    private static final int FRAME_UNIFORM_BYTES = 112;
    private static final int WORLD_MODE = 0;
    private static final int BOOTSTRAP_MODE = 1;
    private static final int TLAS_BINDING = 0;
    private static final int DYNAMIC_TLAS_BINDING = 8;
    private static final int OUTPUT_BINDING = 1;
    private static final int SECTION_RECORDS_BINDING = 2;
    private static final int FACE_RECORDS_BINDING = 3;
    private static final int FRAME_UNIFORMS_BINDING = 4;
    private static final int TEXTURE_RECORDS_BINDING = 5;
    private static final int TEXTURE_PIXELS_BINDING = 6;
    private static final int DYNAMIC_SCENE_BINDING = 7;
    private static final int DIAGNOSTIC_GBUFFER_BINDING = 9;
    private static final int DIAGNOSTIC_GBUFFER_UINTS_PER_PIXEL = 8;
    private static final int DIAGNOSTIC_GBUFFER_BYTES_PER_PIXEL =
            DIAGNOSTIC_GBUFFER_UINTS_PER_PIXEL * Integer.BYTES;
    private static final int MAX_DYNAMIC_CELESTIAL_BODIES = DynamicRenderScene.MAX_GPU_CELESTIAL_BODIES;
    private static final int MAX_DYNAMIC_PRIMITIVES = DynamicRenderScene.MAX_GPU_PRIMITIVES;
    private static final int MAX_DYNAMIC_PARTICLES = DynamicRenderScene.MAX_GPU_PARTICLES;
    private static final int MAX_DYNAMIC_BEAMS = DynamicRenderScene.MAX_GPU_BEAMS;
    private static final int MAX_DYNAMIC_LIGHTS = DynamicRenderScene.MAX_GPU_LIGHTS;
    private static final int MAX_DYNAMIC_WEATHER_COLUMNS = DynamicRenderScene.MAX_GPU_WEATHER_COLUMNS;
    private static final int MAX_DYNAMIC_BLOCK_DECALS = DynamicRenderScene.MAX_GPU_BLOCK_DECALS;
    private static final int BLOCK_DECAL_TABLE_SLOTS = 128;
    private static final int PARTICLE_TILE_COLUMNS = 32;
    private static final int PARTICLE_TILE_ROWS = 18;
    private static final int PARTICLE_TILE_COUNT = PARTICLE_TILE_COLUMNS * PARTICLE_TILE_ROWS;
    private static final int MAX_PARTICLE_TILE_REFERENCES = 16_384;
    private static final int DYNAMIC_ENVIRONMENT_FLAG_FOG_KNOWN = 1;
    private static final int DYNAMIC_ENVIRONMENT_FLAG_CLOUD_KNOWN = 1 << 1;
    private static final int DYNAMIC_ENVIRONMENT_FLAG_SKY_VISIBLE = 1 << 2;
    private static final int DYNAMIC_SCENE_LIGHTMAP_RGBA_RECORDS = VanillaLightmapLut.PACKED_UVEC4_RECORDS;
    private static final int DYNAMIC_SCENE_HEADER_VEC4_RECORDS = 12 + DYNAMIC_SCENE_LIGHTMAP_RGBA_RECORDS;
    private static final int DYNAMIC_SCENE_ENVIRONMENT_VEC4_RECORDS = 8
            + MAX_DYNAMIC_WEATHER_COLUMNS * 3
            + BLOCK_DECAL_TABLE_SLOTS * 2;
    private static final int DYNAMIC_SCENE_VEC4_RECORDS = DYNAMIC_SCENE_HEADER_VEC4_RECORDS
            + MAX_DYNAMIC_CELESTIAL_BODIES * 2
            + MAX_DYNAMIC_PRIMITIVES * 2
            /* position, color, quaternion, atlas UV, and lifecycle/light */
            + MAX_DYNAMIC_PARTICLES * 5
            + MAX_DYNAMIC_BEAMS * 3
            + MAX_DYNAMIC_LIGHTS * 2
            + DYNAMIC_SCENE_ENVIRONMENT_VEC4_RECORDS
            + 1
            + PARTICLE_TILE_COUNT
            + MAX_PARTICLE_TILE_REFERENCES / 4;
    private static final int DYNAMIC_SCENE_BUFFER_BYTES = DYNAMIC_SCENE_VEC4_RECORDS * 4 * Float.BYTES;
    private static final int DYNAMIC_HEADER_RECORD = 0;
    private static final int CELESTIAL_DIRECTION_RECORD = DYNAMIC_SCENE_HEADER_VEC4_RECORDS;
    private static final int CELESTIAL_COLOR_RECORD = CELESTIAL_DIRECTION_RECORD + MAX_DYNAMIC_CELESTIAL_BODIES;
    private static final int PRIMITIVE_POSITION_RECORD = CELESTIAL_COLOR_RECORD + MAX_DYNAMIC_CELESTIAL_BODIES;
    private static final int PRIMITIVE_COLOR_RECORD = PRIMITIVE_POSITION_RECORD + MAX_DYNAMIC_PRIMITIVES;
    private static final int PARTICLE_POSITION_RECORD = PRIMITIVE_COLOR_RECORD + MAX_DYNAMIC_PRIMITIVES;
    private static final int PARTICLE_COLOR_RECORD = PARTICLE_POSITION_RECORD + MAX_DYNAMIC_PARTICLES;
    private static final int PARTICLE_ROTATION_RECORD = PARTICLE_COLOR_RECORD + MAX_DYNAMIC_PARTICLES;
    private static final int PARTICLE_UV_RECORD = PARTICLE_ROTATION_RECORD + MAX_DYNAMIC_PARTICLES;
    private static final int PARTICLE_LIFECYCLE_RECORD = PARTICLE_UV_RECORD + MAX_DYNAMIC_PARTICLES;
    private static final int BEAM_START_RECORD = PARTICLE_LIFECYCLE_RECORD + MAX_DYNAMIC_PARTICLES;
    private static final int BEAM_END_RECORD = BEAM_START_RECORD + MAX_DYNAMIC_BEAMS;
    private static final int BEAM_COLOR_RECORD = BEAM_END_RECORD + MAX_DYNAMIC_BEAMS;
    private static final int LOCAL_LIGHT_POSITION_RECORD = BEAM_COLOR_RECORD + MAX_DYNAMIC_BEAMS;
    private static final int LOCAL_LIGHT_COLOR_RECORD = LOCAL_LIGHT_POSITION_RECORD + MAX_DYNAMIC_LIGHTS;
    private static final int ENVIRONMENT_RECORD = LOCAL_LIGHT_COLOR_RECORD + MAX_DYNAMIC_LIGHTS;
    private static final int WEATHER_BOUNDS_RECORD = ENVIRONMENT_RECORD + 5;
    private static final int WEATHER_DATA_RECORD = WEATHER_BOUNDS_RECORD + MAX_DYNAMIC_WEATHER_COLUMNS;
    private static final int WEATHER_META_RECORD = WEATHER_DATA_RECORD + MAX_DYNAMIC_WEATHER_COLUMNS;
    private static final int BLOCK_DECAL_INFO_RECORD = WEATHER_META_RECORD + MAX_DYNAMIC_WEATHER_COLUMNS;
    private static final int BLOCK_DECAL_BOUNDS_MIN_RECORD = BLOCK_DECAL_INFO_RECORD + 1;
    private static final int BLOCK_DECAL_BOUNDS_MAX_RECORD = BLOCK_DECAL_BOUNDS_MIN_RECORD + 1;
    private static final int BLOCK_DECAL_RECORD = BLOCK_DECAL_BOUNDS_MAX_RECORD + 1;
    private static final int BLOCK_DECAL_OFFSET_RECORD = BLOCK_DECAL_RECORD + BLOCK_DECAL_TABLE_SLOTS;
    private static final int PARTICLE_TILE_INFO_RECORD = BLOCK_DECAL_OFFSET_RECORD + BLOCK_DECAL_TABLE_SLOTS;
    private static final int PARTICLE_TILE_RANGES_RECORD = PARTICLE_TILE_INFO_RECORD + 1;
    private static final int PARTICLE_TILE_INDICES_RECORD = PARTICLE_TILE_RANGES_RECORD + PARTICLE_TILE_COUNT;
    private static final int MATERIAL_LOOKUP_STAGE_FLAGS =
            KHRRayTracingPipeline.VK_SHADER_STAGE_RAYGEN_BIT_KHR
                    | KHRRayTracingPipeline.VK_SHADER_STAGE_CLOSEST_HIT_BIT_KHR
                    | KHRRayTracingPipeline.VK_SHADER_STAGE_ANY_HIT_BIT_KHR;
    private static final int DYNAMIC_SCENE_STAGE_FLAGS =
            KHRRayTracingPipeline.VK_SHADER_STAGE_RAYGEN_BIT_KHR
                    | KHRRayTracingPipeline.VK_SHADER_STAGE_MISS_BIT_KHR
                    | KHRRayTracingPipeline.VK_SHADER_STAGE_CLOSEST_HIT_BIT_KHR;

    private final VkDevice device;
    private final VkPhysicalDevice physicalDevice;
    private final long allocator;
    private final boolean externalOutputExportEnabled;
    private final boolean externalOutputDedicatedAllocation;
    private final long descriptorSetLayout;
    private final long descriptorPool;
    private FrameSlot[] frameSlots;
    private final long pipelineLayout;
    private final long pipeline;
    private long boundTopLevelAccelerationStructure;
    private long boundDynamicTopLevelAccelerationStructure;
    private RtSceneMaterialTable boundSceneMaterialTable;
    private int boundTerrainMaterialCount;
    private final RtGpuBuffer shaderBindingTableBuffer;
    private final int shaderBindingTableBaseOffsetBytes;
    private final RtGpuBuffer frameUniformBuffer;
    private final RtRayTracingPipelineProperties.ShaderBindingTableLayout shaderBindingTableLayout;
    private final BootstrapReadback bootstrapReadback;
    private final FrameOutputConfig frameOutputConfig;
    private final int recursionDepth;
    private final int bootstrapDispatchWidth;
    private final int bootstrapDispatchHeight;
    private final int bootstrapDispatches;
    private final int frameDispatchInterval;
    private final int frameReadbackInterval;
    private final int maxPendingFrameSubmissions;
    private final boolean frameReadbackEnabled;
    private final boolean diagnosticGBufferEnabled;
    private final boolean frameDispatchRequiresPresentationEligibility;
    private final boolean committedFrontContinuityRequired;
    private long observedFrameStates;
    private long skippedPresentationGateFrames;
    private long skippedUnavailableFrameStates;
    private long skippedIntervalFrames;
    private long skippedPendingAsyncFrames;
    private long skippedPendingBacklogFrames;
    private long freshnessCatchUpFrameDispatches;
    private long frameDispatches;
    private long frameReadbacks;
    private long skippedReadbackIntervalFrames;
    private long skippedNoFrameSlots;
    private long frameSlotDescriptorRefreshes;
    private long asyncFrameSubmissions;
    private long asyncFrameCompletions;
    private long asyncFramePollsNotReady;
    private long coalescedFrameCompletionPolls;
    private long asyncFrameCloseWaits;
    private long lastPendingFramePolls;
    private long maxPendingFramePolls;
    private long lastPendingFrameAgeMillis;
    private long maxPendingFrameAgeMillis;
    private long outputResourceReallocations;
    private long outputResourceCleanupFailures;
    private String lastOutputResourceCleanupFailure = "";
    private long lastFrameDispatchMillis;
    private long maxFrameDispatchMillis;
    private long totalFrameDispatchMillis;
    private RtFrameSnapshot lastFrameReadback;
    private RtGBufferSnapshot lastGBufferReadback;
    private long completedGBufferCaptures;
    private long latestCompletedFrameStateSequence = -1L;
    private long latestCompletedDynamicSceneRevision = -1L;
    private PackedSectionMembership latestCompletedFrameSectionKeys = PackedSectionMembership.empty();
    private SectionRevisionSnapshot latestCompletedFrameSectionContentRevisions =
            SectionRevisionSnapshot.empty();
    private RendererViewState latestCompletedFrameViewState = RendererViewState.allResident();
    /*
     * Presentation queries occur more than once per Minecraft frame. Freeze
     * section coverage exactly once at GPU completion and reuse this immutable
     * value; reconstructing SharedFrameState here used to copy every section
     * revision map on each query and drove G1 humongous allocation pauses.
     */
    private RtCore.SharedFrameState latestCompletedSharedFrameState = RtCore.SharedFrameState.unavailable();
    /*
     * The latest GPU completion and the visible front are deliberately separate
     * publications.  Minecraft may keep presenting while the RT dispatch ring is
     * temporarily unable to publish a newer frame (camera turns, block edits, or
     * WSI backpressure).  UE-style presentation ownership therefore needs an
     * immutable "last actually presented" identity instead of asking the hot
     * path to rediscover it from the mutable latest-completed slot.
     */
    private RtCore.SharedFrameState presentedSharedFrameState = RtCore.SharedFrameState.unavailable();
    private long latestCompletedFrameDispatch;
    private FrameSlot latestCompletedFrameSlot;
    private FrameSlot presentedFrameSlot;
    private FrameSlot exportedSharedFrameSlot;
    /*
     * A late-acquire frame must keep the exact output that passed RendererCore's
     * visibility gate alive until Minecraft really owns a swapchain image.
     * This is deliberately one slot: it is a mailbox, never an unbounded
     * presentation queue that could starve the dispatch ring during WSI backpressure.
     */
    private FrameSlot deferredMinecraftPresentationSlot;
    private final List<FrameSlot[]> retiredFrameSlotRings = new ArrayList<>();
    private VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore latestSharedFrameSignalSemaphore;
    private long sharedFramePresentationAcknowledgements;
    private long sharedFramePresentationAcknowledgementRejects;
    private long retiredFrameSlotRingsClosed;
    private long sharedFrameSignalSemaphores;
    private long sharedFrameSignalSemaphoresSkippedFenceSatisfied;
    private long sharedFrameSignalHandlesExported;
    private long sharedFrameSignalHandlesMissing;
    private final Deque<PendingFrameSubmission> pendingFrameSubmissions = new ArrayDeque<>();
    private int nextFrameSlotIndex;
    private long activeFrameCompletionPollEpoch = -1L;
    private long lastCompletionPollEpoch = Long.MIN_VALUE;
    private long activeDescriptorGeneration = 1L;
    private DynamicRenderScene latestDynamicScene = DynamicRenderScene.empty();
    private long dynamicSceneUploads;
    private long dynamicSceneRevisionChanges;
    private long latestDynamicSceneRevision;
    private long latestDispatchedDynamicSceneRevision = -1L;
    private int latestDynamicSceneElements;
    private long particleTileWindowStartNanos;
    private long particleTileWindowSamples;
    private long particleTileWindowParticles;
    private long particleTileWindowReferences;
    private long particleTileWindowOccupiedTiles;
    private long particleTileWindowCandidateSum;
    private int particleTileWindowMaxCandidates;
    private final long[] particleTileWindowFallbacks = new long[ParticleTileFallback.values().length];
    private final ParticleTileScratch particleTileScratch = new ParticleTileScratch();
    private final DynamicSceneRangeDiffLedger dynamicSceneRangeDiffLedger = new DynamicSceneRangeDiffLedger();
    private long dispatchCpuWindowStartNanos;
    private long dispatchCpuWindowSamples;
    private final long[] dispatchCpuWindowNanos = new long[DispatchCpuStage.values().length];
    private final RendererRtDiagnostics diagnostics;
    private boolean closed;
    private RtCore.NativeDispatchDecision latestDispatchDecision = RtCore.NativeDispatchDecision.unavailable();

    private RtRayTracingPipeline(
            VkDevice device,
            VkPhysicalDevice physicalDevice,
            long allocator,
            boolean externalOutputExportEnabled,
            boolean externalOutputDedicatedAllocation,
            long descriptorSetLayout,
            long descriptorPool,
            FrameSlot[] frameSlots,
            long pipelineLayout,
            long pipeline,
            long boundTopLevelAccelerationStructure,
            long boundDynamicTopLevelAccelerationStructure,
            RtSceneMaterialTable boundSceneMaterialTable,
            RtGpuBuffer shaderBindingTableBuffer,
            int shaderBindingTableBaseOffsetBytes,
            RtGpuBuffer frameUniformBuffer,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout shaderBindingTableLayout,
            BootstrapReadback bootstrapReadback,
            FrameOutputConfig frameOutputConfig,
            int recursionDepth,
            int bootstrapDispatchWidth,
            int bootstrapDispatchHeight,
            int bootstrapDispatches,
            int frameDispatchInterval,
            int frameReadbackInterval,
            int maxPendingFrameSubmissions,
            boolean frameReadbackEnabled,
            boolean diagnosticGBufferEnabled,
            boolean frameDispatchRequiresPresentationEligibility,
            boolean committedFrontContinuityRequired,
            long activeDescriptorGeneration,
            RendererRtDiagnostics diagnostics
    ) {
        this.device = Objects.requireNonNull(device, "device");
        this.physicalDevice = Objects.requireNonNull(physicalDevice, "physicalDevice");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        this.allocator = allocator;
        this.externalOutputExportEnabled = externalOutputExportEnabled;
        this.externalOutputDedicatedAllocation = externalOutputDedicatedAllocation;
        this.descriptorSetLayout = descriptorSetLayout;
        this.descriptorPool = descriptorPool;
        this.frameSlots = validateFrameSlots(frameSlots);
        this.pipelineLayout = pipelineLayout;
        this.pipeline = pipeline;
        this.boundTopLevelAccelerationStructure = boundTopLevelAccelerationStructure;
        this.boundDynamicTopLevelAccelerationStructure = boundDynamicTopLevelAccelerationStructure;
        this.boundSceneMaterialTable = Objects.requireNonNull(boundSceneMaterialTable, "boundSceneMaterialTable");
        this.shaderBindingTableBuffer = Objects.requireNonNull(shaderBindingTableBuffer, "shaderBindingTableBuffer");
        if (shaderBindingTableBaseOffsetBytes < 0) {
            throw new IllegalArgumentException("shaderBindingTableBaseOffsetBytes must not be negative");
        }
        this.shaderBindingTableBaseOffsetBytes = shaderBindingTableBaseOffsetBytes;
        this.frameUniformBuffer = Objects.requireNonNull(frameUniformBuffer, "frameUniformBuffer");
        this.shaderBindingTableLayout = Objects.requireNonNull(shaderBindingTableLayout, "shaderBindingTableLayout");
        this.bootstrapReadback = Objects.requireNonNull(bootstrapReadback, "bootstrapReadback");
        this.frameOutputConfig = Objects.requireNonNull(frameOutputConfig, "frameOutputConfig");
        this.recursionDepth = recursionDepth;
        this.bootstrapDispatchWidth = bootstrapDispatchWidth;
        this.bootstrapDispatchHeight = bootstrapDispatchHeight;
        this.bootstrapDispatches = bootstrapDispatches;
        if (frameDispatchInterval <= 0) {
            throw new IllegalArgumentException("frameDispatchInterval must be positive");
        }
        this.frameDispatchInterval = frameDispatchInterval;
        if (frameReadbackInterval <= 0) {
            throw new IllegalArgumentException("frameReadbackInterval must be positive");
        }
        this.frameReadbackInterval = frameReadbackInterval;
        if (maxPendingFrameSubmissions <= 0) {
            throw new IllegalArgumentException("maxPendingFrameSubmissions must be positive");
        }
        if (maxPendingFrameSubmissions > this.frameSlots.length) {
            throw new IllegalArgumentException("maxPendingFrameSubmissions must not exceed frameSlots length");
        }
        this.maxPendingFrameSubmissions = maxPendingFrameSubmissions;
        this.frameReadbackEnabled = frameReadbackEnabled;
        this.diagnosticGBufferEnabled = diagnosticGBufferEnabled;
        this.frameDispatchRequiresPresentationEligibility = frameDispatchRequiresPresentationEligibility;
        this.committedFrontContinuityRequired = committedFrontContinuityRequired;
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        if (activeDescriptorGeneration <= 0L) {
            throw new IllegalArgumentException("activeDescriptorGeneration must be positive");
        }
        this.activeDescriptorGeneration = activeDescriptorGeneration;
    }

    private static FrameSlot[] validateFrameSlots(FrameSlot[] frameSlots) {
        Objects.requireNonNull(frameSlots, "frameSlots");
        if (frameSlots.length < MIN_FRAME_RESOURCE_RING_SIZE) {
            throw new IllegalArgumentException("at least two RT frame slots are required");
        }
        FrameSlot[] copy = frameSlots.clone();
        boolean[] seen = new boolean[copy.length];
        for (FrameSlot frameSlot : copy) {
            Objects.requireNonNull(frameSlot, "frameSlot");
            if (frameSlot.index() < 0 || frameSlot.index() >= copy.length) {
                throw new IllegalArgumentException("frame slot index is outside the slot ring");
            }
            if (seen[frameSlot.index()]) {
                throw new IllegalArgumentException("duplicate frame slot index " + frameSlot.index());
            }
            seen[frameSlot.index()] = true;
        }
        return copy;
    }

    public static RtRayTracingPipeline create(
            VkDevice device,
            VkPhysicalDevice physicalDevice,
            long allocator,
            boolean externalOutputExportEnabled,
            boolean externalOutputDedicatedAllocation,
            RtCommandContext commandContext,
            RtAccelerationStructure topLevelAccelerationStructure,
            RtSceneMaterialTable sceneMaterialTable,
            RtRayTracingPipelineProperties properties
    ) {
        return create(device, physicalDevice, allocator, externalOutputExportEnabled,
                externalOutputDedicatedAllocation, commandContext, topLevelAccelerationStructure,
                sceneMaterialTable, properties, RendererRtDiagnostics.noop());
    }

    public static RtRayTracingPipeline create(
            VkDevice device,
            VkPhysicalDevice physicalDevice,
            long allocator,
            boolean externalOutputExportEnabled,
            boolean externalOutputDedicatedAllocation,
            RtCommandContext commandContext,
            RtAccelerationStructure topLevelAccelerationStructure,
            RtSceneMaterialTable sceneMaterialTable,
            RtRayTracingPipelineProperties properties,
            RendererRtDiagnostics diagnostics
    ) {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(physicalDevice, "physicalDevice");
        Objects.requireNonNull(commandContext, "commandContext");
        Objects.requireNonNull(topLevelAccelerationStructure, "topLevelAccelerationStructure");
        Objects.requireNonNull(sceneMaterialTable, "sceneMaterialTable");
        Objects.requireNonNull(properties, "properties");
        Objects.requireNonNull(diagnostics, "diagnostics");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            boolean diagnosticGBufferEnabled = Boolean.getBoolean(DIAGNOSTIC_GBUFFER_ENABLED_PROPERTY);
            long raygenModule = 0L;
            long missModule = 0L;
            long closestHitModule = 0L;
            long anyHitModule = 0L;
            long descriptorSetLayout = 0L;
            long descriptorPool = 0L;
            long[] descriptorSets = null;
            long pipelineLayout = 0L;
            long pipeline = 0L;
            RtGpuBuffer sbtBuffer = null;
            int sbtBaseOffsetBytes = 0;
            FrameSlot[] frameSlots = null;
            RtGpuBuffer frameUniformBuffer = null;
            RtGpuBuffer bootstrapReadbackBuffer = null;
            try {
                raygenModule = createShaderModule(
                        stack,
                        device,
                        compileShader("assets/mcvulkanrt/shaders/bootstrap.rgen", Shaderc.shaderc_raygen_shader,
                                diagnostics.edges())
                );
                missModule = createShaderModule(
                        stack,
                        device,
                        compileShader("assets/mcvulkanrt/shaders/bootstrap.rmiss", Shaderc.shaderc_miss_shader,
                                diagnostics.edges())
                );
                closestHitModule = createShaderModule(
                        stack,
                        device,
                        compileShader("assets/mcvulkanrt/shaders/bootstrap.rchit", Shaderc.shaderc_closesthit_shader,
                                diagnostics.edges())
                );
                anyHitModule = createShaderModule(
                        stack,
                        device,
                        compileShader("assets/mcvulkanrt/shaders/bootstrap.rahit", Shaderc.shaderc_anyhit_shader,
                                diagnostics.edges())
                );
                descriptorSetLayout = createDescriptorSetLayout(stack, device, diagnosticGBufferEnabled);
                boolean explicitFrameReadbackEnabled = Boolean.getBoolean(FRAME_READBACK_ENABLED_PROPERTY);
                boolean presentationEnabled = Boolean.getBoolean(RtPresentationBridge.ENABLED_PROPERTY);
                boolean renderReplacementEnabled = RendererCore.renderReplacementEnabled();
                boolean gpuSharedPresentationEnabled = RtPresentationBridge.gpuSharedEnabled(renderReplacementEnabled);
                boolean visualOutputExperimentEnabled = Boolean.getBoolean(VISUAL_OUTPUT_EXPERIMENTAL_ENABLED_PROPERTY);
                boolean frameReadbackEnabled = shouldEnableFrameReadback(
                        explicitFrameReadbackEnabled,
                        presentationEnabled,
                        gpuSharedPresentationEnabled,
                        renderReplacementEnabled
                );
                boolean frameDispatchRequiresPresentationEligibility = shouldRequirePresentationEligibleForFrameDispatch(
                        explicitFrameReadbackEnabled,
                        presentationEnabled,
                        gpuSharedPresentationEnabled,
                        renderReplacementEnabled
                );
                int frameReadbackInterval = frameReadbackIntervalByProperties(
                        explicitFrameReadbackEnabled,
                        presentationEnabled,
                        gpuSharedPresentationEnabled,
                        renderReplacementEnabled,
                        visualOutputExperimentEnabled
                );
                boolean outputFollowsRenderTarget = shouldFollowRenderTargetForOutput(
                        frameReadbackEnabled,
                        presentationEnabled,
                        gpuSharedPresentationEnabled,
                        renderReplacementEnabled,
                        visualOutputExperimentEnabled
                );
                FrameOutputConfig frameOutputConfig = frameOutputConfigByProperties(outputFollowsRenderTarget);
                FrameOutputExtent initialOutputExtent = frameOutputConfig.initialExtent();
                int frameResourceRingSize = frameResourceRingSizeByProperties(
                        gpuSharedPresentationEnabled,
                        renderReplacementEnabled,
                        visualOutputExperimentEnabled
                );
                int maxPendingFrameSubmissions = maxPendingFrameSubmissionsByProperties(
                        gpuSharedPresentationEnabled,
                        renderReplacementEnabled,
                        visualOutputExperimentEnabled,
                        frameResourceRingSize
                );
                frameUniformBuffer = createFrameUniformBuffer(device, allocator, diagnostics.stalls());
                bootstrapReadbackBuffer = createReadbackBuffer(
                        device,
                        allocator,
                        BOOTSTRAP_OUTPUT_WIDTH,
                        BOOTSTRAP_OUTPUT_HEIGHT,
                        diagnostics.stalls()
                );
                int descriptorSetCount = descriptorSetCountForFrameSlots(frameResourceRingSize);
                descriptorPool = createDescriptorPool(stack, device, descriptorSetCount, diagnosticGBufferEnabled);
                descriptorSets = allocateDescriptorSets(
                        stack,
                        device,
                        descriptorPool,
                        descriptorSetLayout,
                        descriptorSetCount
                );
                frameSlots = createFrameSlots(
                        stack,
                        physicalDevice,
                        device,
                        allocator,
                        externalOutputExportEnabled,
                        externalOutputDedicatedAllocation,
                        frameReadbackEnabled,
                        diagnosticGBufferEnabled,
                        descriptorSets,
                        topLevelAccelerationStructure,
                        topLevelAccelerationStructure,
                        sceneMaterialTable,
                        frameUniformBuffer,
                        initialOutputExtent,
                        frameOutputConfig.primaryRayUpscaleFactor(),
                        1L,
                        diagnostics
                );
                pipelineLayout = createPipelineLayout(stack, device, descriptorSetLayout);
                pipeline = createPipeline(
                        stack,
                        device,
                        pipelineLayout,
                        raygenModule,
                        missModule,
                        closestHitModule,
                        anyHitModule
                );

                byte[] shaderGroupHandles = queryShaderGroupHandles(properties, device, pipeline);
                RtRayTracingPipelineProperties.ShaderBindingTableData shaderBindingTable =
                        properties.packShaderGroupHandles(
                                shaderGroupHandles,
                                RAYGEN_GROUPS,
                                MISS_GROUPS,
                                HIT_GROUPS,
                                CALLABLE_GROUPS
                        );
                sbtBuffer = createShaderBindingTableBuffer(
                        device,
                        allocator,
                        commandContext,
                        shaderBindingTable.bytes(),
                        shaderBindingTable.layout()
                );
                sbtBaseOffsetBytes = shaderBindingTableBaseOffsetBytes(
                        sbtBuffer.deviceAddress(),
                        shaderBindingTable.layout().baseAlignmentBytes()
                );
                BootstrapReadback bootstrapReadback = dispatchBootstrapAndReadback(
                        commandContext,
                        pipelineLayout,
                        pipeline,
                        frameSlots[0].descriptorSet(0),
                        sbtBuffer,
                        sbtBaseOffsetBytes,
                        frameSlots[0].traceImage(),
                        frameSlots[0].frameUniformBuffer(),
                        bootstrapReadbackBuffer,
                        shaderBindingTable.layout()
                );
                frameSlots[0].traceImageLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);

                RtRayTracingPipeline result = new RtRayTracingPipeline(
                        device,
                        physicalDevice,
                        allocator,
                        externalOutputExportEnabled,
                        externalOutputDedicatedAllocation,
                        descriptorSetLayout,
                        descriptorPool,
                        frameSlots,
                        pipelineLayout,
                        pipeline,
                        topLevelAccelerationStructure.handle(),
                        topLevelAccelerationStructure.handle(),
                        sceneMaterialTable,
                        sbtBuffer,
                        sbtBaseOffsetBytes,
                        frameUniformBuffer,
                        shaderBindingTable.layout(),
                        bootstrapReadback,
                        frameOutputConfig,
                        1,
                        BOOTSTRAP_OUTPUT_WIDTH,
                        BOOTSTRAP_OUTPUT_HEIGHT,
                        1,
                        frameDispatchIntervalByProperties(
                                frameReadbackEnabled,
                                renderReplacementEnabled,
                                visualOutputExperimentEnabled,
                                gpuSharedPresentationEnabled
                        ),
                        frameReadbackInterval,
                        maxPendingFrameSubmissions,
                        frameReadbackEnabled,
                        diagnosticGBufferEnabled,
                        frameDispatchRequiresPresentationEligibility,
                        committedFrontContinuityRequired(
                                gpuSharedPresentationEnabled,
                                renderReplacementEnabled,
                                visualOutputExperimentEnabled
                        ),
                        1L,
                        diagnostics
                );
                descriptorSetLayout = 0L;
                descriptorPool = 0L;
                pipelineLayout = 0L;
                pipeline = 0L;
                sbtBuffer = null;
                frameSlots = null;
                frameUniformBuffer = null;
                return result;
            } finally {
                if (bootstrapReadbackBuffer != null) {
                    bootstrapReadbackBuffer.close();
                }
                if (frameSlots != null) {
                    closeFrameSlots(frameSlots);
                }
                if (frameUniformBuffer != null) {
                    frameUniformBuffer.close();
                }
                if (sbtBuffer != null) {
                    sbtBuffer.close();
                }
                if (pipeline != 0L) {
                    VK10.vkDestroyPipeline(device, pipeline, null);
                }
                if (pipelineLayout != 0L) {
                    VK10.vkDestroyPipelineLayout(device, pipelineLayout, null);
                }
                if (descriptorPool != 0L) {
                    VK10.vkDestroyDescriptorPool(device, descriptorPool, null);
                }
                if (descriptorSetLayout != 0L) {
                    VK10.vkDestroyDescriptorSetLayout(device, descriptorSetLayout, null);
                }
                destroyShaderModule(device, anyHitModule);
                destroyShaderModule(device, closestHitModule);
                destroyShaderModule(device, missModule);
                destroyShaderModule(device, raygenModule);
            }
        }
    }

    public static int bootstrapOutputFormat() {
        return BOOTSTRAP_OUTPUT_FORMAT;
    }

    /**
     * Begins the single non-blocking completion probe permitted for an outer
     * Minecraft frame.  Several renderer decisions query descriptor safety,
     * frame-slot availability and shared-frame state in one accept call.  They
     * must observe one coherent fence snapshot instead of issuing repeated
     * {@code vkGetFenceStatus} calls against the same unfinished submission.
     */
    public synchronized void beginFrameCompletionPoll(long frameStateSequence) {
        if (frameStateSequence < 0L) {
            throw new IllegalArgumentException("frameStateSequence must not be negative");
        }
        if (frameStateSequence != activeFrameCompletionPollEpoch) {
            activeFrameCompletionPollEpoch = frameStateSequence;
            lastCompletionPollEpoch = Long.MIN_VALUE;
        }
        pollPendingFrameSubmissionsForActiveFrame();
    }

    public synchronized DescriptorGenerationBinding bindWorldScene(
            RtAccelerationStructure topLevelAccelerationStructure,
            RtSceneMaterialTable sceneMaterialTable,
            int terrainMaterialCount,
            boolean materialBuffersChanged
    ) {
        Objects.requireNonNull(topLevelAccelerationStructure, "topLevelAccelerationStructure");
        Objects.requireNonNull(sceneMaterialTable, "sceneMaterialTable");
        validateTerrainMaterialCount(terrainMaterialCount, sceneMaterialTable);
        if (closed) {
            throw new IllegalStateException("ray tracing pipeline is already closed");
        }
        if (boundTopLevelAccelerationStructure == topLevelAccelerationStructure.handle()
                && boundTerrainMaterialCount == terrainMaterialCount
                && !materialBuffersChanged) {
            return DescriptorGenerationBinding.unchanged(activeDescriptorGeneration);
        }
        pollPendingFrameSubmissionsForActiveFrame();
        long previousDescriptorGeneration = activeDescriptorGeneration;
        long nextDescriptorGeneration = Math.addExact(previousDescriptorGeneration, 1L);
        boundTopLevelAccelerationStructure = topLevelAccelerationStructure.handle();
        boundSceneMaterialTable = sceneMaterialTable;
        boundTerrainMaterialCount = terrainMaterialCount;
        activeDescriptorGeneration = nextDescriptorGeneration;
        return new DescriptorGenerationBinding(previousDescriptorGeneration, nextDescriptorGeneration, true);
    }

    public synchronized DescriptorGenerationBinding bindWorldScene(
            RtAccelerationStructure topLevelAccelerationStructure,
            RtAccelerationStructure dynamicTopLevelAccelerationStructure,
            RtSceneMaterialTable sceneMaterialTable,
            int terrainMaterialCount,
            boolean materialBuffersChanged
    ) {
        Objects.requireNonNull(topLevelAccelerationStructure, "topLevelAccelerationStructure");
        Objects.requireNonNull(dynamicTopLevelAccelerationStructure, "dynamicTopLevelAccelerationStructure");
        Objects.requireNonNull(sceneMaterialTable, "sceneMaterialTable");
        validateTerrainMaterialCount(terrainMaterialCount, sceneMaterialTable);
        if (closed) {
            throw new IllegalStateException("ray tracing pipeline is already closed");
        }
        if (boundTopLevelAccelerationStructure == topLevelAccelerationStructure.handle()
                && boundDynamicTopLevelAccelerationStructure == dynamicTopLevelAccelerationStructure.handle()
                && boundTerrainMaterialCount == terrainMaterialCount
                && !materialBuffersChanged) {
            return DescriptorGenerationBinding.unchanged(activeDescriptorGeneration);
        }
        pollPendingFrameSubmissionsForActiveFrame();
        long previousDescriptorGeneration = activeDescriptorGeneration;
        long nextDescriptorGeneration = Math.addExact(previousDescriptorGeneration, 1L);
        boundTopLevelAccelerationStructure = topLevelAccelerationStructure.handle();
        boundDynamicTopLevelAccelerationStructure = dynamicTopLevelAccelerationStructure.handle();
        boundSceneMaterialTable = sceneMaterialTable;
        boundTerrainMaterialCount = terrainMaterialCount;
        activeDescriptorGeneration = nextDescriptorGeneration;
        diagnostics.materials().descriptorGenerationBound(
                "worldScene",
                previousDescriptorGeneration,
                nextDescriptorGeneration,
                topLevelAccelerationStructure.handle(),
                materialBuffersChanged,
                sceneMaterialTable.sectionRecordBufferBytes(),
                sceneMaterialTable.faceRecordBufferBytes(),
                sceneMaterialTable.textureRecordBufferBytes(),
                sceneMaterialTable.texturePixelBufferBytes()
        );
        return new DescriptorGenerationBinding(
                previousDescriptorGeneration,
                nextDescriptorGeneration,
                true
        );
    }

    public synchronized DescriptorGenerationBinding bindWorldSceneLazily(
            RtAccelerationStructure topLevelAccelerationStructure,
            RtSceneMaterialTable sceneMaterialTable,
            int terrainMaterialCount
    ) {
        Objects.requireNonNull(topLevelAccelerationStructure, "topLevelAccelerationStructure");
        Objects.requireNonNull(sceneMaterialTable, "sceneMaterialTable");
        validateTerrainMaterialCount(terrainMaterialCount, sceneMaterialTable);
        if (closed) {
            throw new IllegalStateException("ray tracing pipeline is already closed");
        }
        if (boundTopLevelAccelerationStructure == topLevelAccelerationStructure.handle()
                && boundTerrainMaterialCount == terrainMaterialCount) {
            return DescriptorGenerationBinding.unchanged(activeDescriptorGeneration);
        }
        long previousDescriptorGeneration = activeDescriptorGeneration;
        long nextDescriptorGeneration = Math.addExact(previousDescriptorGeneration, 1L);
        boundTopLevelAccelerationStructure = topLevelAccelerationStructure.handle();
        boundSceneMaterialTable = sceneMaterialTable;
        boundTerrainMaterialCount = terrainMaterialCount;
        activeDescriptorGeneration = nextDescriptorGeneration;
        return new DescriptorGenerationBinding(previousDescriptorGeneration, nextDescriptorGeneration, true);
    }

    public synchronized DescriptorGenerationBinding bindWorldSceneLazily(
            RtAccelerationStructure topLevelAccelerationStructure,
            RtAccelerationStructure dynamicTopLevelAccelerationStructure,
            RtSceneMaterialTable sceneMaterialTable,
            int terrainMaterialCount
    ) {
        Objects.requireNonNull(topLevelAccelerationStructure, "topLevelAccelerationStructure");
        Objects.requireNonNull(dynamicTopLevelAccelerationStructure, "dynamicTopLevelAccelerationStructure");
        Objects.requireNonNull(sceneMaterialTable, "sceneMaterialTable");
        validateTerrainMaterialCount(terrainMaterialCount, sceneMaterialTable);
        if (closed) {
            throw new IllegalStateException("ray tracing pipeline is already closed");
        }
        if (boundTopLevelAccelerationStructure == topLevelAccelerationStructure.handle()
                && boundDynamicTopLevelAccelerationStructure == dynamicTopLevelAccelerationStructure.handle()
                && boundTerrainMaterialCount == terrainMaterialCount) {
            return DescriptorGenerationBinding.unchanged(activeDescriptorGeneration);
        }

        long previousDescriptorGeneration = activeDescriptorGeneration;
        long nextDescriptorGeneration = Math.addExact(previousDescriptorGeneration, 1L);
        boundTopLevelAccelerationStructure = topLevelAccelerationStructure.handle();
        boundDynamicTopLevelAccelerationStructure = dynamicTopLevelAccelerationStructure.handle();
        boundSceneMaterialTable = sceneMaterialTable;
        boundTerrainMaterialCount = terrainMaterialCount;
        activeDescriptorGeneration = nextDescriptorGeneration;
        diagnostics.materials().descriptorGenerationBound(
                "worldSceneLazy",
                previousDescriptorGeneration,
                nextDescriptorGeneration,
                topLevelAccelerationStructure.handle(),
                false,
                sceneMaterialTable.sectionRecordBufferBytes(),
                sceneMaterialTable.faceRecordBufferBytes(),
                sceneMaterialTable.textureRecordBufferBytes(),
                sceneMaterialTable.texturePixelBufferBytes()
        );
        return new DescriptorGenerationBinding(
                previousDescriptorGeneration,
                nextDescriptorGeneration,
                true
        );
    }


    public synchronized boolean canUpdateWorldSceneDescriptors() {
        pollPendingFrameSubmissionsForActiveFrame();
        return canStageDescriptorGeneration();
    }

    public synchronized boolean canUpdateMaterialBuffersInPlace() {
        pollPendingFrameSubmissionsForActiveFrame();
        /*
         * A presented shared image is consumed by OpenGL, not by the Vulkan
         * descriptor set that produced it. The material SSBO is unsafe only
         * while a Vulkan trace using that descriptor generation is in flight.
         * Treating the displayed image as a live SSBO user forced a four-buffer
         * replacement for every streaming material delta and was the source of
         * the repeated 100+ MiB buffer retirements in 32-distance smoke.
         */
        return pendingFrameSubmissions.isEmpty();
    }

    public static boolean committedFrontContinuityRequired(
            boolean gpuSharedPresentationEnabled,
            boolean renderReplacementEnabled,
            boolean visualOutputExperimentEnabled
    ) {
        return gpuSharedPresentationEnabled && (renderReplacementEnabled || visualOutputExperimentEnabled);
    }

    public synchronized boolean hasFrameSubmissionCapacity() {
        pollPendingFrameSubmissionsForActiveFrame();
        return hasFrameSubmissionCapacity(
                0,
                pendingFrameSubmissions.size(),
                maxPendingFrameSubmissions,
                hasWritableFrameSlot()
        );
    }

    public static boolean hasFrameSubmissionCapacity(
            int pendingRecordings,
            int pendingSubmissions,
            int maxPendingSubmissions,
            boolean hasWritableFrameSlot
    ) {
        if (pendingRecordings < 0 || pendingSubmissions < 0 || maxPendingSubmissions <= 0) {
            throw new IllegalArgumentException("frame submission counts must be valid");
        }
        return hasWritableFrameSlot
                && (long) pendingRecordings + pendingSubmissions < maxPendingSubmissions;
    }

    public synchronized long frameBoundResourceRetirementGeneration() {
        pollPendingFrameSubmissionsForActiveFrame();
        PendingFrameWork oldestPending = oldestPendingFrameWork();
        return frameBoundResourceRetirementGeneration(
                activeDescriptorGeneration,
                oldestPending == null ? -1L : oldestPending.descriptorGeneration()
        );
    }

    public synchronized void acceptDynamicSceneUpdate(DynamicRenderScene dynamicScene) {
        Objects.requireNonNull(dynamicScene, "dynamicScene");
        if (closed) {
            throw new IllegalStateException("ray tracing pipeline is already closed");
        }
        rememberDynamicSceneUpdate(dynamicScene);
    }

    public synchronized RtFrameSnapshot dispatchFrameIfDue(
            RtCommandContext commandContext,
            RendererFrameCausality causality,
            RendererFrameState frameState,
            DynamicRenderScene dynamicScene,
            long boundTlasDynamicSceneRevision,
            PackedSectionMembership boundSectionKeys,
            SectionRevisionSnapshot boundSectionContentRevisions,
            RendererViewState boundViewState,
            boolean presentationEligible
    ) {
        Objects.requireNonNull(commandContext, "commandContext");
        Objects.requireNonNull(causality, "causality");
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(dynamicScene, "dynamicScene");
        if (boundTlasDynamicSceneRevision < 0L) {
            throw new IllegalArgumentException("boundTlasDynamicSceneRevision must not be negative");
        }
        Objects.requireNonNull(boundSectionKeys, "boundSectionKeys");
        if (Objects.requireNonNull(boundSectionContentRevisions, "boundSectionContentRevisions")
                .membership() != boundSectionKeys) {
            throw new IllegalArgumentException(
                    "bound section revisions must retain the exact bound section membership publication"
            );
        }
        Objects.requireNonNull(boundViewState, "boundViewState");
        if (closed) {
            throw new IllegalStateException("ray tracing pipeline is already closed");
        }

        observedFrameStates++;
        pollPendingFrameSubmissionsForActiveFrame();
        if (frameDispatchRequiresPresentationEligibility
                && !presentationEligible
                && !shouldDispatchPresentationGateProbe(observedFrameStates, PRESENTATION_GATE_PROBE_INTERVAL)) {
            skippedPresentationGateFrames++;
            recordDispatchDecision(frameState.sequence(), false, "pipeline", "presentationEligibilityGate");
            return lastFrameReadback;
        }
        if (!frameState.valid()) {
            skippedUnavailableFrameStates++;
            recordDispatchDecision(-1L, false, "pipeline", "invalidFrameState");
            return lastFrameReadback;
        }
        if (shouldSkipFrameDispatchByInterval(frameState.sequence(), presentationEligible)) {
            skippedIntervalFrames++;
            recordDispatchDecision(frameState.sequence(), false, "pipeline", "dispatchInterval");
            return lastFrameReadback;
        }
        if (pendingFrameSubmissions.size() >= maxPendingFrameSubmissions) {
            skippedPendingAsyncFrames++;
            skippedPendingBacklogFrames++;
            recordDispatchDecision(frameState.sequence(), false, "pipeline", "maxPendingSubmissions");
            return lastFrameReadback;
        }
        if (pendingFrameSubmissions.size() >= frameSlots.length) {
            skippedPendingAsyncFrames++;
            recordDispatchDecision(frameState.sequence(), false, "pipeline", "frameSlotRingBusy");
            return lastFrameReadback;
        }
        DynamicRenderScene dispatchDynamicScene = resolveDynamicSceneForDispatch(dynamicScene);
        boolean profileDispatch = diagnostics.edges().enabled();
        long[] dispatchStageNanos = profileDispatch ? new long[DispatchCpuStage.values().length] : null;
        long dispatchStageStart = profileDispatch ? System.nanoTime() : 0L;

        ensureFrameOutputResources(frameState);
        FrameSlot dispatchFrameSlot = acquireFrameSlotForDispatch();
        if (dispatchFrameSlot == null) {
            skippedNoFrameSlots++;
            skippedPendingAsyncFrames++;
            recordDispatchDecision(frameState.sequence(), false, "pipeline", "noWritableFrameSlot");
            return lastFrameReadback;
        }
        int dispatchDescriptorIndex;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            dispatchDescriptorIndex = ensureFrameSlotDescriptors(stack, dispatchFrameSlot);
        }
        RtGpuImage dispatchOutputImage = dispatchFrameSlot.outputImage();
        RtGpuImage dispatchTraceImage = dispatchFrameSlot.traceImage();
        long dispatchDescriptorSet = dispatchFrameSlot.descriptorSet(dispatchDescriptorIndex);
        int dispatchOutputImageLayout = dispatchFrameSlot.imageLayout();
        int dispatchTraceImageLayout = dispatchFrameSlot.traceImageLayout();
        int outputSourceAccessMask = switch (dispatchOutputImageLayout) {
            case VK10.VK_IMAGE_LAYOUT_UNDEFINED -> 0;
            case VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL -> VK10.VK_ACCESS_TRANSFER_READ_BIT;
            case VK10.VK_IMAGE_LAYOUT_GENERAL -> VK10.VK_ACCESS_SHADER_WRITE_BIT;
            default -> throw new IllegalStateException(
                    "unsupported RT presentation output layout: " + imageLayoutName(dispatchOutputImageLayout)
            );
        };
        int outputSourceStageMask = switch (dispatchOutputImageLayout) {
            case VK10.VK_IMAGE_LAYOUT_UNDEFINED -> VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
            case VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL -> VK10.VK_PIPELINE_STAGE_TRANSFER_BIT;
            case VK10.VK_IMAGE_LAYOUT_GENERAL -> KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR;
            default -> throw new IllegalStateException(
                    "unsupported RT presentation output layout: " + imageLayoutName(dispatchOutputImageLayout)
            );
        };
        boolean scheduledFrameReadback = shouldCaptureFrameReadback(
                frameReadbackEnabled,
                frameDispatches,
                frameReadbackInterval,
                frameState.sequence(),
                lastFrameReadback == null ? -1L : lastFrameReadback.frameStateSequence()
        );
        String gBufferCaptureReason = diagnosticGBufferEnabled ? RtGBufferCaptureRequests.claim() : null;
        boolean captureGBuffer = gBufferCaptureReason != null;
        boolean captureReadback = scheduledFrameReadback || captureGBuffer;
        /*
         * Dynamic scene revisions advance for transform collection and
         * environment time. They are not a GPU-copy contract: every ring slot
         * owns a persistent byte mirror and records only dirty ABI records.
         */
        boolean uploadDynamicScene = true;

        VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore signalSemaphore =
                createSharedFrameSignalSemaphore(dispatchOutputImage);
        recordDispatchStage(dispatchStageNanos, DispatchCpuStage.RESOURCE_PREP, dispatchStageStart);
        VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore submissionSignalSemaphore = signalSemaphore;
        long dispatchStart = System.nanoTime();
        dispatchFrameSlot.beginWrite(dispatchDescriptorIndex, activeDescriptorGeneration);
        RtCommandContext.AsyncSubmission submission;
        try {
            submission = commandContext.submitOneTimeAsync(
                    (commandBuffer, commandStack) -> {
                long commandStageStart = profileDispatch ? System.nanoTime() : 0L;
                recordFrameUniformUpload(
                        commandBuffer,
                        commandStack,
                        dispatchFrameSlot.frameUniformBuffer(),
                        frameState,
                        dispatchTraceImage,
                        WORLD_MODE,
                        boundTerrainMaterialCount
                );
                recordDispatchStage(dispatchStageNanos, DispatchCpuStage.FRAME_UNIFORM, commandStageStart);
                DynamicSceneUploadTiming dynamicUploadTiming = recordDynamicSceneUpload(
                        commandBuffer,
                        commandStack,
                        dispatchFrameSlot,
                        dispatchDynamicScene,
                        frameState
                );
                if (dispatchStageNanos != null) {
                    dispatchStageNanos[DispatchCpuStage.DYNAMIC_SCENE_PACK.ordinal()] =
                            dynamicUploadTiming.packNanos();
                    dispatchStageNanos[DispatchCpuStage.DYNAMIC_SCENE_COMMANDS.ordinal()] =
                            dynamicUploadTiming.commandNanos();
                }
                commandStageStart = profileDispatch ? System.nanoTime() : 0L;
                if (dispatchTraceImageLayout != VK10.VK_IMAGE_LAYOUT_GENERAL) {
                    recordImageLayoutTransition(
                            commandBuffer,
                            commandStack,
                            dispatchTraceImage.image(),
                            dispatchTraceImageLayout,
                            VK10.VK_IMAGE_LAYOUT_GENERAL,
                            dispatchTraceImageLayout == VK10.VK_IMAGE_LAYOUT_UNDEFINED
                                    ? 0
                                    : VK10.VK_ACCESS_TRANSFER_READ_BIT,
                            VK10.VK_ACCESS_SHADER_WRITE_BIT,
                            dispatchTraceImageLayout == VK10.VK_IMAGE_LAYOUT_UNDEFINED
                                    ? VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT
                                    : VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                            KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
                    );
                }
                recordDispatchStage(dispatchStageNanos, DispatchCpuStage.PRE_TRACE_BARRIERS, commandStageStart);
                commandStageStart = profileDispatch ? System.nanoTime() : 0L;
                recordTraceRays(
                        commandBuffer,
                        commandStack,
                        pipelineLayout,
                        pipeline,
                        dispatchDescriptorSet,
                        shaderBindingTableBuffer,
                        shaderBindingTableBaseOffsetBytes,
                        shaderBindingTableLayout,
                        dispatchTraceImage.width(),
                        dispatchTraceImage.height()
                );
                recordDispatchStage(dispatchStageNanos, DispatchCpuStage.TRACE_COMMAND, commandStageStart);
                commandStageStart = profileDispatch ? System.nanoTime() : 0L;
                recordImageLayoutTransition(
                        commandBuffer,
                        commandStack,
                        dispatchTraceImage.image(),
                        VK10.VK_IMAGE_LAYOUT_GENERAL,
                        VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        VK10.VK_ACCESS_SHADER_WRITE_BIT,
                        VK10.VK_ACCESS_TRANSFER_READ_BIT,
                        KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
                );
                recordDispatchStage(dispatchStageNanos, DispatchCpuStage.TRACE_TO_TRANSFER, commandStageStart);
                commandStageStart = profileDispatch ? System.nanoTime() : 0L;
                recordImageLayoutTransition(
                        commandBuffer,
                        commandStack,
                        dispatchOutputImage.image(),
                        dispatchOutputImageLayout,
                        VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        outputSourceAccessMask,
                        VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                        outputSourceStageMask,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
                );
                recordDispatchStage(dispatchStageNanos, DispatchCpuStage.OUTPUT_TO_TRANSFER, commandStageStart);
                commandStageStart = profileDispatch ? System.nanoTime() : 0L;
                recordImageBlit(commandBuffer, commandStack, dispatchTraceImage, dispatchOutputImage);
                recordDispatchStage(dispatchStageNanos, DispatchCpuStage.IMAGE_BLIT, commandStageStart);
                commandStageStart = profileDispatch ? System.nanoTime() : 0L;
                recordImageLayoutTransition(
                        commandBuffer,
                        commandStack,
                        dispatchOutputImage.image(),
                        VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK10.VK_IMAGE_LAYOUT_GENERAL,
                        VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK10.VK_ACCESS_SHADER_WRITE_BIT,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
                );
                recordDispatchStage(dispatchStageNanos, DispatchCpuStage.OUTPUT_TO_GENERAL, commandStageStart);
                commandStageStart = profileDispatch ? System.nanoTime() : 0L;
                recordImageLayoutTransition(
                        commandBuffer,
                        commandStack,
                        dispatchTraceImage.image(),
                        VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        VK10.VK_IMAGE_LAYOUT_GENERAL,
                        VK10.VK_ACCESS_TRANSFER_READ_BIT,
                        VK10.VK_ACCESS_SHADER_WRITE_BIT,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
                );
                recordDispatchStage(dispatchStageNanos, DispatchCpuStage.TRACE_TO_GENERAL, commandStageStart);
                if (captureReadback) {
                    commandStageStart = profileDispatch ? System.nanoTime() : 0L;
                    recordFrameReadback(
                            commandBuffer,
                            commandStack,
                            dispatchOutputImage,
                            dispatchFrameSlot.readbackBuffer()
                    );
                    recordDispatchStage(dispatchStageNanos, DispatchCpuStage.READBACK_COMMAND, commandStageStart);
                }
                if (captureGBuffer) {
                    recordDiagnosticGBufferReadback(
                            commandBuffer,
                            commandStack,
                            dispatchFrameSlot.diagnosticGBuffer(),
                            dispatchFrameSlot.diagnosticGBufferReadback()
                    );
                }
                    },
                    submissionSignalSemaphore
            );
            if (profileDispatch) {
                dispatchStageNanos[DispatchCpuStage.COMMAND_POOL_ACQUIRE.ordinal()] =
                        submission.commandPoolAcquireWaitNanos();
                dispatchStageNanos[DispatchCpuStage.COMMAND_RECORD.ordinal()] = submission.commandRecordNanos();
                dispatchStageNanos[DispatchCpuStage.QUEUE_LOCK_WAIT.ordinal()] = submission.queueLockWaitNanos();
                dispatchStageNanos[DispatchCpuStage.VK_QUEUE_SUBMIT.ordinal()] = submission.vkQueueSubmitNanos();
                long knownRecordNanos = 0L;
                for (DispatchCpuStage stage : DispatchCpuStage.commandRecordingStages()) {
                    knownRecordNanos += dispatchStageNanos[stage.ordinal()];
                }
                dispatchStageNanos[DispatchCpuStage.COMMAND_WRAPPER_AND_SUBMIT.ordinal()] =
                        Math.max(0L, System.nanoTime() - dispatchStart - knownRecordNanos);
            }
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            dispatchFrameSlot.abortWrite();
            RtGBufferCaptureRequests.restore(gBufferCaptureReason);
            closeSuppressing(ex, signalSemaphore);
            throw ex;
        }
        if (uploadDynamicScene) {
            dispatchFrameSlot.dynamicSceneRevision(dispatchDynamicScene.revision(), frameState.sequence());
            if (dispatchFrameSlot.dynamicSceneUploadRecorded()) {
                dispatchFrameSlot.commitDynamicSceneUpload();
            }
            if (dispatchFrameSlot.dynamicSceneUploadRecorded()) {
            dynamicSceneUploads++;
            }
        }
        dispatchFrameSlot.imageLayout(captureReadback
                ? VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL
                : VK10.VK_IMAGE_LAYOUT_GENERAL);
        dispatchFrameSlot.traceImageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);

        long dispatchOrdinal = frameDispatches + 1L;
        PendingFrameSubmission pendingFrame = new PendingFrameSubmission(
                submission,
                dispatchFrameSlot,
                frameState.sequence(),
                causality,
                boundSectionKeys,
                boundSectionContentRevisions,
                boundViewState,
                dispatchOrdinal,
                dispatchOutputImage,
                captureReadback,
                captureGBuffer,
                gBufferCaptureReason,
                signalSemaphore,
                dispatchStart,
                observedFrameStates,
                activeDescriptorGeneration,
                dispatchDynamicScene.revision(),
                boundTlasDynamicSceneRevision
        );
        try {
            pendingFrameSubmissions.addLast(pendingFrame);
            asyncFrameSubmissions++;
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            submission.close();
            dispatchFrameSlot.abortWrite();
            closeSuppressing(ex, signalSemaphore);
            throw ex;
        }
        frameDispatches = dispatchOrdinal;
        diagnostics.edges().edge(
                "frameSubmitted",
                "dispatchOrdinal=" + dispatchOrdinal
                        + ", frameSequence=" + frameState.sequence()
                        + ", descriptorGeneration=" + activeDescriptorGeneration
                        + ", sections=" + boundSectionKeys.size()
                        + ", pendingFrames=" + pendingFrameSubmissions.size()
        );
        latestDispatchedDynamicSceneRevision = dispatchDynamicScene.revision();
        recordDispatchDecision(frameState.sequence(), true, "pipeline", "submitted");
        signalSemaphore = null;
        if (!captureReadback && frameReadbackEnabled) {
            skippedReadbackIntervalFrames++;
        }
        recordFrameDispatchTelemetry(System.nanoTime() - dispatchStart);
        if (profileDispatch) {
            long accounted = 0L;
            for (DispatchCpuStage stage : DispatchCpuStage.values()) {
                if (stage != DispatchCpuStage.BOOKKEEPING) {
                    accounted += dispatchStageNanos[stage.ordinal()];
                }
            }
            dispatchStageNanos[DispatchCpuStage.BOOKKEEPING.ordinal()] =
                    Math.max(0L, System.nanoTime() - dispatchStart
                            - (accounted - dispatchStageNanos[DispatchCpuStage.RESOURCE_PREP.ordinal()]));
            recordDispatchCpuWindow(dispatchStageNanos);
        }
        return lastFrameReadback;
    }

    private static void recordDispatchStage(long[] stages, DispatchCpuStage stage, long startNanos) {
        if (stages != null) {
            stages[stage.ordinal()] += System.nanoTime() - startNanos;
        }
    }

    private void recordDispatchCpuWindow(long[] stages) {
        long now = System.nanoTime();
        if (dispatchCpuWindowStartNanos == 0L) {
            dispatchCpuWindowStartNanos = now;
        }
        dispatchCpuWindowSamples++;
        for (DispatchCpuStage stage : DispatchCpuStage.values()) {
            dispatchCpuWindowNanos[stage.ordinal()] += stages[stage.ordinal()];
        }
        if (now - dispatchCpuWindowStartNanos < 1_000_000_000L) {
            return;
        }
        StringBuilder details = new StringBuilder("samples=").append(dispatchCpuWindowSamples).append(", micros={");
        for (DispatchCpuStage stage : DispatchCpuStage.values()) {
            if (stage.ordinal() > 0) {
                details.append(',');
            }
            details.append(stage.logName).append('=').append(dispatchCpuWindowNanos[stage.ordinal()] / 1_000L);
        }
        details.append('}');
        diagnostics.builds().aggregate("rtDispatchCpu", details.toString());
        dispatchCpuWindowStartNanos = now;
        dispatchCpuWindowSamples = 0L;
        java.util.Arrays.fill(dispatchCpuWindowNanos, 0L);
    }

    private enum DispatchCpuStage {
        RESOURCE_PREP("resourcePrep"),
        FRAME_UNIFORM("frameUniform"),
        DYNAMIC_SCENE_PACK("dynamicScenePack"),
        DYNAMIC_SCENE_COMMANDS("dynamicSceneCommands"),
        PRE_TRACE_BARRIERS("preTraceBarriers"),
        TRACE_COMMAND("traceCommand"),
        TRACE_TO_TRANSFER("traceToTransfer"),
        OUTPUT_TO_TRANSFER("outputToTransfer"),
        IMAGE_BLIT("imageBlit"),
        OUTPUT_TO_GENERAL("outputToGeneral"),
        TRACE_TO_GENERAL("traceToGeneral"),
        READBACK_COMMAND("readbackCommand"),
        COMMAND_POOL_ACQUIRE("commandPoolAcquire"),
        COMMAND_RECORD("commandRecord"),
        QUEUE_LOCK_WAIT("queueLockWait"),
        VK_QUEUE_SUBMIT("vkQueueSubmit"),
        COMMAND_WRAPPER_AND_SUBMIT("commandWrapperAndSubmit"),
        BOOKKEEPING("bookkeeping");

        private static final DispatchCpuStage[] COMMAND_RECORDING = {
                FRAME_UNIFORM,
                DYNAMIC_SCENE_PACK,
                DYNAMIC_SCENE_COMMANDS,
                PRE_TRACE_BARRIERS,
                TRACE_COMMAND,
                TRACE_TO_TRANSFER,
                OUTPUT_TO_TRANSFER,
                IMAGE_BLIT,
                OUTPUT_TO_GENERAL,
                TRACE_TO_GENERAL,
                READBACK_COMMAND
        };
        private final String logName;

        DispatchCpuStage(String logName) {
            this.logName = logName;
        }

        static DispatchCpuStage[] commandRecordingStages() {
            return COMMAND_RECORDING;
        }
    }

    public synchronized RtCore.NativeDispatchDecision nativeDispatchDecision() {
        return latestDispatchDecision;
    }

    public synchronized long activeDescriptorGeneration() {
        return activeDescriptorGeneration;
    }

    public synchronized long latestDynamicSceneRevision() {
        return latestDynamicSceneRevision;
    }

    public synchronized long latestDispatchedDynamicSceneRevision() {
        return latestDispatchedDynamicSceneRevision;
    }

    /** Diagnostic-only exact progress for one immutable section content generation. */
    public synchronized RtCore.FrameGenerationProgress sectionFrameProgress(
            SectionKey key,
            long contentRevision
    ) {
        Objects.requireNonNull(key, "key");
        if (contentRevision < 0L) {
            return RtCore.FrameGenerationProgress.unavailable();
        }
        long dispatched = -1L;
        for (PendingFrameSubmission pending : pendingFrameSubmissions) {
            Long revision = pending.sectionContentRevisions.get(key);
            if (revision != null && revision == contentRevision) {
                dispatched = Math.max(dispatched, pending.frameStateSequence());
            }
        }
        long completed = frameSequenceForSection(latestCompletedSharedFrameState, key, contentRevision);
        long presented = frameSequenceForSection(presentedSharedFrameState, key, contentRevision);
        if (completed >= 0L) {
            dispatched = Math.max(dispatched, completed);
        }
        if (presented >= 0L) {
            completed = Math.max(completed, presented);
            dispatched = Math.max(dispatched, presented);
        }
        return new RtCore.FrameGenerationProgress(dispatched, completed, presented, presented);
    }

    /** Diagnostic-only progress for a dynamic scene generation containing an entity. */
    public synchronized RtCore.FrameGenerationProgress dynamicFrameProgress(long sceneRevision) {
        if (sceneRevision < 0L) {
            return RtCore.FrameGenerationProgress.unavailable();
        }
        long dispatched = -1L;
        for (PendingFrameSubmission pending : pendingFrameSubmissions) {
            if (pending.dynamicSceneRevision() >= sceneRevision) {
                dispatched = Math.max(dispatched, pending.frameStateSequence());
            }
        }
        long completed = latestCompletedDynamicSceneRevision >= sceneRevision
                ? latestCompletedFrameStateSequence
                : -1L;
        long presented = presentedFrameSlot != null
                && presentedFrameSlot.dynamicSceneRevision() >= sceneRevision
                ? presentedSharedFrameState.frameStateSequence()
                : -1L;
        if (completed >= 0L) {
            dispatched = Math.max(dispatched, completed);
        }
        if (presented >= 0L) {
            completed = Math.max(completed, presented);
            dispatched = Math.max(dispatched, presented);
        }
        return new RtCore.FrameGenerationProgress(dispatched, completed, presented, presented);
    }

    private static long frameSequenceForSection(
            RtCore.SharedFrameState state,
            SectionKey key,
            long contentRevision
    ) {
        if (!state.available()) {
            return -1L;
        }
        Long revision = state.sectionContentRevisions().get(key);
        return revision != null && revision == contentRevision ? state.frameStateSequence() : -1L;
    }

    public synchronized long latestCompletedDynamicSceneRevision() {
        pollPendingFrameSubmissionsForActiveFrame();
        return latestCompletedDynamicSceneRevision;
    }

    public synchronized void recordExternalDispatchDecision(long frameStateSequence, String stage, String reason) {
        recordDispatchDecision(frameStateSequence, false, stage, reason);
    }

    private void recordDispatchDecision(long frameStateSequence, boolean dispatched, String stage, String reason) {
        diagnostics.causality().frameReason(
                dispatched ? RtCausalitySink.Stage.GPU_DISPATCH : RtCausalitySink.Stage.FRAME_REJECTED,
                frameStateSequence,
                latestCompletedFrameStateSequence,
                pendingFrameSubmissions.size(),
                RtCausalitySink.dispatchReason(reason)
        );
        if (!TAKEOVER_FLIGHT_RECORDER_ENABLED) {
            return;
        }
        PendingFrameWork oldestPending = oldestPendingFrameWork();
        latestDispatchDecision = new RtCore.NativeDispatchDecision(
                frameStateSequence,
                dispatched,
                stage,
                reason,
                pendingFrameSubmissions.size(),
                frameSlots.length,
                maxPendingFrameSubmissions,
                frameDispatches,
                latestCompletedFrameStateSequence,
                oldestPending == null ? -1L : oldestPending.frameStateSequence(),
                observedFrameStates,
                skippedPresentationGateFrames,
                skippedUnavailableFrameStates,
                skippedIntervalFrames,
                skippedPendingAsyncFrames,
                skippedNoFrameSlots
        );
    }

    private DynamicRenderScene resolveDynamicSceneForDispatch(DynamicRenderScene dynamicScene) {
        rememberDynamicSceneUpdate(dynamicScene);
        return latestDynamicScene;
    }

    private void rememberDynamicSceneUpdate(DynamicRenderScene dynamicScene) {
        if (!dynamicScene.hasSceneUpdate()) {
            return;
        }
        if (dynamicScene.revision() != latestDynamicSceneRevision) {
            dynamicSceneRevisionChanges++;
        }
        latestDynamicScene = dynamicScene;
        latestDynamicSceneRevision = dynamicScene.revision();
        latestDynamicSceneElements = dynamicScene.totalElements();
    }

    public synchronized RtFrameSnapshot latestFrameSnapshot() {
        pollPendingFrameSubmissionsForActiveFrame();
        return lastFrameReadback;
    }

    /** Queues exactly one diagnostic readback; normal frame dispatches remain GPU-only. */
    public synchronized boolean requestGBufferCapture() {
        if (!diagnosticGBufferEnabled || closed) {
            return false;
        }
        return RtGBufferCaptureRequests.request("explicitApiRequest");
    }

    public synchronized RtGBufferSnapshot latestGBufferSnapshot() {
        pollPendingFrameSubmissionsForActiveFrame();
        return lastGBufferReadback;
    }

    public synchronized long latestSharedFrameSequence() {
        pollPendingFrameSubmissionsForActiveFrame();
        RtGpuImage sharedImage = latestCompletedFrameSlot == null
                ? null
                : latestCompletedFrameSlot.outputImage();
        if (!sharedFrameAvailable(
                closed,
                pendingWritesImage(sharedImage),
                latestCompletedFrameStateSequence,
                sharedImage != null
        )) {
            return -1L;
        }
        return latestCompletedFrameStateSequence;
    }

    public synchronized Set<SectionKey> latestSharedFrameSectionKeys() {
        pollPendingFrameSubmissionsForActiveFrame();
        return latestCompletedFrameSectionKeys;
    }

    public synchronized RtCore.SharedFrameState latestSharedFrameState() {
        pollPendingFrameSubmissionsForActiveFrame();
        RtGpuImage sharedImage = latestCompletedFrameSlot == null
                ? null
                : latestCompletedFrameSlot.outputImage();
        if (!sharedFrameAvailable(
                closed,
                pendingWritesImage(sharedImage),
                latestCompletedFrameStateSequence,
                sharedImage != null
        )) {
            return presentedSharedFrameState.available()
                    ? presentedSharedFrameState
                    : RtCore.SharedFrameState.unavailable();
        }
        return latestCompletedSharedFrameState;
    }

    public synchronized DirectCopySource completedOutputForMinecraftPresentation(long requiredFrameStateSequence) {
        if (requiredFrameStateSequence < 0L) {
            throw new IllegalArgumentException("requiredFrameStateSequence must not be negative");
        }
        pollPendingFrameSubmissionsForActiveFrame();
        FrameSlot slot = latestCompletedFrameSlot;
        if (closed || slot == null || latestCompletedFrameStateSequence != requiredFrameStateSequence) {
            return null;
        }
        return directCopySource(slot, requiredFrameStateSequence);
    }

    /**
     * Returns the slot protected by presentation ownership, not the newest
     * completed slot. The renderer may keep producing later incomplete scene
     * generations while this image remains the only valid visual front.
     */
    public synchronized DirectCopySource presentedOutputForMinecraftPresentation() {
        FrameSlot slot = presentedFrameSlot;
        if (closed || slot == null || slot.completedFrameStateSequence() < 0L) {
            return completedOutputForRetainedMinecraftPresentation();
        }
        return directCopySource(slot, slot.completedFrameStateSequence());
    }

    private DirectCopySource completedOutputForRetainedMinecraftPresentation() {
        FrameSlot slot = latestCompletedFrameSlot;
        RtGpuImage image = slot == null ? null : slot.outputImage();
        if (closed
                || slot == null
                || latestCompletedFrameStateSequence < 0L
                || pendingWritesImage(image)) {
            return null;
        }
        return directCopySource(slot, latestCompletedFrameStateSequence);
    }

    private static DirectCopySource directCopySource(FrameSlot slot, long frameStateSequence) {
        int layout = slot.imageLayout();
        if (layout != VK10.VK_IMAGE_LAYOUT_GENERAL && layout != VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
            throw new IllegalStateException("completed RT output is not in GENERAL layout: "
                    + imageLayoutName(layout));
        }
        return new DirectCopySource(frameStateSequence, slot.outputImage(), layout);
    }

    public synchronized boolean deferMinecraftVulkanPresentation(long requiredFrameStateSequence) {
        if (requiredFrameStateSequence < 0L) {
            throw new IllegalArgumentException("requiredFrameStateSequence must not be negative");
        }
        pollPendingFrameSubmissionsForActiveFrame();
        FrameSlot slot = latestCompletedFrameSlot;
        if (closed || slot == null || latestCompletedFrameStateSequence != requiredFrameStateSequence) {
            return false;
        }
        FrameSlot previousDeferred = deferredMinecraftPresentationSlot;
        if (previousDeferred == slot) {
            return true;
        }
        deferredMinecraftPresentationSlot = slot;
        releaseDeferredMinecraftPresentationSlot(previousDeferred);
        return true;
    }

    public synchronized void discardDeferredMinecraftVulkanPresentation() {
        FrameSlot deferred = deferredMinecraftPresentationSlot;
        deferredMinecraftPresentationSlot = null;
        releaseDeferredMinecraftPresentationSlot(deferred);
    }

    public record DirectCopySource(long frameStateSequence, RtGpuImage image, int layout) {
        public DirectCopySource {
            if (frameStateSequence < 0L) {
                throw new IllegalArgumentException("direct-copy frame sequence must not be negative");
            }
            Objects.requireNonNull(image, "image");
            if (layout != VK10.VK_IMAGE_LAYOUT_GENERAL && layout != VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
                throw new IllegalArgumentException("direct-copy source must be GENERAL or TRANSFER_SRC_OPTIMAL");
            }
        }
    }

    public synchronized RtCore.SharedFrameImage exportLatestSharedFrameImage() {
        pollPendingFrameSubmissionsForActiveFrame();
        FrameSlot sharedFrameSlot = latestCompletedFrameSlot;
        RtGpuImage sharedImage = sharedFrameSlot == null ? null : sharedFrameSlot.outputImage();
        if (!sharedFrameAvailable(
                closed,
                pendingWritesImage(sharedImage),
                latestCompletedFrameStateSequence,
                sharedImage != null && sharedImage.exportableWin32Memory()
        )) {
            return null;
        }
        reserveSharedFrameForPresentation(sharedFrameSlot);
        long handle = sharedImage.sharedWin32MemoryHandle();
        long syncHandle = detachLatestSharedFrameSignalHandle();
        int syncHandleType = sharedFrameSyncHandleType(
                syncHandle,
                latestSharedFrameSignalSemaphore == null ? 0 : latestSharedFrameSignalSemaphore.handleType()
        );
        try {
            return new RtCore.SharedFrameImage(
                    latestCompletedFrameStateSequence,
                    latestCompletedSharedFrameState.causality(),
                    sharedImage.width(),
                    sharedImage.height(),
                    sharedImage.format(),
                    VulkanWin32ExternalMemoryProbe.GL_RGBA8_INTERNAL_FORMAT,
                    sharedImage.image(),
                    sharedImage.memory(),
                    sharedImage.allocationSize(),
                    sharedImage.memoryTypeIndex(),
                    sharedImage.dedicatedAllocation(),
                    handle,
                    syncHandle,
                    syncHandleType
            );
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            if (syncHandle != 0L) {
                Win32HandleSupport.close(syncHandle);
            }
            throw ex;
        }
    }

    public synchronized RtCore.SharedFrameImage exportSharedFrameImage(long requiredFrameStateSequence) {
        if (requiredFrameStateSequence < 0L) {
            throw new IllegalArgumentException("requiredFrameStateSequence must not be negative");
        }
        pollPendingFrameSubmissionsForActiveFrame();
        if (latestCompletedFrameStateSequence != requiredFrameStateSequence) {
            return null;
        }
        return exportLatestSharedFrameImage();
    }

    public synchronized boolean acknowledgeSharedFramePresented(long frameStateSequence, long vulkanImage) {
        if (frameStateSequence < 0L) {
            throw new IllegalArgumentException("frameStateSequence must not be negative");
        }
        if (vulkanImage == 0L) {
            throw new IllegalArgumentException("vulkanImage must not be null");
        }
        pollPendingFrameSubmissionsForActiveFrame();

        FrameSlot acknowledged = findCompletedFrameSlot(frameStateSequence, vulkanImage);
        if (acknowledged == null) {
            sharedFramePresentationAcknowledgementRejects++;
            return false;
        }
        if (exportedSharedFrameSlot == acknowledged) {
            exportedSharedFrameSlot = null;
        }
        if (presentedFrameSlot == acknowledged) {
            if (deferredMinecraftPresentationSlot == acknowledged) {
                deferredMinecraftPresentationSlot = null;
            }
            publishPresentedSharedFrameState(acknowledged, frameStateSequence);
            sharedFramePresentationAcknowledgements++;
            return true;
        }

        FrameSlot previousPresented = presentedFrameSlot;
        FrameSlot previousDeferred = deferredMinecraftPresentationSlot;
        if (previousDeferred == acknowledged) {
            deferredMinecraftPresentationSlot = null;
        }
        acknowledged.markPresented(frameStateSequence);
        presentedFrameSlot = acknowledged;
        publishPresentedSharedFrameState(acknowledged, frameStateSequence);
        if (previousPresented != null) {
            previousPresented.releasePresentation(previousPresented == latestCompletedFrameSlot);
        }
        releaseDeferredMinecraftPresentationSlot(previousDeferred);
        closeRetiredFrameSlotRingsExceptPresented();
        sharedFramePresentationAcknowledgements++;
        return true;
    }

    public synchronized RtCore.RuntimeActivity runtimeActivity() {
        pollPendingFrameSubmissionsForActiveFrame();
        PendingFrameWork oldestPendingFrame = oldestPendingFrameWork();
        return new RtCore.RuntimeActivity(
                frameDispatches,
                frameReadbacks,
                lastFrameReadback == null ? -1L : lastFrameReadback.frameStateSequence(),
                oldestPendingFrame != null,
                oldestPendingFrame == null ? -1L : oldestPendingFrame.frameStateSequence(),
                oldestPendingFrame == null ? 0L : pendingFrameAgeMillis(oldestPendingFrame, System.nanoTime()),
                oldestPendingFrame == null ? 0L : oldestPendingFrame.polls(),
                oldestPendingFrame == null ? 0L : observedFrameStates - oldestPendingFrame.observedFrameStatesAtSubmit(),
                latestCompletedFrameDispatch,
                latestCompletedFrameStateSequence
        );
    }

    synchronized void waitForPendingFrameSubmission() {
        pollPendingFrameSubmissions(true);
    }

    private void ensureFrameOutputResources(RendererFrameState frameState) {
        FrameOutputExtent desiredExtent = frameOutputConfig.resolve(frameState);
        if (frameOutputResourcesMatch(desiredExtent)) {
            return;
        }

        /*
         * Reallocating the exportable storage image must wait for any command buffer
         * still using the old image. The common same-size path must stay asynchronous;
         * waiting there serialized every visible RT frame on the render thread.
         */
        pollPendingFrameSubmissions(true);
        if (frameOutputResourcesMatch(desiredExtent)) {
            return;
        }

        FrameSlot[] nextFrameSlots = null;
        try {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                nextFrameSlots = createFrameSlots(
                        stack,
                        physicalDevice,
                        device,
                        allocator,
                        externalOutputExportEnabled,
                        externalOutputDedicatedAllocation,
                        frameReadbackEnabled,
                        diagnosticGBufferEnabled,
                        frameSlotDescriptorSets(),
                        boundTopLevelAccelerationStructure,
                        boundDynamicTopLevelAccelerationStructure,
                        boundSceneMaterialTable,
                        frameUniformBuffer,
                        desiredExtent,
                        frameOutputConfig.primaryRayUpscaleFactor(),
                        activeDescriptorGeneration,
                        diagnostics
                );
            }

            FrameSlot[] previousFrameSlots = replaceFrameSlots(nextFrameSlots);
            lastFrameReadback = null;
            latestCompletedFrameSlot = null;
            latestCompletedFrameStateSequence = -1L;
            latestCompletedFrameSectionKeys = PackedSectionMembership.empty();
            latestCompletedFrameSectionContentRevisions = SectionRevisionSnapshot.empty();
            latestCompletedFrameViewState = RendererViewState.allResident();
            latestCompletedSharedFrameState = RtCore.SharedFrameState.unavailable();
            latestCompletedFrameDispatch = 0L;
            closeLatestSharedFrameSignalSemaphore();
            outputResourceReallocations++;
            nextFrameSlots = null;

            if (containsFrameSlot(previousFrameSlots, presentedFrameSlot)
                    || containsFrameSlot(previousFrameSlots, exportedSharedFrameSlot)) {
                retiredFrameSlotRings.add(previousFrameSlots);
            } else {
                closeReplacedFrameSlots(previousFrameSlots);
            }
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            FrameSlot[] abandonedFrameSlots = nextFrameSlots;
            closeSuppressing(ex, () -> closeFrameSlots(abandonedFrameSlots));
            throw ex;
        }
    }

    private boolean frameOutputResourcesMatch(FrameOutputExtent desiredExtent) {
        FrameOutputExtent desiredTraceExtent = primaryRayTraceExtent(
                desiredExtent,
                frameOutputConfig.primaryRayUpscaleFactor()
        );
        for (FrameSlot frameSlot : frameSlots) {
            if (frameSlot.outputImage().width() != desiredExtent.width()
                    || frameSlot.outputImage().height() != desiredExtent.height()
                    || frameSlot.traceImage().width() != desiredTraceExtent.width()
                    || frameSlot.traceImage().height() != desiredTraceExtent.height()) {
                return false;
            }
        }
        return true;
    }

    private FrameSlot acquireFrameSlotForDispatch() {
        for (int offset = 0; offset < frameSlots.length; offset++) {
            int index = (nextFrameSlotIndex + offset) % frameSlots.length;
            FrameSlot frameSlot = frameSlots[index];
            if (!frameSlot.writable()) {
                continue;
            }
            nextFrameSlotIndex = (index + 1) % frameSlots.length;
            return frameSlot;
        }
        return null;
    }

    private boolean hasWritableFrameSlot() {
        for (FrameSlot frameSlot : frameSlots) {
            if (frameSlot.writable()) {
                return true;
            }
        }
        return false;
    }

    private boolean canStageDescriptorGeneration() {
        for (FrameSlot frameSlot : frameSlots) {
            if (!frameSlot.hasStageableDescriptorSet()) {
                return false;
            }
        }
        return true;
    }

    private int ensureFrameSlotDescriptors(MemoryStack stack, FrameSlot frameSlot) {
        int descriptorIndex = frameSlot.descriptorIndexForGeneration(activeDescriptorGeneration);
        if (descriptorIndex >= 0) {
            return descriptorIndex;
        }
        descriptorIndex = frameSlot.stageableDescriptorIndex();
        updateSceneDescriptors(
                stack,
                device,
                frameSlot.descriptorSet(descriptorIndex),
                boundTopLevelAccelerationStructure,
                boundDynamicTopLevelAccelerationStructure,
                boundSceneMaterialTable,
                frameSlot.hasDiagnosticGBuffer() ? frameSlot.diagnosticGBuffer() : null
        );
        diagnostics.materials().descriptorSetWritten(
                activeDescriptorGeneration,
                descriptorIndex,
                frameSlot.descriptorSet(descriptorIndex),
                boundTopLevelAccelerationStructure,
                boundDynamicTopLevelAccelerationStructure,
                boundSceneMaterialTable.sectionRecordBuffer(),
                boundSceneMaterialTable.sectionRecordBufferBytes(),
                boundSceneMaterialTable.faceRecordBuffer(),
                boundSceneMaterialTable.faceRecordBufferBytes(),
                boundSceneMaterialTable.textureRecordBuffer(),
                boundSceneMaterialTable.textureRecordBufferBytes(),
                boundSceneMaterialTable.texturePixelBuffer(),
                boundSceneMaterialTable.texturePixelBufferBytes()
        );
        frameSlot.descriptorGeneration(descriptorIndex, activeDescriptorGeneration);
        frameSlotDescriptorRefreshes++;
        return descriptorIndex;
    }

    private FrameSlot[] replaceFrameSlots(FrameSlot[] nextFrameSlots) {
        FrameSlot[] previousFrameSlots = frameSlots;
        frameSlots = validateFrameSlots(nextFrameSlots);
        nextFrameSlotIndex = 0;
        return previousFrameSlots;
    }

    private long[] frameSlotDescriptorSets() {
        long[] descriptorSets = new long[descriptorSetCountForFrameSlots(frameSlots.length)];
        int descriptorSetIndex = 0;
        for (FrameSlot frameSlot : frameSlots) {
            for (int index = 0; index < frameSlot.descriptorSetCount(); index++) {
                descriptorSets[descriptorSetIndex++] = frameSlot.descriptorSet(index);
            }
        }
        return descriptorSets;
    }

    private void closeReplacedFrameSlots(FrameSlot[] replacedFrameSlots) {
        for (FrameSlot frameSlot : replacedFrameSlots) {
            try {
                frameSlot.close();
            } catch (Exception ex) {
                outputResourceCleanupFailures++;
                lastOutputResourceCleanupFailure =
                        "rtFrameSlot[" + frameSlot.index() + "]: "
                                + ex.getClass().getSimpleName()
                                + ": "
                                + ex.getMessage();
            }
        }
    }

    private FrameSlot findCompletedFrameSlot(long frameStateSequence, long vulkanImage) {
        FrameSlot found = findCompletedFrameSlot(frameSlots, frameStateSequence, vulkanImage);
        if (found != null) {
            return found;
        }
        for (FrameSlot[] retiredRing : retiredFrameSlotRings) {
            found = findCompletedFrameSlot(retiredRing, frameStateSequence, vulkanImage);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private void reserveSharedFrameForPresentation(FrameSlot sharedFrameSlot) {
        if (sharedFrameSlot == null || sharedFrameSlot != latestCompletedFrameSlot) {
            throw new IllegalStateException("shared frame export must reserve the current completed slot");
        }
        FrameSlot previousExport = exportedSharedFrameSlot;
        if (previousExport != null
                && previousExport != sharedFrameSlot
                && previousExport != presentedFrameSlot
                && previousExport != latestCompletedFrameSlot) {
            previousExport.releaseCompleted();
        }
        exportedSharedFrameSlot = sharedFrameSlot;
    }

    private void releaseDeferredMinecraftPresentationSlot(FrameSlot deferred) {
        if (deferred == null
                || deferred == latestCompletedFrameSlot
                || deferred == presentedFrameSlot
                || deferred == exportedSharedFrameSlot) {
            return;
        }
        deferred.releaseCompleted();
    }

    static boolean retainsCompletedFrameForSharedPresentation(
            boolean isPresentedFrame,
            boolean isExportedForPresentation
    ) {
        return isPresentedFrame || isExportedForPresentation;
    }

    private static FrameSlot findCompletedFrameSlot(
            FrameSlot[] slots,
            long frameStateSequence,
            long vulkanImage
    ) {
        for (FrameSlot slot : slots) {
            if (slot.matchesCompletedFrame(frameStateSequence, vulkanImage)) {
                return slot;
            }
        }
        return null;
    }

    private void closeRetiredFrameSlotRingsExceptPresented() {
        for (int index = retiredFrameSlotRings.size() - 1; index >= 0; index--) {
            FrameSlot[] retiredRing = retiredFrameSlotRings.get(index);
            if (containsFrameSlot(retiredRing, presentedFrameSlot)
                    || containsFrameSlot(retiredRing, exportedSharedFrameSlot)) {
                continue;
            }
            closeReplacedFrameSlots(retiredRing);
            retiredFrameSlotRings.remove(index);
            retiredFrameSlotRingsClosed++;
        }
    }

    private static boolean containsFrameSlot(FrameSlot[] slots, FrameSlot candidate) {
        if (candidate == null) {
            return false;
        }
        for (FrameSlot slot : slots) {
            if (slot == candidate) {
                return true;
            }
        }
        return false;
    }

    private static void closeFrameSlots(FrameSlot[] frameSlots) {
        if (frameSlots == null) {
            return;
        }
        RuntimeException firstFailure = null;
        for (FrameSlot frameSlot : frameSlots) {
            if (frameSlot == null) {
                continue;
            }
            try {
                frameSlot.close();
            } catch (RuntimeException ex) {
                if (firstFailure == null) {
                    firstFailure = ex;
                } else {
                    firstFailure.addSuppressed(ex);
                }
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
    }

    public String summary(String name) {
        PendingFrameWork oldestPendingFrame = oldestPendingFrameWork();
        return name
                + "{pipeline=0x" + Long.toHexString(pipeline)
                + ", layout=0x" + Long.toHexString(pipelineLayout)
                + ", recursionDepth=" + recursionDepth
                + ", groups=" + GROUP_COUNT
                + ", sbtStride=" + shaderBindingTableLayout.strideBytes()
                + ", sbtBytes=" + shaderBindingTableLayout.totalBytes()
                + ", sbtBaseOffset=" + shaderBindingTableBaseOffsetBytes
                + ", raygenOffset=" + shaderBindingTableLayout.raygen().offsetBytes()
                + ", missOffset=" + shaderBindingTableLayout.miss().offsetBytes()
                + ", hitOffset=" + shaderBindingTableLayout.hit().offsetBytes()
                + ", frameSlots=" + frameSlotsSummary()
                + ", nextFrameSlotIndex=" + nextFrameSlotIndex
                + ", activeDescriptorGeneration=" + activeDescriptorGeneration
                + ", frameSlotDescriptorRefreshes=" + frameSlotDescriptorRefreshes
                + ", pendingFrameSlotIndex=" + pendingFrameSlotIndex(oldestPendingFrame)
                + ", tlasDescriptor=0x" + Long.toHexString(boundTopLevelAccelerationStructure)
                + ", bootstrapDispatches=" + bootstrapDispatches
                + ", bootstrapDispatch=" + bootstrapDispatchWidth + "x" + bootstrapDispatchHeight
                + ", frameDispatches=" + frameDispatches
                + ", observedFrameStates=" + observedFrameStates
                + ", skippedPresentationGateFrames=" + skippedPresentationGateFrames
                + ", skippedUnavailableFrameStates=" + skippedUnavailableFrameStates
                + ", skippedIntervalFrames=" + skippedIntervalFrames
                + ", skippedPendingAsyncFrames=" + skippedPendingAsyncFrames
                + ", skippedPendingBacklogFrames=" + skippedPendingBacklogFrames
                + ", freshnessCatchUpFrameDispatches=" + freshnessCatchUpFrameDispatches
                + ", frameDispatchInterval=" + frameDispatchInterval
                + ", frameReadbackInterval=" + frameReadbackInterval
                + ", maxPendingFrameSubmissions=" + maxPendingFrameSubmissions
                + ", frameReadbackEnabled=" + frameReadbackEnabled
                + ", frameReadbacks=" + frameReadbacks
                + ", skippedReadbackIntervalFrames=" + skippedReadbackIntervalFrames
                + ", skippedNoFrameSlots=" + skippedNoFrameSlots
                + ", dynamicSceneUploads=" + dynamicSceneUploads
                + ", dynamicSceneRevisionChanges=" + dynamicSceneRevisionChanges
                + ", latestDynamicSceneRevision=" + latestDynamicSceneRevision
                + ", latestDynamicSceneElements=" + latestDynamicSceneElements
                + ", asyncFrameSubmissions=" + asyncFrameSubmissions
                + ", asyncFrameCompletions=" + asyncFrameCompletions
                + ", asyncFramePollsNotReady=" + asyncFramePollsNotReady
                + ", coalescedFrameCompletionPolls=" + coalescedFrameCompletionPolls
                + ", asyncFrameCloseWaits=" + asyncFrameCloseWaits
                + ", pendingFrame=" + (oldestPendingFrame != null)
                + ", pendingFrameCount=" + pendingFrameSubmissions.size()
                + ", pendingFrameSequence=" + (oldestPendingFrame == null
                ? -1L
                : oldestPendingFrame.frameStateSequence())
                + ", pendingFrameAgeMillis=" + (oldestPendingFrame == null
                ? 0L
                : pendingFrameAgeMillis(oldestPendingFrame, System.nanoTime()))
                + ", pendingFramePolls=" + (oldestPendingFrame == null ? 0L : oldestPendingFrame.polls())
                + ", pendingFrameObservedLag=" + (oldestPendingFrame == null
                ? 0L
                : observedFrameStates - oldestPendingFrame.observedFrameStatesAtSubmit())
                + ", lastPendingFramePolls=" + lastPendingFramePolls
                + ", maxPendingFramePolls=" + maxPendingFramePolls
                + ", lastPendingFrameAgeMillis=" + lastPendingFrameAgeMillis
                + ", maxPendingFrameAgeMillis=" + maxPendingFrameAgeMillis
                + ", frameDispatchRequiresPresentationEligibility=" + frameDispatchRequiresPresentationEligibility
                + ", outputResourceReallocations=" + outputResourceReallocations
                + ", outputResourceCleanupFailures=" + outputResourceCleanupFailures
                + ", lastOutputResourceCleanupFailure=" + lastOutputResourceCleanupFailure
                + ", " + frameOutputConfig.summary("frameOutputConfig")
                + ", lastFrameDispatchMillis=" + lastFrameDispatchMillis
                + ", maxFrameDispatchMillis=" + maxFrameDispatchMillis
                + ", totalFrameDispatchMillis=" + totalFrameDispatchMillis
                + ", latestCompletedFrameStateSequence=" + latestCompletedFrameStateSequence
                + ", latestCompletedFrameSlot=" + (latestCompletedFrameSlot == null
                ? -1
                : latestCompletedFrameSlot.index())
                + ", presentedFrameSlot=" + (presentedFrameSlot == null ? -1 : presentedFrameSlot.index())
                + ", presentedFrameSequence=" + (presentedFrameSlot == null
                ? -1L
                : presentedFrameSlot.completedFrameStateSequence())
                + ", presentedSharedFrameStateSequence=" + presentedSharedFrameState.frameStateSequence()
                + ", sharedFramePresentationAcknowledgements=" + sharedFramePresentationAcknowledgements
                + ", sharedFramePresentationAcknowledgementRejects="
                + sharedFramePresentationAcknowledgementRejects
                + ", retiredFrameSlotRings=" + retiredFrameSlotRings.size()
                + ", retiredFrameSlotRingsClosed=" + retiredFrameSlotRingsClosed
                + ", sharedFrameSignalSemaphores=" + sharedFrameSignalSemaphores
                + ", sharedFrameSignalSemaphoresSkippedFenceSatisfied="
                + sharedFrameSignalSemaphoresSkippedFenceSatisfied
                + ", sharedFrameSignalHandlesExported=" + sharedFrameSignalHandlesExported
                + ", sharedFrameSignalHandlesMissing=" + sharedFrameSignalHandlesMissing
                + ", latestSharedFrameImage=" + (latestCompletedFrameSlot == null
                ? "none"
                : "0x" + Long.toHexString(latestCompletedFrameSlot.outputImage().image()))
                + ", lastFrameReadback=" + (lastFrameReadback == null ? "none" : lastFrameReadback.asLogFragment())
                + ", " + bootstrapReadback.summary("bootstrapReadback")
                + ", " + shaderBindingTableBuffer.summary("sbtBuffer")
                + "}";
    }

    private String frameSlotsSummary() {
        StringBuilder summary = new StringBuilder("[");
        for (int index = 0; index < frameSlots.length; index++) {
            if (index > 0) {
                summary.append(',');
            }
            summary.append(frameSlots[index].summary());
        }
        return summary.append(']').toString();
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        presentedSharedFrameState = RtCore.SharedFrameState.unavailable();
        pollPendingFrameSubmissions(true);
        RuntimeException failure = null;
        failure = closeCollecting(failure, this::closeLatestSharedFrameSignalSemaphore);
        VK10.vkDestroyPipeline(device, pipeline, null);
        VK10.vkDestroyPipelineLayout(device, pipelineLayout, null);
        VK10.vkDestroyDescriptorPool(device, descriptorPool, null);
        VK10.vkDestroyDescriptorSetLayout(device, descriptorSetLayout, null);
        failure = closeCollecting(failure, shaderBindingTableBuffer);
        failure = closeCollecting(failure, frameUniformBuffer);
        failure = closeCollecting(failure, () -> closeFrameSlots(frameSlots));
        for (FrameSlot[] retiredFrameSlots : retiredFrameSlotRings) {
            failure = closeCollecting(failure, () -> closeFrameSlots(retiredFrameSlots));
        }
        retiredFrameSlotRings.clear();
        if (failure != null) {
            throw failure;
        }
    }

    private void pollPendingFrameSubmissions(boolean wait) {
        while (!pendingFrameSubmissions.isEmpty()) {
            PendingFrameSubmission pending = pendingFrameSubmissions.peekFirst();
            if (wait) {
                pending.submission().close();
                asyncFrameCloseWaits++;
            } else if (!pending.submission().pollComplete()) {
                asyncFramePollsNotReady++;
                pending.incrementPolls();
                diagnostics.edges().edgeOnce(
                        "frameNotReady:" + pending.dispatchOrdinal(),
                        "framePollNotReady",
                        "dispatchOrdinal=" + pending.dispatchOrdinal()
                                + ", frameSequence=" + pending.frameStateSequence()
                                + ", pendingFrames=" + pendingFrameSubmissions.size()
                );
                long ageMillis = pendingFrameAgeMillis(pending, System.nanoTime());
                lastPendingFrameAgeMillis = ageMillis;
                maxPendingFrameAgeMillis = Math.max(maxPendingFrameAgeMillis, ageMillis);
                maxPendingFramePolls = Math.max(maxPendingFramePolls, pending.polls());
                return;
            }

            pendingFrameSubmissions.removeFirst();
            completePendingFrameSubmission(pending);
        }
    }

    private void pollPendingFrameSubmissionsForActiveFrame() {
        /*
         * Queries made outside acceptFrameUpdate (for example an explicit
         * shared-frame export) retain their previous immediate semantics.  The
         * coalescing contract applies only after the device has named an outer
         * frame epoch.  Readback verification deliberately remains immediate:
         * its small frame ring and CPU-visible capture contract need each
         * completion edge, whereas the production GPU-shared path does not.
         */
        if (frameReadbackEnabled || activeFrameCompletionPollEpoch < 0L) {
            pollPendingFrameSubmissions(false);
            return;
        }
        if (lastCompletionPollEpoch == activeFrameCompletionPollEpoch) {
            coalescedFrameCompletionPolls++;
            return;
        }
        lastCompletionPollEpoch = activeFrameCompletionPollEpoch;
        pollPendingFrameSubmissions(false);
    }

    private PendingFrameWork oldestPendingFrameWork() {
        return pendingFrameSubmissions.peekFirst();
    }

    private void completePendingFrameSubmission(PendingFrameSubmission pending) {
        asyncFrameCompletions++;
        diagnostics.edges().edge(
                "frameCompleted",
                "dispatchOrdinal=" + pending.dispatchOrdinal()
                        + ", frameSequence=" + pending.frameStateSequence()
                        + ", gpuLatencyMs=" + pendingFrameAgeMillis(pending, System.nanoTime())
                        + ", polls=" + pending.polls()
        );
        lastPendingFramePolls = pending.polls();
        FrameSlot completedFrameSlot = pending.frameSlot();
        completedFrameSlot.completeWrite(pending.frameStateSequence());
        FrameSlot previousLatest = latestCompletedFrameSlot;
        if (previousLatest != null
                && previousLatest != presentedFrameSlot
                && previousLatest != exportedSharedFrameSlot
                && previousLatest != deferredMinecraftPresentationSlot) {
            previousLatest.releaseCompleted();
        }
        latestCompletedFrameSlot = completedFrameSlot;
        latestCompletedFrameDispatch = pending.dispatchOrdinal();
        latestCompletedFrameStateSequence = pending.frameStateSequence();
        latestCompletedDynamicSceneRevision = pending.dynamicSceneRevision();
        latestCompletedFrameSectionKeys = pending.sectionKeys;
        latestCompletedFrameSectionContentRevisions = pending.sectionContentRevisions;
        latestCompletedFrameViewState = pending.viewState;
        latestCompletedSharedFrameState = RtCore.SharedFrameState.trustedFrozen(
                pending.frameStateSequence(),
                pending.sectionKeys,
                pending.viewState,
                pending.sectionContentRevisions,
                pending.causality
        );
        replaceLatestSharedFrameSignalSemaphore(pending.signalSemaphore());
        diagnostics.causality().firstFrontFrame(
                "gpuFrameCompleted",
                pending.frameStateSequence(),
                "dispatchOrdinal=" + pending.dispatchOrdinal()
                        + ", gpuLatencyMs=" + pendingFrameAgeMillis(pending, System.nanoTime())
                        + ", sections=" + pending.sectionKeys.size()
        );
        diagnostics.causality().frameCausality(
                RtCausalitySink.Stage.GPU_COMPLETED,
                pending.causality,
                new RendererCausalityEvidence(
                        pending.dynamicSceneRevision(),
                        pending.sectionKeys.size(),
                        RtCausalitySink.Reason.NONE
                )
        );
        if (pending.captureReadback()) {
            frameReadbacks++;
            lastFrameReadback = RtFrameSnapshot.capture(
                    pending.frameSlot().readbackBuffer().readBytes(pending.readbackBytes()),
                    pending.width(),
                    pending.height(),
                    pending.frameStateSequence(),
                    pending.dynamicSceneRevision(),
                    pending.boundTlasDynamicSceneRevision(),
                    RtSceneMaterialTable.missRgba8()
            );
        }
        if (pending.captureGBuffer()) {
            lastGBufferReadback = RtGBufferSnapshot.capture(
                    pending.frameSlot().diagnosticGBufferReadback().readBytes(
                            checkedImageByteSize(
                                    pending.gBufferWidth(),
                                    pending.gBufferHeight(),
                                    DIAGNOSTIC_GBUFFER_BYTES_PER_PIXEL
                            )
                    ),
                    pending.gBufferWidth(),
                    pending.gBufferHeight(),
                    pending.frameStateSequence()
            );
            completedGBufferCaptures++;
            persistGBufferIfConfigured(pending, lastGBufferReadback, lastFrameReadback);
        }
    }

    private void publishPresentedSharedFrameState(FrameSlot acknowledged, long frameStateSequence) {
        if (acknowledged == latestCompletedFrameSlot
                && latestCompletedSharedFrameState.available()
                && latestCompletedSharedFrameState.frameStateSequence() == frameStateSequence) {
            presentedSharedFrameState = latestCompletedSharedFrameState;
        } else if (presentedSharedFrameState.frameStateSequence() != frameStateSequence) {
            /*
             * A retained retired slot may still be replayable after an output
             * resource rotation, but without its immutable coverage identity it
             * must not masquerade as a fresh scene.  The direct-copy hold path
             * can still keep pixels visible; the visual gate will wait for the
             * next fully described GPU completion before promoting new content.
             */
            presentedSharedFrameState = RtCore.SharedFrameState.unavailable();
        }
    }

    private static void persistGBufferIfConfigured(
            PendingFrameSubmission pending,
            RtGBufferSnapshot snapshot,
            RtFrameSnapshot frame
    ) {
        String outputDirectory = System.getProperty(DIAGNOSTIC_GBUFFER_DIRECTORY_PROPERTY, "").trim();
        if (outputDirectory.isEmpty()) {
            return;
        }
        try {
            RtGBufferArtifactWriter.write(
                    java.nio.file.Path.of(outputDirectory),
                    pending.gBufferCaptureReason(),
                    snapshot,
                    frame,
                    pending.dynamicSceneRevision(),
                    pending.boundTlasDynamicSceneRevision(),
                    pending.sectionContentRevisions
            );
        } catch (IOException | RuntimeException failure) {
            top.ceroxe.mcvulkanrt.MCVulkanRT.LOGGER.warn("RT G-buffer artifact write failed", failure);
        }
    }

    private static long pendingFrameAgeMillis(PendingFrameWork pending, long nowNanos) {
        return Math.max(0L, nowNanos - pending.submittedNanos()) / 1_000_000L;
    }

    private boolean shouldSkipFrameDispatchByInterval(long frameStateSequence, boolean presentationEligible) {
        if ((observedFrameStates - 1L) % frameDispatchInterval == 0L) {
            return false;
        }
        if (shouldBypassFrameDispatchInterval(presentationEligible)) {
            return false;
        }
        if (shouldDispatchForPresentationFreshness(
                frameStateSequence,
                latestCompletedFrameStateSequence,
                newestPendingFrameStateSequence(),
                frameDispatchInterval
        )) {
            freshnessCatchUpFrameDispatches++;
            return false;
        }
        return true;
    }

    private long newestPendingFrameStateSequence() {
        long newest = -1L;
        for (PendingFrameSubmission pending : pendingFrameSubmissions) {
            newest = Math.max(newest, pending.frameStateSequence());
        }
        return newest;
    }

    private boolean pendingWritesImage(RtGpuImage image) {
        if (image == null) {
            return false;
        }
        for (PendingFrameSubmission pending : pendingFrameSubmissions) {
            if (pending.outputImage() == image) {
                return true;
            }
        }
        return false;
    }

    private static int pendingFrameSlotIndex(PendingFrameWork pendingFrame) {
        if (pendingFrame instanceof PendingFrameSubmission submission) {
            return submission.frameSlot().index();
        }
        return -1;
    }

    static boolean sharedFrameAvailable(
            boolean closed,
            boolean pendingWritesSharedImage,
            long latestCompletedFrameStateSequence,
            boolean sharedImageExportable
    ) {
        return !closed
                && !pendingWritesSharedImage
                && latestCompletedFrameStateSequence >= 0L
                && sharedImageExportable;
    }

    static PackedSectionMembership snapshotFrameSectionKeys(Set<SectionKey> sectionKeys) {
        return PackedSectionMembership.copyOf(Objects.requireNonNull(sectionKeys, "sectionKeys"));
    }

    static int sharedFrameSyncHandleType(long syncHandle, int exportedSemaphoreHandleType) {
        if (syncHandle == 0L) {
            return 0;
        }
        if (exportedSemaphoreHandleType == 0) {
            throw new IllegalArgumentException("exported semaphore handle type must be set when sync handle is present");
        }
        return exportedSemaphoreHandleType;
    }

    private VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore createSharedFrameSignalSemaphore(RtGpuImage outputImage) {
        if (!outputImage.exportableWin32Memory()) {
            return null;
        }
        if (!externalFrameSemaphoreEnabled()) {
            sharedFrameSignalSemaphoresSkippedFenceSatisfied++;
            return null;
        }
        VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore signalSemaphore =
                VulkanWin32ExternalSemaphoreProbe.exportSemaphore(device);
        sharedFrameSignalSemaphores++;
        return signalSemaphore;
    }

    private long detachLatestSharedFrameSignalHandle() {
        if (latestSharedFrameSignalSemaphore == null) {
            sharedFrameSignalHandlesMissing++;
            return 0L;
        }
        long handle = latestSharedFrameSignalSemaphore.detachWin32Handle();
        if (handle == 0L) {
            sharedFrameSignalHandlesMissing++;
        } else {
            sharedFrameSignalHandlesExported++;
        }
        return handle;
    }

    private void replaceLatestSharedFrameSignalSemaphore(
            VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore signalSemaphore
    ) {
        closeLatestSharedFrameSignalSemaphore();
        latestSharedFrameSignalSemaphore = signalSemaphore;
    }

    private void closeLatestSharedFrameSignalSemaphore() {
        if (latestSharedFrameSignalSemaphore != null) {
            latestSharedFrameSignalSemaphore.close();
            latestSharedFrameSignalSemaphore = null;
        }
    }

    private static long createDescriptorSetLayout(
            MemoryStack stack,
            VkDevice device,
            boolean diagnosticGBufferEnabled
    ) {
        VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(
                diagnosticGBufferEnabled ? 10 : 9,
                stack
        );
        bindings.get(0)
                .binding(TLAS_BINDING)
                .descriptorType(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                .descriptorCount(1)
                .stageFlags(KHRRayTracingPipeline.VK_SHADER_STAGE_RAYGEN_BIT_KHR);
        bindings.get(1)
                .binding(OUTPUT_BINDING)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                .descriptorCount(1)
                .stageFlags(KHRRayTracingPipeline.VK_SHADER_STAGE_RAYGEN_BIT_KHR);
        bindings.get(2)
                .binding(SECTION_RECORDS_BINDING)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .stageFlags(MATERIAL_LOOKUP_STAGE_FLAGS);
        bindings.get(3)
                .binding(FACE_RECORDS_BINDING)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .stageFlags(MATERIAL_LOOKUP_STAGE_FLAGS);
        bindings.get(4)
                .binding(FRAME_UNIFORMS_BINDING)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .stageFlags(MATERIAL_LOOKUP_STAGE_FLAGS
                        | KHRRayTracingPipeline.VK_SHADER_STAGE_MISS_BIT_KHR);
        bindings.get(5)
                .binding(TEXTURE_RECORDS_BINDING)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .stageFlags(MATERIAL_LOOKUP_STAGE_FLAGS);
        bindings.get(6)
                .binding(TEXTURE_PIXELS_BINDING)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .stageFlags(MATERIAL_LOOKUP_STAGE_FLAGS);
        bindings.get(7)
                .binding(DYNAMIC_SCENE_BINDING)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .stageFlags(DYNAMIC_SCENE_STAGE_FLAGS);
        bindings.get(8)
                .binding(DYNAMIC_TLAS_BINDING)
                .descriptorType(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                .descriptorCount(1)
                .stageFlags(KHRRayTracingPipeline.VK_SHADER_STAGE_RAYGEN_BIT_KHR);
        if (diagnosticGBufferEnabled) {
            bindings.get(9)
                    .binding(DIAGNOSTIC_GBUFFER_BINDING)
                    .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(1)
                    .stageFlags(KHRRayTracingPipeline.VK_SHADER_STAGE_RAYGEN_BIT_KHR);
        }

        VkDescriptorSetLayoutCreateInfo createInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                .sType$Default()
                .pBindings(bindings);
        LongBuffer handle = stack.longs(0L);
        checkVk(VK10.vkCreateDescriptorSetLayout(device, createInfo, null, handle), "vkCreateDescriptorSetLayout");
        return handle.get(0);
    }

    private static long createDescriptorPool(
            MemoryStack stack,
            VkDevice device,
            int descriptorSetCount,
            boolean diagnosticGBufferEnabled
    ) {
        if (descriptorSetCount <= 0) {
            throw new IllegalArgumentException("descriptorSetCount must be positive");
        }
        VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(3, stack);
        poolSizes.get(0)
                .type(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                .descriptorCount(Math.multiplyExact(2, descriptorSetCount));
        poolSizes.get(1)
                .type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                .descriptorCount(descriptorSetCount);
        poolSizes.get(2)
                .type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount((diagnosticGBufferEnabled ? 7 : 6) * descriptorSetCount);
        VkDescriptorPoolCreateInfo createInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                .sType$Default()
                .maxSets(descriptorSetCount)
                .pPoolSizes(poolSizes);
        LongBuffer handle = stack.longs(0L);
        checkVk(VK10.vkCreateDescriptorPool(device, createInfo, null, handle), "vkCreateDescriptorPool");
        return handle.get(0);
    }

    private static long[] allocateDescriptorSets(
            MemoryStack stack,
            VkDevice device,
            long descriptorPool,
            long descriptorSetLayout,
            int descriptorSetCount
    ) {
        if (descriptorSetCount <= 0) {
            throw new IllegalArgumentException("descriptorSetCount must be positive");
        }
        LongBuffer setLayouts = stack.mallocLong(descriptorSetCount);
        for (int index = 0; index < descriptorSetCount; index++) {
            setLayouts.put(index, descriptorSetLayout);
        }
        VkDescriptorSetAllocateInfo allocateInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                .sType$Default()
                .descriptorPool(descriptorPool)
                .pSetLayouts(setLayouts);
        LongBuffer handles = stack.mallocLong(descriptorSetCount);
        checkVk(VK10.vkAllocateDescriptorSets(device, allocateInfo, handles), "vkAllocateDescriptorSets");
        long[] descriptorSets = new long[descriptorSetCount];
        for (int index = 0; index < descriptorSetCount; index++) {
            descriptorSets[index] = handles.get(index);
        }
        return descriptorSets;
    }

    private static void updateDescriptors(
            MemoryStack stack,
            VkDevice device,
            long descriptorSet,
            long topLevelAccelerationStructure,
            long dynamicTopLevelAccelerationStructure,
            RtGpuImage outputImage,
            RtSceneMaterialTable sceneMaterialTable,
            RtGpuBuffer frameUniformBuffer,
            RtGpuBuffer dynamicSceneBuffer,
            RtGpuBuffer diagnosticGBuffer
    ) {
        Objects.requireNonNull(dynamicSceneBuffer, "dynamicSceneBuffer");
        VkWriteDescriptorSetAccelerationStructureKHR accelerationStructureInfo =
                accelerationStructureDescriptorInfo(stack, topLevelAccelerationStructure);
        VkWriteDescriptorSetAccelerationStructureKHR dynamicAccelerationStructureInfo =
                accelerationStructureDescriptorInfo(stack, dynamicTopLevelAccelerationStructure);

        VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack);
        imageInfo.get(0)
                .sampler(VK10.VK_NULL_HANDLE)
                .imageView(outputImage.imageView())
                .imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);

        VkDescriptorBufferInfo.Buffer bufferInfos = VkDescriptorBufferInfo.calloc(diagnosticGBuffer == null ? 6 : 7, stack);
        bufferInfos.get(0)
                .buffer(sceneMaterialTable.sectionRecordBuffer())
                .offset(0L)
                .range(sceneMaterialTable.sectionRecordBufferBytes());
        bufferInfos.get(1)
                .buffer(sceneMaterialTable.faceRecordBuffer())
                .offset(0L)
                .range(sceneMaterialTable.faceRecordBufferBytes());
        bufferInfos.get(2)
                .buffer(frameUniformBuffer.buffer())
                .offset(0L)
                .range(FRAME_UNIFORM_BYTES);
        bufferInfos.get(3)
                .buffer(sceneMaterialTable.textureRecordBuffer())
                .offset(0L)
                .range(sceneMaterialTable.textureRecordBufferBytes());
        bufferInfos.get(4)
                .buffer(sceneMaterialTable.texturePixelBuffer())
                .offset(0L)
                .range(sceneMaterialTable.texturePixelBufferBytes());
        bufferInfos.get(5)
                .buffer(dynamicSceneBuffer.buffer())
                .offset(0L)
                .range(DYNAMIC_SCENE_BUFFER_BYTES);
        if (diagnosticGBuffer != null) {
            bufferInfos.get(6)
                    .buffer(diagnosticGBuffer.buffer())
                    .offset(0L)
                    .range(diagnosticGBuffer.sizeBytes());
        }

        VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(diagnosticGBuffer == null ? 9 : 10, stack);
        writeTopLevelAccelerationStructureDescriptor(writes.get(0), descriptorSet, accelerationStructureInfo);
        writes.get(1)
                .sType$Default()
                .dstSet(descriptorSet)
                .dstBinding(OUTPUT_BINDING)
                .dstArrayElement(0)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                .descriptorCount(1)
                .pImageInfo(imageInfo);
        writeStorageBufferDescriptor(
                writes.get(2),
                descriptorSet,
                SECTION_RECORDS_BINDING,
                bufferInfos.get(0)
        );
        writeStorageBufferDescriptor(
                writes.get(3),
                descriptorSet,
                FACE_RECORDS_BINDING,
                bufferInfos.get(1)
        );
        writeStorageBufferDescriptor(
                writes.get(4),
                descriptorSet,
                FRAME_UNIFORMS_BINDING,
                bufferInfos.get(2)
        );
        writeStorageBufferDescriptor(
                writes.get(5),
                descriptorSet,
                TEXTURE_RECORDS_BINDING,
                bufferInfos.get(3)
        );
        writeStorageBufferDescriptor(
                writes.get(6),
                descriptorSet,
                TEXTURE_PIXELS_BINDING,
                bufferInfos.get(4)
        );
        writeStorageBufferDescriptor(
                writes.get(7),
                descriptorSet,
                DYNAMIC_SCENE_BINDING,
                bufferInfos.get(5)
        );
        writeDynamicTopLevelAccelerationStructureDescriptor(
                writes.get(8),
                descriptorSet,
                dynamicAccelerationStructureInfo
        );
        if (diagnosticGBuffer != null) {
            writeStorageBufferDescriptor(writes.get(9), descriptorSet, DIAGNOSTIC_GBUFFER_BINDING, bufferInfos.get(6));
        }
        VK10.vkUpdateDescriptorSets(device, writes, null);
    }

    private static void updateOutputImageDescriptor(
            MemoryStack stack,
            VkDevice device,
            long descriptorSet,
            RtGpuImage outputImage
    ) {
        VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack);
        imageInfo.get(0)
                .sampler(VK10.VK_NULL_HANDLE)
                .imageView(outputImage.imageView())
                .imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);

        VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(1, stack);
        writes.get(0)
                .sType$Default()
                .dstSet(descriptorSet)
                .dstBinding(OUTPUT_BINDING)
                .dstArrayElement(0)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                .descriptorCount(1)
                .pImageInfo(imageInfo);
        VK10.vkUpdateDescriptorSets(device, writes, null);
    }

    private static void updateOutputImageDescriptors(
            MemoryStack stack,
            VkDevice device,
            long[] descriptorSets,
            RtGpuImage outputImage
    ) {
        for (long descriptorSet : descriptorSets) {
            updateOutputImageDescriptor(stack, device, descriptorSet, outputImage);
        }
    }

    private static void updateSceneDescriptors(
            MemoryStack stack,
            VkDevice device,
            long descriptorSet,
            long topLevelAccelerationStructure,
            long dynamicTopLevelAccelerationStructure,
            RtSceneMaterialTable sceneMaterialTable,
            RtGpuBuffer diagnosticGBuffer
    ) {
        VkWriteDescriptorSetAccelerationStructureKHR accelerationStructureInfo =
                accelerationStructureDescriptorInfo(stack, topLevelAccelerationStructure);
        VkWriteDescriptorSetAccelerationStructureKHR dynamicAccelerationStructureInfo =
                accelerationStructureDescriptorInfo(stack, dynamicTopLevelAccelerationStructure);

        VkDescriptorBufferInfo.Buffer bufferInfos = VkDescriptorBufferInfo.calloc(4, stack);
        bufferInfos.get(0)
                .buffer(sceneMaterialTable.sectionRecordBuffer())
                .offset(0L)
                .range(sceneMaterialTable.sectionRecordBufferBytes());
        bufferInfos.get(1)
                .buffer(sceneMaterialTable.faceRecordBuffer())
                .offset(0L)
                .range(sceneMaterialTable.faceRecordBufferBytes());
        bufferInfos.get(2)
                .buffer(sceneMaterialTable.textureRecordBuffer())
                .offset(0L)
                .range(sceneMaterialTable.textureRecordBufferBytes());
        bufferInfos.get(3)
                .buffer(sceneMaterialTable.texturePixelBuffer())
                .offset(0L)
                .range(sceneMaterialTable.texturePixelBufferBytes());

        VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(diagnosticGBuffer == null ? 6 : 7, stack);
        writeTopLevelAccelerationStructureDescriptor(writes.get(0), descriptorSet, accelerationStructureInfo);
        writeStorageBufferDescriptor(writes.get(1), descriptorSet, SECTION_RECORDS_BINDING, bufferInfos.get(0));
        writeStorageBufferDescriptor(writes.get(2), descriptorSet, FACE_RECORDS_BINDING, bufferInfos.get(1));
        writeStorageBufferDescriptor(writes.get(3), descriptorSet, TEXTURE_RECORDS_BINDING, bufferInfos.get(2));
        writeStorageBufferDescriptor(writes.get(4), descriptorSet, TEXTURE_PIXELS_BINDING, bufferInfos.get(3));
        writeDynamicTopLevelAccelerationStructureDescriptor(writes.get(5), descriptorSet, dynamicAccelerationStructureInfo);
        if (diagnosticGBuffer != null) {
            VkDescriptorBufferInfo.Buffer diagnosticInfo = VkDescriptorBufferInfo.calloc(1, stack);
            diagnosticInfo.get(0)
                    .buffer(diagnosticGBuffer.buffer())
                    .offset(0L)
                    .range(diagnosticGBuffer.sizeBytes());
            writeStorageBufferDescriptor(writes.get(6), descriptorSet, DIAGNOSTIC_GBUFFER_BINDING, diagnosticInfo.get(0));
        }
        VK10.vkUpdateDescriptorSets(device, writes, null);
    }

    private static VkWriteDescriptorSetAccelerationStructureKHR accelerationStructureDescriptorInfo(
            MemoryStack stack,
            long topLevelAccelerationStructure
    ) {
        if (topLevelAccelerationStructure == 0L) {
            throw new IllegalArgumentException("topLevelAccelerationStructure must not be null");
        }
        return VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack)
                .sType$Default()
                .accelerationStructureCount(1)
                .pAccelerationStructures(stack.longs(topLevelAccelerationStructure));
    }

    private static void writeTopLevelAccelerationStructureDescriptor(
            VkWriteDescriptorSet write,
            long descriptorSet,
            VkWriteDescriptorSetAccelerationStructureKHR accelerationStructureInfo
    ) {
        write
                .sType$Default()
                .pNext(accelerationStructureInfo.address())
                .dstSet(descriptorSet)
                .dstBinding(TLAS_BINDING)
                .dstArrayElement(0)
                .descriptorType(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                .descriptorCount(1);
    }

    private static void writeDynamicTopLevelAccelerationStructureDescriptor(
            VkWriteDescriptorSet write,
            long descriptorSet,
            VkWriteDescriptorSetAccelerationStructureKHR accelerationStructureInfo
    ) {
        write
                .sType$Default()
                .pNext(accelerationStructureInfo.address())
                .dstSet(descriptorSet)
                .dstBinding(DYNAMIC_TLAS_BINDING)
                .dstArrayElement(0)
                .descriptorType(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                .descriptorCount(1);
    }

    private static void writeStorageBufferDescriptor(
            VkWriteDescriptorSet write,
            long descriptorSet,
            int binding,
            VkDescriptorBufferInfo bufferInfo
    ) {
        write
                .sType$Default()
                .dstSet(descriptorSet)
                .dstBinding(binding)
                .dstArrayElement(0)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .pBufferInfo(VkDescriptorBufferInfo.create(bufferInfo.address(), 1));
    }

    private static long createPipelineLayout(MemoryStack stack, VkDevice device, long descriptorSetLayout) {
        VkPipelineLayoutCreateInfo createInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                .sType$Default()
                .pSetLayouts(stack.longs(descriptorSetLayout));
        LongBuffer handle = stack.longs(0L);
        checkVk(VK10.vkCreatePipelineLayout(device, createInfo, null, handle), "vkCreatePipelineLayout");
        return handle.get(0);
    }

    private static long createPipeline(
            MemoryStack stack,
            VkDevice device,
            long pipelineLayout,
            long raygenModule,
            long missModule,
            long closestHitModule,
            long anyHitModule
    ) {
        ByteBuffer mainEntryPoint = stack.UTF8("main");
        VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(4, stack);
        shaderStage(stages.get(RAYGEN_STAGE), KHRRayTracingPipeline.VK_SHADER_STAGE_RAYGEN_BIT_KHR, raygenModule, mainEntryPoint);
        shaderStage(stages.get(MISS_STAGE), KHRRayTracingPipeline.VK_SHADER_STAGE_MISS_BIT_KHR, missModule, mainEntryPoint);
        shaderStage(
                stages.get(CLOSEST_HIT_STAGE),
                KHRRayTracingPipeline.VK_SHADER_STAGE_CLOSEST_HIT_BIT_KHR,
                closestHitModule,
                mainEntryPoint
        );
        shaderStage(
                stages.get(ANY_HIT_STAGE),
                KHRRayTracingPipeline.VK_SHADER_STAGE_ANY_HIT_BIT_KHR,
                anyHitModule,
                mainEntryPoint
        );

        VkRayTracingShaderGroupCreateInfoKHR.Buffer groups = VkRayTracingShaderGroupCreateInfoKHR.calloc(GROUP_COUNT, stack);
        generalShaderGroup(groups.get(0), RAYGEN_STAGE);
        generalShaderGroup(groups.get(1), MISS_STAGE);
        trianglesHitGroup(groups.get(2), CLOSEST_HIT_STAGE, ANY_HIT_STAGE);

        VkRayTracingPipelineCreateInfoKHR.Buffer createInfo = VkRayTracingPipelineCreateInfoKHR.calloc(1, stack);
        createInfo.get(0)
                .sType$Default()
                .pStages(stages)
                .pGroups(groups)
                .maxPipelineRayRecursionDepth(1)
                .layout(pipelineLayout)
                .basePipelineHandle(VK10.VK_NULL_HANDLE)
                .basePipelineIndex(-1);

        LongBuffer pipelineHandle = stack.longs(0L);
        checkVk(
                KHRRayTracingPipeline.vkCreateRayTracingPipelinesKHR(
                        device,
                        VK10.VK_NULL_HANDLE,
                        VK10.VK_NULL_HANDLE,
                        createInfo,
                        null,
                        pipelineHandle
                ),
                "vkCreateRayTracingPipelinesKHR"
        );
        return pipelineHandle.get(0);
    }

    private static void shaderStage(
            VkPipelineShaderStageCreateInfo stage,
            int stageFlag,
            long shaderModule,
            ByteBuffer entryPoint
    ) {
        stage.sType$Default()
                .stage(stageFlag)
                .module(shaderModule)
                .pName(entryPoint);
    }

    private static void generalShaderGroup(VkRayTracingShaderGroupCreateInfoKHR group, int generalStageIndex) {
        group.sType$Default()
                .type(KHRRayTracingPipeline.VK_RAY_TRACING_SHADER_GROUP_TYPE_GENERAL_KHR)
                .generalShader(generalStageIndex)
                .closestHitShader(KHRRayTracingPipeline.VK_SHADER_UNUSED_KHR)
                .anyHitShader(KHRRayTracingPipeline.VK_SHADER_UNUSED_KHR)
                .intersectionShader(KHRRayTracingPipeline.VK_SHADER_UNUSED_KHR);
    }

    private static void trianglesHitGroup(
            VkRayTracingShaderGroupCreateInfoKHR group,
            int closestHitStageIndex,
            int anyHitStageIndex
    ) {
        group.sType$Default()
                .type(KHRRayTracingPipeline.VK_RAY_TRACING_SHADER_GROUP_TYPE_TRIANGLES_HIT_GROUP_KHR)
                .generalShader(KHRRayTracingPipeline.VK_SHADER_UNUSED_KHR)
                .closestHitShader(closestHitStageIndex)
                .anyHitShader(anyHitStageIndex)
                .intersectionShader(KHRRayTracingPipeline.VK_SHADER_UNUSED_KHR);
    }

    private static byte[] queryShaderGroupHandles(
            RtRayTracingPipelineProperties properties,
            VkDevice device,
            long pipeline
    ) {
        int handleBytes = properties.shaderGroupHandleSize() * GROUP_COUNT;
        ByteBuffer handles = MemoryUtil.memAlloc(handleBytes);
        try {
            checkVk(
                    KHRRayTracingPipeline.vkGetRayTracingShaderGroupHandlesKHR(
                            device,
                            pipeline,
                            0,
                            GROUP_COUNT,
                            handles
                    ),
                    "vkGetRayTracingShaderGroupHandlesKHR"
            );
            byte[] copy = new byte[handleBytes];
            handles.get(0, copy);
            return copy;
        } finally {
            MemoryUtil.memFree(handles);
        }
    }

    private static RtGpuBuffer createShaderBindingTableBuffer(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            byte[] shaderBindingTable,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout layout
    ) {
        Objects.requireNonNull(shaderBindingTable, "shaderBindingTable");
        Objects.requireNonNull(layout, "layout");
        if (shaderBindingTable.length != layout.totalBytes()) {
            throw new IllegalArgumentException("shaderBindingTable length must match SBT layout totalBytes");
        }
        long bufferBytes = checkedAdd(shaderBindingTable.length, layout.baseAlignmentBytes());
        RtGpuBuffer buffer = RtGpuBuffer.createDeviceAddressBuffer(
                device,
                allocator,
                bufferBytes,
                VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT
                        | KHRRayTracingPipeline.VK_BUFFER_USAGE_SHADER_BINDING_TABLE_BIT_KHR,
                commandContext.stallTelemetry()
        );
        boolean uploaded = false;
        try {
            int baseOffsetBytes = shaderBindingTableBaseOffsetBytes(buffer.deviceAddress(), layout.baseAlignmentBytes());
            validateBufferRange(baseOffsetBytes, shaderBindingTable.length, buffer.sizeBytes(), "SBT upload");
            commandContext.submitOneTime((commandBuffer, commandStack) -> {
                recordByteArrayUpload(commandBuffer, buffer.buffer(), baseOffsetBytes, shaderBindingTable);
                recordMemoryBarrier(
                        commandBuffer,
                        commandStack,
                        VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK10.VK_ACCESS_SHADER_READ_BIT,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
                );
            });
            uploaded = true;
            return buffer;
        } finally {
            if (!uploaded) {
                buffer.close();
            }
        }
    }

    private static RtGpuImage createOutputImage(
            VkPhysicalDevice physicalDevice,
            VkDevice device,
            long allocator,
            int width,
            int height,
            boolean externalOutputExportEnabled,
            boolean dedicatedAllocationRequired
    ) {
        return externalOutputExportEnabled
                ? RtGpuImage.createExportableStorageImage(
                        physicalDevice, device, width, height, BOOTSTRAP_OUTPUT_FORMAT, dedicatedAllocationRequired)
                : RtGpuImage.createStorageImage(device, allocator, width, height, BOOTSTRAP_OUTPUT_FORMAT);
    }

    private static FrameOutputExtent primaryRayTraceExtent(
            FrameOutputExtent outputExtent,
            int primaryRayUpscaleFactor
    ) {
        Objects.requireNonNull(outputExtent, "outputExtent");
        FrameOutputExtent scaledExtent = outputExtent.divideAndRoundUp(primaryRayUpscaleFactor);
        return new FrameOutputExtent(
                Math.max(BOOTSTRAP_OUTPUT_WIDTH, scaledExtent.width()),
                Math.max(BOOTSTRAP_OUTPUT_HEIGHT, scaledExtent.height())
        );
    }

    private static RtGpuBuffer createFrameUniformBuffer(
            VkDevice device,
            long allocator,
            RtStallTelemetrySink stalls
    ) {
        return RtGpuBuffer.createDeviceAddressBuffer(
                device,
                allocator,
                FRAME_UNIFORM_BYTES,
                VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT,
                stalls
        );
    }

    private static RtGpuBuffer createDynamicSceneBuffer(
            VkDevice device,
            long allocator,
            RtStallTelemetrySink stalls
    ) {
        return RtGpuBuffer.createDeviceAddressBuffer(
                device,
                allocator,
                DYNAMIC_SCENE_BUFFER_BYTES,
                VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT,
                stalls
        );
    }

    private static RtGpuBuffer createReadbackBuffer(
            VkDevice device, long allocator, int width, int height, RtStallTelemetrySink stalls
    ) {
        return createReadbackBuffer(
                device, allocator, checkedImageByteSize(width, height, Integer.BYTES), stalls);
    }

    private static RtGpuBuffer createDiagnosticGBuffer(
            VkDevice device, long allocator, int width, int height, RtStallTelemetrySink stalls
    ) {
        return RtGpuBuffer.createDeviceAddressBuffer(
                device,
                allocator,
                checkedImageByteSize(width, height, DIAGNOSTIC_GBUFFER_BYTES_PER_PIXEL),
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                stalls
        );
    }

    private static RtGpuBuffer createDiagnosticGBufferReadback(
            VkDevice device, long allocator, int width, int height, RtStallTelemetrySink stalls
    ) {
        return createReadbackBuffer(device, allocator,
                checkedImageByteSize(width, height, DIAGNOSTIC_GBUFFER_BYTES_PER_PIXEL), stalls);
    }

    private static RtGpuBuffer createReadbackBuffer(
            VkDevice device, long allocator, long sizeBytes, RtStallTelemetrySink stalls
    ) {
        return RtGpuBuffer.createHostVisibleBuffer(
                device, allocator, sizeBytes, VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT, stalls);
    }

    private static long checkedImageByteSize(int width, int height, int bytesPerPixel) {
        if (width <= 0 || height <= 0 || bytesPerPixel <= 0) {
            throw new IllegalArgumentException("image byte-size inputs must be positive");
        }
        return Math.multiplyExact(Math.multiplyExact((long) width, height), bytesPerPixel);
    }

    private static FrameSlot[] createFrameSlots(
            MemoryStack stack,
            VkPhysicalDevice physicalDevice,
            VkDevice device,
            long allocator,
            boolean externalOutputExportEnabled,
            boolean externalOutputDedicatedAllocation,
            boolean frameReadbackResourcesEnabled,
            boolean diagnosticGBufferResourcesEnabled,
            long[] descriptorSets,
            RtAccelerationStructure topLevelAccelerationStructure,
            RtAccelerationStructure dynamicTopLevelAccelerationStructure,
            RtSceneMaterialTable sceneMaterialTable,
            RtGpuBuffer frameUniformBuffer,
            FrameOutputExtent extent,
            int primaryRayUpscaleFactor,
            long descriptorGeneration,
            RendererRtDiagnostics diagnostics
    ) {
        Objects.requireNonNull(topLevelAccelerationStructure, "topLevelAccelerationStructure");
        Objects.requireNonNull(dynamicTopLevelAccelerationStructure, "dynamicTopLevelAccelerationStructure");
        return createFrameSlots(
                stack,
                physicalDevice,
                device,
                allocator,
                externalOutputExportEnabled,
                externalOutputDedicatedAllocation,
                frameReadbackResourcesEnabled,
                diagnosticGBufferResourcesEnabled,
                descriptorSets,
                topLevelAccelerationStructure.handle(),
                dynamicTopLevelAccelerationStructure.handle(),
                sceneMaterialTable,
                frameUniformBuffer,
                extent,
                primaryRayUpscaleFactor,
                descriptorGeneration,
                diagnostics
        );
    }

    private static FrameSlot[] createFrameSlots(
            MemoryStack stack,
            VkPhysicalDevice physicalDevice,
            VkDevice device,
            long allocator,
            boolean externalOutputExportEnabled,
            boolean externalOutputDedicatedAllocation,
            boolean frameReadbackResourcesEnabled,
            boolean diagnosticGBufferResourcesEnabled,
            long[] descriptorSets,
            long topLevelAccelerationStructure,
            long dynamicTopLevelAccelerationStructure,
            RtSceneMaterialTable sceneMaterialTable,
            RtGpuBuffer frameUniformBuffer,
            FrameOutputExtent extent,
            int primaryRayUpscaleFactor,
            long descriptorGeneration,
            RendererRtDiagnostics diagnostics
    ) {
        Objects.requireNonNull(stack, "stack");
        Objects.requireNonNull(descriptorSets, "descriptorSets");
        Objects.requireNonNull(sceneMaterialTable, "sceneMaterialTable");
        Objects.requireNonNull(frameUniformBuffer, "frameUniformBuffer");
        Objects.requireNonNull(extent, "extent");
        Objects.requireNonNull(diagnostics, "diagnostics");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        if (descriptorSets.length < descriptorSetCountForFrameSlots(MIN_FRAME_RESOURCE_RING_SIZE)
                || descriptorSets.length % DESCRIPTOR_SETS_PER_FRAME_SLOT != 0) {
            throw new IllegalArgumentException(
                    "descriptor set count must provide two generations for every frame slot"
            );
        }
        if (descriptorGeneration <= 0L) {
            throw new IllegalArgumentException("descriptorGeneration must be positive");
        }
        FrameOutputExtent traceExtent = primaryRayTraceExtent(extent, primaryRayUpscaleFactor);

        int frameSlotCount = descriptorSets.length / DESCRIPTOR_SETS_PER_FRAME_SLOT;
        FrameSlot[] frameSlots = new FrameSlot[frameSlotCount];
        try {
            for (int index = 0; index < frameSlotCount; index++) {
                long[] frameDescriptorSets = new long[DESCRIPTOR_SETS_PER_FRAME_SLOT];
                for (int descriptorIndex = 0; descriptorIndex < DESCRIPTOR_SETS_PER_FRAME_SLOT; descriptorIndex++) {
                    long descriptorSet = descriptorSets[index * DESCRIPTOR_SETS_PER_FRAME_SLOT + descriptorIndex];
                    if (descriptorSet == 0L) {
                        throw new IllegalArgumentException("descriptor set handle must not be null");
                    }
                    frameDescriptorSets[descriptorIndex] = descriptorSet;
                }
                RtGpuImage outputImage = null;
                RtGpuImage traceImage = null;
                RtGpuBuffer readbackBuffer = null;
                RtGpuBuffer diagnosticGBuffer = null;
                RtGpuBuffer diagnosticGBufferReadback = null;
                RtGpuBuffer frameSlotUniformBuffer = null;
                RtGpuBuffer dynamicSceneBuffer = null;
                try {
                    outputImage = createOutputImage(
                            physicalDevice,
                            device,
                            allocator,
                            extent.width(),
                            extent.height(),
                            externalOutputExportEnabled,
                            externalOutputDedicatedAllocation
                    );
                    traceImage = RtGpuImage.createStorageImage(
                            device,
                            allocator,
                            traceExtent.width(),
                            traceExtent.height(),
                            BOOTSTRAP_OUTPUT_FORMAT
                    );
                    readbackBuffer = frameReadbackResourcesEnabled
                            ? createReadbackBuffer(
                                    device, allocator, extent.width(), extent.height(), diagnostics.stalls())
                            : null;
                    diagnosticGBuffer = diagnosticGBufferResourcesEnabled
                            ? createDiagnosticGBuffer(
                                    device, allocator, traceExtent.width(), traceExtent.height(), diagnostics.stalls())
                            : null;
                    diagnosticGBufferReadback = diagnosticGBufferResourcesEnabled
                            ? createDiagnosticGBufferReadback(
                                    device, allocator, traceExtent.width(), traceExtent.height(), diagnostics.stalls())
                            : null;
                    frameSlotUniformBuffer = createFrameUniformBuffer(device, allocator, diagnostics.stalls());
                    dynamicSceneBuffer = createDynamicSceneBuffer(device, allocator, diagnostics.stalls());
                    for (int descriptorIndex = 0; descriptorIndex < frameDescriptorSets.length; descriptorIndex++) {
                        long descriptorSet = frameDescriptorSets[descriptorIndex];
                        updateDescriptors(
                                stack,
                                device,
                                descriptorSet,
                                topLevelAccelerationStructure,
                                dynamicTopLevelAccelerationStructure,
                                traceImage,
                                sceneMaterialTable,
                                frameSlotUniformBuffer,
                                dynamicSceneBuffer,
                                diagnosticGBuffer
                        );
                        diagnostics.materials().descriptorSetWritten(
                                descriptorGeneration,
                                descriptorIndex,
                                descriptorSet,
                                topLevelAccelerationStructure,
                                dynamicTopLevelAccelerationStructure,
                                sceneMaterialTable.sectionRecordBuffer(),
                                sceneMaterialTable.sectionRecordBufferBytes(),
                                sceneMaterialTable.faceRecordBuffer(),
                                sceneMaterialTable.faceRecordBufferBytes(),
                                sceneMaterialTable.textureRecordBuffer(),
                                sceneMaterialTable.textureRecordBufferBytes(),
                                sceneMaterialTable.texturePixelBuffer(),
                                sceneMaterialTable.texturePixelBufferBytes()
                        );
                    }
                    frameSlots[index] = new FrameSlot(
                            index,
                            frameDescriptorSets,
                            outputImage,
                            traceImage,
                            readbackBuffer,
                            diagnosticGBuffer,
                            diagnosticGBufferReadback,
                            frameSlotUniformBuffer,
                            dynamicSceneBuffer,
                            VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                            VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                            descriptorGeneration
                    );
                    outputImage = null;
                    traceImage = null;
                    readbackBuffer = null;
                    diagnosticGBuffer = null;
                    diagnosticGBufferReadback = null;
                    frameSlotUniformBuffer = null;
                    dynamicSceneBuffer = null;
                } finally {
                    if (dynamicSceneBuffer != null) {
                        dynamicSceneBuffer.close();
                    }
                    if (readbackBuffer != null) {
                        readbackBuffer.close();
                    }
                    if (diagnosticGBufferReadback != null) {
                        diagnosticGBufferReadback.close();
                    }
                    if (diagnosticGBuffer != null) {
                        diagnosticGBuffer.close();
                    }
                    if (frameSlotUniformBuffer != null) {
                        frameSlotUniformBuffer.close();
                    }
                    if (outputImage != null) {
                        outputImage.close();
                    }
                    if (traceImage != null) {
                        traceImage.close();
                    }
                }
            }
            return frameSlots;
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            closeSuppressing(ex, () -> closeFrameSlots(frameSlots));
            throw ex;
        }
    }

    private static BootstrapReadback dispatchBootstrapAndReadback(
            RtCommandContext commandContext,
            long pipelineLayout,
            long pipeline,
            long descriptorSet,
            RtGpuBuffer shaderBindingTableBuffer,
            int shaderBindingTableBaseOffsetBytes,
            RtGpuImage outputImage,
            RtGpuBuffer frameUniformBuffer,
            RtGpuBuffer readbackBuffer,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout layout
    ) {
        commandContext.submitOneTime((commandBuffer, commandStack) -> {
            recordFrameUniformUpload(
                    commandBuffer,
                    commandStack,
                    frameUniformBuffer,
                    bootstrapFrameState(outputImage),
                    outputImage,
                    BOOTSTRAP_MODE,
                    0
            );
            recordImageLayoutTransition(
                    commandBuffer,
                    commandStack,
                    outputImage.image(),
                    VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    0,
                    VK10.VK_ACCESS_SHADER_WRITE_BIT,
                    VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
            );
            recordTraceRays(
                    commandBuffer,
                    commandStack,
                    pipelineLayout,
                    pipeline,
                    descriptorSet,
                    shaderBindingTableBuffer,
                    shaderBindingTableBaseOffsetBytes,
                    layout,
                    BOOTSTRAP_OUTPUT_WIDTH,
                    BOOTSTRAP_OUTPUT_HEIGHT
            );
            recordImageLayoutTransition(
                    commandBuffer,
                    commandStack,
                    outputImage.image(),
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK10.VK_ACCESS_SHADER_WRITE_BIT,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT,
                    KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
            );
            recordImageToBufferCopy(
                    commandBuffer,
                    commandStack,
                    outputImage,
                    readbackBuffer.buffer(),
                    BOOTSTRAP_OUTPUT_WIDTH,
                    BOOTSTRAP_OUTPUT_HEIGHT
            );
            recordMemoryBarrier(
                    commandBuffer,
                    commandStack,
                    VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK10.VK_ACCESS_HOST_READ_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_HOST_BIT
            );
        });
        return BootstrapReadback.verify(
                readbackBuffer.readBytes(),
                BOOTSTRAP_OUTPUT_WIDTH,
                BOOTSTRAP_OUTPUT_HEIGHT
        );
    }

    private void recordFrameReadback(
            VkCommandBuffer commandBuffer,
            MemoryStack commandStack,
            RtGpuImage outputImage,
            RtGpuBuffer readbackBuffer
    ) {
        recordImageLayoutTransition(
                commandBuffer,
                commandStack,
                outputImage.image(),
                VK10.VK_IMAGE_LAYOUT_GENERAL,
                VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                VK10.VK_ACCESS_SHADER_WRITE_BIT,
                VK10.VK_ACCESS_TRANSFER_READ_BIT,
                KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
        );
        recordImageToBufferCopy(
                commandBuffer,
                commandStack,
                outputImage,
                readbackBuffer.buffer(),
                outputImage.width(),
                outputImage.height()
        );
        recordMemoryBarrier(
                commandBuffer,
                commandStack,
                VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                VK10.VK_ACCESS_HOST_READ_BIT,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK10.VK_PIPELINE_STAGE_HOST_BIT
        );
    }

    private static void recordTraceRays(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            long pipelineLayout,
            long pipeline,
            long descriptorSet,
            RtGpuBuffer shaderBindingTableBuffer,
            int shaderBindingTableBaseOffsetBytes,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout layout,
            int width,
            int height
    ) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("trace dimensions must be positive");
        }
        VK10.vkCmdBindPipeline(
                commandBuffer,
                KHRRayTracingPipeline.VK_PIPELINE_BIND_POINT_RAY_TRACING_KHR,
                pipeline
        );
        VK10.vkCmdBindDescriptorSets(
                commandBuffer,
                KHRRayTracingPipeline.VK_PIPELINE_BIND_POINT_RAY_TRACING_KHR,
                pipelineLayout,
                0,
                stack.longs(descriptorSet),
                null
        );

        VkStridedDeviceAddressRegionKHR raygenRegion = sbtRegion(
                stack,
                shaderBindingTableBuffer,
                shaderBindingTableBaseOffsetBytes,
                layout,
                layout.raygen()
        );
        VkStridedDeviceAddressRegionKHR missRegion = sbtRegion(
                stack,
                shaderBindingTableBuffer,
                shaderBindingTableBaseOffsetBytes,
                layout,
                layout.miss()
        );
        VkStridedDeviceAddressRegionKHR hitRegion = sbtRegion(
                stack,
                shaderBindingTableBuffer,
                shaderBindingTableBaseOffsetBytes,
                layout,
                layout.hit()
        );
        VkStridedDeviceAddressRegionKHR callableRegion = VkStridedDeviceAddressRegionKHR.calloc(stack);

        KHRRayTracingPipeline.vkCmdTraceRaysKHR(
                commandBuffer,
                raygenRegion,
                missRegion,
                hitRegion,
                callableRegion,
                width,
                height,
                1
        );
    }

    private static VkStridedDeviceAddressRegionKHR sbtRegion(
            MemoryStack stack,
            RtGpuBuffer shaderBindingTableBuffer,
            int shaderBindingTableBaseOffsetBytes,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout layout,
            RtRayTracingPipelineProperties.Region region
    ) {
        long deviceAddress = addDeviceAddressOffset(
                addDeviceAddressOffset(shaderBindingTableBuffer.deviceAddress(), shaderBindingTableBaseOffsetBytes),
                region.offsetBytes()
        );
        requireAligned(deviceAddress, layout.baseAlignmentBytes(), "SBT region deviceAddress");
        return VkStridedDeviceAddressRegionKHR.calloc(stack)
                .deviceAddress(deviceAddress)
                .stride(region.strideBytes())
                .size(region.sizeBytes());
    }

    private static void recordImageToBufferCopy(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            RtGpuImage sourceImage,
            long destinationBuffer,
            int copyWidth,
            int copyHeight
    ) {
        if (copyWidth <= 0 || copyHeight <= 0) {
            throw new IllegalArgumentException("copy dimensions must be positive");
        }
        if (copyWidth > sourceImage.width() || copyHeight > sourceImage.height()) {
            throw new IllegalArgumentException("copy dimensions exceed source image");
        }
        VkBufferImageCopy.Buffer copyRegion = VkBufferImageCopy.calloc(1, stack);
        copyRegion.get(0)
                .bufferOffset(0L)
                .bufferRowLength(0)
                .bufferImageHeight(0);
        copyRegion.get(0).imageSubresource()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0)
                .baseArrayLayer(0)
                .layerCount(1);
        copyRegion.get(0).imageOffset()
                .x(0)
                .y(0)
                .z(0);
        copyRegion.get(0).imageExtent()
                .width(copyWidth)
                .height(copyHeight)
                .depth(1);
        VK10.vkCmdCopyImageToBuffer(
                commandBuffer,
                sourceImage.image(),
                VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                destinationBuffer,
                copyRegion
        );
    }

    private static void recordDiagnosticGBufferReadback(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            RtGpuBuffer diagnosticGBuffer,
            RtGpuBuffer readbackBuffer
    ) {
        if (diagnosticGBuffer.sizeBytes() != readbackBuffer.sizeBytes()) {
            throw new IllegalArgumentException("diagnostic G-buffer and readback buffer sizes must match");
        }
        recordMemoryBarrier(
                commandBuffer,
                stack,
                VK10.VK_ACCESS_SHADER_WRITE_BIT,
                VK10.VK_ACCESS_TRANSFER_READ_BIT,
                KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
        );
        VkBufferCopy.Buffer copy = VkBufferCopy.calloc(1, stack);
        copy.get(0).srcOffset(0L).dstOffset(0L).size(diagnosticGBuffer.sizeBytes());
        VK10.vkCmdCopyBuffer(commandBuffer, diagnosticGBuffer.buffer(), readbackBuffer.buffer(), copy);
        recordMemoryBarrier(
                commandBuffer,
                stack,
                VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                VK10.VK_ACCESS_HOST_READ_BIT,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK10.VK_PIPELINE_STAGE_HOST_BIT
        );
    }

    /**
     * Resolves the internal primary-ray image into the full-size external
     * presentation image without involving host memory. The source dimensions
     * intentionally differ from the destination: this is the Vulkan analogue
     * of UE's primary-ray resolution fraction followed by an RDG upsample pass.
     */
    private static void recordImageBlit(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            RtGpuImage sourceImage,
            RtGpuImage destinationImage
    ) {
        Objects.requireNonNull(sourceImage, "sourceImage");
        Objects.requireNonNull(destinationImage, "destinationImage");
        VkImageBlit.Buffer blitRegion = VkImageBlit.calloc(1, stack);
        blitRegion.get(0).srcSubresource()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0)
                .baseArrayLayer(0)
                .layerCount(1);
        blitRegion.get(0).srcOffsets(0)
                .x(0)
                .y(0)
                .z(0);
        blitRegion.get(0).srcOffsets(1)
                .x(sourceImage.width())
                .y(sourceImage.height())
                .z(1);
        blitRegion.get(0).dstSubresource()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0)
                .baseArrayLayer(0)
                .layerCount(1);
        blitRegion.get(0).dstOffsets(0)
                .x(0)
                .y(0)
                .z(0);
        blitRegion.get(0).dstOffsets(1)
                .x(destinationImage.width())
                .y(destinationImage.height())
                .z(1);
        VK10.vkCmdBlitImage(
                commandBuffer,
                sourceImage.image(),
                VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                destinationImage.image(),
                VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                blitRegion,
                VK10.VK_FILTER_LINEAR
        );
    }

    private static void recordImageLayoutTransition(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            long image,
            int oldLayout,
            int newLayout,
            int sourceAccessMask,
            int destinationAccessMask,
            int sourceStageMask,
            int destinationStageMask
    ) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0)
                .sType$Default()
                .srcAccessMask(sourceAccessMask)
                .dstAccessMask(destinationAccessMask)
                .oldLayout(oldLayout)
                .newLayout(newLayout)
                .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.get(0).subresourceRange()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(0)
                .levelCount(1)
                .baseArrayLayer(0)
                .layerCount(1);
        VK10.vkCmdPipelineBarrier(
                commandBuffer,
                sourceStageMask,
                destinationStageMask,
                0,
                null,
                null,
                barrier
        );
    }

    private static void recordMemoryBarrier(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            int sourceAccessMask,
            int destinationAccessMask,
            int sourceStageMask,
            int destinationStageMask
    ) {
        VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack);
        barrier.get(0)
                .sType$Default()
                .srcAccessMask(sourceAccessMask)
                .dstAccessMask(destinationAccessMask);
        VK10.vkCmdPipelineBarrier(
                commandBuffer,
                sourceStageMask,
                destinationStageMask,
                0,
                barrier,
                null,
                null
        );
    }

    private static void recordFrameUniformUpload(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            RtGpuBuffer frameUniformBuffer,
            RendererFrameState frameState,
            RtGpuImage outputImage,
            int renderMode,
            int terrainMaterialCount
    ) {
        Objects.requireNonNull(frameUniformBuffer, "frameUniformBuffer");
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(outputImage, "outputImage");
        byte[] uniforms = packFrameUniforms(
                frameState,
                outputImage.width(),
                outputImage.height(),
                renderMode,
                terrainMaterialCount
        );
        recordByteArrayUpload(commandBuffer, frameUniformBuffer.buffer(), 0L, uniforms);
        recordMemoryBarrier(
                commandBuffer,
                stack,
                VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                VK10.VK_ACCESS_SHADER_READ_BIT,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
        );
    }

    private DynamicSceneUploadTiming recordDynamicSceneUpload(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            FrameSlot frameSlot,
            DynamicRenderScene dynamicScene,
            RendererFrameState frameState
    ) {
        Objects.requireNonNull(frameSlot, "frameSlot");
        Objects.requireNonNull(dynamicScene, "dynamicScene");
        long packStartNanos = System.nanoTime();
        PackedDynamicScene packedScene = packDynamicSceneUpload(
                dynamicScene,
                frameState,
                this,
                frameSlot.dynamicSceneStaging
        );
        List<UploadRange> dirtyRanges = dynamicSceneDirtyUploadRangesWithinCandidates(
                frameSlot.committedDynamicSceneBytes(),
                packedScene.bytes(),
                frameSlot.dynamicSceneInitialized(),
                packedScene.ranges()
        );
        frameSlot.dynamicSceneUploadRecorded(!dirtyRanges.isEmpty());
        dynamicSceneRangeDiffLedger.record(dirtyRanges);
        long packNanos = System.nanoTime() - packStartNanos;
        long commandStartNanos = System.nanoTime();
        recordByteArrayRangesUpload(
                commandBuffer,
                frameSlot.dynamicSceneBuffer().buffer(),
                packedScene.bytes(),
                dirtyRanges
        );
        recordMemoryBarrier(
                commandBuffer,
                stack,
                VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                VK10.VK_ACCESS_SHADER_READ_BIT,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
        );
        return new DynamicSceneUploadTiming(packNanos, System.nanoTime() - commandStartNanos);
    }

    public static byte[] packDynamicScene(DynamicRenderScene dynamicScene) {
        return packDynamicScene(dynamicScene, RendererFrameState.unavailable());
    }

    public static byte[] packDynamicScene(DynamicRenderScene dynamicScene, RendererFrameState frameState) {
        return packDynamicScene(dynamicScene, frameState, null);
    }

    private static byte[] packDynamicScene(
            DynamicRenderScene dynamicScene,
            RendererFrameState frameState,
            RtRayTracingPipeline telemetryOwner
    ) {
        Objects.requireNonNull(dynamicScene, "dynamicScene");
        Objects.requireNonNull(frameState, "frameState");
        byte[] bytes = new byte[DYNAMIC_SCENE_BUFFER_BYTES];
        packDynamicSceneInto(dynamicScene, frameState, telemetryOwner, bytes);
        return bytes;
    }

    private static void packDynamicSceneInto(
            DynamicRenderScene dynamicScene,
            RendererFrameState frameState,
            RtRayTracingPipeline telemetryOwner,
            byte[] bytes
    ) {
        if (bytes.length != DYNAMIC_SCENE_BUFFER_BYTES) {
            throw new IllegalArgumentException("dynamic scene staging size does not match the shader ABI");
        }
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        boolean active = dynamicScene.hasSceneUpdate();
        int celestialCount = active
                ? Math.min(dynamicScene.celestialBodies().size(), MAX_DYNAMIC_CELESTIAL_BODIES)
                : 0;
        int primitiveCount = active
                ? Math.min(countAnalyticPrimitives(dynamicScene), MAX_DYNAMIC_PRIMITIVES)
                : 0;
        int particleCount = active
                ? Math.min(dynamicScene.particles().size(), MAX_DYNAMIC_PARTICLES)
                : 0;
        int beamCount = active
                ? Math.min(dynamicScene.beams().size(), MAX_DYNAMIC_BEAMS)
                : 0;
        int localLightCount = active
                ? Math.min(countLocalLights(dynamicScene), MAX_DYNAMIC_LIGHTS)
                : 0;
        int weatherColumnCount = active
                ? Math.min(dynamicScene.weatherColumns().size(), MAX_DYNAMIC_WEATHER_COLUMNS)
                : 0;
        int blockDecalCount = active
                ? Math.min(dynamicScene.blockDecals().size(), MAX_DYNAMIC_BLOCK_DECALS)
                : 0;
        putUvec4(
                buffer,
                (int) dynamicScene.revision(),
                (int) (dynamicScene.revision() >>> Integer.SIZE),
                celestialCount,
                active ? 1 : 0
        );
        putUvec4(buffer, primitiveCount, particleCount, beamCount, localLightCount);

        SkyPalette skyPalette = SkyPalette.from(dynamicScene, active);
        putVec4(buffer, skyPalette.zenithRed(), skyPalette.zenithGreen(), skyPalette.zenithBlue(), active ? 1.0F : 0.0F);
        putVec4(buffer, skyPalette.horizonRed(), skyPalette.horizonGreen(), skyPalette.horizonBlue(), skyPalette.intensity());

        DirectionalLight directionalLight = DirectionalLight.from(dynamicScene, active);
        putVec4(
                buffer,
                directionalLight.directionX(),
                directionalLight.directionY(),
                directionalLight.directionZ(),
                directionalLight.intensity()
        );
        putVec4(
                buffer,
                directionalLight.red(),
                directionalLight.green(),
                directionalLight.blue(),
                directionalLight.castsShadow() ? 1.0F : 0.0F
        );
        VanillaLightmapState lightmapState = dynamicScene.lightmapState();
        putVec4(
                buffer,
                lightmapState.skyFactor(),
                lightmapState.blockFactor(),
                lightmapState.nightVisionFactor(),
                lightmapState.darknessScale()
        );
        putVec4(
                buffer,
                lightmapState.bossOverlayWorldDarkeningFactor(),
                lightmapState.brightnessFactor(),
                lightmapState.known() ? 1.0F : 0.0F,
                0.0F
        );
        putVec4(
                buffer,
                lightmapState.blockLightTintRed(),
                lightmapState.blockLightTintGreen(),
                lightmapState.blockLightTintBlue(),
                0.0F
        );
        putVec4(
                buffer,
                lightmapState.skyLightColorRed(),
                lightmapState.skyLightColorGreen(),
                lightmapState.skyLightColorBlue(),
                0.0F
        );
        putVec4(
                buffer,
                lightmapState.ambientColorRed(),
                lightmapState.ambientColorGreen(),
                lightmapState.ambientColorBlue(),
                0.0F
        );
        putVec4(
                buffer,
                lightmapState.nightVisionColorRed(),
                lightmapState.nightVisionColorGreen(),
                lightmapState.nightVisionColorBlue(),
                0.0F
        );
        VanillaLightmapLut.bake(lightmapState).writePackedUvec4Records(
                (x, y, z, w) -> putUvec4(buffer, x, y, z, w)
        );

        for (int index = 0; index < celestialCount; index++) {
                DynamicRenderScene.CelestialBody body = dynamicScene.celestialBodies().get(index);
                putVec4(
                        buffer,
                        body.directionX(),
                        body.directionY(),
                        body.directionZ(),
                        body.angularRadius()
                );
        }
        buffer.position(CELESTIAL_COLOR_RECORD * 16);
        for (int index = 0; index < celestialCount; index++) {
                DynamicRenderScene.CelestialBody body = dynamicScene.celestialBodies().get(index);
                putUvec4(
                        buffer,
                        body.rgba8(),
                        body.kind().ordinal(),
                        body.textureKey(),
                        Float.floatToRawIntBits(body.brightness())
                );
        }
        buffer.position(PRIMITIVE_POSITION_RECORD * 16);
        for (int index = 0; index < primitiveCount; index++) {
                DynamicRenderScene.DynamicPrimitive primitive = analyticPrimitiveAt(dynamicScene, index);
                putVec4(
                        buffer,
                        (float) primitive.x(),
                        (float) primitive.y(),
                        (float) primitive.z(),
                        primitive.radiusX()
                );
        }
        buffer.position(PRIMITIVE_COLOR_RECORD * 16);
        for (int index = 0; index < primitiveCount; index++) {
                DynamicRenderScene.DynamicPrimitive primitive = analyticPrimitiveAt(dynamicScene, index);
                putUvec4(
                        buffer,
                        primitiveRgba8(primitive),
                        packDynamicPrimitiveKinds(primitive.geometryKind(), primitive.kind()),
                        Float.floatToRawIntBits(primitive.radiusY()),
                        Float.floatToRawIntBits(primitive.radiusZ())
                );
        }
        buffer.position(PARTICLE_POSITION_RECORD * 16);
        for (int index = 0; index < particleCount; index++) {
                DynamicRenderScene.BillboardParticle particle = dynamicScene.particles().get(index);
                putVec4(
                        buffer,
                        (float) particle.x(),
                        (float) particle.y(),
                        (float) particle.z(),
                        particle.size()
                );
        }
        buffer.position(PARTICLE_COLOR_RECORD * 16);
        for (int index = 0; index < particleCount; index++) {
                DynamicRenderScene.BillboardParticle particle = dynamicScene.particles().get(index);
                putUvec4(
                        buffer,
                        particle.rgba8(),
                        particle.kind().ordinal(),
                        particle.textureId(),
                        Float.floatToRawIntBits(particle.ageFraction())
                );
        }
        buffer.position(PARTICLE_ROTATION_RECORD * 16);
        for (int index = 0; index < particleCount; index++) {
            DynamicRenderScene.BillboardParticle particle = dynamicScene.particles().get(index);
            putVec4(
                    buffer,
                    particle.rotationX(),
                    particle.rotationY(),
                    particle.rotationZ(),
                    particle.rotationW()
            );
        }
        buffer.position(PARTICLE_UV_RECORD * 16);
        for (int index = 0; index < particleCount; index++) {
            DynamicRenderScene.BillboardParticle particle = dynamicScene.particles().get(index);
            putVec4(buffer, particle.u0(), particle.u1(), particle.v0(), particle.v1());
        }
        buffer.position(PARTICLE_LIFECYCLE_RECORD * 16);
        for (int index = 0; index < particleCount; index++) {
            DynamicRenderScene.BillboardParticle particle = dynamicScene.particles().get(index);
            putVec4(buffer, particle.ageFraction(), particle.lifecycleAlpha(), particle.packedLight(), 0.0F);
        }
        buffer.position(BEAM_START_RECORD * 16);
        for (int index = 0; index < beamCount; index++) {
                DynamicRenderScene.Beam beam = dynamicScene.beams().get(index);
                putVec4(
                        buffer,
                        (float) beam.startX(),
                        (float) beam.startY(),
                        (float) beam.startZ(),
                        beam.radius()
                );
        }
        buffer.position(BEAM_END_RECORD * 16);
        for (int index = 0; index < beamCount; index++) {
                DynamicRenderScene.Beam beam = dynamicScene.beams().get(index);
                putVec4(
                        buffer,
                        (float) beam.endX(),
                        (float) beam.endY(),
                        (float) beam.endZ(),
                        beam.additive() ? 1.0F : 0.0F
                );
        }
        buffer.position(BEAM_COLOR_RECORD * 16);
        for (int index = 0; index < beamCount; index++) {
                DynamicRenderScene.Beam beam = dynamicScene.beams().get(index);
                putUvec4(
                        buffer,
                        beam.rgba8(),
                        beam.kind().ordinal(),
                        beam.textureKey(),
                        beam.packedLight()
                );
        }
        buffer.position(LOCAL_LIGHT_POSITION_RECORD * 16);
        int packedLocalLights = 0;
        for (DynamicRenderScene.SceneLight light : dynamicScene.lights()) {
            if (packedLocalLights >= localLightCount) {
                break;
            }
            if (!isLocalLight(light)) {
                continue;
            }
            putVec4(
                    buffer,
                    (float) light.x(),
                    (float) light.y(),
                    (float) light.z(),
                    clamp(light.radius(), 0.001F, 1024.0F)
            );
            packedLocalLights++;
        }
        buffer.position(LOCAL_LIGHT_COLOR_RECORD * 16);
        packedLocalLights = 0;
        for (DynamicRenderScene.SceneLight light : dynamicScene.lights()) {
            if (packedLocalLights >= localLightCount) {
                break;
            }
            if (!isLocalLight(light)) {
                continue;
            }
            putUvec4(
                    buffer,
                    packLightRgb8(light.rgb8()),
                    light.kind().ordinal(),
                    Float.floatToRawIntBits(clamp(light.intensity(), 0.0F, 4096.0F)),
                    light.castsShadow() ? 1 : 0
            );
            packedLocalLights++;
        }
        buffer.position(ENVIRONMENT_RECORD * 16);
        DynamicRenderScene.EnvironmentState environmentState =
                active ? dynamicScene.environmentState() : DynamicRenderScene.EnvironmentState.unknown();
        putVec4(
                buffer,
                environmentState.fogRed(),
                environmentState.fogGreen(),
                environmentState.fogBlue(),
                environmentState.fogKnown() ? 1.0F : 0.0F
        );
        putVec4(
                buffer,
                environmentState.environmentalStart(),
                environmentState.environmentalEnd(),
                environmentState.renderDistanceStart(),
                environmentState.renderDistanceEnd()
        );
        putVec4(
                buffer,
                environmentState.skyEnd(),
                environmentState.cloudEnd(),
                environmentState.cloudHeight(),
                environmentState.cloudRange()
        );
        int environmentFlags = 0;
        if (environmentState.fogKnown()) {
            environmentFlags |= DYNAMIC_ENVIRONMENT_FLAG_FOG_KNOWN;
        }
        if (environmentState.cloudKnown()) {
            environmentFlags |= DYNAMIC_ENVIRONMENT_FLAG_CLOUD_KNOWN;
        }
        if (environmentState.skyVisible()) {
            environmentFlags |= DYNAMIC_ENVIRONMENT_FLAG_SKY_VISIBLE;
        }
        putUvec4(
                buffer,
                environmentState.cloudRgba8(),
                environmentState.cloudStatus(),
                environmentFlags,
                weatherColumnCount
        );
        /* Clock/fog alpha are frame uniforms so this persistent SSBO stays stable between scene changes. */
        putVec4(buffer, 0.0F, 0.0F, 0.0F, 0.0F);
        for (int index = 0; index < weatherColumnCount; index++) {
                DynamicRenderScene.WeatherColumn column = dynamicScene.weatherColumns().get(index);
                putVec4(
                        buffer,
                        (float) column.x(),
                        (float) column.z(),
                        column.bottomY(),
                        column.topY()
                );
        }
        buffer.position(WEATHER_DATA_RECORD * 16);
        for (int index = 0; index < weatherColumnCount; index++) {
                DynamicRenderScene.WeatherColumn column = dynamicScene.weatherColumns().get(index);
                putVec4(
                        buffer,
                        column.uOffset(),
                        column.vOffset(),
                        column.alpha(),
                        0.0F
                );
        }
        buffer.position(WEATHER_META_RECORD * 16);
        for (int index = 0; index < weatherColumnCount; index++) {
                DynamicRenderScene.WeatherColumn column = dynamicScene.weatherColumns().get(index);
                putUvec4(
                        buffer,
                        column.kind().ordinal(),
                        column.lightCoords(),
                        0,
                        0
                );
        }
        buffer.position(BLOCK_DECAL_INFO_RECORD * 16);
        putUvec4(buffer, blockDecalCount, BLOCK_DECAL_TABLE_SLOTS - 1, 0, 0);
        int minimumBlockX = Integer.MAX_VALUE;
        int minimumBlockY = Integer.MAX_VALUE;
        int minimumBlockZ = Integer.MAX_VALUE;
        int maximumBlockX = Integer.MIN_VALUE;
        int maximumBlockY = Integer.MIN_VALUE;
        int maximumBlockZ = Integer.MIN_VALUE;
        for (int index = 0; index < blockDecalCount; index++) {
            DynamicRenderScene.BlockDecal decal = dynamicScene.blockDecals().get(index);
            minimumBlockX = Math.min(minimumBlockX, decal.blockX());
            minimumBlockY = Math.min(minimumBlockY, decal.blockY());
            minimumBlockZ = Math.min(minimumBlockZ, decal.blockZ());
            maximumBlockX = Math.max(maximumBlockX, decal.blockX());
            maximumBlockY = Math.max(maximumBlockY, decal.blockY());
            maximumBlockZ = Math.max(maximumBlockZ, decal.blockZ());
        }
        buffer.position(BLOCK_DECAL_BOUNDS_MIN_RECORD * 16);
        putUvec4(
                buffer,
                blockDecalCount == 0 ? 0 : minimumBlockX - 1,
                blockDecalCount == 0 ? 0 : minimumBlockY - 1,
                blockDecalCount == 0 ? 0 : minimumBlockZ - 1,
                0
        );
        putUvec4(
                buffer,
                blockDecalCount == 0 ? 0 : maximumBlockX + 1,
                blockDecalCount == 0 ? 0 : maximumBlockY + 1,
                blockDecalCount == 0 ? 0 : maximumBlockZ + 1,
                0
        );
        boolean[] occupiedBlockDecalSlots = new boolean[BLOCK_DECAL_TABLE_SLOTS];
        for (int index = 0; index < blockDecalCount; index++) {
            DynamicRenderScene.BlockDecal decal = dynamicScene.blockDecals().get(index);
            int slot = blockDecalTableSlot(
                    decal.blockX(), decal.blockY(), decal.blockZ(), occupiedBlockDecalSlots
            );
            buffer.position((BLOCK_DECAL_RECORD + slot) * 16);
            putUvec4(
                    buffer,
                    decal.blockX(),
                    decal.blockY(),
                    decal.blockZ(),
                    decal.textureId()
            );
            buffer.position((BLOCK_DECAL_OFFSET_RECORD + slot) * 16);
            putVec4(buffer, decal.offsetX(), decal.offsetY(), decal.offsetZ(), decal.progress());
        }
        buffer.position(PARTICLE_TILE_INFO_RECORD * 16);
        ParticleTileUploadIndex particleTiles = telemetryOwner == null
                ? ParticleTileUploadIndex.fromPublic(
                buildParticleTileIndex(dynamicScene, frameState, particleCount)
        )
                : telemetryOwner.particleTileScratch.build(dynamicScene, frameState, particleCount);
        if (telemetryOwner != null) {
            telemetryOwner.recordParticleTileIndex(particleCount, particleTiles);
        }
        putUvec4(
                buffer,
                PARTICLE_TILE_COLUMNS,
                PARTICLE_TILE_ROWS,
                particleTiles.referenceCount(),
                particleTiles.fallbackToFullScan() ? 1 : 0
        );
        for (int tile = 0; tile < PARTICLE_TILE_COUNT; tile++) {
            putUvec4(buffer, particleTiles.offsets()[tile], particleTiles.counts()[tile], 0, 0);
        }
        int[] references = particleTiles.references();
        int referenceCount = particleTiles.referenceCount();
        for (int record = 0; record < MAX_PARTICLE_TILE_REFERENCES / 4; record++) {
            int base = record * 4;
            putUvec4(
                    buffer,
                    base < referenceCount ? references[base] : 0,
                    base + 1 < referenceCount ? references[base + 1] : 0,
                    base + 2 < referenceCount ? references[base + 2] : 0,
                    base + 3 < referenceCount ? references[base + 3] : 0
            );
        }
    }

    private static PackedDynamicScene packDynamicSceneUpload(
            DynamicRenderScene scene,
            RendererFrameState frameState,
            RtRayTracingPipeline telemetryOwner,
            byte[] staging
    ) {
        packDynamicSceneInto(scene, frameState, telemetryOwner, staging);
        byte[] bytes = staging;
        boolean active = scene.hasSceneUpdate();
        int celestialCount = active ? Math.min(scene.celestialBodies().size(), MAX_DYNAMIC_CELESTIAL_BODIES) : 0;
        int primitiveCount = active ? Math.min(countAnalyticPrimitives(scene), MAX_DYNAMIC_PRIMITIVES) : 0;
        int particleCount = active ? Math.min(scene.particles().size(), MAX_DYNAMIC_PARTICLES) : 0;
        int beamCount = active ? Math.min(scene.beams().size(), MAX_DYNAMIC_BEAMS) : 0;
        int lightCount = active ? Math.min(countLocalLights(scene), MAX_DYNAMIC_LIGHTS) : 0;
        int weatherCount = active ? Math.min(scene.weatherColumns().size(), MAX_DYNAMIC_WEATHER_COLUMNS) : 0;
        int particleTileReferenceCount = ByteBuffer.wrap(bytes)
                .order(ByteOrder.LITTLE_ENDIAN)
                .getInt(PARTICLE_TILE_INFO_RECORD * 16 + 8);
        ArrayList<UploadRange> ranges = new ArrayList<>();
        addRecordRange(ranges, DYNAMIC_HEADER_RECORD, DYNAMIC_SCENE_HEADER_VEC4_RECORDS);
        addRecordRange(ranges, CELESTIAL_DIRECTION_RECORD, celestialCount);
        addRecordRange(ranges, CELESTIAL_COLOR_RECORD, celestialCount);
        addRecordRange(ranges, PRIMITIVE_POSITION_RECORD, primitiveCount);
        addRecordRange(ranges, PRIMITIVE_COLOR_RECORD, primitiveCount);
        addRecordRange(ranges, PARTICLE_POSITION_RECORD, particleCount);
        addRecordRange(ranges, PARTICLE_COLOR_RECORD, particleCount);
        addRecordRange(ranges, PARTICLE_ROTATION_RECORD, particleCount);
        addRecordRange(ranges, PARTICLE_UV_RECORD, particleCount);
        addRecordRange(ranges, PARTICLE_LIFECYCLE_RECORD, particleCount);
        addRecordRange(ranges, BEAM_START_RECORD, beamCount);
        addRecordRange(ranges, BEAM_END_RECORD, beamCount);
        addRecordRange(ranges, BEAM_COLOR_RECORD, beamCount);
        addRecordRange(ranges, LOCAL_LIGHT_POSITION_RECORD, lightCount);
        addRecordRange(ranges, LOCAL_LIGHT_COLOR_RECORD, lightCount);
        addRecordRange(ranges, ENVIRONMENT_RECORD, 5);
        addRecordRange(ranges, WEATHER_BOUNDS_RECORD, weatherCount);
        addRecordRange(ranges, WEATHER_DATA_RECORD, weatherCount);
        addRecordRange(ranges, WEATHER_META_RECORD, weatherCount);
        addRecordRange(
                ranges,
                BLOCK_DECAL_INFO_RECORD,
                BLOCK_DECAL_OFFSET_RECORD + BLOCK_DECAL_TABLE_SLOTS - BLOCK_DECAL_INFO_RECORD
        );
        addRecordRange(ranges, PARTICLE_TILE_INFO_RECORD, 1 + PARTICLE_TILE_COUNT);
        addRecordRange(ranges, PARTICLE_TILE_INDICES_RECORD, (particleTileReferenceCount + 3) / 4);
        return new PackedDynamicScene(bytes, mergeUploadRanges(ranges));
    }

    private static void addRecordRange(List<UploadRange> ranges, int firstRecord, int recordCount) {
        if (recordCount > 0) {
            ranges.add(new UploadRange(firstRecord * 16, recordCount * 16));
        }
    }

    static int blockDecalTableSlot(int blockX, int blockY, int blockZ, boolean[] occupiedSlots) {
        Objects.requireNonNull(occupiedSlots, "occupiedSlots");
        if (occupiedSlots.length != BLOCK_DECAL_TABLE_SLOTS) {
            throw new IllegalArgumentException("block decal table occupancy must match the shader ABI");
        }
        int hash = blockX * 0x8DA6_B343 ^ blockY * 0xD816_3841 ^ blockZ * 0xCB1A_B31F;
        hash ^= hash >>> 16;
        int mask = occupiedSlots.length - 1;
        for (int probe = 0; probe < occupiedSlots.length; probe++) {
            int slot = (hash + probe) & mask;
            if (!occupiedSlots[slot]) {
                occupiedSlots[slot] = true;
                return slot;
            }
        }
        throw new IllegalStateException("block decal hash table is full");
    }

    public static List<UploadRange> mergeUploadRanges(List<UploadRange> ranges) {
        if (ranges.isEmpty()) {
            return List.of();
        }
        ArrayList<UploadRange> merged = new ArrayList<>();
        UploadRange current = ranges.get(0);
        for (int index = 1; index < ranges.size(); index++) {
            UploadRange next = ranges.get(index);
            if (current.endOffsetBytes() == next.offsetBytes()) {
                current = new UploadRange(current.offsetBytes(), current.byteCount() + next.byteCount());
            } else {
                merged.add(current);
                current = next;
            }
        }
        merged.add(current);
        return List.copyOf(merged);
    }

    /**
     * Converts the immutable shader ABI into persistent 16-byte update units.
     * A slot's first use must initialize its full buffer; later calls compare
     * every record against the bytes that were successfully submitted for that
     * same slot. This preserves stale-record safety while eliminating copies of
     * lightmap, particle and material-adjacent regions that did not change.
     */
    public static List<UploadRange> dynamicSceneDirtyUploadRanges(
            byte[] committed,
            byte[] current,
            boolean initialized
    ) {
        Objects.requireNonNull(committed, "committed");
        Objects.requireNonNull(current, "current");
        if (committed.length != DYNAMIC_SCENE_BUFFER_BYTES || current.length != DYNAMIC_SCENE_BUFFER_BYTES) {
            throw new IllegalArgumentException("dynamic scene byte mirrors must match the shader ABI");
        }
        return dynamicSceneDirtyUploadRangesWithinCandidates(
                committed,
                current,
                initialized,
                List.of(new UploadRange(0, DYNAMIC_SCENE_BUFFER_BYTES))
        );
    }

    public static List<UploadRange> dynamicSceneDirtyUploadRangesWithinCandidates(
            byte[] committed,
            byte[] current,
            boolean initialized,
            List<UploadRange> candidateRanges
    ) {
        Objects.requireNonNull(candidateRanges, "candidateRanges");
        if (!initialized) {
            return List.of(new UploadRange(0, DYNAMIC_SCENE_BUFFER_BYTES));
        }
        ArrayList<UploadRange> ranges = new ArrayList<>();
        int previousCandidateEnd = 0;
        for (UploadRange candidate : candidateRanges) {
            if ((candidate.offsetBytes() & 15) != 0 || (candidate.byteCount() & 15) != 0
                    || candidate.endOffsetBytes() > DYNAMIC_SCENE_BUFFER_BYTES
                    || candidate.offsetBytes() < previousCandidateEnd) {
                throw new IllegalArgumentException("dynamic scene candidate ranges must be bounded vec4 records");
            }
            previousCandidateEnd = candidate.endOffsetBytes();
            int firstChangedOffset = -1;
            for (int offset = candidate.offsetBytes(); offset < candidate.endOffsetBytes(); offset += 16) {
                boolean changed = false;
                for (int byteIndex = 0; byteIndex < 16; byteIndex++) {
                    if (committed[offset + byteIndex] != current[offset + byteIndex]) {
                        changed = true;
                        break;
                    }
                }
                if (changed) {
                    if (firstChangedOffset < 0) {
                        firstChangedOffset = offset;
                    }
                } else if (firstChangedOffset >= 0) {
                    ranges.add(new UploadRange(firstChangedOffset, offset - firstChangedOffset));
                    firstChangedOffset = -1;
                }
            }
            if (firstChangedOffset >= 0) {
                ranges.add(new UploadRange(firstChangedOffset, candidate.endOffsetBytes() - firstChangedOffset));
            }
        }
        return ranges.isEmpty() ? List.of() : mergeUploadRanges(ranges);
    }

    public record UploadRange(int offsetBytes, int byteCount) {
        public UploadRange {
            if (offsetBytes < 0 || byteCount <= 0 || (offsetBytes & 3) != 0 || (byteCount & 3) != 0) {
                throw new IllegalArgumentException("upload ranges must be positive and 4-byte aligned");
            }
        }

        int endOffsetBytes() {
            return Math.addExact(offsetBytes, byteCount);
        }
    }

    private record PackedDynamicScene(byte[] bytes, List<UploadRange> ranges) {
    }

    private record DynamicSceneUploadTiming(long packNanos, long commandNanos) {
    }

    /**
     * Smoke-only dirty-record evidence for the persistent dynamic SSBO. The
     * existing `revision` is intentionally not used as an upload decision: a
     * moving entity changes it every frame even when lightmap/material/particle
     * regions are byte-identical. This ledger first records the actual region
     * churn from the upload planner's already-computed ranges. Diagnostics must
     * never rescan or copy the complete frame buffer after the upload decision.
     */
    private final class DynamicSceneRangeDiffLedger {
        private static final DynamicSceneRange[] RANGES = {
                new DynamicSceneRange("header", DYNAMIC_HEADER_RECORD, 12),
                new DynamicSceneRange("lightmapLut", 12, DYNAMIC_SCENE_LIGHTMAP_RGBA_RECORDS),
                new DynamicSceneRange("celestial", CELESTIAL_DIRECTION_RECORD, MAX_DYNAMIC_CELESTIAL_BODIES * 2),
                new DynamicSceneRange("analytic", PRIMITIVE_POSITION_RECORD, MAX_DYNAMIC_PRIMITIVES * 2),
                new DynamicSceneRange("particles", PARTICLE_POSITION_RECORD, MAX_DYNAMIC_PARTICLES * 5),
                new DynamicSceneRange("beams", BEAM_START_RECORD, MAX_DYNAMIC_BEAMS * 3),
                new DynamicSceneRange("localLights", LOCAL_LIGHT_POSITION_RECORD, MAX_DYNAMIC_LIGHTS * 2),
                new DynamicSceneRange("environment", ENVIRONMENT_RECORD, DYNAMIC_SCENE_ENVIRONMENT_VEC4_RECORDS),
                new DynamicSceneRange(
                        "particleTiles",
                        PARTICLE_TILE_INFO_RECORD,
                        1 + PARTICLE_TILE_COUNT + MAX_PARTICLE_TILE_REFERENCES / 4
                )
        };

        private final long[] changedFrames = new long[RANGES.length];
        private final long[] changedBytes = new long[RANGES.length];
        private long samples;
        private long windowStartNanos;

        void record(List<UploadRange> dirtyRanges) {
            if (!diagnostics.builds().enabled()) {
                return;
            }
            for (int index = 0; index < RANGES.length; index++) {
                DynamicSceneRange range = RANGES[index];
                int changed = changedBytes(dirtyRanges, range);
                if (changed > 0) {
                    changedFrames[index]++;
                    changedBytes[index] += changed;
                }
            }
            recordWindow();
        }

        private static int changedBytes(List<UploadRange> dirtyRanges, DynamicSceneRange range) {
            int changed = 0;
            int rangeStart = range.offsetBytes();
            int rangeEnd = rangeStart + range.byteCount();
            for (UploadRange dirty : dirtyRanges) {
                int overlapStart = Math.max(rangeStart, dirty.offsetBytes());
                int overlapEnd = Math.min(rangeEnd, dirty.endOffsetBytes());
                changed += Math.max(0, overlapEnd - overlapStart);
            }
            return changed;
        }

        private void recordWindow() {
            long now = System.nanoTime();
            if (windowStartNanos == 0L) {
                windowStartNanos = now;
            }
            samples++;
            if (now - windowStartNanos < 1_000_000_000L) {
                return;
            }
            StringBuilder details = new StringBuilder("samples=").append(samples).append(", ranges={");
            for (int index = 0; index < RANGES.length; index++) {
                if (index > 0) {
                    details.append(',');
                }
                DynamicSceneRange range = RANGES[index];
                details.append(range.name())
                        .append(":frames=").append(changedFrames[index])
                        .append("/bytes=").append(changedBytes[index])
                        .append("/capacity=").append(range.byteCount());
            }
            details.append('}');
            diagnostics.builds().aggregate("dynamicSceneRangeDiff", details.toString());
            windowStartNanos = now;
            samples = 0L;
            java.util.Arrays.fill(changedFrames, 0L);
            java.util.Arrays.fill(changedBytes, 0L);
        }
    }

    private record DynamicSceneRange(String name, int firstRecord, int recordCount) {
        private DynamicSceneRange {
            if (name == null || name.isBlank() || firstRecord < 0 || recordCount <= 0) {
                throw new IllegalArgumentException("dynamic scene range must be named and non-empty");
            }
        }

        private int offsetBytes() {
            return firstRecord * 16;
        }

        private int byteCount() {
            return recordCount * 16;
        }
    }

    public static ParticleTileIndex buildParticleTileIndex(
            DynamicRenderScene scene,
            RendererFrameState frameState,
            int particleCount
    ) {
        if (particleCount <= 0) {
            return ParticleTileIndex.empty();
        }
        if (!frameState.valid()) {
            return ParticleTileIndex.fullScan(ParticleTileFallback.INVALID_FRAME);
        }
        CameraRayMath.RayScale scale = CameraRayMath.rayScale(
                frameState,
                frameState.targetWidth(),
                frameState.targetHeight()
        );
        int[][] particleBounds = new int[particleCount][4];
        int[] counts = new int[PARTICLE_TILE_COUNT];
        long references = 0L;
        for (int particleIndex = 0; particleIndex < particleCount; particleIndex++) {
            DynamicRenderScene.BillboardParticle particle = scene.particles().get(particleIndex);
            double rx = particle.x() - frameState.cameraX();
            double ry = particle.y() - frameState.cameraY();
            double rz = particle.z() - frameState.cameraZ();
            double depth = rx * frameState.cameraForwardX()
                    + ry * frameState.cameraForwardY()
                    + rz * frameState.cameraForwardZ();
            // MC rotates a square quad around the view axis.  Its half diagonal,
            // not its half width, is the conservative screen-space bound.
            double radius = particle.size() * 0.5 * Math.sqrt(2.0);
            if (depth <= radius + 0.001) {
                return ParticleTileIndex.fullScan(ParticleTileFallback.NEAR_PLANE_INTERSECTION);
            }
            double centerX = (rx * frameState.cameraRightX()
                    + ry * frameState.cameraRightY()
                    + rz * frameState.cameraRightZ()) / (depth * scale.horizontalTan());
            double centerY = (rx * frameState.cameraUpX()
                    + ry * frameState.cameraUpY()
                    + rz * frameState.cameraUpZ()) / (depth * scale.verticalTan());
            double radiusX = radius / ((depth - radius) * scale.horizontalTan());
            double radiusY = radius / ((depth - radius) * scale.verticalTan());
            int minX = tileCoordinate(centerX - radiusX, PARTICLE_TILE_COLUMNS);
            int maxX = tileCoordinate(centerX + radiusX, PARTICLE_TILE_COLUMNS);
            int minY = tileCoordinate(-centerY - radiusY, PARTICLE_TILE_ROWS);
            int maxY = tileCoordinate(-centerY + radiusY, PARTICLE_TILE_ROWS);
            if (maxX < 0 || minX >= PARTICLE_TILE_COLUMNS || maxY < 0 || minY >= PARTICLE_TILE_ROWS) {
                particleBounds[particleIndex] = new int[]{0, -1, 0, -1};
                continue;
            }
            minX = Math.max(0, minX);
            maxX = Math.min(PARTICLE_TILE_COLUMNS - 1, maxX);
            minY = Math.max(0, minY);
            maxY = Math.min(PARTICLE_TILE_ROWS - 1, maxY);
            particleBounds[particleIndex] = new int[]{minX, maxX, minY, maxY};
            references += (long) (maxX - minX + 1) * (maxY - minY + 1);
            if (references > MAX_PARTICLE_TILE_REFERENCES) {
                return ParticleTileIndex.fullScan(ParticleTileFallback.REFERENCE_CAPACITY);
            }
            for (int y = minY; y <= maxY; y++) {
                for (int x = minX; x <= maxX; x++) {
                    counts[y * PARTICLE_TILE_COLUMNS + x]++;
                }
            }
        }
        int[] offsets = new int[PARTICLE_TILE_COUNT];
        int cursor = 0;
        for (int tile = 0; tile < PARTICLE_TILE_COUNT; tile++) {
            offsets[tile] = cursor;
            cursor += counts[tile];
        }
        int[] tileCursors = offsets.clone();
        int[] packedReferences = new int[cursor];
        for (int particleIndex = 0; particleIndex < particleCount; particleIndex++) {
            int[] bounds = particleBounds[particleIndex];
            for (int y = bounds[2]; y <= bounds[3]; y++) {
                for (int x = bounds[0]; x <= bounds[1]; x++) {
                    int tile = y * PARTICLE_TILE_COLUMNS + x;
                    packedReferences[tileCursors[tile]++] = particleIndex;
                }
            }
        }
        return new ParticleTileIndex(offsets, counts, packedReferences, ParticleTileFallback.NONE);
    }

    private static int tileCoordinate(double ndc, int tileCount) {
        return (int) Math.floor((ndc * 0.5 + 0.5) * tileCount);
    }

    private void recordParticleTileIndex(int particleCount, ParticleTileMetrics index) {
        if (!diagnostics.builds().enabled()) {
            return;
        }
        long now = System.nanoTime();
        if (particleTileWindowStartNanos == 0L) {
            particleTileWindowStartNanos = now;
        }
        particleTileWindowSamples++;
        particleTileWindowParticles += particleCount;
        particleTileWindowReferences += index.referenceCount();
        int occupiedTiles = 0;
        int candidateSum = 0;
        int maxCandidates = 0;
        for (int count : index.counts()) {
            if (count > 0) {
                occupiedTiles++;
                candidateSum += count;
                maxCandidates = Math.max(maxCandidates, count);
            }
        }
        particleTileWindowOccupiedTiles += occupiedTiles;
        particleTileWindowCandidateSum += candidateSum;
        particleTileWindowMaxCandidates = Math.max(particleTileWindowMaxCandidates, maxCandidates);
        particleTileWindowFallbacks[index.fallback().ordinal()]++;
        if (now - particleTileWindowStartNanos < 1_000_000_000L) {
            return;
        }
        StringBuilder fallbackSummary = new StringBuilder();
        for (ParticleTileFallback fallback : ParticleTileFallback.values()) {
            long samples = particleTileWindowFallbacks[fallback.ordinal()];
            if (fallback != ParticleTileFallback.NONE && samples > 0L) {
                if (!fallbackSummary.isEmpty()) {
                    fallbackSummary.append('|');
                }
                fallbackSummary.append(fallback.name()).append(':').append(samples);
            }
        }
        diagnostics.builds().aggregate(
                "particleTileIndex",
                "samples=" + particleTileWindowSamples
                        + ", particles=" + particleTileWindowParticles
                        + ", references=" + particleTileWindowReferences
                        + ", occupiedTiles=" + particleTileWindowOccupiedTiles
                        + ", maxCandidatesPerTile=" + particleTileWindowMaxCandidates
                        + ", avgCandidatesPerOccupiedTile="
                        + (particleTileWindowOccupiedTiles == 0L
                        ? 0.0D
                        : particleTileWindowCandidateSum / (double) particleTileWindowOccupiedTiles)
                        + ", fallbacks=" + (fallbackSummary.isEmpty() ? "none" : fallbackSummary)
        );
        particleTileWindowStartNanos = now;
        particleTileWindowSamples = 0L;
        particleTileWindowParticles = 0L;
        particleTileWindowReferences = 0L;
        particleTileWindowOccupiedTiles = 0L;
        particleTileWindowCandidateSum = 0L;
        particleTileWindowMaxCandidates = 0;
        java.util.Arrays.fill(particleTileWindowFallbacks, 0L);
    }

    public enum ParticleTileFallback {
        NONE,
        INVALID_FRAME,
        NEAR_PLANE_INTERSECTION,
        REFERENCE_CAPACITY
    }

    private interface ParticleTileMetrics {
        int[] counts();

        int referenceCount();

        ParticleTileFallback fallback();

        default boolean fallbackToFullScan() {
            return fallback() != ParticleTileFallback.NONE;
        }
    }

    public record ParticleTileIndex(
            int[] offsets,
            int[] counts,
            int[] references,
            ParticleTileFallback fallback
    ) implements ParticleTileMetrics {
        private static final ParticleTileIndex EMPTY = new ParticleTileIndex(
                new int[PARTICLE_TILE_COUNT], new int[PARTICLE_TILE_COUNT], new int[0], ParticleTileFallback.NONE
        );

        public ParticleTileIndex {
            Objects.requireNonNull(fallback, "fallback");
            offsets = offsets.clone();
            counts = counts.clone();
            references = references.clone();
        }

        static ParticleTileIndex empty() {
            return EMPTY;
        }

        static ParticleTileIndex fullScan(ParticleTileFallback fallback) {
            if (fallback == ParticleTileFallback.NONE) {
                throw new IllegalArgumentException("full scan requires a failure reason");
            }
            return new ParticleTileIndex(
                    new int[PARTICLE_TILE_COUNT], new int[PARTICLE_TILE_COUNT], new int[0], fallback
            );
        }

        public boolean fallbackToFullScan() {
            return fallback != ParticleTileFallback.NONE;
        }

        public int referenceCount() {
            return references.length;
        }
    }

    /**
     * Pipeline-owned particle binning workspace.
     *
     * <p>The public builder intentionally returns defensive arrays for tests and
     * external callers. The dispatch path is single-owner and consumes the index
     * synchronously, so retaining bounded scratch removes one bounds matrix and
     * four tile/reference arrays per animated frame without weakening lifetime
     * safety.</p>
     */
    private static final class ParticleTileScratch {
        private int[] particleBounds = new int[0];
        private final int[] counts = new int[PARTICLE_TILE_COUNT];
        private final int[] offsets = new int[PARTICLE_TILE_COUNT];
        private final int[] cursors = new int[PARTICLE_TILE_COUNT];
        private final int[] references = new int[MAX_PARTICLE_TILE_REFERENCES];

        private ParticleTileUploadIndex build(
                DynamicRenderScene scene,
                RendererFrameState frameState,
                int particleCount
        ) {
            java.util.Arrays.fill(counts, 0);
            java.util.Arrays.fill(offsets, 0);
            if (particleCount <= 0) {
                return publication(0, ParticleTileFallback.NONE);
            }
            if (!frameState.valid()) {
                return publication(0, ParticleTileFallback.INVALID_FRAME);
            }
            ensureParticleCapacity(particleCount);
            CameraRayMath.RayScale scale = CameraRayMath.rayScale(
                    frameState,
                    frameState.targetWidth(),
                    frameState.targetHeight()
            );
            int referenceCount = 0;
            for (int particleIndex = 0; particleIndex < particleCount; particleIndex++) {
                DynamicRenderScene.BillboardParticle particle = scene.particles().get(particleIndex);
                double rx = particle.x() - frameState.cameraX();
                double ry = particle.y() - frameState.cameraY();
                double rz = particle.z() - frameState.cameraZ();
                double depth = rx * frameState.cameraForwardX()
                        + ry * frameState.cameraForwardY()
                        + rz * frameState.cameraForwardZ();
                double radius = particle.size() * 0.5 * Math.sqrt(2.0);
                if (depth <= radius + 0.001) {
                    return fallback(ParticleTileFallback.NEAR_PLANE_INTERSECTION);
                }
                double centerX = (rx * frameState.cameraRightX()
                        + ry * frameState.cameraRightY()
                        + rz * frameState.cameraRightZ()) / (depth * scale.horizontalTan());
                double centerY = (rx * frameState.cameraUpX()
                        + ry * frameState.cameraUpY()
                        + rz * frameState.cameraUpZ()) / (depth * scale.verticalTan());
                double radiusX = radius / ((depth - radius) * scale.horizontalTan());
                double radiusY = radius / ((depth - radius) * scale.verticalTan());
                int minX = tileCoordinate(centerX - radiusX, PARTICLE_TILE_COLUMNS);
                int maxX = tileCoordinate(centerX + radiusX, PARTICLE_TILE_COLUMNS);
                int minY = tileCoordinate(-centerY - radiusY, PARTICLE_TILE_ROWS);
                int maxY = tileCoordinate(-centerY + radiusY, PARTICLE_TILE_ROWS);
                int bounds = particleIndex * 4;
                if (maxX < 0 || minX >= PARTICLE_TILE_COLUMNS
                        || maxY < 0 || minY >= PARTICLE_TILE_ROWS) {
                    particleBounds[bounds] = 0;
                    particleBounds[bounds + 1] = -1;
                    particleBounds[bounds + 2] = 0;
                    particleBounds[bounds + 3] = -1;
                    continue;
                }
                minX = Math.max(0, minX);
                maxX = Math.min(PARTICLE_TILE_COLUMNS - 1, maxX);
                minY = Math.max(0, minY);
                maxY = Math.min(PARTICLE_TILE_ROWS - 1, maxY);
                particleBounds[bounds] = minX;
                particleBounds[bounds + 1] = maxX;
                particleBounds[bounds + 2] = minY;
                particleBounds[bounds + 3] = maxY;
                referenceCount = Math.addExact(
                        referenceCount,
                        (maxX - minX + 1) * (maxY - minY + 1)
                );
                if (referenceCount > MAX_PARTICLE_TILE_REFERENCES) {
                    return fallback(ParticleTileFallback.REFERENCE_CAPACITY);
                }
                for (int y = minY; y <= maxY; y++) {
                    for (int x = minX; x <= maxX; x++) {
                        counts[y * PARTICLE_TILE_COLUMNS + x]++;
                    }
                }
            }
            int cursor = 0;
            for (int tile = 0; tile < PARTICLE_TILE_COUNT; tile++) {
                offsets[tile] = cursor;
                cursor += counts[tile];
                cursors[tile] = offsets[tile];
            }
            if (cursor != referenceCount) {
                throw new IllegalStateException("particle tile reference count changed during publication");
            }
            for (int particleIndex = 0; particleIndex < particleCount; particleIndex++) {
                int bounds = particleIndex * 4;
                for (int y = particleBounds[bounds + 2]; y <= particleBounds[bounds + 3]; y++) {
                    for (int x = particleBounds[bounds]; x <= particleBounds[bounds + 1]; x++) {
                        int tile = y * PARTICLE_TILE_COLUMNS + x;
                        references[cursors[tile]++] = particleIndex;
                    }
                }
            }
            return publication(referenceCount, ParticleTileFallback.NONE);
        }

        private ParticleTileUploadIndex fallback(ParticleTileFallback fallback) {
            java.util.Arrays.fill(counts, 0);
            java.util.Arrays.fill(offsets, 0);
            return publication(0, fallback);
        }

        private ParticleTileUploadIndex publication(int referenceCount, ParticleTileFallback fallback) {
            return new ParticleTileUploadIndex(offsets, counts, references, referenceCount, fallback);
        }

        private void ensureParticleCapacity(int particleCount) {
            int required = Math.multiplyExact(particleCount, 4);
            if (required <= particleBounds.length) {
                return;
            }
            int capacity = Math.max(16, particleBounds.length);
            while (capacity < required) {
                capacity = Math.multiplyExact(capacity, 2);
            }
            particleBounds = new int[capacity];
        }
    }

    private record ParticleTileUploadIndex(
            int[] offsets,
            int[] counts,
            int[] references,
            int referenceCount,
            ParticleTileFallback fallback
    ) implements ParticleTileMetrics {
        private ParticleTileUploadIndex {
            Objects.requireNonNull(offsets, "offsets");
            Objects.requireNonNull(counts, "counts");
            Objects.requireNonNull(references, "references");
            Objects.requireNonNull(fallback, "fallback");
            if (referenceCount < 0 || referenceCount > references.length) {
                throw new IllegalArgumentException("particle reference count exceeds scratch capacity");
            }
        }

        private static ParticleTileUploadIndex fromPublic(ParticleTileIndex index) {
            return new ParticleTileUploadIndex(
                    index.offsets(),
                    index.counts(),
                    index.references(),
                    index.referenceCount(),
                    index.fallback()
            );
        }
    }

    private static int countAnalyticPrimitives(DynamicRenderScene dynamicScene) {
        int count = 0;
        for (DynamicRenderScene.DynamicPrimitive primitive : dynamicScene.primitives()) {
            if (!primitive.usesAnalyticFastPath()) {
                continue;
            }
            count++;
            if (count >= MAX_DYNAMIC_PRIMITIVES) {
                return MAX_DYNAMIC_PRIMITIVES;
            }
        }
        return count;
    }

    private static DynamicRenderScene.DynamicPrimitive analyticPrimitiveAt(
            DynamicRenderScene dynamicScene,
            int targetIndex
    ) {
        int index = 0;
        for (DynamicRenderScene.DynamicPrimitive primitive : dynamicScene.primitives()) {
            if (!primitive.usesAnalyticFastPath()) {
                continue;
            }
            if (index == targetIndex) {
                return primitive;
            }
            index++;
        }
        throw new IllegalArgumentException("analytic primitive index outside packed dynamic scene: " + targetIndex);
    }

    public static byte[] packFrameUniforms(RendererFrameState frameState, int outputWidth, int outputHeight, int renderMode) {
        return packFrameUniforms(frameState, frameState.frameEnvironment(), outputWidth, outputHeight, renderMode, 0);
    }

    public static byte[] packFrameUniforms(
            RendererFrameState frameState,
            int outputWidth,
            int outputHeight,
            int renderMode,
            int terrainMaterialCount
    ) {
        return packFrameUniforms(
                frameState,
                frameState.frameEnvironment(),
                outputWidth,
                outputHeight,
                renderMode,
                terrainMaterialCount
        );
    }

    public static byte[] packFrameUniforms(
            RendererFrameState frameState,
            DynamicRenderScene.EnvironmentState environmentState,
            int outputWidth,
            int outputHeight,
            int renderMode
    ) {
        return packFrameUniforms(
                frameState,
                RendererFrameEnvironment.from(environmentState),
                outputWidth,
                outputHeight,
                renderMode,
                0
        );
    }

    private static byte[] packFrameUniforms(
            RendererFrameState frameState,
            RendererFrameEnvironment frameEnvironment,
            int outputWidth,
            int outputHeight,
            int renderMode,
            int terrainMaterialCount
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(frameEnvironment, "frameEnvironment");
        if (!frameState.valid()) {
            throw new IllegalArgumentException("frameState must be valid");
        }
        if (outputWidth <= 0 || outputHeight <= 0) {
            throw new IllegalArgumentException("output dimensions must be positive");
        }
        if (renderMode != WORLD_MODE && renderMode != BOOTSTRAP_MODE) {
            throw new IllegalArgumentException("unknown RT render mode: " + renderMode);
        }
        if (terrainMaterialCount < 0
                || terrainMaterialCount > RtDynamicBlasCache.DYNAMIC_MATERIAL_INDEX_BIT) {
            throw new IllegalArgumentException("terrainMaterialCount overlaps the stable dynamic material namespace");
        }

        float aspect = outputWidth / (float) outputHeight;
        CameraRayMath.RayScale rayScale = CameraRayMath.rayScale(frameState, outputWidth, outputHeight);

        ByteBuffer uniforms = ByteBuffer.allocate(FRAME_UNIFORM_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        putVec4(uniforms, (float) frameState.cameraX(), (float) frameState.cameraY(), (float) frameState.cameraZ(), 1.0f);
        putVec4(uniforms, frameState.cameraForwardX(), frameState.cameraForwardY(), frameState.cameraForwardZ(), rayScale.horizontalTan());
        putVec4(uniforms, frameState.cameraRightX(), frameState.cameraRightY(), frameState.cameraRightZ(), rayScale.verticalTan());
        putVec4(uniforms, frameState.cameraUpX(), frameState.cameraUpY(), frameState.cameraUpZ(), aspect);
        uniforms.putInt(outputWidth);
        uniforms.putInt(outputHeight);
        uniforms.putInt(renderMode);
        uniforms.putInt(frameState.cameraFluidMedium().active() ? 1 : 0);
        uniforms.putLong(frameState.sequence());
        uniforms.putInt(frameState.cameraFluidMedium().packedRgba());
        uniforms.putInt(Float.floatToRawIntBits(frameState.cameraFluidMedium().density()));
        putVec4(
                uniforms,
                (float) (frameEnvironment.gameTime() % 2_147_483_647L),
                frameEnvironment.partialTicks(),
                frameEnvironment.fogAlpha(),
                (float) terrainMaterialCount
        );
        return uniforms.array();
    }

    private static void validateTerrainMaterialCount(
            int terrainMaterialCount,
            RtSceneMaterialTable sceneMaterialTable
    ) {
        Objects.requireNonNull(sceneMaterialTable, "sceneMaterialTable");
        if (terrainMaterialCount < 0
                || terrainMaterialCount > RtDynamicBlasCache.DYNAMIC_MATERIAL_INDEX_BIT) {
            throw new IllegalArgumentException("terrainMaterialCount overlaps the stable dynamic material namespace");
        }
    }

    private static RendererFrameState bootstrapFrameState(RtGpuImage outputImage) {
        return new RendererFrameState(
                0L,
                true,
                outputImage.width(),
                outputImage.height(),
                0.0D,
                0.0D,
                1.0D,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                -1.0F,
                1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                1.0F,
                1.0F,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                false,
                false
        );
    }

    private record SkyPalette(
            float zenithRed,
            float zenithGreen,
            float zenithBlue,
            float horizonRed,
            float horizonGreen,
            float horizonBlue,
            float intensity
    ) {
        private static SkyPalette from(DynamicRenderScene dynamicScene, boolean active) {
            if (!active) {
                float red = 92.0F / 255.0F;
                float green = 148.0F / 255.0F;
                float blue = 224.0F / 255.0F;
                return new SkyPalette(red, green, blue, red, green, blue, 0.0F);
            }
            for (DynamicRenderScene.SceneLight light : dynamicScene.lights()) {
                if (light.kind() == DynamicRenderScene.LightKind.SKY) {
                    float intensity = clamp(light.intensity(), 0.0F, 4.0F);
                    float scale = clamp(0.35F + intensity * 0.25F, 0.0F, 1.5F);
                    float red = clamp(rgbRed(light.rgb8()) * scale, 0.0F, 1.0F);
                    float green = clamp(rgbGreen(light.rgb8()) * scale, 0.0F, 1.0F);
                    float blue = clamp(rgbBlue(light.rgb8()) * scale, 0.0F, 1.0F);
                    return new SkyPalette(
                            red,
                            green,
                            blue,
                            mix(red, 0.78F, 0.45F),
                            mix(green, 0.86F, 0.45F),
                            mix(blue, 1.0F, 0.45F),
                            intensity
                    );
                }
            }
            return new SkyPalette(
                    0.20F,
                    0.43F,
                    0.95F,
                    0.62F,
                    0.78F,
                    1.0F,
                    1.0F
            );
        }
    }

    private record DirectionalLight(
            float directionX,
            float directionY,
            float directionZ,
            float intensity,
            float red,
            float green,
            float blue,
            boolean castsShadow
    ) {
        private static DirectionalLight from(DynamicRenderScene dynamicScene, boolean active) {
            if (!active) {
                return none();
            }
            for (DynamicRenderScene.SceneLight light : dynamicScene.lights()) {
                if (light.kind() == DynamicRenderScene.LightKind.SUN
                        || light.kind() == DynamicRenderScene.LightKind.MOON
                        || light.kind() == DynamicRenderScene.LightKind.SKY) {
                    return new DirectionalLight(
                            light.directionX(),
                            light.directionY(),
                            light.directionZ(),
                            clamp(light.intensity(), 0.0F, 64.0F),
                            rgbRed(light.rgb8()),
                            rgbGreen(light.rgb8()),
                            rgbBlue(light.rgb8()),
                            light.castsShadow()
                    );
                }
            }
            for (DynamicRenderScene.CelestialBody body : dynamicScene.celestialBodies()) {
                if (body.kind() == DynamicRenderScene.CelestialKind.SUN
                        || body.kind() == DynamicRenderScene.CelestialKind.MOON) {
                    return new DirectionalLight(
                            body.directionX(),
                            body.directionY(),
                            body.directionZ(),
                            clamp(body.brightness(), 0.0F, 64.0F),
                            rgbaRed(body.rgba8()),
                            rgbaGreen(body.rgba8()),
                            rgbaBlue(body.rgba8()),
                            true
                    );
                }
            }
            return none();
        }

        private static DirectionalLight none() {
            return new DirectionalLight(0.0F, -1.0F, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F, false);
        }
    }

    private static float rgbRed(int rgb8) {
        return ((rgb8 >>> 16) & 0xff) / 255.0F;
    }

    private static float rgbGreen(int rgb8) {
        return ((rgb8 >>> 8) & 0xff) / 255.0F;
    }

    private static float rgbBlue(int rgb8) {
        return (rgb8 & 0xff) / 255.0F;
    }

    private static float rgbaRed(int rgba8) {
        return (rgba8 & 0xff) / 255.0F;
    }

    private static float rgbaGreen(int rgba8) {
        return ((rgba8 >>> 8) & 0xff) / 255.0F;
    }

    private static float rgbaBlue(int rgba8) {
        return ((rgba8 >>> 16) & 0xff) / 255.0F;
    }

    static int packDynamicPrimitiveKinds(
            DynamicRenderScene.PrimitiveGeometryKind geometryKind,
            DynamicRenderScene.PrimitiveKind primitiveKind
    ) {
        Objects.requireNonNull(geometryKind, "geometryKind");
        Objects.requireNonNull(primitiveKind, "primitiveKind");
        return (geometryKind.ordinal() & 0xFFFF) | ((primitiveKind.ordinal() & 0xFFFF) << 16);
    }

    public static DynamicRenderScene.PrimitiveGeometryKind unpackDynamicPrimitiveGeometryKind(int packedKinds) {
        int ordinal = packedKinds & 0xFFFF;
        DynamicRenderScene.PrimitiveGeometryKind[] values = DynamicRenderScene.PrimitiveGeometryKind.values();
        if (ordinal >= values.length) {
            throw new IllegalArgumentException("invalid dynamic primitive geometry kind ordinal: " + ordinal);
        }
        return values[ordinal];
    }

    public static DynamicRenderScene.PrimitiveKind unpackDynamicPrimitiveKind(int packedKinds) {
        int ordinal = (packedKinds >>> 16) & 0xFFFF;
        DynamicRenderScene.PrimitiveKind[] values = DynamicRenderScene.PrimitiveKind.values();
        if (ordinal >= values.length) {
            throw new IllegalArgumentException("invalid dynamic primitive kind ordinal: " + ordinal);
        }
        return values[ordinal];
    }

    private static int primitiveRgba8(DynamicRenderScene.DynamicPrimitive primitive) {
        int materialKey = primitive.materialKey();
        if ((materialKey & 0xff000000) != 0) {
            return materialKey;
        }
        int hash = primitive.kind().ordinal() * 0x45d9f3b
                ^ primitive.geometryKind().ordinal() * 0x27d4eb2d
                ^ primitive.textureKey() * 0x165667b1
                ^ materialKey * 0x9e3779b9;
        hash ^= hash >>> 16;
        int red = 96 + (hash & 0x7f);
        int green = 96 + ((hash >>> 8) & 0x7f);
        int blue = 96 + ((hash >>> 16) & 0x7f);
        return red | (green << 8) | (blue << 16) | 0xff000000;
    }

    private static int countLocalLights(DynamicRenderScene dynamicScene) {
        int count = 0;
        for (DynamicRenderScene.SceneLight light : dynamicScene.lights()) {
            if (isLocalLight(light)) {
                count++;
            }
        }
        return count;
    }

    private static boolean isLocalLight(DynamicRenderScene.SceneLight light) {
        return light.kind() == DynamicRenderScene.LightKind.BLOCK_EMISSION
                || light.kind() == DynamicRenderScene.LightKind.ENTITY_EMISSION
                || light.kind() == DynamicRenderScene.LightKind.BEAM_EMISSION;
    }

    private static int packLightRgb8(int rgb8) {
        return (rgb8 & 0xff0000) >> 16
                | (rgb8 & 0x00ff00)
                | (rgb8 & 0x0000ff) << 16;
    }

    private static float mix(float left, float right, float alpha) {
        return left * (1.0F - alpha) + right * alpha;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void putUvec4(ByteBuffer target, int x, int y, int z, int w) {
        target.putInt(x);
        target.putInt(y);
        target.putInt(z);
        target.putInt(w);
    }

    private static void putVec4(ByteBuffer target, float x, float y, float z, float w) {
        target.putFloat(x);
        target.putFloat(y);
        target.putFloat(z);
        target.putFloat(w);
    }

    private static int shaderBindingTableBaseOffsetBytes(long bufferDeviceAddress, int baseAlignmentBytes) {
        if (baseAlignmentBytes <= 0) {
            throw new IllegalArgumentException("SBT base alignment must be positive");
        }
        long remainder = Long.remainderUnsigned(bufferDeviceAddress, baseAlignmentBytes);
        long padding = remainder == 0L ? 0L : baseAlignmentBytes - remainder;
        return checkedToInt(padding, "SBT base offset");
    }

    private static void validateBufferRange(long offsetBytes, long sizeBytes, long bufferBytes, String label) {
        if (offsetBytes < 0L || sizeBytes < 0L || bufferBytes < 0L) {
            throw new IllegalArgumentException(label + " range values must not be negative");
        }
        if (checkedAdd(offsetBytes, sizeBytes) > bufferBytes) {
            throw new IllegalStateException(
                    label
                            + " range exceeds buffer: offset="
                            + offsetBytes
                            + ", size="
                            + sizeBytes
                            + ", buffer="
                            + bufferBytes
            );
        }
    }

    private static void requireAligned(long value, int alignmentBytes, String label) {
        if (alignmentBytes <= 0) {
            throw new IllegalArgumentException(label + " alignment must be positive");
        }
        if (Long.remainderUnsigned(value, alignmentBytes) != 0L) {
            throw new IllegalStateException(label + " must be aligned to " + alignmentBytes + " bytes");
        }
    }

    private static long addDeviceAddressOffset(long deviceAddress, long offsetBytes) {
        if (offsetBytes < 0L) {
            throw new IllegalArgumentException("device address offset must not be negative");
        }
        long result = deviceAddress + offsetBytes;
        if (Long.compareUnsigned(result, deviceAddress) < 0) {
            throw new IllegalArgumentException("device address overflow");
        }
        return result;
    }

    private static long checkedAdd(long left, long right) {
        long result = left + right;
        if (((left ^ result) & (right ^ result)) < 0L) {
            throw new IllegalArgumentException("size overflow");
        }
        return result;
    }

    private static int checkedToInt(long value, String label) {
        if (value < 0L || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(label + " outside int range: " + value);
        }
        return (int) value;
    }

    private void recordFrameDispatchTelemetry(long elapsedNanos) {
        long elapsedMillis = elapsedNanos / 1_000_000L;
        lastFrameDispatchMillis = elapsedMillis;
        totalFrameDispatchMillis += elapsedMillis;
        maxFrameDispatchMillis = Math.max(maxFrameDispatchMillis, elapsedMillis);
    }

    private static int positiveIntProperty(String name, int defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static int positiveOptionalIntProperty(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return 0;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    static int descriptorSetCountForFrameSlots(int frameSlotCount) {
        return RtFrameDispatchPolicy.descriptorSetCountForFrameSlots(frameSlotCount);
    }

    static long frameBoundResourceRetirementGeneration(
            long activeDescriptorGeneration,
            long oldestPendingDescriptorGeneration
    ) {
        return RtFrameDispatchPolicy.frameBoundResourceRetirementGeneration(
                activeDescriptorGeneration,
                oldestPendingDescriptorGeneration
        );
    }

    static int stageableDescriptorIndex(long[] descriptorGenerations, int inFlightDescriptorIndex) {
        return RtFrameDispatchPolicy.stageableDescriptorIndex(descriptorGenerations, inFlightDescriptorIndex);
    }

    static int frameResourceRingSizeByProperties() {
        return frameResourceRingSizeByProperties(false, false, false);
    }

    static int frameResourceRingSizeByProperties(
            boolean gpuSharedPresentationEnabled,
            boolean renderReplacementEnabled,
            boolean visualOutputExperimentEnabled
    ) {
        return RtFrameDispatchPolicy.frameResourceRingSize(
                positiveOptionalIntProperty(FRAME_RESOURCE_RING_SIZE_PROPERTY),
                gpuSharedPresentationEnabled,
                renderReplacementEnabled,
                visualOutputExperimentEnabled
        );
    }

    static int maxPendingFrameSubmissionsByProperties(
            boolean gpuSharedPresentationEnabled,
            boolean renderReplacementEnabled,
            boolean visualOutputExperimentEnabled,
            int frameResourceRingSize
    ) {
        return RtFrameDispatchPolicy.maxPendingFrameSubmissions(
                positiveOptionalIntProperty(FRAME_MAX_PENDING_SUBMISSIONS_PROPERTY),
                gpuSharedPresentationEnabled,
                renderReplacementEnabled,
                visualOutputExperimentEnabled,
                frameResourceRingSize
        );
    }

    static FrameOutputConfig frameOutputConfigByProperties(boolean followsRenderTarget) {
        return frameOutputConfig(
                positiveOptionalIntProperty(FRAME_OUTPUT_WIDTH_PROPERTY),
                positiveOptionalIntProperty(FRAME_OUTPUT_HEIGHT_PROPERTY),
                positiveIntProperty(FRAME_OUTPUT_MAX_PIXELS_PROPERTY, DEFAULT_FRAME_MAX_PIXELS),
                followsRenderTarget,
                primaryRayUpscaleFactorByProperties(followsRenderTarget)
        );
    }

    static FrameOutputConfig frameOutputConfig(
            int configuredWidth,
            int configuredHeight,
            int maxPixels,
            boolean followsRenderTarget
    ) {
        return frameOutputConfig(
                configuredWidth,
                configuredHeight,
                maxPixels,
                followsRenderTarget,
                followsRenderTarget
                        ? DEFAULT_VISIBLE_PRIMARY_RAY_UPSCALE_FACTOR
                        : DEFAULT_BACKGROUND_PRIMARY_RAY_UPSCALE_FACTOR
        );
    }

    static FrameOutputConfig frameOutputConfig(
            int configuredWidth,
            int configuredHeight,
            int maxPixels,
            boolean followsRenderTarget,
            int primaryRayUpscaleFactor
    ) {
        RtFrameDispatchPolicy.OutputConfig config = RtFrameDispatchPolicy.outputConfig(
                configuredWidth,
                configuredHeight,
                maxPixels,
                followsRenderTarget,
                primaryRayUpscaleFactor
        );
        return new FrameOutputConfig(
                config.width(),
                config.height(),
                config.maxPixels(),
                config.followsRenderTarget(),
                config.primaryRayUpscaleFactor()
        );
    }

    private static int primaryRayUpscaleFactorByProperties(boolean followsRenderTarget) {
        int configuredFactor = positiveOptionalIntProperty(PRIMARY_RAY_UPSCALE_FACTOR_PROPERTY);
        if (followsRenderTarget) {
            return DEFAULT_VISIBLE_PRIMARY_RAY_UPSCALE_FACTOR;
        }
        int defaultFactor = followsRenderTarget
                ? DEFAULT_VISIBLE_PRIMARY_RAY_UPSCALE_FACTOR
                : DEFAULT_BACKGROUND_PRIMARY_RAY_UPSCALE_FACTOR;
        int selectedFactor = configuredFactor == 0 ? defaultFactor : configuredFactor;
        return Math.max(1, Math.min(MAX_PRIMARY_RAY_UPSCALE_FACTOR, selectedFactor));
    }

    static boolean shouldFollowRenderTargetForOutput(
            boolean frameReadbackEnabled,
            boolean presentationEnabled,
            boolean gpuSharedPresentationEnabled,
            boolean renderReplacementEnabled,
            boolean visualOutputExperimentEnabled
    ) {
        return RtFrameDispatchPolicy.shouldFollowRenderTargetForOutput(
                frameReadbackEnabled,
                presentationEnabled,
                gpuSharedPresentationEnabled,
                renderReplacementEnabled,
                visualOutputExperimentEnabled
        );
    }

    static int frameDispatchIntervalByProperties(
            boolean frameReadbackEnabled,
            boolean renderReplacementEnabled,
            boolean visualOutputExperimentEnabled,
            boolean gpuSharedPresentationEnabled
    ) {
        return RtFrameDispatchPolicy.frameDispatchInterval(
                positiveOptionalIntProperty(FRAME_DISPATCH_INTERVAL_PROPERTY),
                frameReadbackEnabled,
                renderReplacementEnabled,
                visualOutputExperimentEnabled,
                gpuSharedPresentationEnabled
        );
    }

    static boolean shouldBypassFrameDispatchInterval(boolean presentationEligible) {
        /*
         * Presentation ineligibility is not a license to trace every Minecraft
         * frame. During warmup and chunk streaming the front buffer may be held
         * for several game frames; unconditionally bypassing cadence here queues
         * old frame states and recreates the GPU-bound stalls this path is meant
         * to avoid. Freshness catch-up below is the single policy that may break
         * cadence, because it can see both completed and queued frame sequences.
         */
        return false;
    }

    static boolean shouldDispatchForPresentationFreshness(
            long frameStateSequence,
            long latestCompletedFrameStateSequence,
            long newestPendingFrameStateSequence,
            int frameDispatchInterval
    ) {
        return RtFrameDispatchPolicy.shouldDispatchForPresentationFreshness(
                frameStateSequence,
                latestCompletedFrameStateSequence,
                newestPendingFrameStateSequence,
                frameDispatchInterval
        );
    }

    static long presentationFreshnessDispatchWatermark(int frameDispatchInterval) {
        return RtFrameDispatchPolicy.presentationFreshnessDispatchWatermark(frameDispatchInterval);
    }

    static int frameReadbackIntervalByProperties(
            boolean explicitReadbackEnabled,
            boolean presentationEnabled,
            boolean gpuSharedPresentationEnabled,
            boolean renderReplacementEnabled,
            boolean visualOutputExperimentEnabled
    ) {
        return RtFrameDispatchPolicy.frameReadbackInterval(
                positiveOptionalIntProperty(FRAME_READBACK_INTERVAL_PROPERTY),
                explicitReadbackEnabled,
                presentationEnabled,
                gpuSharedPresentationEnabled,
                renderReplacementEnabled,
                visualOutputExperimentEnabled
        );
    }

    static boolean shouldCaptureFrameReadback(
            boolean frameReadbackEnabled,
            long completedFrameDispatches,
            int frameReadbackInterval
    ) {
        return RtFrameDispatchPolicy.shouldCaptureFrameReadback(
                frameReadbackEnabled,
                completedFrameDispatches,
                frameReadbackInterval
        );
    }

    static boolean shouldCaptureFrameReadback(
            boolean frameReadbackEnabled,
            long completedFrameDispatches,
            int frameReadbackInterval,
            long frameStateSequence,
            long lastReadbackFrameStateSequence
    ) {
        return RtFrameDispatchPolicy.shouldCaptureFrameReadback(
                frameReadbackEnabled,
                completedFrameDispatches,
                frameReadbackInterval,
                frameStateSequence,
                lastReadbackFrameStateSequence
        );
    }

    static boolean shouldEnableFrameReadback(
            boolean explicitReadbackEnabled,
            boolean presentationEnabled,
            boolean gpuSharedPresentationEnabled,
            boolean renderReplacementEnabled
    ) {
        return RtFrameDispatchPolicy.shouldEnableFrameReadback(
                explicitReadbackEnabled,
                presentationEnabled,
                gpuSharedPresentationEnabled,
                renderReplacementEnabled
        );
    }

    static boolean shouldRequirePresentationEligibleForFrameDispatch(
            boolean explicitReadbackEnabled,
            boolean presentationEnabled,
            boolean gpuSharedPresentationEnabled,
            boolean renderReplacementEnabled
    ) {
        return RtFrameDispatchPolicy.shouldRequirePresentationEligibleForFrameDispatch(
                explicitReadbackEnabled,
                presentationEnabled,
                gpuSharedPresentationEnabled,
                renderReplacementEnabled
        );
    }

    static boolean shouldDispatchPresentationGateProbe(long observedFrameStates, int probeInterval) {
        return RtFrameDispatchPolicy.shouldDispatchPresentationGateProbe(observedFrameStates, probeInterval);
    }

    static boolean externalFrameSemaphoreEnabled() {
        return Boolean.getBoolean(FRAME_EXTERNAL_SEMAPHORE_ENABLED_PROPERTY);
    }

    private static void closeSuppressing(Throwable failure, AutoCloseable resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception ex) {
            failure.addSuppressed(ex);
        }
    }

    private static RuntimeException closeCollecting(RuntimeException failure, AutoCloseable resource) {
        if (resource == null) {
            return failure;
        }
        try {
            resource.close();
        } catch (Exception ex) {
            RuntimeException closeFailure = ex instanceof RuntimeException runtimeException
                    ? runtimeException
                    : new RuntimeException(ex);
            if (failure == null) {
                return closeFailure;
            }
            failure.addSuppressed(closeFailure);
        }
        return failure;
    }

    private static String imageLayoutName(int layout) {
        return switch (layout) {
            case VK10.VK_IMAGE_LAYOUT_UNDEFINED -> "UNDEFINED";
            case VK10.VK_IMAGE_LAYOUT_GENERAL -> "GENERAL";
            case VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL -> "TRANSFER_SRC_OPTIMAL";
            default -> Integer.toString(layout);
        };
    }

    private static void recordByteArrayUpload(
            VkCommandBuffer commandBuffer,
            long buffer,
            long targetOffsetBytes,
            byte[] values
    ) {
        if ((targetOffsetBytes & 3L) != 0L || (values.length & 3) != 0) {
            throw new IllegalArgumentException("vkCmdUpdateBuffer requires 4-byte aligned offset and byte count");
        }
        ByteBuffer upload = MemoryUtil.memAlloc(values.length);
        try {
            upload.put(values).flip();
            for (int offset = 0; offset < values.length; offset += MAX_UPDATE_BUFFER_BYTES) {
                int count = Math.min(MAX_UPDATE_BUFFER_BYTES, values.length - offset);
                ByteBuffer chunk = upload.duplicate();
                chunk.position(offset);
                chunk.limit(offset + count);
                VK10.vkCmdUpdateBuffer(commandBuffer, buffer, checkedAdd(targetOffsetBytes, offset), chunk.slice());
            }
        } finally {
            MemoryUtil.memFree(upload);
        }
    }

    private static void recordByteArrayRangesUpload(
            VkCommandBuffer commandBuffer,
            long buffer,
            byte[] values,
            List<UploadRange> ranges
    ) {
        Objects.requireNonNull(values, "values");
        Objects.requireNonNull(ranges, "ranges");
        int maxBytes = 0;
        for (UploadRange range : ranges) {
            if (range.endOffsetBytes() > values.length) {
                throw new IllegalArgumentException("upload range exceeds packed payload");
            }
            maxBytes = Math.max(maxBytes, Math.min(MAX_UPDATE_BUFFER_BYTES, range.byteCount()));
        }
        if (maxBytes == 0) {
            return;
        }
        ByteBuffer upload = MemoryUtil.memAlloc(maxBytes);
        try {
            for (UploadRange range : ranges) {
                int consumed = 0;
                while (consumed < range.byteCount()) {
                    int count = Math.min(MAX_UPDATE_BUFFER_BYTES, range.byteCount() - consumed);
                    upload.clear();
                    upload.put(values, range.offsetBytes() + consumed, count).flip();
                    VK10.vkCmdUpdateBuffer(
                            commandBuffer,
                            buffer,
                            checkedAdd(range.offsetBytes(), consumed),
                            upload
                    );
                    consumed += count;
                }
            }
        } finally {
            MemoryUtil.memFree(upload);
        }
    }

    private static long createShaderModule(MemoryStack stack, VkDevice device, byte[] spirv) {
        if (spirv.length == 0 || spirv.length % Integer.BYTES != 0) {
            throw new IllegalArgumentException("SPIR-V bytecode size must be positive and 4-byte aligned");
        }
        ByteBuffer code = MemoryUtil.memAlloc(spirv.length);
        try {
            code.put(spirv).flip();
            VkShaderModuleCreateInfo createInfo = VkShaderModuleCreateInfo.calloc(stack)
                    .sType$Default()
                    .pCode(code);
            LongBuffer handle = stack.longs(0L);
            checkVk(VK10.vkCreateShaderModule(device, createInfo, null, handle), "vkCreateShaderModule");
            return handle.get(0);
        } finally {
            MemoryUtil.memFree(code);
        }
    }

    private static byte[] compileShader(String resourcePath, int shaderKind) {
        return compileShader(resourcePath, shaderKind, Boolean.getBoolean(DIAGNOSTIC_GBUFFER_ENABLED_PROPERTY));
    }

    /** Package-visible verifier for the opt-in descriptor/shader ABI; it creates no Vulkan objects. */
    static byte[] compileDiagnosticShaderForVerification(String resourcePath, int shaderKind) {
        return compileShader(resourcePath, shaderKind, true);
    }

    private static byte[] compileShader(
            String resourcePath,
            int shaderKind,
            boolean diagnosticGBufferEnabled
    ) {
        return compileShader(resourcePath, shaderKind, diagnosticGBufferEnabled,
                top.ceroxe.mcvulkanrt.renderer.RtEdgeSink.NOOP);
    }

    private static byte[] compileShader(
            String resourcePath,
            int shaderKind,
            top.ceroxe.mcvulkanrt.renderer.RtEdgeSink edges
    ) {
        return compileShader(resourcePath, shaderKind,
                Boolean.getBoolean(DIAGNOSTIC_GBUFFER_ENABLED_PROPERTY), edges);
    }

    private static byte[] compileShader(
            String resourcePath,
            int shaderKind,
            boolean diagnosticGBufferEnabled,
            top.ceroxe.mcvulkanrt.renderer.RtEdgeSink edges
    ) {
        String source = readUtf8Resource(resourcePath);
        long compiler = Shaderc.shaderc_compiler_initialize();
        if (compiler == 0L) {
            throw new IllegalStateException("shaderc_compiler_initialize returned null");
        }
        long options = Shaderc.shaderc_compile_options_initialize();
        if (options == 0L) {
            Shaderc.shaderc_compiler_release(compiler);
            throw new IllegalStateException("shaderc_compile_options_initialize returned null");
        }
        long result = 0L;
        try {
            Shaderc.shaderc_compile_options_set_source_language(options, Shaderc.shaderc_source_language_glsl);
            Shaderc.shaderc_compile_options_set_target_env(
                    options,
                    Shaderc.shaderc_target_env_vulkan,
                    Shaderc.shaderc_env_version_vulkan_1_2
            );
            Shaderc.shaderc_compile_options_set_optimization_level(options, Shaderc.shaderc_optimization_level_performance);
            boolean disableDynamicAnalyticLoop = "assets/mcvulkanrt/shaders/bootstrap.rgen".equals(resourcePath)
                    && edges.enabled()
                    && Boolean.getBoolean(SMOKE_DISABLE_DYNAMIC_ANALYTIC_LOOP_PROPERTY);
            if (disableDynamicAnalyticLoop) {
                Shaderc.shaderc_compile_options_add_macro_definition(
                        options,
                        "MCVULKANRT_DISABLE_DYNAMIC_ANALYTIC_LOOP",
                        "1"
                );
                edges.edge(
                        "shaderCausality",
                        "dynamicAnalyticLoop=disabledForCausality"
                );
            }
            if (diagnosticGBufferEnabled) {
                Shaderc.shaderc_compile_options_add_macro_definition(options, "MCVULKANRT_GBUFFER", "1");
            }
            result = Shaderc.shaderc_compile_into_spv(compiler, source, shaderKind, resourcePath, "main", options);
            if (result == 0L) {
                throw new IllegalStateException("shaderc_compile_into_spv returned null for " + resourcePath);
            }
            int status = Shaderc.shaderc_result_get_compilation_status(result);
            if (status != Shaderc.shaderc_compilation_status_success) {
                throw new IllegalStateException(
                        "shaderc failed for " + resourcePath + ": " + Shaderc.shaderc_result_get_error_message(result)
                );
            }

            long length = Shaderc.shaderc_result_get_length(result);
            if (length <= 0L || length > Integer.MAX_VALUE) {
                throw new IllegalStateException("shaderc returned invalid SPIR-V length for " + resourcePath + ": " + length);
            }
            ByteBuffer bytes = Shaderc.shaderc_result_get_bytes(result, length);
            byte[] copy = new byte[(int) length];
            bytes.get(0, copy);
            return copy;
        } finally {
            if (result != 0L) {
                Shaderc.shaderc_result_release(result);
            }
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    private static String readUtf8Resource(String resourcePath) {
        ClassLoader loader = RtRayTracingPipeline.class.getClassLoader();
        try (InputStream stream = loader.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                throw new IllegalStateException("shader resource not found: " + resourcePath);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("failed to read shader resource: " + resourcePath, ex);
        }
    }

    private static void destroyShaderModule(VkDevice device, long shaderModule) {
        if (shaderModule != 0L) {
            VK10.vkDestroyShaderModule(device, shaderModule, null);
        }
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
            case VK10.VK_ERROR_INITIALIZATION_FAILED -> "VK_ERROR_INITIALIZATION_FAILED";
            case VK10.VK_ERROR_DEVICE_LOST -> "VK_ERROR_DEVICE_LOST";
            default -> Integer.toString(result);
        };
    }

    record FrameOutputConfig(
            int baseWidth,
            int baseHeight,
            int maxPixels,
            boolean followsRenderTarget,
            int primaryRayUpscaleFactor
    ) {
        FrameOutputConfig {
            if (baseWidth <= 0 || baseHeight <= 0) {
                throw new IllegalArgumentException("frame output base dimensions must be positive");
            }
            if (maxPixels <= 0) {
                throw new IllegalArgumentException("frame output maxPixels must be positive");
            }
            if (primaryRayUpscaleFactor <= 0 || primaryRayUpscaleFactor > MAX_PRIMARY_RAY_UPSCALE_FACTOR) {
                throw new IllegalArgumentException(
                        "frame output primaryRayUpscaleFactor must be within 1.."
                                + MAX_PRIMARY_RAY_UPSCALE_FACTOR
                );
            }
        }

        FrameOutputExtent initialExtent() {
            return new FrameOutputExtent(baseWidth, baseHeight);
        }

        FrameOutputExtent resolve(RendererFrameState frameState) {
            Objects.requireNonNull(frameState, "frameState");
            if (!followsRenderTarget || !frameState.valid()) {
                return initialExtent();
            }
            return FrameOutputExtent.fitWithin(frameState.targetWidth(), frameState.targetHeight(), maxPixels);
        }

        String summary(String name) {
            return name
                    + "{base=" + baseWidth + "x" + baseHeight
                    + ", maxPixels=" + maxPixels
                    + ", followsRenderTarget=" + followsRenderTarget
                    + ", primaryRayUpscaleFactor=" + primaryRayUpscaleFactor
                    + "}";
        }
    }

    record FrameOutputExtent(int width, int height) {
        FrameOutputExtent {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("frame output extent must be positive");
            }
        }

        static FrameOutputExtent fitWithin(int width, int height, int maxPixels) {
            if (maxPixels <= 0) {
                throw new IllegalArgumentException("maxPixels must be positive");
            }
            long pixels = (long) width * height;
            if (pixels <= 0L) {
                throw new IllegalArgumentException("frame output extent must be positive");
            }
            if (pixels <= maxPixels) {
                return new FrameOutputExtent(width, height);
            }

            double scale = Math.sqrt(maxPixels / (double) pixels);
            int scaledWidth = Math.max(1, (int) Math.floor(width * scale));
            int scaledHeight = Math.max(1, (int) Math.floor(height * scale));
            while ((long) scaledWidth * scaledHeight > maxPixels) {
                if (scaledWidth >= scaledHeight && scaledWidth > 1) {
                    scaledWidth--;
                } else if (scaledHeight > 1) {
                    scaledHeight--;
                } else {
                    break;
                }
            }
            return new FrameOutputExtent(scaledWidth, scaledHeight);
        }

        FrameOutputExtent divideAndRoundUp(int factor) {
            if (factor <= 0) {
                throw new IllegalArgumentException("frame output scale factor must be positive");
            }
            return new FrameOutputExtent(
                    Math.max(1, Math.ceilDiv(width, factor)),
                    Math.max(1, Math.ceilDiv(height, factor))
            );
        }
    }

    public record DescriptorGenerationBinding(
            long previousGeneration,
            long activeGeneration,
            boolean advanced
    ) {
        public DescriptorGenerationBinding {
            if (previousGeneration <= 0L || activeGeneration <= 0L) {
                throw new IllegalArgumentException("descriptor generations must be positive");
            }
            if (advanced != (activeGeneration > previousGeneration)) {
                throw new IllegalArgumentException("descriptor generation transition is inconsistent");
            }
        }

        private static DescriptorGenerationBinding unchanged(long activeGeneration) {
            return new DescriptorGenerationBinding(activeGeneration, activeGeneration, false);
        }
    }

    enum FrameSlotState {
        WRITABLE,
        WRITING,
        COMPLETED,
        PRESENTED
    }

    enum FrameSlotEvent {
        BEGIN_WRITE,
        ABORT_WRITE,
        COMPLETE_WRITE,
        PRESENT,
        SUPERSEDE_COMPLETED,
        RELEASE_PRESENTED_TO_COMPLETED,
        RELEASE_PRESENTED_TO_WRITABLE
    }

    static FrameSlotState transitionFrameSlotState(FrameSlotState state, FrameSlotEvent event) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(event, "event");
        return switch (event) {
            case BEGIN_WRITE -> requireFrameSlotState(state, FrameSlotState.WRITABLE, FrameSlotState.WRITING, event);
            case ABORT_WRITE -> requireFrameSlotState(state, FrameSlotState.WRITING, FrameSlotState.WRITABLE, event);
            case COMPLETE_WRITE -> requireFrameSlotState(state, FrameSlotState.WRITING, FrameSlotState.COMPLETED, event);
            case PRESENT -> {
                if (state != FrameSlotState.COMPLETED && state != FrameSlotState.PRESENTED) {
                    throw new IllegalStateException("cannot apply " + event + " to frame slot in " + state);
                }
                yield FrameSlotState.PRESENTED;
            }
            case SUPERSEDE_COMPLETED ->
                    requireFrameSlotState(state, FrameSlotState.COMPLETED, FrameSlotState.WRITABLE, event);
            case RELEASE_PRESENTED_TO_COMPLETED ->
                    requireFrameSlotState(state, FrameSlotState.PRESENTED, FrameSlotState.COMPLETED, event);
            case RELEASE_PRESENTED_TO_WRITABLE ->
                    requireFrameSlotState(state, FrameSlotState.PRESENTED, FrameSlotState.WRITABLE, event);
        };
    }

    private static FrameSlotState requireFrameSlotState(
            FrameSlotState actual,
            FrameSlotState required,
            FrameSlotState next,
            FrameSlotEvent event
    ) {
        if (actual != required) {
            throw new IllegalStateException("cannot apply " + event + " to frame slot in " + actual);
        }
        return next;
    }

    private static final class FrameSlot implements AutoCloseable {
        private final int index;
        private final long[] descriptorSets;
        private final long[] descriptorGenerations;
        private final RtGpuImage outputImage;
        private final RtGpuImage traceImage;
        private final RtGpuBuffer readbackBuffer;
        private final RtGpuBuffer diagnosticGBuffer;
        private final RtGpuBuffer diagnosticGBufferReadback;
        private final RtGpuBuffer frameUniformBuffer;
        private final RtGpuBuffer dynamicSceneBuffer;
        private final byte[] dynamicSceneStaging = new byte[DYNAMIC_SCENE_BUFFER_BYTES];
        /* Updated only after command submission succeeded. */
        private final byte[] committedDynamicSceneBytes = new byte[DYNAMIC_SCENE_BUFFER_BYTES];
        private boolean dynamicSceneInitialized;
        private boolean dynamicSceneUploadRecorded;
        private int imageLayout;
        private int traceImageLayout;
        private long dynamicSceneRevision = Long.MIN_VALUE;
        private long dynamicSceneFrameSequence = Long.MIN_VALUE;
        private FrameSlotState state = FrameSlotState.WRITABLE;
        private int inFlightDescriptorIndex = -1;
        private long inFlightDescriptorGeneration = -1L;
        private long completedFrameStateSequence = -1L;
        private boolean closed;

        private FrameSlot(
                int index,
                long[] descriptorSets,
                RtGpuImage outputImage,
                RtGpuImage traceImage,
                RtGpuBuffer readbackBuffer,
                RtGpuBuffer diagnosticGBuffer,
                RtGpuBuffer diagnosticGBufferReadback,
                RtGpuBuffer frameUniformBuffer,
                RtGpuBuffer dynamicSceneBuffer,
                int imageLayout,
                int traceImageLayout,
                long descriptorGeneration
        ) {
            if (index < 0) {
                throw new IllegalArgumentException("frame slot index must not be negative");
            }
            if (descriptorGeneration <= 0L) {
                throw new IllegalArgumentException("frame slot descriptorGeneration must be positive");
            }
            this.index = index;
            Objects.requireNonNull(descriptorSets, "descriptorSets");
            if (descriptorSets.length != DESCRIPTOR_SETS_PER_FRAME_SLOT) {
                throw new IllegalArgumentException("frame slot must own exactly two descriptor generations");
            }
            this.descriptorSets = descriptorSets.clone();
            this.descriptorGenerations = new long[descriptorSets.length];
            for (int descriptorIndex = 0; descriptorIndex < descriptorSets.length; descriptorIndex++) {
                if (descriptorSets[descriptorIndex] == 0L) {
                    throw new IllegalArgumentException("frame slot descriptorSet must not be null");
                }
                descriptorGenerations[descriptorIndex] = descriptorGeneration;
            }
            this.outputImage = Objects.requireNonNull(outputImage, "outputImage");
            this.traceImage = Objects.requireNonNull(traceImage, "traceImage");
            this.readbackBuffer = readbackBuffer;
            if ((diagnosticGBuffer == null) != (diagnosticGBufferReadback == null)) {
                throw new IllegalArgumentException("diagnostic G-buffer and readback must be allocated as a pair");
            }
            this.diagnosticGBuffer = diagnosticGBuffer;
            this.diagnosticGBufferReadback = diagnosticGBufferReadback;
            this.frameUniformBuffer = Objects.requireNonNull(frameUniformBuffer, "frameUniformBuffer");
            this.dynamicSceneBuffer = Objects.requireNonNull(dynamicSceneBuffer, "dynamicSceneBuffer");
            this.imageLayout = imageLayout;
            this.traceImageLayout = traceImageLayout;
        }

        private int index() {
            return index;
        }

        private int descriptorSetCount() {
            return descriptorSets.length;
        }

        private long descriptorSet(int descriptorIndex) {
            requireDescriptorIndex(descriptorIndex);
            return descriptorSets[descriptorIndex];
        }

        private RtGpuImage outputImage() {
            return outputImage;
        }

        private RtGpuImage traceImage() {
            return traceImage;
        }

        private RtGpuBuffer readbackBuffer() {
            if (readbackBuffer == null) {
                throw new IllegalStateException("frame readback buffer was not allocated for this GPU-only slot");
            }
            return readbackBuffer;
        }

        private boolean hasDiagnosticGBuffer() {
            return diagnosticGBuffer != null;
        }

        private RtGpuBuffer diagnosticGBuffer() {
            if (diagnosticGBuffer == null) {
                throw new IllegalStateException("diagnostic G-buffer was not allocated for this frame slot");
            }
            return diagnosticGBuffer;
        }

        private RtGpuBuffer diagnosticGBufferReadback() {
            if (diagnosticGBufferReadback == null) {
                throw new IllegalStateException("diagnostic G-buffer readback was not allocated for this frame slot");
            }
            return diagnosticGBufferReadback;
        }

        private RtGpuBuffer dynamicSceneBuffer() {
            return dynamicSceneBuffer;
        }

        private byte[] committedDynamicSceneBytes() {
            return committedDynamicSceneBytes;
        }

        private boolean dynamicSceneInitialized() {
            return dynamicSceneInitialized;
        }

        private void dynamicSceneUploadRecorded(boolean recorded) {
            dynamicSceneUploadRecorded = recorded;
        }

        private boolean dynamicSceneUploadRecorded() {
            return dynamicSceneUploadRecorded;
        }

        private void commitDynamicSceneUpload() {
            System.arraycopy(dynamicSceneStaging, 0, committedDynamicSceneBytes, 0, DYNAMIC_SCENE_BUFFER_BYTES);
            dynamicSceneInitialized = true;
        }

        private RtGpuBuffer frameUniformBuffer() {
            return frameUniformBuffer;
        }

        private boolean hasDynamicSceneRevision(long revision, long frameSequence) {
            if (revision < 0L) {
                throw new IllegalArgumentException("dynamic scene revision must not be negative");
            }
            return dynamicSceneRevision == revision && dynamicSceneFrameSequence == frameSequence;
        }

        private void dynamicSceneRevision(long revision, long frameSequence) {
            if (revision < 0L) {
                throw new IllegalArgumentException("dynamic scene revision must not be negative");
            }
            dynamicSceneRevision = revision;
            dynamicSceneFrameSequence = frameSequence;
        }

        private long dynamicSceneRevision() {
            return dynamicSceneRevision == Long.MIN_VALUE ? -1L : dynamicSceneRevision;
        }

        private int imageLayout() {
            return imageLayout;
        }

        private void imageLayout(int imageLayout) {
            this.imageLayout = imageLayout;
        }

        private int traceImageLayout() {
            return traceImageLayout;
        }

        private void traceImageLayout(int traceImageLayout) {
            this.traceImageLayout = traceImageLayout;
        }

        private long descriptorGeneration(int descriptorIndex) {
            requireDescriptorIndex(descriptorIndex);
            return descriptorGenerations[descriptorIndex];
        }

        private void descriptorGeneration(int descriptorIndex, long descriptorGeneration) {
            requireDescriptorIndex(descriptorIndex);
            if (descriptorGeneration <= 0L) {
                throw new IllegalArgumentException("descriptorGeneration must be positive");
            }
            if (descriptorIndex == inFlightDescriptorIndex) {
                throw new IllegalStateException("cannot mutate an in-flight descriptor generation");
            }
            descriptorGenerations[descriptorIndex] = descriptorGeneration;
        }

        private boolean hasStageableDescriptorSet() {
            return stageableDescriptorIndexOrMissing() >= 0;
        }

        private int stageableDescriptorIndex() {
            int descriptorIndex = stageableDescriptorIndexOrMissing();
            if (descriptorIndex < 0) {
                throw new IllegalStateException("frame slot has no stageable descriptor generation");
            }
            return descriptorIndex;
        }

        private int stageableDescriptorIndexOrMissing() {
            return RtRayTracingPipeline.stageableDescriptorIndex(
                    descriptorGenerations,
                    inFlightDescriptorIndex
            );
        }

        private int descriptorIndexForGeneration(long descriptorGeneration) {
            if (descriptorGeneration <= 0L) {
                throw new IllegalArgumentException("descriptorGeneration must be positive");
            }
            for (int descriptorIndex = 0; descriptorIndex < descriptorGenerations.length; descriptorIndex++) {
                if (descriptorIndex != inFlightDescriptorIndex
                        && descriptorGenerations[descriptorIndex] == descriptorGeneration) {
                    return descriptorIndex;
                }
            }
            return -1;
        }

        private void requireDescriptorIndex(int descriptorIndex) {
            if (descriptorIndex < 0 || descriptorIndex >= descriptorSets.length) {
                throw new IllegalArgumentException("descriptor index is outside the frame slot generation bank");
            }
        }

        private boolean writable() {
            return state == FrameSlotState.WRITABLE;
        }

        private void beginWrite(int descriptorIndex, long descriptorGeneration) {
            requireDescriptorIndex(descriptorIndex);
            if (descriptorGeneration <= 0L) {
                throw new IllegalArgumentException("descriptorGeneration must be positive");
            }
            if (descriptorGenerations[descriptorIndex] != descriptorGeneration) {
                throw new IllegalStateException("frame dispatch descriptor generation is stale");
            }
            state = transitionFrameSlotState(state, FrameSlotEvent.BEGIN_WRITE);
            inFlightDescriptorIndex = descriptorIndex;
            inFlightDescriptorGeneration = descriptorGeneration;
            completedFrameStateSequence = -1L;
        }

        private void abortWrite() {
            state = transitionFrameSlotState(state, FrameSlotEvent.ABORT_WRITE);
            inFlightDescriptorIndex = -1;
            inFlightDescriptorGeneration = -1L;
            completedFrameStateSequence = -1L;
        }

        private void completeWrite(long frameStateSequence) {
            if (frameStateSequence < 0L) {
                throw new IllegalArgumentException("frameStateSequence must not be negative");
            }
            state = transitionFrameSlotState(state, FrameSlotEvent.COMPLETE_WRITE);
            inFlightDescriptorIndex = -1;
            inFlightDescriptorGeneration = -1L;
            completedFrameStateSequence = frameStateSequence;
        }

        private void markPresented(long frameStateSequence) {
            if (completedFrameStateSequence != frameStateSequence) {
                throw new IllegalStateException(
                        "presented frame sequence does not match completed slot: completed="
                                + completedFrameStateSequence + ", presented=" + frameStateSequence
                );
            }
            state = transitionFrameSlotState(state, FrameSlotEvent.PRESENT);
        }

        private void releaseCompleted() {
            state = transitionFrameSlotState(state, FrameSlotEvent.SUPERSEDE_COMPLETED);
            completedFrameStateSequence = -1L;
        }

        private void releasePresentation(boolean remainsLatestCompleted) {
            state = transitionFrameSlotState(
                    state,
                    remainsLatestCompleted
                            ? FrameSlotEvent.RELEASE_PRESENTED_TO_COMPLETED
                            : FrameSlotEvent.RELEASE_PRESENTED_TO_WRITABLE
            );
            if (!remainsLatestCompleted) {
                completedFrameStateSequence = -1L;
            }
        }

        private boolean matchesCompletedFrame(long frameStateSequence, long vulkanImage) {
            return (state == FrameSlotState.COMPLETED || state == FrameSlotState.PRESENTED)
                    && completedFrameStateSequence == frameStateSequence
                    && outputImage.image() == vulkanImage;
        }

        private long completedFrameStateSequence() {
            return completedFrameStateSequence;
        }

        private String summary() {
            return "slot" + index
                    + "{descriptorSets=" + descriptorSetSummary()
                    + ", outputImage=0x" + Long.toHexString(outputImage.image())
                    + ", outputLayout=" + imageLayoutName(imageLayout)
                    + ", traceImage=0x" + Long.toHexString(traceImage.image())
                    + ", traceLayout=" + imageLayoutName(traceImageLayout)
                    + ", descriptorGenerations=" + java.util.Arrays.toString(descriptorGenerations)
                    + ", inFlightDescriptorIndex=" + inFlightDescriptorIndex
                    + ", inFlightDescriptorGeneration=" + inFlightDescriptorGeneration
                    + ", outputExtent=" + outputImage.width() + "x" + outputImage.height()
                    + ", traceExtent=" + traceImage.width() + "x" + traceImage.height()
                    + ", readbackBuffer=" + (readbackBuffer == null ? "disabled" : "0x" + Long.toHexString(readbackBuffer.buffer()))
                    + ", diagnosticGBuffer=" + (diagnosticGBuffer == null ? "disabled" : "0x" + Long.toHexString(diagnosticGBuffer.buffer()))
                    + ", frameUniformBuffer=0x" + Long.toHexString(frameUniformBuffer.buffer())
                    + ", dynamicSceneBuffer=0x" + Long.toHexString(dynamicSceneBuffer.buffer())
                    + ", dynamicSceneRevision=" + (dynamicSceneRevision == Long.MIN_VALUE ? "none" : dynamicSceneRevision)
                    + ", state=" + state
                    + ", completedFrameStateSequence=" + completedFrameStateSequence
                    + ", exportable=" + outputImage.exportableWin32Memory()
                    + "}";
        }

        private String descriptorSetSummary() {
            StringBuilder summary = new StringBuilder("[");
            for (int descriptorIndex = 0; descriptorIndex < descriptorSets.length; descriptorIndex++) {
                if (descriptorIndex > 0) {
                    summary.append(',');
                }
                summary.append("0x").append(Long.toHexString(descriptorSets[descriptorIndex]));
            }
            return summary.append(']').toString();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            RuntimeException firstFailure = null;
            try {
                dynamicSceneBuffer.close();
            } catch (RuntimeException ex) {
                firstFailure = ex;
            }
            try {
                frameUniformBuffer.close();
            } catch (RuntimeException ex) {
                if (firstFailure == null) {
                    firstFailure = ex;
                } else {
                    firstFailure.addSuppressed(ex);
                }
            }
            if (readbackBuffer != null) {
                try {
                    readbackBuffer.close();
                } catch (RuntimeException ex) {
                    if (firstFailure == null) {
                        firstFailure = ex;
                    } else {
                        firstFailure.addSuppressed(ex);
                    }
                }
            }
            if (diagnosticGBufferReadback != null) {
                try {
                    diagnosticGBufferReadback.close();
                } catch (RuntimeException ex) {
                    if (firstFailure == null) {
                        firstFailure = ex;
                    } else {
                        firstFailure.addSuppressed(ex);
                    }
                }
            }
            if (diagnosticGBuffer != null) {
                try {
                    diagnosticGBuffer.close();
                } catch (RuntimeException ex) {
                    if (firstFailure == null) {
                        firstFailure = ex;
                    } else {
                        firstFailure.addSuppressed(ex);
                    }
                }
            }
            try {
                outputImage.close();
            } catch (RuntimeException ex) {
                if (firstFailure == null) {
                    firstFailure = ex;
                } else {
                    firstFailure.addSuppressed(ex);
                }
            }
            try {
                traceImage.close();
            } catch (RuntimeException ex) {
                if (firstFailure == null) {
                    firstFailure = ex;
                } else {
                    firstFailure.addSuppressed(ex);
                }
            }
            if (firstFailure != null) {
                throw firstFailure;
            }
        }
    }

    private abstract static class PendingFrameWork {
        abstract long frameStateSequence();

        abstract long submittedNanos();

        abstract long observedFrameStatesAtSubmit();

        abstract long descriptorGeneration();

        abstract long polls();
    }

    private static final class PendingFrameSubmission extends PendingFrameWork {
        private final RtCommandContext.AsyncSubmission submission;
        private final FrameSlot frameSlot;
        private final long frameStateSequence;
        private final RendererFrameCausality causality;
        private final PackedSectionMembership sectionKeys;
        private final SectionRevisionSnapshot sectionContentRevisions;
        private final RendererViewState viewState;
        private final long dispatchOrdinal;
        private final RtGpuImage outputImage;
        private final boolean captureReadback;
        private final boolean captureGBuffer;
        private final String gBufferCaptureReason;
        private final VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore signalSemaphore;
        private final long submittedNanos;
        private final long observedFrameStatesAtSubmit;
        private final long descriptorGeneration;
        private final long dynamicSceneRevision;
        private final long boundTlasDynamicSceneRevision;
        private long polls;

        private PendingFrameSubmission(
                RtCommandContext.AsyncSubmission submission,
                FrameSlot frameSlot,
                long frameStateSequence,
                RendererFrameCausality causality,
                PackedSectionMembership sectionKeys,
                SectionRevisionSnapshot sectionContentRevisions,
                RendererViewState viewState,
                long dispatchOrdinal,
                RtGpuImage outputImage,
                boolean captureReadback,
                boolean captureGBuffer,
                String gBufferCaptureReason,
                VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore signalSemaphore,
                long submittedNanos,
                long observedFrameStatesAtSubmit,
                long descriptorGeneration,
                long dynamicSceneRevision,
                long boundTlasDynamicSceneRevision
        ) {
            this.submission = Objects.requireNonNull(submission, "submission");
            this.frameSlot = Objects.requireNonNull(frameSlot, "frameSlot");
            if (frameStateSequence < 0L) {
                throw new IllegalArgumentException("pending frame sequence must not be negative");
            }
            this.frameStateSequence = frameStateSequence;
            this.causality = Objects.requireNonNull(causality, "causality");
            if (causality.frameSequence() != frameStateSequence) {
                throw new IllegalArgumentException("pending frame causality must match its frame sequence");
            }
            this.sectionKeys = Objects.requireNonNull(sectionKeys, "sectionKeys");
            this.sectionContentRevisions = Objects.requireNonNull(
                    sectionContentRevisions,
                    "sectionContentRevisions"
            );
            if (this.sectionContentRevisions.membership() != this.sectionKeys) {
                throw new IllegalArgumentException(
                        "pending frame revisions must retain the exact section membership publication"
                );
            }
            this.viewState = Objects.requireNonNull(viewState, "viewState");
            if (dispatchOrdinal <= 0L) {
                throw new IllegalArgumentException("pending frame dispatch ordinal must be positive");
            }
            this.dispatchOrdinal = dispatchOrdinal;
            this.outputImage = Objects.requireNonNull(outputImage, "outputImage");
            if (outputImage != frameSlot.outputImage()) {
                throw new IllegalArgumentException("pending frame output image must belong to its frame slot");
            }
            this.captureReadback = captureReadback;
            this.captureGBuffer = captureGBuffer;
            if (captureGBuffer != (gBufferCaptureReason != null)) {
                throw new IllegalArgumentException("G-buffer capture flag and reason must agree");
            }
            this.gBufferCaptureReason = gBufferCaptureReason;
            this.signalSemaphore = signalSemaphore;
            if (submittedNanos <= 0L) {
                throw new IllegalArgumentException("pending frame submittedNanos must be positive");
            }
            this.submittedNanos = submittedNanos;
            if (observedFrameStatesAtSubmit <= 0L) {
                throw new IllegalArgumentException("pending frame observedFrameStatesAtSubmit must be positive");
            }
            this.observedFrameStatesAtSubmit = observedFrameStatesAtSubmit;
            if (descriptorGeneration <= 0L) {
                throw new IllegalArgumentException("pending frame descriptorGeneration must be positive");
            }
            this.descriptorGeneration = descriptorGeneration;
            if (dynamicSceneRevision < 0L) {
                throw new IllegalArgumentException("pending frame dynamicSceneRevision must not be negative");
            }
            this.dynamicSceneRevision = dynamicSceneRevision;
            if (boundTlasDynamicSceneRevision < 0L) {
                throw new IllegalArgumentException("pending frame boundTlasDynamicSceneRevision must not be negative");
            }
            this.boundTlasDynamicSceneRevision = boundTlasDynamicSceneRevision;
        }

        private RtCommandContext.AsyncSubmission submission() {
            return submission;
        }

        private FrameSlot frameSlot() {
            return frameSlot;
        }

        long frameStateSequence() {
            return frameStateSequence;
        }

        private long dispatchOrdinal() {
            return dispatchOrdinal;
        }

        private RtGpuImage outputImage() {
            return outputImage;
        }

        long descriptorGeneration() {
            return descriptorGeneration;
        }

        private long dynamicSceneRevision() {
            return dynamicSceneRevision;
        }

        private long boundTlasDynamicSceneRevision() {
            return boundTlasDynamicSceneRevision;
        }

        private int width() {
            return outputImage.width();
        }

        private int height() {
            return outputImage.height();
        }

        private long readbackBytes() {
            return (long) outputImage.width() * outputImage.height() * Integer.BYTES;
        }

        private boolean captureReadback() {
            return captureReadback;
        }

        private boolean captureGBuffer() {
            return captureGBuffer;
        }

        private String gBufferCaptureReason() {
            if (gBufferCaptureReason == null) {
                throw new IllegalStateException("pending frame has no G-buffer capture reason");
            }
            return gBufferCaptureReason;
        }

        private int gBufferWidth() {
            return frameSlot.traceImage().width();
        }

        private int gBufferHeight() {
            return frameSlot.traceImage().height();
        }

        private VulkanWin32ExternalSemaphoreProbe.ExportedSemaphore signalSemaphore() {
            return signalSemaphore;
        }

        long submittedNanos() {
            return submittedNanos;
        }

        long observedFrameStatesAtSubmit() {
            return observedFrameStatesAtSubmit;
        }

        long polls() {
            return polls;
        }

        private void incrementPolls() {
            polls++;
        }
    }

    private record BootstrapReadback(int origin, int center, int last, long checksum) {
        private static BootstrapReadback verify(byte[] bytes, int width, int height) {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("bootstrap readback dimensions must be positive");
            }
            long expectedBytes = (long) width * height * Integer.BYTES;
            if (expectedBytes > Integer.MAX_VALUE || bytes.length != (int) expectedBytes) {
                throw new IllegalStateException(
                        "bootstrap readback byte size mismatch: expected "
                                + expectedBytes
                                + ", actual "
                                + bytes.length
                );
            }

            int origin = RtFrameSnapshot.pixel(bytes, width, 0, 0);
            int centerX = width / 2;
            int centerY = height / 2;
            int center = RtFrameSnapshot.pixel(bytes, width, centerX, centerY);
            int last = RtFrameSnapshot.pixel(bytes, width, width - 1, height - 1);
            BootstrapReadback readback = new BootstrapReadback(origin, center, last, RtFrameSnapshot.checksum(bytes));
            assertPixel(origin, expectedPixel(0, 0, width, height), 0, 0, readback);
            assertPixel(center, expectedPixel(centerX, centerY, width, height), centerX, centerY, readback);
            assertPixel(last, expectedPixel(width - 1, height - 1, width, height), width - 1, height - 1, readback);
            return readback;
        }

        private String summary(String name) {
            return name
                    + "{origin=" + hex(origin)
                    + ", center=" + hex(center)
                    + ", last=" + hex(last)
                    + ", checksum=" + hex(checksum)
                    + "}";
        }

        private static int expectedPixel(int x, int y, int width, int height) {
            boolean bootstrapTriangleHit = x < width / 2;
            return bootstrapTriangleHit ? RtSceneMaterialTable.bootstrapHitRgba8() : RtSceneMaterialTable.missRgba8();
        }

        private static void assertPixel(int actual, int expected, int x, int y, BootstrapReadback readback) {
            if (actual != expected) {
                throw new IllegalStateException(
                        "bootstrap ray tracing readback mismatch at ("
                                + x
                                + ","
                                + y
                                + "): expected "
                                + hex(expected)
                                + ", actual "
                                + hex(actual)
                                + ", "
                                + readback.summary("readback")
                );
            }
        }

        private static String hex(int value) {
            return RtFrameSnapshot.hex(value);
        }

        private static String hex(long value) {
            return RtFrameSnapshot.hex(value);
        }
    }
}
