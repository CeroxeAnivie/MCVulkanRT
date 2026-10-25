package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.systems.GpuQueryPool;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.OptionalDouble;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.nio.file.Path;
import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import top.ceroxe.mcvulkanrt.semantic.SemanticPackagePublication;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.joml.Vector4fc;
import org.lwjgl.PointerBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.BorrowedRenderPassView;
import top.ceroxe.mcvulkanrt.capture.BorrowedSubmissionObserver;
import top.ceroxe.mcvulkanrt.capture.CaptureResourceKind;
import top.ceroxe.mcvulkanrt.semantic.MatrixLayout;
import top.ceroxe.mcvulkanrt.semantic.NativeReadLease;
import top.ceroxe.mcvulkanrt.semantic.SemanticBufferRange;
import top.ceroxe.mcvulkanrt.semantic.SemanticCopyFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticDeferredUniform;
import top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState;
import top.ceroxe.mcvulkanrt.semantic.SemanticEventArena;
import top.ceroxe.mcvulkanrt.semantic.SemanticEventType;
import top.ceroxe.mcvulkanrt.semantic.SemanticFrameAudit;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticAttachmentFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticMultiDrawPayload;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnedRange;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnedRangeSet;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnershipBinding;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnershipSnapshot;
import top.ceroxe.mcvulkanrt.semantic.SemanticShaderInterface;
import top.ceroxe.mcvulkanrt.semantic.SemanticShaderSourceFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticScissorFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticStageInterfaceFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticSourceWitness;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureInput;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureCoverage;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureDescription;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureCopyFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticColorTarget;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentWitness;
import top.ceroxe.mcvulkanrt.semantic.SemanticPipelineFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticPipelineBindingFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticRenderPassFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticRenderPassClearValues;
import top.ceroxe.mcvulkanrt.semantic.SemanticLoadOp;
import top.ceroxe.mcvulkanrt.semantic.SemanticStoreOp;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureWriteFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;
import top.ceroxe.mcvulkanrt.s3.S3PackagePreviewRuntime;
import top.ceroxe.mcvulkanrt.semantic.SemanticVertexBinding;
import top.ceroxe.mcvulkanrt.semantic.SemanticVertexAttribute;

/**
 * G2 observer and bounded worker handoff.
 *
 * <p>The observer performs only scalar encoding and the minimum ownership
 * decision required while G1's borrow window is open.  It never runs a
 * reducer, replay, or backend operation on the render thread.  A sealed arena
 * is transferred to one bounded worker queue at submit; the worker publishes
 * the same immutable package consumed by ordinary and high-observation modes.</p>
 */
public final class SemanticCaptureCoordinator implements BorrowedSubmissionObserver {
    private static final long UNIFORM_BLOCK_LAYOUT_UNAVAILABLE = -2L;
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G2");
    private static final SemanticCaptureCoordinator INSTANCE = new SemanticCaptureCoordinator();
    private static final boolean HIGH_OBSERVATION =
            Boolean.getBoolean("mcvulkanrt.capture.highObservation");
    /**
     * The queue is deliberately bounded, but large enough to absorb a short
     * submit burst while the fixed seal pool drains it.  Overflow remains a
     * hard rejection; it is never converted into silent latest-only loss.
     */
    private static final int QUEUE_CAPACITY = 32;
    /** Hard cap for one immutable package; an oversized world interval is rejected before G3. */
    private static final long MAX_PACKAGE_BYTES = 128L << 20;
    /** Aggregate cap for queued and in-flight package arenas. */
    private static final long MAX_PENDING_BYTES = 256L << 20;
    /*
     * Sealing is a throughput service for the descriptor stream.  Each world
     * interval can contain millions of draw facts and every queued package
     * retains the bounded ownership leases needed to prove those facts.  A
     * small pool lets payloads accumulate until the queue's byte pressure
     * becomes an OOM; use one lane per logical CPU (capped) so packages are
     * consumed at capture rate while the queue remains bounded and fail-closed.
     */
    /* Keep enough bounded reducer lanes to drain the world stream; payloads
     * are immutable read-through leases, so this no longer creates a copy
     * storm on the render thread. */
    private static final int SEAL_WORKERS = Math.max(1, Math.min(2,
            Runtime.getRuntime().availableProcessors()));
    private static final int AUDIT_QUEUE_CAPACITY = 1;
    private static final int MAX_INDIRECT_DRAWS = 1_000_000;
    /** Bounded interval/ownership index; overflow remains a hard rejection. */
    /* Dynamic mapped rings can legitimately expose many disjoint writes over
     * one long smoke window. Keep the index finite, but do not reject a
     * lossless stream merely because it crossed the old 4K bookkeeping limit.
     * The bound is still small relative to a backing allocation and overflow
     * remains a hard rejection rather than silent segment eviction. */
    private static final int MAX_OWNED_SEGMENTS_PER_RESOURCE = 16384;
    /** All long-lived semantic lookup tables have a common finite budget. */
    private static final int MAX_SEMANTIC_CACHE_ENTRIES = 4096;
    /** Binding descriptors are immutable for a resource revision and may be reused safely. */
    private static final int MAX_BINDING_DESCRIPTOR_CACHE_ENTRIES = 65536;
    private static final int MAX_LIVE_RESOURCE_ENTRIES = 1 << 20;
    private static final long MAX_TEXTURE_SUBRESOURCES = 4096L;
    private static final int MAX_GENERATION_WITNESSES_PER_PACKAGE = 65536;

    private final ArrayBlockingQueue<PendingFrame> pending = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final ArrayBlockingQueue<SemanticFramePackage> auditPending =
            new ArrayBlockingQueue<>(AUDIT_QUEUE_CAPACITY);
    private final AtomicReference<SemanticFramePackage> latest = new AtomicReference<>();
    private final AtomicLong published = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong workerFailures = new AtomicLong();
    private final AtomicLong auditFailures = new AtomicLong();
    private final AtomicLong auditReplaced = new AtomicLong();
    private final AtomicLong sealInFlight = new AtomicLong();
    private final AtomicLong pendingBytes = new AtomicLong();
    private final AtomicLong auditInFlight = new AtomicLong();
    private final Object publishLock = new Object();
    /** Serializes late linked-program patches with source-witness capture and arena sealing. */
    private final Object eventLock = new Object();
    /**
     * Out-of-order reducer results remain part of admission pressure until the
     * missing earlier sequence arrives.  Keeping the retained-byte charge with
     * the result closes the former gap where worker take() made a large arena
     * invisible to the 512 MiB bound while it was still retained by sealing or
     * by this reorder table.
     */
    private final Map<Long, CompletedFrame> completedPackages = new HashMap<>();
    private final IdentityHashMap<Object, Long> handles = new IdentityHashMap<>();
    private final IdentityHashMap<Object, ResourceState> resources = new IdentityHashMap<>();
    /**
     * Texture views are descriptors over a texture, not independent storage.
     * Keep that relationship explicitly instead of relying on a view key to
     * keep pointing at the same mutable ResourceState after resource-close
     * callbacks or view churn.
     */
    private final IdentityHashMap<GpuTextureView, TextureViewFact> textureViews = new IdentityHashMap<>();
    private final IdentityHashMap<GpuSampler, SamplerFact> samplerFacts = new IdentityHashMap<>();
    private final IdentityHashMap<BorrowedRenderPassView, Object[]> passAttachments = new IdentityHashMap<>();
    /**
     * CFR re-emits the same vertex/index declarations before many draws. The
     * declarations are persistent pass state, so retaining identical
     * consecutive binds only inflates the primitive arena and worker replay.
     * This table is discarded with the pass and never changes draw ordering.
     */
    private final IdentityHashMap<BorrowedRenderPassView, BindingDedupState> passBindingDedup = new IdentityHashMap<>();
    private final IdentityHashMap<RenderPipeline, PipelineFact> pipelineFacts = new IdentityHashMap<>();
    private final PrimitiveRangeCache rangeDescriptorCache = new PrimitiveRangeCache();
    private final IdentityHashMap<GpuBuffer, CachedUniformResult> uniformBufferResultCache = new IdentityHashMap<>();
    private final PrimitiveOwnershipCache ownershipDescriptorCache = new PrimitiveOwnershipCache();
    private final IdentityHashMap<GpuTextureView, CachedTextureInput> textureInputCache = new IdentityHashMap<>();
    private final Map<String, PipelineFact> pipelineFactsBySignature = new HashMap<>();
    private final Map<Integer, Long> linkedShaderFingerprints = new HashMap<>();
    private final Map<Integer, SemanticShaderInterface> linkedShaderInterfaces = new HashMap<>();
    private final Map<Integer, SemanticPipelineBindingFacts> pipelineBindingFacts = new HashMap<>();
    private final Map<String, String> shaderSources = new HashMap<>();
    private final Map<String, SemanticShaderSourceFacts> shaderSourceFacts = new HashMap<>();
    private final Map<Integer, SemanticShaderInterface> pendingShaderInterfaces = new HashMap<>();
    private final Map<Integer, ArrayList<Integer>> pendingPipelineEvents = new HashMap<>();
    private final Map<String, ArrayList<Integer>> pendingPipelineSignatureEvents = new HashMap<>();
    private final IdentityHashMap<RenderPipeline, ArrayList<Integer>> pendingPipelineObjects = new IdentityHashMap<>();
    /** One generation witness per resource revision in the active package. */
    private final GenerationWitnessSet frameGenerationWitnesses = new GenerationWitnessSet();
    /** Resource declarations emitted in the currently open package. */
    private final Set<Long> frameDeclaredResources = new HashSet<>();
    private SemanticEventArena arena = new SemanticEventArena();
    private SemanticSourceWitness.Recorder sourceRecorder = new SemanticSourceWitness.Recorder();
    private long nextHandle = 1L;
    private long nextSubmit = 0L;
    private long nextFrameSequence;
    private long nextPublishSequence;
    private long lastSubmitIndex = -1L;
    private long nativeImageWrites;
    private long uniformBlockLookupFailures;
    private long uniformOwnershipDiagnostics;
    private long textureOwnershipDiagnostics;
    private long partialTextureDiagnostics;
    private long vertexOwnershipDiagnostics;
    private long pipelineDiagnostics;
    private long partialBufferWriteDiagnostics;
    private long indexPayloadDiagnostics;
    private final Set<Long> indexPayloadDiagnosticBuffers = new HashSet<>();
    private Thread captureThread;
    private volatile boolean started;
    private boolean worldActive;
    private boolean worldEndRequested;
    /** The CFR encoder has one open render pass at a time; keep it directly. */
    private BorrowedRenderPassView activePass;
    private long activePassId;
    /** Fog setup can run just before LevelRenderer.render; hold it until the
     * real world interval opens instead of manufacturing a partial package. */
    private SemanticEnvironmentState pendingEnvironment;

    private SemanticCaptureCoordinator() {
    }

    /** Installs the observer before any physical G1 event can be emitted. */
    public static void install() {
        if (INSTANCE.started) return;
        synchronized (INSTANCE) {
            if (INSTANCE.started) return;
            BorrowedCaptureRuntime.get().setObserver(INSTANCE);
            INSTANCE.started = true;
            // S3 is an explicitly opt-in validation consumer.  It observes
            // published immutable packages and never participates in capture
            // admission or package sealing when disabled.
            S3PackagePreviewRuntime.start();
            for (int index = 0; index < SEAL_WORKERS; index++) {
                Thread worker = new Thread(INSTANCE::runWorker, "MCVulkanRT-G2-Seal-" + index);
                worker.setDaemon(true);
                // Semantic reduction is deliberately best-effort background
                // work.  It must never compete with Minecraft's render
                // thread for a core; admission remains bounded and overflow
                // is still an explicit fail-closed rejection.
                worker.setPriority(Thread.MIN_PRIORITY);
                worker.start();
            }
            if (HIGH_OBSERVATION) {
                for (int index = 0; index < 1; index++) {
                    Thread worker = new Thread(INSTANCE::runAuditWorker, "MCVulkanRT-G2-Audit-" + index);
                    worker.setDaemon(true);
                    worker.setPriority(Thread.MIN_PRIORITY);
                    worker.start();
                }
            }
            LOGGER.info("G2 semantic package workers active; sealWorkers={} queueCapacity={} auditQueueCapacity={} highObservation={}",
                    SEAL_WORKERS, QUEUE_CAPACITY, AUDIT_QUEUE_CAPACITY, HIGH_OBSERVATION);
        }
    }

    public static SemanticCaptureCoordinator get() {
        return INSTANCE;
    }

    public SemanticFramePackage latestPackage() {
        return latest.get();
    }

    public long publishedPackages() {
        return published.get();
    }

    public long droppedPackages() {
        return dropped.get();
    }

    public long workerFailures() {
        return workerFailures.get();
    }

    public long auditFailures() {
        return auditFailures.get();
    }

    /** Captures a complete model-view matrix at the LevelRenderer boundary. */
    public void recordViewMatrix(float[] viewMatrix) {
        recordViewState(viewMatrix, null, 0.0, 0.0, 0.0, 0.0f, 0.0f, 0.0f);
    }

    public void recordViewState(float[] viewMatrix, float[] projectionMatrix, double cameraX, double cameraY,
            double cameraZ, float xRot, float yRot, float depthFar) {
        onCaptureThread();
        if (viewMatrix == null || viewMatrix.length != 16) {
            reject("view matrix does not contain sixteen values");
            return;
        }
        if (projectionMatrix != null && projectionMatrix.length != 16) {
            reject("projection matrix does not contain sixteen values");
            return;
        }
        if (projectionMatrix == null) {
            reject("view state has no complete projection matrix");
            return;
        }
        SemanticViewState view = new SemanticViewState(MatrixLayout.COLUMN_MAJOR, viewMatrix, projectionMatrix,
                cameraX, cameraY, cameraZ, xRot, yRot, depthFar);
        // Validate the complete source fact before opening the world interval.
        // Otherwise one transient camera state could leave a package with
        // WORLD_BEGIN/WORLD_END but no usable view, which is indistinguishable
        // from a capture-order bug to the independent oracle.
        if (!view.complete()) {
            reject("view/projection facts are incomplete");
            return;
        }
        if (!worldActive) beginWorld();
        append(SemanticEventType.VIEW_MATRIX, 0L, 0L, 0L, 0L, view, null);
    }

    /** Opens the actual LevelRenderer world interval without allocating a second history. */
    public void beginWorld() {
        onCaptureThread();
        if (worldActive) {
            reject("nested LevelRenderer world interval");
            return;
        }
        if (worldEndRequested && arena.size() > 0) {
            reject("previous world interval was not terminated by a submit");
            publishCurrent(lastSubmitIndex < 0L ? nextSubmit++ : lastSubmitIndex);
        }
        worldActive = true;
        worldEndRequested = false;
        append(SemanticEventType.WORLD_BEGIN, 0L, 0L, 0L, 0L, null, null);
        if (pendingEnvironment != null) {
            append(SemanticEventType.ENVIRONMENT, 0L, 0L, 0L, 0L, pendingEnvironment, null);
            pendingEnvironment = null;
        }
    }

    /** Marks the world interval closed; the following terminal submit closes the package. */
    public void endWorld() {
        onCaptureThread();
        if (!worldActive) return;
        append(SemanticEventType.WORLD_END, 0L, 0L, 0L, 0L, null, null);
        worldActive = false;
        worldEndRequested = true;
    }

    /** Captures all FogData fields after FogRenderer has selected its environment. */
    public void recordEnvironment(String fogType, float red, float green, float blue, float alpha,
            float environmentalStart, float environmentalEnd, float renderDistanceStart,
            float renderDistanceEnd, float skyEnd, float cloudEnd) {
        onCaptureThread();
        SemanticEnvironmentState environment = new SemanticEnvironmentState(fogType, red, green, blue, alpha,
                environmentalStart, environmentalEnd, renderDistanceStart, renderDistanceEnd, skyEnd, cloudEnd);
        if (worldActive) {
            append(SemanticEventType.ENVIRONMENT, 0L, 0L, 0L, 0L, environment, null);
        } else {
            pendingEnvironment = environment;
        }
    }

    @Override
    public void bufferCreated(GpuBuffer buffer, int usage, long size, ByteBuffer initialData) {
        onCaptureThread();
        ResourceState state = state(buffer);
        state.known = initialData != null;
        state.generation = initialData == null ? 0L : 1L;
        NativeReadLease payload = initialData == null ? null : NativeReadLease.owned(initialData, initialData.remaining());
        if (payload != null && !payload.readable()) reject(payload.failureReason());
        state.contentLease = payload;
        state.contentOffset = 0L;
        state.contentFingerprint = payload == null ? 0L : payload.contentFingerprint();
        state.bufferUsage = usage;
        state.bufferSize = size;
        if (payload != null) rememberOwnedRange(state, 0L, payload.length(), payload);
        append(SemanticEventType.BUFFER_CREATE, id(buffer), usage, size, 0L, payload, null);
        frameDeclaredResources.add(id(buffer));
        generationFact(buffer);
    }

    @Override
    public void textureCreated(GpuTexture texture, int usage, GpuFormat format, int width, int height,
            int depthOrLayers, int mipLevels) {
        onCaptureThread();
        ResourceState resource = state(texture);
        resource.known = false;
        resource.generation = 0L;
        resource.textureWidth = width;
        resource.textureHeight = height;
        resource.textureDepthOrLayers = depthOrLayers;
        resource.textureMipLevels = mipLevels;
        String formatName = format == null ? "" : format.name();
        String aspect = format == null ? "" : format.hasDepthAspect()
                ? (format.hasStencilAspect() ? "DEPTH_STENCIL" : "DEPTH")
                : (format.hasStencilAspect() ? "STENCIL" : "COLOR");
        resource.textureDescription = new SemanticTextureDescription(usage, formatName,
                format == null ? 0 : format.blockSize(), width, height, depthOrLayers, mipLevels,
                1, "TEXTURE_2D", aspect);
        resource.textureContentComplete = false;
        resource.textureCoverageOverflow = false;
        resource.textureSegments.clear();
        resource.textureCompleteSubresources.clear();
        // CFR's GlDevice allocation path is glTexImage2D for this target and
        // has no multisample allocation.  Preserve that source fact explicitly
        // in the neutral description instead of leaving it implicit in a string.
        SemanticTextureDescription description = resource.textureDescription;
        if (!description.complete()) reject("texture allocation facts are incomplete");
        try {
            if (Math.multiplyExact((long)mipLevels, depthOrLayers) > MAX_TEXTURE_SUBRESOURCES) {
                reject("texture subresource table bound exceeded");
                resource.textureCoverageOverflow = true;
            }
        } catch (ArithmeticException overflow) {
            reject("texture subresource count overflows");
            resource.textureCoverageOverflow = true;
        }
        append(SemanticEventType.TEXTURE_CREATE, id(texture), usage, width, height, description, null);
        generationFact(texture);
    }

    @Override
    public void textureViewCreated(GpuTextureView view, GpuTexture texture, int baseMipLevel, int mipLevels) {
        onCaptureThread();
        if (!textureViews.containsKey(view) && textureViews.size() >= MAX_SEMANTIC_CACHE_ENTRIES) {
            reject("texture view cache bound exceeded");
            return;
        }
        ResourceState textureState = state(texture);
        textureViews.put(view, new TextureViewFact(texture, baseMipLevel, mipLevels));
        resources.put(view, textureState);
        append(SemanticEventType.TEXTURE_VIEW_CREATE, id(view), id(texture), baseMipLevel, mipLevels,
                textureState.textureDescription, null);
    }

    @Override
    public void samplerCreated(GpuSampler sampler, AddressMode addressModeU, AddressMode addressModeV,
            FilterMode minFilter, FilterMode magFilter, int maxAnisotropy, OptionalDouble maxLod) {
        onCaptureThread();
        if (!samplerFacts.containsKey(sampler) && samplerFacts.size() >= MAX_SEMANTIC_CACHE_ENTRIES) {
            reject("sampler semantic cache bound exceeded");
            return;
        }
        samplerFacts.put(sampler, new SamplerFact(addressModeU, addressModeV, minFilter, magFilter));
        append(SemanticEventType.SAMPLER_CREATE, id(sampler), maxAnisotropy,
                Double.doubleToRawLongBits(maxLod.orElse(Double.NaN)), 0L,
                addressModeU.name() + "/" + addressModeV.name() + "/" + minFilter.name() + "/" + magFilter.name(), null);
    }

    @Override
    public void queryPoolCreated(GpuQueryPool pool, int size) {
        onCaptureThread();
        append(SemanticEventType.QUERY_POOL_CREATE, id(pool), size, 0L, 0L, null, null);
    }

    @Override
    public void transientSliceAllocated(GpuBufferSlice slice, boolean cpuMapped) {
        onCaptureThread();
        append(SemanticEventType.TRANSIENT_SLICE, cpuMapped ? 1L : 0L, 0L, 0L, 0L, range(slice), null);
    }

    @Override
    public void transientBackingCreated(GpuBuffer buffer, int usage, long size) {
        onCaptureThread();
        ResourceState resource = state(buffer);
        resource.bufferUsage = usage;
        resource.bufferSize = size;
        append(SemanticEventType.BUFFER_CREATE, id(buffer), usage, size, 1L, "transient-backing", null);
        frameDeclaredResources.add(id(buffer));
    }

    @Override
    public void transientUploaded(List<ByteBuffer> sources, GpuBufferSlice destination,
            List<GpuBufferSlice> destinations, long alignment) {
        onCaptureThread();
        long total = 0L;
        int sourceCount = sources == null ? 0 : sources.size();
        NativeReadLease[] payloads = new NativeReadLease[sourceCount];
        int payloadIndex = 0;
        for (ByteBuffer source : sources) {
            if (source == null) {
                reject("transient upload contains a null source");
                continue;
            }
            total = Math.addExact(total, source.remaining());
            payloads[payloadIndex] = NativeReadLease.owned(source, source.remaining());
            if (!payloads[payloadIndex].readable()) reject(payloads[payloadIndex].failureReason());
            payloadIndex++;
        }
        Object destinationFacts = null;
        if (destination != null) {
            touchKnown(destination.buffer());
            long writeOffset = destination.offset();
            SemanticBufferRange[] ranges = new SemanticBufferRange[payloads.length];
            for (int i = 0; i < payloads.length; i++) {
                NativeReadLease payload = payloads[i];
                if (payload == null) continue;
                long writeLength = payload.length();
                long destinationEnd;
                try {
                    destinationEnd = Math.addExact(destination.offset(), destination.length());
                } catch (ArithmeticException overflow) {
                    reject("transient upload destination range overflows");
                    break;
                }
                if (writeOffset < destination.offset() || writeLength > destinationEnd - writeOffset) {
                    reject("transient upload source exceeds packed destination range");
                    break;
                }
                ranges[i] = new SemanticBufferRange(id(destination.buffer()), writeOffset, writeLength,
                        state(destination.buffer()).generation);
                rememberOwnedRange(state(destination.buffer()), writeOffset, writeLength, payload);
                try {
                    writeOffset = Math.addExact(writeOffset, writeLength);
                    if (i + 1 < payloads.length) writeOffset = roundUp(writeOffset, alignment);
                } catch (ArithmeticException overflow) {
                    reject("transient upload packed offset overflows");
                    break;
                }
            }
            destinationFacts = ranges;
        }
        if (destinations != null) {
            SemanticBufferRange[] ranges = new SemanticBufferRange[destinations.size()];
            for (int i = 0; i < destinations.size(); i++) {
                GpuBufferSlice slice = destinations.get(i);
                if (slice != null) {
                    touchKnown(slice.buffer());
                    if (i < payloads.length && payloads[i] != null) {
                        long writeLength = Math.min(slice.length(), payloads[i].length());
                        ranges[i] = new SemanticBufferRange(id(slice.buffer()), slice.offset(), writeLength,
                                state(slice.buffer()).generation);
                        rememberOwnedRange(state(slice.buffer()), slice.offset(), writeLength, payloads[i]);
                    }
                }
            }
            destinationFacts = ranges;
        }
        append(SemanticEventType.TRANSIENT_UPLOAD, sourceCount, total, alignment, 0L,
                destinationFacts, payloads);
    }

    private static long roundUp(long value, long alignment) {
        if (alignment <= 0L) throw new IllegalArgumentException("alignment must be positive");
        long remainder = value % alignment;
        return remainder == 0L ? value : Math.addExact(value, alignment - remainder);
    }

    @Override
    public void resourceClosed(Object resource, CaptureResourceKind kind) {
        onCaptureThread();
        append(SemanticEventType.RESOURCE_CLOSE, id(resource), kind.ordinal(), 0L, 0L, null, null);
        if (kind == CaptureResourceKind.TEXTURE_VIEW && resource instanceof GpuTextureView view) {
            textureViews.remove(view);
            textureInputCache.remove(view);
        }
        // CFR keeps a texture's GL storage alive while any view still owns a
        // reference to it.  Removing the texture key here would leave those
        // live views with a stale/empty state on the next bind.  Keep the
        // canonical texture state until the final view is closed; no new draw
        // can legally use a closed view, while queued package leases remain
        // valid for already-recorded commands.
        if (kind == CaptureResourceKind.TEXTURE) {
            boolean referencedByView = false;
            for (TextureViewFact fact : textureViews.values()) {
                if (fact.texture() == resource) {
                    referencedByView = true;
                    break;
                }
            }
            if (referencedByView) {
                return;
            }
        }
        ResourceState state = resources.get(resource);
        // A view intentionally aliases its texture ResourceState. Closing a
        // view must not close the shared lease state while the underlying
        // texture (or another view) is still live.
        if (state != null && kind != CaptureResourceKind.TEXTURE_VIEW) {
            // Packages are sealed asynchronously and may still reference
            // mapped uniform/vertex ranges when CFR closes the backing
            // resource. Preserve those exact ranges before the lifetime
            // boundary; closing the state first would invalidate an otherwise
            // complete package. This walks only the resource's bounded ledger,
            // never the full backing allocation.
            for (OwnedSegment segment : state.ownedSegments) {
                if (segment.lease.kind() == NativeReadLease.Kind.READ_THROUGH
                        && !segment.lease.stabilizeInPlace()) {
                    markOwnershipOverflow(state, "resource close could not stabilize mapped lease");
                    break;
                }
            }
            // Capture-only publication is a deliberate handoff boundary: the sealed package
            // may still be serialized after the host closes its resources. Keep the read-through
            // state readable until that bounded process exits; ordinary runs retain the normal
            // close semantics and never pay this lifetime extension.
            if (!publicationHandoffEnabled()) {
                state.leaseState.close();
                state.promotedSegments.clear();
            }
        }
        clearBufferDescriptorCaches(resource);
        handles.remove(resource);
        resources.remove(resource);
    }

    @Override
    public void mappedBufferCommitted(GpuBufferSlice slice, ByteBuffer data) {
        mappedBufferCommitted(slice, data, true);
    }

    @Override
    public void mappedBufferCommitted(GpuBufferSlice slice, ByteBuffer data, boolean persistent) {
        onCaptureThread();
        ResourceState state = state(slice.buffer());
        state.known = true;
        advanceSemanticGeneration(state);
        // MappedView.data() is already relative to this slice.  Retaining a
        // read-through lease here would make every queued package depend on a
        // mutable revision that is normally advanced by the next dynamic write;
        // the actual draw binding records the stable range it consumes.
        long readableLength = data == null ? 0L : Math.min(slice.length(), data.remaining());
        NativeReadLease committedLease = null;
        if (data != null && readableLength > 0L) {
            try {
                // The mapped ring owns its native storage. Invalidate only
                // the committed interval, then publish a read-through lease
                // at the new revision; no backing allocation is copied.
                // A mapped revision invalidates overlapping older leases. The
                // worker owns any required stabilization for an unsealed
                // package; this render-thread callback never copies payload
                // bytes to preserve an older package.
                prepareOwnedRangeReplacement(state, slice.offset(), readableLength, true);
                committedLease = persistent
                        ? NativeReadLease.readThrough(data, state.leaseState,
                                slice.offset(), Math.toIntExact(readableLength))
                        // Mutable GL storage is unmapped as soon as the view
                        // closes. Promote only the exact committed prefix so
                        // the worker never retains a dangling native address.
                        : NativeReadLease.owned(data, Math.toIntExact(readableLength));
            } catch (RuntimeException failure) {
                committedLease = NativeReadLease.unavailable(persistent
                        ? "mapped read-through lease unavailable"
                        : "mapped read-through unavailable");
            }
        }
        state.contentLease = committedLease;
        state.contentOffset = slice.offset();
        state.contentFingerprint = state.contentLease == null ? 0L : state.contentLease.contentFingerprint();
        if (state.contentLease != null) {
            // The replacement above already performed the invalidation and
            // overlap clipping. Install the new lease directly; routing this
            // through rememberOwnedRange() would scan the ledger a second
            // time for every mapped commit.
            installOwnedRange(state, slice.offset(), readableLength, state.contentLease);
        }
        generationFact(slice.buffer());
        append(SemanticEventType.MAPPED_WRITE, readableLength, state.leaseState.revision(), 0L,
                0L, new SemanticBufferRange(id(slice.buffer()), slice.offset(), readableLength, state.generation),
                committedLease);
        if (HIGH_OBSERVATION && readableLength >= 100_000L) {
            LOGGER.info("G2 large mapped write buffer={} object={} offset={} length={} sliceLength={} generation={} segments={}",
                    id(slice.buffer()), System.identityHashCode(slice.buffer()), slice.offset(), readableLength,
                    slice.length(), state.generation, ownershipSegmentSummary(state));
        }
    }

    @Override
    public void renderPassCreated(RenderPassDescriptor descriptor, BorrowedRenderPassView pass) {
        onCaptureThread();
        if (activePass != null) reject("nested render-pass interval");
        activePass = pass;
        activePassId = id(pass);
        long renderArea = ((long) descriptor.renderArea.width() << 32)
                ^ (descriptor.renderArea.height() & 0xffffffffL);
        long[] colorAttachments = new long[descriptor.colorAttachments().size()];
        long[] colorClearDigests = new long[colorAttachments.length];
        SemanticLoadOp[] colorLoadOps = new SemanticLoadOp[colorAttachments.length];
        SemanticStoreOp[] colorStoreOps = new SemanticStoreOp[colorAttachments.length];
        float[] clearValues = new float[colorAttachments.length * 4];
        java.util.Arrays.fill(clearValues, 0.0f);
        long[] colorResolveAttachmentIds = new long[colorAttachments.length];
        int[] colorAttachmentMipLevels = new int[colorAttachments.length];
        int[] colorAttachmentLayers = new int[colorAttachments.length];
        // Unused color slots have no subresource; zero is the canonical empty
        // coordinate. Populated slots are overwritten from the captured view.
        java.util.Arrays.fill(colorAttachmentMipLevels, 0);
        java.util.Arrays.fill(colorAttachmentLayers, 0);
        Object[] attachmentResources = new Object[descriptor.colorAttachments().size()
                + (descriptor.depthAttachment() == null ? 0 : 1)];
        for (int i = 0; i < colorAttachments.length; i++) {
            RenderPassDescriptor.Attachment<?> attachment = descriptor.colorAttachments().get(i);
            if (attachment != null) {
                colorAttachments[i] = id(attachment.textureView());
                attachmentResources[i] = attachment.textureView();
                TextureViewFact viewFact = textureViews.get(attachment.textureView());
                if (viewFact == null) {
                    reject("render-pass color attachment view subresource is unavailable");
                } else {
                    colorAttachmentMipLevels[i] = viewFact.baseMipLevel();
                    // The current host view creation contract exposes a mip range but no
                    // array-layer selector. Layer zero is therefore the only provable value.
                    colorAttachmentLayers[i] = 0;
                }
                ResourceState attachmentState = state(attachment.textureView());
                attachmentState.pendingX = descriptor.renderArea.x();
                attachmentState.pendingY = descriptor.renderArea.y();
                attachmentState.pendingWidth = descriptor.renderArea.width();
                attachmentState.pendingHeight = descriptor.renderArea.height();
                if (attachment.clearValue() != null && !((java.util.Optional<?>)attachment.clearValue()).isEmpty()) {
                    colorLoadOps[i] = SemanticLoadOp.CLEAR;
                    colorStoreOps[i] = SemanticStoreOp.STORE;
                    colorClearDigests[i] = attachment.clearValue().hashCode();
                    markKnown(attachment.textureView());
                        state(attachment.textureView()).contentFingerprint = contentToken(
                            attachment.clearValue().hashCode(), state(attachment.textureView()).generation);
                    state(attachment.textureView()).pendingWriteDigest = state(attachment.textureView()).contentFingerprint;
                    state(attachment.textureView()).pendingWriteCount++;
                    Object clearValue = ((java.util.Optional<?>) attachment.clearValue()).get();
                    if (!(clearValue instanceof Vector4fc vector)) {
                        reject("render-pass color clear value is not a four-component value");
                    } else {
                        clearValues[i * 4] = vector.x();
                        clearValues[i * 4 + 1] = vector.y();
                        clearValues[i * 4 + 2] = vector.z();
                        clearValues[i * 4 + 3] = vector.w();
                    }
                } else if (!known(attachment.textureView())) {
                    colorLoadOps[i] = SemanticLoadOp.LOAD;
                    colorStoreOps[i] = SemanticStoreOp.STORE;
                    reject("render-pass color attachment LOAD content is unknown");
                } else {
                    colorLoadOps[i] = SemanticLoadOp.LOAD;
                    colorStoreOps[i] = SemanticStoreOp.STORE;
                }
            } else {
                colorLoadOps[i] = SemanticLoadOp.NONE;
                colorStoreOps[i] = SemanticStoreOp.NONE;
            }
        }
        long depthAttachment = 0L;
        int depthAttachmentMipLevel = 0;
        int depthAttachmentLayer = 0;
        long depthClearDigest = 0L;
        SemanticLoadOp depthLoadOp = SemanticLoadOp.NONE;
        SemanticStoreOp depthStoreOp = SemanticStoreOp.NONE;
        boolean depthClearPresent = false;
        double depthClearValue = 1.0;
        if (descriptor.depthAttachment() != null) {
            depthAttachment = id(descriptor.depthAttachment().textureView());
            TextureViewFact depthViewFact = textureViews.get(descriptor.depthAttachment().textureView());
            if (depthViewFact == null) {
                reject("render-pass depth attachment view subresource is unavailable");
            } else {
                depthAttachmentMipLevel = depthViewFact.baseMipLevel();
            }
            attachmentResources[attachmentResources.length - 1] = descriptor.depthAttachment().textureView();
            ResourceState depthState = state(descriptor.depthAttachment().textureView());
            depthState.pendingX = descriptor.renderArea.x();
            depthState.pendingY = descriptor.renderArea.y();
            depthState.pendingWidth = descriptor.renderArea.width();
            depthState.pendingHeight = descriptor.renderArea.height();
            if (!descriptor.depthAttachment().clearValue().isEmpty()) {
                depthLoadOp = SemanticLoadOp.CLEAR;
                depthStoreOp = SemanticStoreOp.STORE;
                depthClearDigest = descriptor.depthAttachment().clearValue().hashCode();
                markKnown(descriptor.depthAttachment().textureView());
                state(descriptor.depthAttachment().textureView()).contentFingerprint = contentToken(
                        descriptor.depthAttachment().clearValue().hashCode(),
                        state(descriptor.depthAttachment().textureView()).generation);
                state(descriptor.depthAttachment().textureView()).pendingWriteDigest =
                        state(descriptor.depthAttachment().textureView()).contentFingerprint;
                state(descriptor.depthAttachment().textureView()).pendingWriteCount++;
                depthClearPresent = true;
                depthClearValue = descriptor.depthAttachment().clearValue().getAsDouble();
            } else if (!known(descriptor.depthAttachment().textureView())) {
                depthLoadOp = SemanticLoadOp.LOAD;
                depthStoreOp = SemanticStoreOp.STORE;
                reject("render-pass depth attachment LOAD content is unknown");
            } else {
                depthLoadOp = SemanticLoadOp.LOAD;
                depthStoreOp = SemanticStoreOp.STORE;
            }
        }
        if (!passAttachments.containsKey(pass) && passAttachments.size() >= MAX_SEMANTIC_CACHE_ENTRIES) {
            reject("render-pass attachment cache bound exceeded");
            return;
        }
        passAttachments.put(pass, attachmentResources);
        passBindingDedup.put(pass, new BindingDedupState());
        boolean resolveKnown = true;
        for (Object attachment : attachmentResources) {
            if (attachment == null) continue;
            ResourceState attachmentState = state(attachment);
            if (attachmentState.textureDescription == null || attachmentState.textureDescription.sampleCount() != 1) {
                resolveKnown = false;
                break;
            }
        }
        if (!resolveKnown) reject("render-pass resolve state is unavailable for multisample attachment");
        // A LOAD may consume content established by an earlier package. Publish
        // an explicit scalar witness so the independent oracle does not mistake
        // the package-local event window for the resource lifetime window.
        for (int index = 0; index < colorAttachments.length; index++) {
            if (colorAttachments[index] <= 0L || colorLoadOps[index] != SemanticLoadOp.LOAD) continue;
            Object attachment = descriptor.colorAttachments().get(index).textureView();
            ResourceState attachmentState = state(attachment);
            TextureViewFact viewFact = textureViews.get(attachment);
            long canonicalId = viewFact == null || viewFact.texture() == null ? colorAttachments[index]
                    : id(viewFact.texture());
            if (attachmentState.known && attachmentState.contentFingerprint != 0L) {
                append(SemanticEventType.RESOURCE_CONTENT_WITNESS, colorAttachments[index],
                        attachmentState.generation, attachmentState.contentFingerprint, canonicalId,
                        new SemanticContentWitness(colorAttachments[index], attachmentState.generation,
                                attachmentState.contentFingerprint), null);
            }
        }
        if (depthAttachment > 0L && depthLoadOp == SemanticLoadOp.LOAD) {
            Object attachment = descriptor.depthAttachment().textureView();
            ResourceState attachmentState = state(attachment);
            TextureViewFact viewFact = textureViews.get(attachment);
            long canonicalId = viewFact == null || viewFact.texture() == null ? depthAttachment
                    : id(viewFact.texture());
            if (attachmentState.known && attachmentState.contentFingerprint != 0L) {
                append(SemanticEventType.RESOURCE_CONTENT_WITNESS, depthAttachment,
                        attachmentState.generation, attachmentState.contentFingerprint, canonicalId,
                        new SemanticContentWitness(depthAttachment, attachmentState.generation,
                                attachmentState.contentFingerprint), null);
            }
        }
        SemanticRenderPassFacts passFacts = new SemanticRenderPassFacts(descriptor.renderArea.x(),
                descriptor.renderArea.y(), descriptor.renderArea.width(), descriptor.renderArea.height(),
                colorAttachments, depthAttachment, colorClearDigests, depthClearDigest, true, resolveKnown, false,
                colorLoadOps, colorStoreOps, depthLoadOp, depthStoreOp, colorResolveAttachmentIds,
                colorAttachmentMipLevels, colorAttachmentLayers, depthAttachmentMipLevel,
                depthAttachmentLayer);
        if (!passFacts.complete()) reject("render-pass attachment facts are incomplete");
        SemanticRenderPassClearValues clearFacts = new SemanticRenderPassClearValues(clearValues,
                depthClearValue, depthClearPresent);
        if (!clearFacts.complete(colorAttachments.length, depthAttachment > 0L)) {
            reject("render-pass clear values are incomplete");
        }
        append(SemanticEventType.RENDER_PASS_BEGIN, id(pass), descriptor.colorAttachments().size(),
                descriptor.depthAttachment() == null ? 0L : 1L, renderArea, passFacts, clearFacts);
        append(SemanticEventType.VIEWPORT, descriptor.renderArea.x(), descriptor.renderArea.y(),
                descriptor.renderArea.width(), descriptor.renderArea.height(), null, null);
    }

    @Override
    public void renderPassEnded() {
        onCaptureThread();
        BorrowedRenderPassView pass = activePass;
        activePass = null;
        activePassId = 0L;
        if (pass != null) {
            Object[] attachments = passAttachments.remove(pass);
            passBindingDedup.remove(pass);
            if (attachments != null) for (Object attachment : attachments) {
                if (attachment == null) continue;
                ResourceState state = state(attachment);
                markAttachmentWritten(attachment, id(pass));
                // markAttachmentWritten advances the content generation. Publish
                // that revision before its checkpoint so the independent oracle
                // can prove the LOAD/store dependency without guessing.
                generationFact(attachment);
                append(SemanticEventType.ATTACHMENT_CHECKPOINT, id(attachment), state.generation,
                        state.known ? 1L : 0L, id(pass),
                        new SemanticAttachmentFacts(id(attachment), state.generation, state.known,
                                state.contentFingerprint, id(pass), state.writeDigest, state.writeCount),
                        state.contentLease);
            }
        }
        else reject("render-pass end has no active pass");
        append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
    }

    @Override
    public void shaderExecutablePrepared(Identifier shader, ShaderType type, ShaderDefines defines, String source) {
        onCaptureThread();
        if (shader == null || type == null || defines == null || source == null) {
            reject("shader source facts are incomplete");
            return;
        }
        SemanticShaderSourceFacts sourceFacts = new SemanticShaderSourceFacts(
                shader.toString(), type.name(), defines.toString(), "main", source);
        if (!sourceFacts.complete()) {
            reject("shader source facts exceed the bounded contract");
            return;
        }
        String sourceKey = shader.toString() + "|" + type.name();
        if (!shaderSources.containsKey(sourceKey) && shaderSources.size() >= MAX_SEMANTIC_CACHE_ENTRIES) {
            reject("shader source cache bound exceeded");
            return;
        }
        shaderSources.put(sourceKey, source);
        shaderSourceFacts.put(sourceKey, sourceFacts);
        append(SemanticEventType.SHADER_PREPARE, type.ordinal(), 0L, 0L, 0L, sourceFacts, null);
        resolvePendingShaderInterfaces();
    }

    @Override
    public void pipelineExecutablePrepared(RenderPipeline pipeline, int programId) {
        onCaptureThread();
        if (pipeline == null || programId <= 0) {
            reject("pipeline linked program is unavailable");
            return;
        }
        String vertexSource = shaderSources.get(pipeline.getVertexShader().toString() + "|VERTEX");
        String fragmentSource = shaderSources.get(pipeline.getFragmentShader().toString() + "|FRAGMENT");
        PipelineFact fact = new PipelineFact(programId, vertexSource, fragmentSource, pipelineFacts(pipeline));
        if (!pipelineFacts.containsKey(pipeline) && pipelineFacts.size() >= MAX_SEMANTIC_CACHE_ENTRIES
                || !pipelineFactsBySignature.containsKey(pipelineSignature(pipeline))
                && pipelineFactsBySignature.size() >= MAX_SEMANTIC_CACHE_ENTRIES) {
            reject("pipeline semantic cache bound exceeded");
            return;
        }
        pipelineFacts.put(pipeline, fact);
        pipelineFactsBySignature.put(pipelineSignature(pipeline), fact);
        SemanticPipelineFacts facts = pipelineFacts(pipeline);
        if (!facts.complete()) {
            reject("pipeline fixed-function facts are incomplete");
            return;
        }
        append(SemanticEventType.PIPELINE_PREPARE, id(pipeline), programId, 0L, 0L, facts, null);
        SemanticShaderInterface pending = pendingShaderInterfaces.remove(programId);
        if (pending != null) shaderInterfaceLinked(programId, pending);
        Long resolvedFingerprint = linkedShaderFingerprints.get(programId);
        if (resolvedFingerprint != null) patchPipelineEvents(pipeline, programId, resolvedFingerprint);
        ArrayList<Integer> signatureEvents = pendingPipelineSignatureEvents.remove(pipelineSignature(pipeline));
        if (signatureEvents != null) {
            for (int event : signatureEvents) {
                arena.patchLong(event, 2, programId);
                arena.patchRef(event, 1, pipelineBindingFacts(fact));
                Long linked = linkedShaderFingerprints.get(programId);
                if (linked != null) arena.patchLong(event, 3, linked);
                else if (!appendBoundedPending(pendingPipelineEvents, programId, event)) {
                    reject("pending pipeline ABI patch bound exceeded");
                }
            }
        }
    }

    @Override
    public void shaderInterfaceLinked(int programId, SemanticShaderInterface shaderInterface) {
        onCaptureThread();
        if (programId <= 0 || shaderInterface == null) {
            reject("linked shader interface is unavailable");
            return;
        }
        SemanticShaderInterface resolved = resolveShaderInterface(programId, shaderInterface);
        if (resolved == null) {
            boolean hasSources = false;
            for (PipelineFact candidate : pipelineFacts.values()) {
                if (candidate.programId() == programId && candidate.vertexSource() != null
                        && candidate.fragmentSource() != null) {
                    hasSources = true;
                    break;
                }
            }
            if (hasSources) {
                reject("linked shader stage interface cannot be proven");
                return;
            }
            if (!pendingShaderInterfaces.containsKey(programId)
                    && pendingShaderInterfaces.size() >= MAX_SEMANTIC_CACHE_ENTRIES) {
                reject("pending shader cache bound exceeded");
                return;
            }
            pendingShaderInterfaces.put(programId, shaderInterface);
            return;
        }
        if (!resolved.complete()) {
            reject("linked shader interface interpolation is unavailable");
            return;
        }
        long fingerprint = resolved.fingerprint();
        if (!linkedShaderFingerprints.containsKey(programId)
                && linkedShaderFingerprints.size() >= MAX_SEMANTIC_CACHE_ENTRIES) {
            reject("linked shader cache bound exceeded");
            return;
        }
        linkedShaderFingerprints.put(programId, fingerprint);
        linkedShaderInterfaces.put(programId, resolved);
        pipelineBindingFacts.remove(programId);
        patchPipelineEvents(programId, fingerprint);
        append(SemanticEventType.SHADER_PREPARE, programId, resolved.uniformNames().length, 1L,
                resolved.attributeNames().length, resolved, null);
    }

    private SemanticShaderInterface resolveShaderInterface(int programId, SemanticShaderInterface interfaceValue) {
        PipelineFact fact = null;
        for (PipelineFact candidate : pipelineFacts.values()) {
            if (candidate.programId() == programId) {
                fact = candidate;
                break;
            }
        }
        if (fact == null || fact.vertexSource() == null || fact.fragmentSource() == null) return null;
        if (!linkedStageInterfaceConsistent(fact.vertexSource(), fact.fragmentSource())) {
            return null;
        }
        if (!linkedEndpointInterfaceConsistent(interfaceValue, fact.vertexSource(), fact.fragmentSource())) {
            return null;
        }
        String source = fact.vertexSource() + "\n" + fact.fragmentSource();
        int[] input = resolveInterpolation(interfaceValue.stageInputNames(), source);
        int[] output = resolveInterpolation(interfaceValue.stageOutputNames(), source);
        return interfaceValue.resolveInterpolation(input, output);
    }

    /** GLSL's omitted interpolation qualifier is smooth; explicit qualifiers are encoded as flags. */
    private static int[] resolveInterpolation(String[] names, String source) {
        int[] result = new int[names.length];
        for (int index = 0; index < names.length; index++) {
            String base = names[index] == null ? "" : names[index].replaceFirst("\\[\\d+\\]$", "");
            int resolved = -1;
            // Built-in stage variables have fixed GLSL semantics and are not
            // user-varying declarations; zero records that the qualifier is
            // not applicable instead of treating it as an unknown user ABI.
            if (base.startsWith("gl_")) {
                result[index] = 0;
                continue;
            }
            String token = java.util.regex.Pattern.quote(base);
            java.util.regex.Pattern declaration = java.util.regex.Pattern.compile(
                    "(?m)^\\s*(?:layout\\s*\\([^)]*\\)\\s*)?(?:(flat|noperspective)\\s+)?(?:(centroid|sample)\\s+)?"
                    + "(?:in|out)\\s+(?:[A-Za-z_][A-Za-z0-9_]*\\s+)+" + token
                    + "(?:\\s*\\[[^]]+\\])?\\s*;");
            java.util.regex.Matcher matcher = declaration.matcher(source);
            while (matcher.find()) {
                String line = matcher.group();
                String normalized = " " + line.trim().replaceAll("\\s+", " ") + " ";
                resolved = normalized.contains(" flat ") ? 1
                        : normalized.contains(" noperspective ") ? 2 : 0;
                if (normalized.contains(" centroid ")) resolved |= 4;
                if (normalized.contains(" sample ")) resolved |= 8;
                break;
            }
            result[index] = resolved;
        }
        return result;
    }

    /**
     * Validates the source-visible portion of the VS->FS ABI before accepting
     * GL endpoint reflection.  OpenGL does not expose inter-stage varying
     * records through the non-separable program interface query, so an
     * interface block or an explicit location/type mismatch is rejected
     * instead of being guessed into a platform-neutral package.
     */
    private static boolean linkedStageInterfaceConsistent(String vertexSource, String fragmentSource) {
        return stageInterfaceFacts(vertexSource, fragmentSource) != null;
    }

    private static boolean linkedEndpointInterfaceConsistent(SemanticShaderInterface shader,
            String vertexSource, String fragmentSource) {
        Map<String, StageVarying> vertexInputs = stageVaryings(vertexSource, "in");
        Map<String, StageVarying> fragmentOutputs = stageVaryings(fragmentSource, "out");
        String[] inputNames = shader.stageInputNames();
        int[] inputTypes = shader.stageInputTypes();
        int[] inputLocations = shader.stageInputLocations();
        for (int index = 0; index < inputNames.length; index++) {
            String name = inputNames[index];
            if (name == null || name.startsWith("gl_")) continue;
            StageVarying source = vertexInputs.get(name.replaceFirst("\\[\\d+\\]$", ""));
            if (source == null || source.location() >= 0 && inputLocations[index] >= 0
                    && source.location() != inputLocations[index]
                    || !glTypeMatches(source == null ? null : source.type(), inputTypes[index])) return false;
        }
        String[] outputNames = shader.stageOutputNames();
        int[] outputTypes = shader.stageOutputTypes();
        int[] outputLocations = shader.stageOutputLocations();
        for (int index = 0; index < outputNames.length; index++) {
            String name = outputNames[index];
            if (name == null || name.startsWith("gl_")) continue;
            StageVarying source = fragmentOutputs.get(name.replaceFirst("\\[\\d+\\]$", ""));
            if (source == null || source.location() >= 0 && outputLocations[index] >= 0
                    && source.location() != outputLocations[index]
                    || !glTypeMatches(source == null ? null : source.type(), outputTypes[index])) return false;
        }
        return true;
    }

    private static boolean glTypeMatches(String glslType, int glType) {
        if (glslType == null || glslType.isBlank() || glType <= 0) return false;
        int expected = switch (glslType) {
            case "float" -> 5126;
            case "vec2" -> 35664;
            case "vec3" -> 35665;
            case "vec4" -> 35666;
            case "int" -> 5124;
            case "ivec2" -> 35667;
            case "ivec3" -> 35668;
            case "ivec4" -> 35669;
            case "uint" -> 5125;
            case "uvec2" -> 36294;
            case "uvec3" -> 36295;
            case "uvec4" -> 36296;
            case "bool" -> 35670;
            case "bvec2" -> 35671;
            case "bvec3" -> 35672;
            case "bvec4" -> 35673;
            case "double" -> 5130;
            case "dvec2" -> 36860;
            case "dvec3" -> 36861;
            case "dvec4" -> 36862;
            case "mat2" -> 35674;
            case "mat3" -> 35675;
            case "mat4" -> 35676;
            default -> -1;
        };
        return expected == glType;
    }

    private static Map<String, StageVarying> stageVaryings(String source, String direction) {
        Map<String, StageVarying> result = new HashMap<>();
        java.util.regex.Pattern declaration = java.util.regex.Pattern.compile(
                "(?m)^\\s*(?:layout\\s*\\(([^)]*)\\)\\s*)?"
                        + "(?:(flat|noperspective|smooth)\\s+)?(?:(centroid|sample)\\s+)?"
                        + "(?:" + direction + ")\\s+(?:(?:highp|mediump|lowp)\\s+)?"
                        + "([A-Za-z_][A-Za-z0-9_]*)\\s+"
                        + "([A-Za-z_][A-Za-z0-9_]*)(?:\\s*\\[[^]]+\\])?\\s*;");
        java.util.regex.Matcher matcher = declaration.matcher(source);
        while (matcher.find()) {
            // Keep these indices adjacent to the declaration pattern.  The
            // pattern has five capture groups: layout, interpolation,
            // auxiliary interpolation, type, and name.  A missing group must
            // fail closed at the caller, never crash the render thread.
            String name = matcher.group(5);
            if (name.startsWith("gl_")) continue;
            String layout = matcher.group(1);
            int location = -1;
            if (layout != null) {
                java.util.regex.Matcher locationMatcher = java.util.regex.Pattern
                        .compile("(?:^|,)\\s*location\\s*=\\s*(\\d+)").matcher(layout);
                if (locationMatcher.find()) location = Integer.parseInt(locationMatcher.group(1));
            }
            String qualifier = matcher.group(2);
            int interpolation = "flat".equals(qualifier) ? 1
                    : "noperspective".equals(qualifier) ? 2 : 0;
            if (matcher.group(3) != null) interpolation |= "centroid".equals(matcher.group(3)) ? 4 : 8;
            result.put(name, new StageVarying(matcher.group(4), location, interpolation));
        }
        return result;
    }

    private record StageVarying(String type, int location, int interpolation) {
    }

    @Override
    public void pipelineCacheCleared() {
        onCaptureThread();
        pipelineFacts.clear();
        pipelineFactsBySignature.clear();
        linkedShaderFingerprints.clear();
        linkedShaderInterfaces.clear();
        pipelineBindingFacts.clear();
        pendingShaderInterfaces.clear();
        pendingPipelineEvents.clear();
        pendingPipelineSignatureEvents.clear();
        pendingPipelineObjects.clear();
        append(SemanticEventType.PIPELINE_CACHE_CLEAR, 0L, 0L, 0L, 0L, null, null);
    }

    @Override
    public void pipelineBound(BorrowedRenderPassView pass, RenderPipeline pipeline) {
        onCaptureThread();
        PipelineFact fact = findPipelineFact(pipeline);
        Long fingerprint = fact == null ? null : linkedShaderFingerprints.get(fact.programId());
        long requiredVertexMask = requiredVertexMask(pipeline);
        SemanticPipelineBindingFacts bindingFacts = fact == null ? null : pipelineBindingFacts(fact);
        int eventIndex = append(SemanticEventType.PIPELINE_BIND, id(pass), id(pipeline),
                fact == null ? 0L : fact.programId(), fingerprint == null ? 0L : fingerprint,
                Long.valueOf(requiredVertexMask), bindingFacts);
        if (HIGH_OBSERVATION && pipelineDiagnostics++ < 8L) {
            LOGGER.info("G2 pipeline bind diagnostic pipelineId={} fact={} program={} fingerprint={} ref={} signature={}",
                    id(pipeline), fact != null, fact == null ? 0 : fact.programId(),
                    fingerprint == null ? 0L : fingerprint, fact == null ? "null" : fact.facts().stableHash(),
                    pipelineSignature(pipeline));
        }
        if (eventIndex >= 0 && (fingerprint == null || fingerprint == 0L)) {
            if (fact != null && fact.programId() > 0) {
                if (!appendBoundedPending(pendingPipelineEvents, fact.programId(), eventIndex)) {
                    reject("pending pipeline event bound exceeded");
                }
            } else {
                ArrayList<Integer> events = pendingPipelineObjects.get(pipeline);
                if (events == null) {
                    if (pendingPipelineObjects.size() >= MAX_SEMANTIC_CACHE_ENTRIES) {
                        reject("pending pipeline object bound exceeded");
                    } else {
                        events = new ArrayList<>();
                        pendingPipelineObjects.put(pipeline, events);
                    }
                }
                if (events != null) {
                    if (events.size() >= SemanticEventArena.MAX_EVENTS) {
                        reject("pending pipeline object event bound exceeded");
                    } else {
                        events.add(eventIndex);
                    }
                }
            }
        }
        if (eventIndex >= 0 && fact == null) {
            if (!appendBoundedPending(pendingPipelineSignatureEvents, pipelineSignature(pipeline), eventIndex)) {
                reject("pending pipeline signature bound exceeded");
            }
        }
    }

    /**
     * GL may expose an equivalent descriptor through a different wrapper
     * instance.  Resolve by immutable pipeline identity facts, never by a
     * guessed material/object category; unresolved facts remain fail-closed.
     */
    private PipelineFact findPipelineFact(RenderPipeline pipeline) {
        if (pipeline == null) return null;
        PipelineFact direct = pipelineFacts.get(pipeline);
        if (direct != null) return direct;
        PipelineFact bySignature = pipelineFactsBySignature.get(pipelineSignature(pipeline));
        if (bySignature != null) return bySignature;
        for (Map.Entry<RenderPipeline, PipelineFact> entry : pipelineFacts.entrySet()) {
            RenderPipeline candidate = entry.getKey();
            if (candidate.getLocation().equals(pipeline.getLocation())
                    && candidate.getVertexShader().equals(pipeline.getVertexShader())
                    && candidate.getFragmentShader().equals(pipeline.getFragmentShader())
                    && candidate.getPrimitiveTopology() == pipeline.getPrimitiveTopology()
                    && candidate.isCull() == pipeline.isCull()
                    && candidate.getPolygonMode() == pipeline.getPolygonMode()) {
                return entry.getValue();
            }
        }
        return null;
    }

    private SemanticPipelineBindingFacts pipelineBindingFacts(PipelineFact fact) {
        SemanticPipelineBindingFacts cached = pipelineBindingFacts.get(fact.programId());
        if (cached != null) return cached;
        SemanticStageInterfaceFacts stage = stageInterfaceFacts(fact.vertexSource(), fact.fragmentSource());
        SemanticPipelineBindingFacts created = new SemanticPipelineBindingFacts(fact.facts(),
                linkedShaderInterfaces.get(fact.programId()), stage,
                fact.vertexSource(), fact.fragmentSource());
        if (pipelineBindingFacts.size() >= MAX_SEMANTIC_CACHE_ENTRIES) {
            reject("pipeline binding ABI cache bound exceeded");
            return created;
        }
        pipelineBindingFacts.put(fact.programId(), created);
        return created;
    }

    private static SemanticStageInterfaceFacts stageInterfaceFacts(String vertexSource, String fragmentSource) {
        if (vertexSource == null || fragmentSource == null) return null;
        if (vertexSource.matches("(?s).*\\b(?:in|out)\\s+[A-Za-z_][A-Za-z0-9_]*\\s*\\{.*")
                || fragmentSource.matches("(?s).*\\b(?:in|out)\\s+[A-Za-z_][A-Za-z0-9_]*\\s*\\{.*")) return null;
        Map<String, StageVarying> outputs = stageVaryings(vertexSource, "out");
        Map<String, StageVarying> inputs = stageVaryings(fragmentSource, "in");
        if (outputs == null || inputs == null) return null;
        ArrayList<String> names = new ArrayList<>();
        ArrayList<String> types = new ArrayList<>();
        ArrayList<Integer> locations = new ArrayList<>();
        java.util.HashSet<Integer> usedLocations = new java.util.HashSet<>();
        ArrayList<Integer> interpolation = new ArrayList<>();
        for (Map.Entry<String, StageVarying> entry : new java.util.TreeMap<>(outputs).entrySet()) {
            StageVarying input = inputs.get(entry.getKey());
            if (input != null && (!entry.getValue().type().equals(input.type())
                    || entry.getValue().interpolation() != input.interpolation()
                    || entry.getValue().location() >= 0 && input.location() != entry.getValue().location()
                    || entry.getValue().location() < 0 && input.location() >= 0)) return null;
            if (input == null) continue;
            names.add(entry.getKey());
            types.add(entry.getValue().type());
            int location = entry.getValue().location();
            if (location >= 0) {
                if (!usedLocations.add(location)) return null;
            }
            locations.add(location);
            interpolation.add(entry.getValue().interpolation());
        }
        for (String input : inputs.keySet()) if (!outputs.containsKey(input)) return null;
        // OpenGL does not expose VS->FS varying locations through the
        // non-separable program interface query.  When both stages prove the
        // same name, type, and interpolation, an omitted location is still an
        // exact linkage fact: Vulkan only needs a deterministic ABI number.
        // Preserve every explicit location and assign the remaining matched
        // names in stable lexical order, rejecting any conflict above.
        int nextLocation = 0;
        for (int index = 0; index < locations.size(); index++) {
            if (locations.get(index) >= 0) continue;
            while (usedLocations.contains(nextLocation)) nextLocation++;
            locations.set(index, nextLocation);
            usedLocations.add(nextLocation++);
        }
        return new SemanticStageInterfaceFacts(names.toArray(String[]::new), types.toArray(String[]::new),
                locations.stream().mapToInt(Integer::intValue).toArray(),
                interpolation.stream().mapToInt(Integer::intValue).toArray());
    }

    private static String pipelineSignature(RenderPipeline pipeline) {
        if (pipeline == null) return "";
        return pipeline.getLocation() + "|" + pipeline.getVertexShader() + "|" + pipeline.getFragmentShader()
                + "|" + pipeline.getPrimitiveTopology() + "|" + pipeline.isCull() + "|" + pipeline.getPolygonMode();
    }

    @Override
    public void textureBound(BorrowedRenderPassView pass, String name, GpuTextureView textureView, GpuSampler sampler) {
        onCaptureThread();
        if (textureView != null) generationFact(textureView);
        if (sampler != null) generationFact(sampler);
        if (textureView != null && !known(textureView)) reject("draw texture binding has unknown content");
        SemanticTextureInput texture = textureView == null ? null : textureInput(textureView, sampler);
        append(SemanticEventType.TEXTURE_BIND, passId(pass), id(textureView), id(sampler), 0L, name, texture);
    }

    @Override
    public void uniformBufferBound(BorrowedRenderPassView pass, String name, GpuBuffer value) {
        onCaptureThread();
        BindingDedupState dedup = passBindingDedup.get(pass);
        if (dedup != null) dedup.trackUniformBuffer(name);
        declareBuffer(value);
        if (value != null) generationFact(value);
        if (!known(value)) reject("uniform buffer content has not been observed");
        long blockSize = uniformBlockSize(pass, name);
        if (blockSize == UNIFORM_BLOCK_LAYOUT_UNAVAILABLE) {
            reject("uniform block linked layout is unavailable:" + name);
        } else if (value != null && blockSize > value.size()) {
            reject("uniform block exceeds bound buffer:" + name);
            recordUniformBlockSizeMismatch(name, blockSize, value.size());
        }
        Object boundRange = value == null || blockSize <= 0L || blockSize > value.size() ? null
                : cachedDeferredOrOwnedUniform(value, cachedRange(value, 0L, blockSize, state(value)),
                        state(value), name);
        append(SemanticEventType.UNIFORM_BIND, passId(pass), id(value), blockSize, 0L, name, boundRange);
    }

    @Override
    public void uniformSliceBound(BorrowedRenderPassView pass, String name, GpuBufferSlice value) {
        onCaptureThread();
        if (value != null) declareBuffer(value.buffer());
        if (value != null) generationFact(value.buffer());
        if (!known(value.buffer())) reject("uniform slice content has not been observed");
        long blockSize = uniformBlockSize(pass, name);
        if (blockSize == UNIFORM_BLOCK_LAYOUT_UNAVAILABLE) {
            reject("uniform block linked layout is unavailable:" + name);
        } else if (blockSize > value.length()) {
            reject("uniform block exceeds bound slice:" + name);
            recordUniformBlockSizeMismatch(name, blockSize, value.length());
        }
        long readableLength = blockSize > 0L ? Math.min(value.length(), blockSize) : 0L;
        Object boundRange = null;
        if (readableLength > 0L) {
            // A GpuBufferSlice is already the exact range stored by
            // GlRenderPass.  It is used directly by ordinary drawIndexed/draw
            // calls; only the separate GpuBuffer overload can represent a
            // backing declaration that is later replaced by an uploader.  Do
            // not mark a slice as deferred: doing so leaves direct draws with
            // a permanently pending uniform even though no dynamic-uploader
            // event will follow.  An unavailable slice remains an explicit
            // fail-closed ownership witness.
            boundRange = cachedOwnershipBinding(id(value.buffer()), value.offset(), readableLength,
                    state(value.buffer()));
        }
        append(SemanticEventType.UNIFORM_BIND, passId(pass), value.length(), 1L, 0L, name, boundRange);
    }

    @Override
    public void vertexBufferBound(BorrowedRenderPassView pass, int slot, GpuBufferSlice value) {
        onCaptureThread();
        if (value != null) declareBuffer(value.buffer());
        if (value != null) generationFact(value.buffer());
        if (value != null && !known(value.buffer())) reject("vertex buffer content has not been observed");
        if (value == null) {
            BindingDedupState dedup = passBindingDedup.get(pass);
            if (dedup != null && !dedup.vertexChanged(slot, 0L, 0L, 0L, 0L, 0L)) return;
            append(SemanticEventType.VERTEX_BIND, passId(pass), slot, 0L, 0L, 0L, 0L, 0L, null, null);
            return;
        }
        com.mojang.blaze3d.vertex.VertexFormat format = pass == null || pass.mcvulkanrt$pipelineDescription() == null
                ? null : pass.mcvulkanrt$pipelineDescription().getVertexFormatBinding(slot);
        com.mojang.blaze3d.vertex.VertexFormatElement uv = format == null ? null : format.getElement("UV0");
        int stride = format == null ? 0 : format.getVertexSize();
        int stepRate = format == null ? 0 : format.getStepRate();
        int uvOffset = uv == null ? -1 : uv.offset();
        int uvFormat = uv == null ? -1 : textureUvEncoding(uv.format());
        SemanticVertexAttribute[] attributes = vertexAttributes(format);
        long packed = packVertexFacts(stride, stepRate, uvOffset, uvFormat);
        if (packed < 0L) {
            reject("vertex format facts exceed primitive descriptor bounds");
            return;
        }
        ResourceState resource = state(value.buffer());
        /*
         * The capture contract is deliberately primitive: constructing an
         * ownership snapshot here made every vertex bind walk and clone the
         * current range table on the render thread.  The worker oracle resolves
         * this exact declaration against ordered write/copy events at draw
         * time, so no correctness information is lost by leaving ref0 empty.
         */
        if (HIGH_OBSERVATION && !ownershipLease(id(value.buffer()), value.offset(), value.length(), resource).readable()
                && vertexOwnershipDiagnostics++ < 64L) {
            LOGGER.warn("G2 vertex ownership snapshot gap buffer={} object={} offset={} length={} generation={} segments={}",
                    id(value.buffer()), System.identityHashCode(value.buffer()), value.offset(), value.length(),
                    resource.generation, ownershipSegmentSummary(resource));
        }
        // Carry the already-published ownership snapshot for stable resources
        // into this package.  A package may bind a static vertex buffer that
        // was written in an earlier frame; replay starts from an empty state,
        // so generation alone cannot prove those bytes are readable.  The
        // descriptor is cached by primitive range/generation and reused across
        // wrapper churn; it does not allocate per draw or copy backing bytes.
        SemanticOwnershipBinding ownership = cachedOwnershipBinding(id(value.buffer()), value.offset(),
                value.length(), resource);
        BindingDedupState dedup = passBindingDedup.get(pass);
        if (dedup != null && !dedup.vertexChanged(slot, id(value.buffer()), value.offset(), value.length(),
                resource.generation, packed)) return;
        append(SemanticEventType.VERTEX_BIND, passId(pass), slot, id(value.buffer()), value.offset(), value.length(),
                resource.generation, packed, ownership, new SemanticVertexBinding(
                        new SemanticBufferRange(id(value.buffer()), value.offset(), value.length(), resource.generation),
                        ownership.snapshot(), stride, stepRate, uvOffset, uvFormat, attributes));
    }

    @Override
    public void indexBufferBound(BorrowedRenderPassView pass, GpuBuffer value, IndexType indexType) {
        onCaptureThread();
        declareBuffer(value);
        if (value != null) generationFact(value);
        if (value != null && !known(value)) reject("index buffer content has not been observed");
        ResourceState resource = value == null ? null : state(value);
        BindingDedupState dedup = passBindingDedup.get(pass);
        long bufferId = id(value);
        long size = value == null ? 0L : value.size();
        long generation = resource == null ? 0L : resource.generation;
        long indexEncoding = indexType == null ? -1L : indexType.ordinal();
        if (dedup != null && !dedup.indexChanged(bufferId, indexEncoding, size, generation)) return;
        // Index declarations are primitive descriptor facts.  The worker
        // oracle resolves the complete buffer range against ordered ownership
        // writes, avoiding the old per-bind snapshot/index-range scan.
        SemanticOwnershipBinding ownership = value == null ? null
                : cachedOwnershipBinding(bufferId, 0L, size, resource);
        if (HIGH_OBSERVATION && value != null && size >= 1024L && ownership != null
                && indexPayloadDiagnostics < 16L && indexPayloadDiagnosticBuffers.add(bufferId)) {
            indexPayloadDiagnostics++;
            try {
                SemanticOwnedRange[] segments = ownership.snapshot().segments();
                if (segments.length > 0 && segments[0].complete() && segments[0].lease().length() >= 2L) {
                    java.nio.ByteBuffer bytes = segments[0].lease().openReadOnly();
                    int p = bytes.position();
                    int first = bytes.get(p) & 0xff;
                    int second = bytes.get(p + 1) & 0xff;
                    int little = first | (second << 8);
                    int big = (first << 8) | second;
                    LOGGER.info("G2 index payload sample buffer={} size={} encoding={} bytes={}:{} shortLE={} shortBE={} lease={}",
                            bufferId, size, indexType, first, second, little, big, segments[0].lease().kind());
                }
            } catch (RuntimeException ignored) {
                LOGGER.info("G2 index payload sample unavailable buffer={} size={} encoding={}", bufferId, size, indexType);
            }
        }
        append(SemanticEventType.INDEX_BIND, passId(pass), bufferId,
                indexEncoding, 0L,
                size, generation,
                0L, ownership, null);
    }

    /**
     * A GpuBuffer uniform bind is a whole-backing-buffer call in the CFR GL
     * implementation, but the linked GLSL block consumes only its declared
     * data size.  Using that linked fact keeps ownership proof tied to the
     * bytes the shader can read instead of treating a resized ring backing as
     * a draw-sized payload.
     */
    private long uniformBlockSize(BorrowedRenderPassView pass, String name) {
        if (pass == null || name == null) return -1L;
        RenderPipeline pipeline = pass.mcvulkanrt$pipelineDescription();
        PipelineFact fact = pipelineFacts.get(pipeline);
        if (fact == null && pipeline != null) {
            // GlRenderPipeline.info() may return an equal descriptor instance
            // rather than the exact object used by the prepare callback.  The
            // identity map remains the hot path; this bounded fallback keeps
            // the linked ABI association deterministic without guessing sizes.
            for (Map.Entry<RenderPipeline, PipelineFact> entry : pipelineFacts.entrySet()) {
                if (entry.getKey() == pipeline || entry.getKey().equals(pipeline)) {
                    fact = entry.getValue();
                    break;
                }
            }
        }
        if (fact == null) return -1L;
        SemanticShaderInterface shader = linkedShaderInterfaces.get(fact.programId());
        if (shader == null) {
            recordUniformBlockLookupFailure(pass, name, "linked-interface-missing", fact.programId(), null);
            return UNIFORM_BLOCK_LAYOUT_UNAVAILABLE;
        }
        long readableSize = shader.uniformBlockReadSize(name);
        if (readableSize < 0L) {
            recordUniformBlockLookupFailure(pass, name, "active-member-layout-missing", fact.programId(),
                    shader.uniformBlockNames());
            return UNIFORM_BLOCK_LAYOUT_UNAVAILABLE;
        }
        if (readableSize > 0L) return readableSize;
        // GlRenderPass retains setUniform calls even when the linked program
        // has no corresponding UBO (CFR's getUniform returns null and skips
        // glBindBufferRange).  That is a valid no-op binding, not an unknown
        // layout; the actual shader read set is empty.
        recordUniformBlockLookupFailure(pass, name, "block-name-missing-or-no-active-members", fact.programId(),
                shader.uniformBlockNames());
        return 0L;
    }

    private void recordUniformBlockLookupFailure(BorrowedRenderPassView pass, String name, String reason,
            int programId, String[] blockNames) {
        if (!HIGH_OBSERVATION || uniformBlockLookupFailures++ >= 32L) return;
        LOGGER.warn("G2 uniform block lookup failed reason={} name={} program={} pipeline={} blocks={}",
                reason, name, programId,
                pass == null || pass.mcvulkanrt$pipelineDescription() == null
                        ? 0 : System.identityHashCode(pass.mcvulkanrt$pipelineDescription()),
                blockNames == null ? "<none>" : Arrays.toString(blockNames));
    }

    private void recordUniformBlockSizeMismatch(String name, long required, long available) {
        if (!HIGH_OBSERVATION || uniformBlockLookupFailures++ >= 32L) return;
        LOGGER.warn("G2 uniform block range mismatch name={} required={} available={}",
                name, required, available);
    }

    private SemanticOwnershipBinding unavailableIndexRange(GpuBuffer value, ResourceState resource, String reason) {
        SemanticBufferRange declared = new SemanticBufferRange(id(value), 0L,
                Math.max(1L, Math.min(value.size(), 1L)), resource.generation);
        SemanticOwnershipSnapshot snapshot = new SemanticOwnershipSnapshot(declared.bufferId(), declared.generation(),
                new SemanticOwnedRange[]{new SemanticOwnedRange(declared, NativeReadLease.unavailable(reason))});
        return new SemanticOwnershipBinding(declared, snapshot);
    }

    @Override
    public void scissorChanged(BorrowedRenderPassView pass, boolean enabled, int x, int y, int width, int height) {
        onCaptureThread();
        SemanticScissorFacts facts = new SemanticScissorFacts(enabled, x, y, width, height);
        if (!facts.complete()) reject("scissor facts are incomplete");
        append(SemanticEventType.SCISSOR, id(pass), enabled ? 1L : 0L, x, y, width, height, 0L, facts, null);
    }

    @Override
    public void clearColor(GpuTexture texture, Vector4fc color) {
        onCaptureThread();
        touchKnown(texture);
        markPendingWrite(texture, color == null ? 0L : color.hashCode());
        ResourceState value = state(texture);
        recordTextureClear(value, 0, 0, value.textureWidth, value.textureHeight,
                color == null ? 0L : color.hashCode());
        append(SemanticEventType.CLEAR_COLOR, id(texture), 0L, 0L, 0L,
                color == null ? "" : color.x() + ":" + color.y() + ":" + color.z() + ":" + color.w(), value.contentLease);
    }

    @Override
    public void clearColorAndDepth(GpuTexture colorTexture, Vector4fc color, GpuTexture depthTexture,
            double depth, boolean regional, int x, int y, int width, int height) {
        onCaptureThread();
        touchKnown(colorTexture);
        touchKnown(depthTexture);
        markPendingWrite(colorTexture, color == null ? 0L : color.hashCode());
        markPendingWrite(depthTexture, Double.doubleToRawLongBits(depth));
        ResourceState colorState = state(colorTexture);
        ResourceState depthState = state(depthTexture);
        int clearWidth = regional ? width : colorState.textureWidth;
        int clearHeight = regional ? height : colorState.textureHeight;
        int clearX = regional ? x : 0;
        int clearY = regional ? y : 0;
        recordTextureClear(colorState, clearX, clearY, clearWidth, clearHeight,
                color == null ? 0L : color.hashCode());
        recordTextureClear(depthState, clearX, clearY, regional ? width : depthState.textureWidth,
                regional ? height : depthState.textureHeight, Double.doubleToRawLongBits(depth));
        append(SemanticEventType.CLEAR_COLOR_DEPTH, id(colorTexture), id(depthTexture),
                Double.doubleToRawLongBits(depth), regional ? 1L : 0L,
                (color == null ? "" : color.x() + ":" + color.y() + ":" + color.z() + ":" + color.w())
                        + ";region=" + x + ":" + y + ":" + width + ":" + height,
                new NativeReadLease[]{colorState.contentLease, depthState.contentLease});
    }

    @Override
    public void clearDepth(GpuTexture texture, double depth) {
        onCaptureThread();
        touchKnown(texture);
        markPendingWrite(texture, Double.doubleToRawLongBits(depth));
        ResourceState value = state(texture);
        recordTextureClear(value, 0, 0, value.textureWidth, value.textureHeight,
                Double.doubleToRawLongBits(depth));
        append(SemanticEventType.CLEAR_DEPTH, id(texture), Double.doubleToRawLongBits(depth), 0L, 0L,
                null, value.contentLease);
    }

    @Override
    public void bufferWritten(GpuBufferSlice destination, ByteBuffer source) {
        onCaptureThread();
        touchKnown(destination.buffer());
        NativeReadLease payload = NativeReadLease.owned(source, source.remaining());
        if (!payload.readable()) reject(payload.failureReason());
        ResourceState state = state(destination.buffer());
        long writeLength = source.remaining();
        if (HIGH_OBSERVATION && writeLength < destination.length() && partialBufferWriteDiagnostics++ < 32L) {
            LOGGER.info("G2 partial buffer write buffer={} offset={} sourceBytes={} destinationSliceBytes={} generation={}",
                    id(destination.buffer()), destination.offset(), writeLength, destination.length(), state.generation);
        }
        state.contentLease = payload;
        state.contentOffset = destination.offset();
        state.contentFingerprint = contentToken(state.contentFingerprint ^ payload.contentFingerprint(), state.generation);
        rememberOwnedRange(state, destination.offset(), writeLength, payload);
        SemanticBufferRange writtenRange = new SemanticBufferRange(id(destination.buffer()), destination.offset(),
                writeLength, state.generation);
        append(SemanticEventType.BUFFER_WRITE, id(destination.buffer()), destination.offset(), writeLength, 0L,
                payload, ownedRange(writtenRange, state));
    }

    @Override
    public void bufferCopied(GpuBufferSlice source, ByteBuffer sourceMappedMemory, GpuBufferSlice destination) {
        onCaptureThread();
        if (!known(source.buffer())) reject("buffer copy source content is unknown");
        touchKnown(destination.buffer());
        NativeReadLease lease = stableCopyLease(source, sourceMappedMemory);
        ResourceState destinationState = state(destination.buffer());
        destinationState.contentLease = lease;
        destinationState.contentOffset = destination.offset();
        destinationState.contentFingerprint = contentToken(destinationState.contentFingerprint ^ lease.contentFingerprint(),
                destinationState.generation);
        rememberOwnedRange(destinationState, destination.offset(), source.length(), lease);
        SemanticBufferRange destinationRange = new SemanticBufferRange(id(destination.buffer()), destination.offset(),
                source.length(), destinationState.generation);
        append(SemanticEventType.BUFFER_COPY, source.length(), 0L, 0L, 0L, range(source),
                new SemanticCopyFacts(destinationRange, lease));
        if (HIGH_OBSERVATION && source.length() >= 100_000L) {
            LOGGER.info("G2 large buffer copy source={}@{}+{} destination={}@{}+{} sourceLease={} destinationGeneration={} destinationSegments={}",
                    id(source.buffer()), source.offset(), source.length(), id(destination.buffer()), destination.offset(),
                    source.length(), lease.kind(), destinationState.generation, ownershipSegmentSummary(destinationState));
        }
        if (!lease.readable()) reject(lease.failureReason());
    }

    @Override
    public void textureWritten(GpuTexture destination, ByteBuffer source, int mipLevel, int depthOrLayer,
            int destinationX, int destinationY, int width, int height) {
        onCaptureThread();
        recordTextureWrite(SemanticEventType.TEXTURE_WRITE, destination, source, mipLevel, depthOrLayer,
                destinationX, destinationY, width, height);
    }

    private void recordTextureWrite(SemanticEventType eventType, GpuTexture destination, ByteBuffer source,
            int mipLevel, int depthOrLayer, int destinationX, int destinationY, int width, int height) {
        ResourceState destinationState = state(destination);
        if (!validTextureRegion(destinationState, mipLevel, depthOrLayer, destinationX, destinationY, width, height)) {
            String reason = "texture write rectangle is outside allocation:mip=" + mipLevel
                    + ":layer=" + depthOrLayer + ":x=" + destinationX + ":y=" + destinationY
                    + ":width=" + width + ":height=" + height;
            reject(reason);
            append(eventType, id(destination), mipLevel, depthOrLayer,
                    ((long)destinationX << 32) ^ (destinationY & 0xffffffffL),
                    new SemanticTextureWriteFacts(destinationX, destinationY, width, height,
                            destinationState.textureWidth, destinationState.textureHeight,
                            destinationState.textureDepthOrLayers, destinationState.textureMipLevels,
                            destination.getFormat().blockSize()),
                    NativeReadLease.unavailable(reason));
            return;
        }
        touchKnown(destination);
        long bytes;
        try {
            bytes = Math.multiplyExact(Math.multiplyExact((long)width, height), destination.getFormat().blockSize());
        } catch (ArithmeticException overflow) {
            String reason = "texture upload byte range overflows";
            reject(reason);
            append(eventType, id(destination), mipLevel, depthOrLayer,
                    ((long)destinationX << 32) ^ (destinationY & 0xffffffffL),
                    new SemanticTextureWriteFacts(destinationX, destinationY, width, height,
                            destinationState.textureWidth, destinationState.textureHeight,
                            destinationState.textureDepthOrLayers, destinationState.textureMipLevels,
                            destination.getFormat().blockSize()),
                    NativeReadLease.unavailable(reason));
            return;
        }
        NativeReadLease payload = bytes > Integer.MAX_VALUE
                ? NativeReadLease.unavailable("texture upload exceeds bounded Java payload size")
                : NativeReadLease.owned(source, (int)bytes);
        if (!payload.readable()) reject(payload.failureReason());
        destinationState.contentLease = payload;
        destinationState.contentOffset = 0L;
        destinationState.contentFingerprint = contentToken(destinationState.contentFingerprint ^ payload.contentFingerprint(), destinationState.generation);
        rememberTextureRange(destinationState, mipLevel, depthOrLayer, destinationX, destinationY, width, height, payload);
        append(eventType, id(destination), mipLevel, depthOrLayer,
                ((long)destinationX << 32) ^ (destinationY & 0xffffffffL),
                new SemanticTextureWriteFacts(destinationX, destinationY, width, height,
                        destinationState.textureWidth, destinationState.textureHeight,
                        destinationState.textureDepthOrLayers, destinationState.textureMipLevels,
                        destination.getFormat().blockSize()), payload);
    }

    @Override
    public void textureWrittenFromNativeImage(GpuTexture destination, ByteBuffer source, int mipLevel,
            int depthOrLayer, int destinationX, int destinationY, int width, int height) {
        onCaptureThread();
        nativeImageWrites++;
        recordTextureWrite(SemanticEventType.TEXTURE_WRITE_NATIVE_IMAGE, destination, source, mipLevel,
                depthOrLayer, destinationX, destinationY, width, height);
    }

    @Override
    public void bufferCopiedToTexture(GpuBufferSlice source, int sourceX, int sourceY, int sourceWidth,
            int sourceHeight, GpuTexture destination, int destinationX, int destinationY, int copyWidth,
            int copyHeight, int mipLevel, int arrayLayer) {
        onCaptureThread();
        if (!validTextureRegion(state(destination), mipLevel, arrayLayer, destinationX, destinationY,
                copyWidth, copyHeight) || sourceX < 0 || sourceY < 0 || sourceWidth <= 0 || sourceHeight <= 0
                || copyWidth <= 0 || copyHeight <= 0 || sourceX > sourceWidth - copyWidth
                || sourceY > sourceHeight - copyHeight) {
            reject("buffer-to-texture copy rectangle is outside allocation");
        }
        if (!known(source.buffer())) reject("buffer-to-texture source content is unknown");
        touchKnown(destination);
        SemanticOwnedRange sourceRange = ownedRange(source);
        if (sourceRange == null || !sourceRange.complete()) reject("buffer-to-texture source range is not owned");
        state(destination).contentLease = sourceRange.lease();
        ResourceState destinationState = state(destination);
        destinationState.contentFingerprint = contentToken(destinationState.contentFingerprint
                ^ sourceRange.lease().contentFingerprint(), destinationState.generation);
        rememberTextureRange(destinationState, mipLevel, arrayLayer, destinationX, destinationY,
                copyWidth, copyHeight, sourceRange.lease());
        SemanticBufferRange sourceBufferRange = range(source);
        SemanticTextureCopyFacts facts = new SemanticTextureCopyFacts(id(source.buffer()),
                state(source.buffer()).generation, id(destination), state(destination).generation,
                0, arrayLayer, sourceX, sourceY, copyWidth, copyHeight, mipLevel, arrayLayer,
                destinationX, destinationY, new NativeReadLease[]{sourceRange.lease()},
                new SemanticTextureCoverage[0], sourceBufferRange, null,
                SemanticTextureCopyFacts.Direction.BUFFER_TO_TEXTURE, null, destinationState.textureDescription);
        append(SemanticEventType.BUFFER_TO_TEXTURE_COPY, id(destination), sourceWidth, sourceHeight,
                copyWidth, copyHeight, 0L, 0L, facts, sourceBufferRange);
    }

    @Override
    public void textureCopiedToBuffer(GpuTexture source, GpuBuffer destination, long offset, Runnable callback,
            int mipLevel, int x, int y, int width, int height) {
        onCaptureThread();
        if (!validTextureRegion(state(source), mipLevel, 0, x, y, width, height)) {
            reject("texture-to-buffer copy rectangle is outside allocation");
        }
        if (!known(source)) reject("texture-to-buffer source content is unknown");
        touchKnown(destination);
        state(destination).contentFingerprint = state(source).contentFingerprint;
        state(destination).textureContentComplete = state(source).textureContentComplete;
        state(destination).contentLease = state(source).contentLease;
        state(destination).contentOffset = 0L;
        if (state(source).textureContentComplete && state(source).contentLease != null
                && state(source).contentLease.readable() && width > 0 && height > 0) {
            rememberOwnedRange(state(destination), offset, state(source).contentLease.length(), state(source).contentLease);
        } else {
            reject("texture-to-buffer source has no single readable ownership lease");
        }
        long destinationLength;
        try {
            destinationLength = Math.multiplyExact(Math.multiplyExact((long) width, height), source.getFormat().blockSize());
        } catch (ArithmeticException overflow) {
            reject("texture-to-buffer destination range overflows");
            destinationLength = 0L;
        }
        if (offset < 0L || destinationLength <= 0L || offset > destination.size()
                || destinationLength > destination.size() - offset) {
            reject("texture-to-buffer destination range is outside the buffer");
            destinationLength = 0L;
        }
        SemanticTextureCopyFacts facts = textureCopyFacts(source, destination, mipLevel, 0, x, y, width, height,
                mipLevel, 0, 0, 0, destinationLength <= 0L ? null
                        : new SemanticBufferRange(id(destination), offset, destinationLength,
                                state(destination).generation), SemanticTextureCopyFacts.Direction.TEXTURE_TO_BUFFER);
        if (!facts.complete()) reject("texture-to-buffer copy dependency is incomplete");
        append(SemanticEventType.TEXTURE_TO_BUFFER_COPY, id(source), id(destination), offset,
                ((long)width << 32) ^ (height & 0xffffffffL), facts, null);
    }

    @Override
    public void textureCopied(GpuTexture source, GpuTexture destination, int mipLevel, int destinationX,
            int destinationY, int sourceX, int sourceY, int width, int height) {
        onCaptureThread();
        if (!validTextureRegion(state(source), mipLevel, 0, sourceX, sourceY, width, height)
                || !validTextureRegion(state(destination), mipLevel, 0, destinationX, destinationY, width, height)) {
            reject("texture copy rectangle is outside allocation");
        }
        if (!known(source)) reject("texture copy source content is unknown");
        touchKnown(destination);
        state(destination).contentFingerprint = state(source).contentFingerprint;
        state(destination).contentLease = state(source).contentLease;
        state(destination).contentOffset = 0L;
        ResourceState destinationState = state(destination);
        if (state(source).textureContentComplete && sourceX == 0 && sourceY == 0
                && destinationX == 0 && destinationY == 0 && width == destinationState.textureWidth
            && height == destinationState.textureHeight) {
            destinationState.textureSegments.clear();
            destinationState.textureCoverageOverflow = false;
            destinationState.textureCompleteSubresources.clear();
            for (TextureSegment segment : state(source).textureSegments) {
                if (segment.lease() != null && segment.lease().readable()) {
                    rememberTextureRange(destinationState, segment.mip(), segment.layer(), segment.x(), segment.y(),
                            segment.width(), segment.height(), segment.lease());
                }
            }
            recomputeTextureSubresourceCompleteness(destinationState);
        } else {
            reject("partial texture copy lacks subresource ownership proof");
        }
        SemanticTextureCopyFacts facts = textureCopyFacts(source, destination, mipLevel, 0, sourceX, sourceY, width,
                height, mipLevel, 0, destinationX, destinationY, null, SemanticTextureCopyFacts.Direction.TEXTURE_TO_TEXTURE);
        if (!facts.complete()) reject("texture copy dependency is incomplete");
        append(SemanticEventType.TEXTURE_COPY, id(source), id(destination), mipLevel,
                ((long)width << 32) ^ (height & 0xffffffffL), facts, null);
    }

    private SemanticTextureCopyFacts textureCopyFacts(GpuTexture source, GpuBuffer destination,
            int sourceMip, int sourceLayer, int sourceX, int sourceY, int width, int height,
            int destinationMip, int destinationLayer, int destinationX, int destinationY,
            SemanticBufferRange destinationRange, SemanticTextureCopyFacts.Direction direction) {
        ResourceState sourceState = state(source);
        ResourceState destinationState = state(destination);
        ArrayList<NativeReadLease> leases = new ArrayList<>();
        ArrayList<SemanticTextureCoverage> coverage = new ArrayList<>();
        for (TextureSegment segment : sourceState.textureSegments) {
            if (segment.mip() == sourceMip && segment.layer() == sourceLayer
                    && segment.lease() != null && segment.lease().readable()) {
                leases.add(segment.lease());
                coverage.add(new SemanticTextureCoverage(segment.mip(), segment.layer(), segment.x(), segment.y(),
                        segment.width(), segment.height()));
            }
        }
        if (leases.isEmpty() && sourceState.contentLease != null && sourceState.contentLease.readable()) {
            leases.add(sourceState.contentLease);
            coverage.add(new SemanticTextureCoverage(sourceMip, sourceLayer, sourceX, sourceY, width, height));
        }
        return new SemanticTextureCopyFacts(id(source), sourceState.generation, id(destination),
                destinationState.generation, sourceMip, sourceLayer, sourceX, sourceY, width, height,
                destinationMip, destinationLayer, destinationX, destinationY,
                leases.toArray(NativeReadLease[]::new), coverage.toArray(SemanticTextureCoverage[]::new), null,
                destinationRange, direction, sourceState.textureDescription, destinationState.textureDescription);
    }

    private SemanticTextureCopyFacts textureCopyFacts(GpuTexture source, GpuTexture destination,
            int sourceMip, int sourceLayer, int sourceX, int sourceY, int width, int height,
            int destinationMip, int destinationLayer, int destinationX, int destinationY,
            Object ignored, SemanticTextureCopyFacts.Direction direction) {
        ResourceState sourceState = state(source);
        ResourceState destinationState = state(destination);
        ArrayList<NativeReadLease> leases = new ArrayList<>();
        ArrayList<SemanticTextureCoverage> coverage = new ArrayList<>();
        for (TextureSegment segment : sourceState.textureSegments) {
            if (segment.mip() == sourceMip && segment.layer() == sourceLayer
                    && segment.lease() != null && segment.lease().readable()) {
                leases.add(segment.lease());
                coverage.add(new SemanticTextureCoverage(segment.mip(), segment.layer(), segment.x(), segment.y(),
                        segment.width(), segment.height()));
            }
        }
        if (leases.isEmpty() && sourceState.contentLease != null && sourceState.contentLease.readable()) {
            leases.add(sourceState.contentLease);
            coverage.add(new SemanticTextureCoverage(sourceMip, sourceLayer, sourceX, sourceY, width, height));
        }
        return new SemanticTextureCopyFacts(id(source), sourceState.generation, id(destination),
                destinationState.generation, sourceMip, sourceLayer, sourceX, sourceY, width, height,
                destinationMip, destinationLayer, destinationX, destinationY,
                leases.toArray(NativeReadLease[]::new), coverage.toArray(SemanticTextureCoverage[]::new), null, null, direction,
                sourceState.textureDescription, destinationState.textureDescription);
    }

    @Override
    public void dynamicUniformBound(BorrowedRenderPassView pass, String name, GpuBufferSlice value) {
        onCaptureThread();
        if (value != null) generationFact(value.buffer());
        if (!known(value.buffer())) reject("dynamic uniform content has not been observed");
        long blockSize = uniformBlockSize(pass, name);
        if (blockSize == UNIFORM_BLOCK_LAYOUT_UNAVAILABLE) {
            reject("dynamic uniform linked layout is unavailable:" + name);
        } else if (blockSize > value.length()) {
            reject("dynamic uniform block exceeds bound slice:" + name);
            recordUniformBlockSizeMismatch(name, blockSize, value.length());
        }
        long readableLength = blockSize > 0L ? Math.min(value.length(), blockSize) : 0L;
        // Dynamic uniform slices are commonly unique ring-buffer wrappers.
        // Encode their exact range in primitive event slots instead of
        // allocating a new SemanticBufferRange/OwnershipBinding per draw;
        // the independent oracle reconstructs and verifies the range from the
        // preceding ownership-producing event.
        if (blockSize > 0L && readableLength > 0L) {
            ResourceState resource = state(value.buffer());
            SemanticOwnershipBinding ownership = cachedOwnershipBinding(id(value.buffer()), value.offset(),
                    readableLength, resource);
            appendDynamicUniform(passId(pass), readableLength, id(value.buffer()), value.offset(),
                    resource.generation, name, ownership);
        } else {
            appendDynamicUniform(passId(pass), value.length(), 0L, 0L, 0L, name,
                    blockSize == 0L ? "NO_OP_UNIFORM" : null);
        }
    }

    @Override
    public void directDraw(BorrowedRenderPassView pass, int baseVertex, int firstIndex, int count,
            IndexType indexType, int instanceCount, int firstInstance) {
        onCaptureThread();
        observeCurrentVertexStateIfMissing(pass);
        observeCurrentUniformStateIfNeeded(pass);
        validateDrawInputs(pass);
        appendDirectDraw(passId(pass), baseVertex, firstIndex, count,
                indexType == null ? -1 : indexType.ordinal(), instanceCount, firstInstance);
    }

    /**
     * Some backend draw paths update the render-pass arrays as part of their
     * setup and do not call the public binding entry point.  At the physical
     * draw boundary the arrays are still borrowed and authoritative, so take
     * one bounded pass-local observation if no non-null vertex binding has
     * reached the dedup state.  This never invents a buffer and is suppressed
     * after the first effective bind per slot.
     */
    private void observeCurrentVertexStateIfMissing(BorrowedRenderPassView pass) {
        if (pass == null) return;
        BindingDedupState dedup = passBindingDedup.get(pass);
        if (dedup == null) return;
        GpuBufferSlice[] current = pass.mcvulkanrt$vertexBuffers();
        if (current == null) return;
        int limit = Math.min(current.length, Long.SIZE);
        com.mojang.blaze3d.pipeline.RenderPipeline pipeline = pass.mcvulkanrt$pipelineDescription();
        com.mojang.blaze3d.vertex.VertexFormat[] required = pipeline == null
                ? null : pipeline.getVertexFormatBindings();
        for (int slot = 0; slot < limit; slot++) {
            // A draw may have one required slot observed while another required
            // slot was installed by an internal backend path. Reconcile each
            // required slot independently; checking only hasBoundVertex()
            // loses that state and produces a package with an incomplete draw.
            if (required != null && (slot >= required.length || required[slot] == null)) continue;
            if (required != null && dedup.hasBoundVertexSlot(slot)) continue;
            GpuBufferSlice value = current[slot];
            if (value != null) vertexBufferBound(pass, slot, value);
        }
    }

    /**
     * {@code setUniform(String, GpuBuffer)} stores a slice in GlRenderPass,
     * but its callback exposes only the backing buffer.  At the physical draw
     * boundary reconcile the current slice for those names so a dynamic ring
     * update has an exact owned range.  The fixed per-pass signature table
     * suppresses duplicate events and keeps ordinary direct draws bounded.
     */
    private void observeCurrentUniformStateIfNeeded(BorrowedRenderPassView pass) {
        if (pass == null) return;
        BindingDedupState dedup = passBindingDedup.get(pass);
        if (dedup == null || dedup.uniformBufferCount == 0) return;
        Map<String, GpuBufferSlice> uniforms = pass.mcvulkanrt$uniforms();
        if (uniforms == null || uniforms.isEmpty()) return;
        for (int index = 0; index < dedup.uniformBufferCount; index++) {
            String name = dedup.uniformBufferNames[index];
            GpuBufferSlice value = uniforms.get(name);
            if (value == null) continue;
            ResourceState resource = state(value.buffer());
            if (dedup.uniformChanged(index, id(value.buffer()), value.offset(), value.length(), resource.generation)) {
                dynamicUniformBound(pass, name, value);
            }
        }
    }

    @Override
    public void multiDraw(BorrowedRenderPassView pass, IndexType indexType, PointerBuffer firstIndexOffsets,
            IntBuffer counts, IntBuffer vertexOffsets, int drawCount) {
        onCaptureThread();
        observeCurrentVertexStateIfMissing(pass);
        validateDrawInputs(pass);
        if (drawCount < 0 || drawCount > MAX_INDIRECT_DRAWS || counts == null || vertexOffsets == null
                || counts.remaining() < drawCount || vertexOffsets.remaining() < drawCount
                || indexType != null && firstIndexOffsets == null) {
            reject("multi-draw child descriptors are unavailable or exceed the bound");
            return;
        }
        long[] first = new long[drawCount];
        int[] countValues = new int[drawCount];
        int[] vertexValues = new int[drawCount];
        for (int i = 0; i < drawCount; i++) {
            first[i] = firstIndexOffsets == null ? 0L : firstIndexOffsets.get(firstIndexOffsets.position() + i);
            countValues[i] = counts.get(counts.position() + i);
            vertexValues[i] = vertexOffsets.get(vertexOffsets.position() + i);
        }
        append(SemanticEventType.MULTI_DRAW, passId(pass), drawCount, indexType == null ? -1L : indexType.ordinal(), 0L,
                new SemanticMultiDrawPayload(first, countValues, vertexValues), null);
    }

    @Override
    public void indirectDraw(BorrowedRenderPassView pass, IndexType indexType, GpuBuffer commands, long offset,
            int drawCount) {
        onCaptureThread();
        observeCurrentVertexStateIfMissing(pass);
        validateDrawInputs(pass);
        if (drawCount < 0 || drawCount > MAX_INDIRECT_DRAWS) {
            reject("indirect draw count exceeds the bounded decoder");
            append(SemanticEventType.INDIRECT_DRAW, passId(pass), id(commands), offset, drawCount, null, null);
            return;
        }
        ByteBuffer mapped = BorrowedCaptureRuntime.borrowedMappedMemory(commands);
        long[] decoded = decodeIndirect(mapped, commands == null ? -1L : commands.size(), offset, drawCount,
                indexType != null);
        if (decoded == null) reject("indirect command bytes are not stably readable");
        // Indirect command records have a fixed five-word layout when indexed,
        // but the index element width belongs to the draw contract, not to the
        // command-buffer bytes. Preserve that ordinal so the worker oracle can
        // validate 16-bit and 32-bit index ranges without guessing.
        append(SemanticEventType.INDIRECT_DRAW, passId(pass), id(commands), offset, drawCount,
                indexType == null ? -1L : indexType.ordinal(), 0L, 0L, decoded, null);
    }

    @Override
    public void presented(GpuTextureView textureView, int swapchainWidth, int swapchainHeight) {
        onCaptureThread();
        append(SemanticEventType.PRESENT, id(textureView), swapchainWidth, swapchainHeight, 0L,
                System.nanoTime(), 0L, 0L, null, null);
    }

    @Override
    public void timestampWritten(GpuQueryPool pool, int index) {
        onCaptureThread();
        append(SemanticEventType.TIMESTAMP, id(pool), index, 0L, 0L, null, null);
    }

    @Override
    public void fenceCreated(Object fence) {
        onCaptureThread();
        append(SemanticEventType.FENCE_CREATE, id(fence), 0L, 0L, 0L, null, null);
    }

    @Override
    public void fenceAwaited(long submitIndex, long timeoutNanos, boolean completed) {
        onCaptureThread();
        append(SemanticEventType.FENCE_AWAIT, submitIndex, timeoutNanos, completed ? 1L : 0L, 0L, null, null);
    }

    @Override
    public void submitted(long submitIndex) {
        onCaptureThread();
        synchronized (eventLock) {
            long effectiveSubmit = submitIndex < 0L ? nextSubmit : submitIndex;
            nextSubmit = Math.max(nextSubmit, effectiveSubmit + 1L);
            lastSubmitIndex = effectiveSubmit;
            boolean closesWorld = !worldActive && worldEndRequested;
            // A terminal submit while the world is open belongs to that world
            // interval, but it is not the package terminator.  Metadata-only
            // submits outside a world are deliberately retained as G1 facts and
            // do not create a worker job of their own.
            if (worldActive) {
                append(SemanticEventType.SUBMIT_BOUNDARY, effectiveSubmit, 0L, 0L, 0L, null, null);
                return;
            }
            if (!closesWorld) return;
            if (HIGH_OBSERVATION && arena.size() > 0) {
                SemanticSourceWitness witness = currentSourceWitness();
                append(SemanticEventType.SOURCE_WITNESS, witness.eventCount(), witness.drawCount(),
                        witness.attachmentCount(), witness.digest(), witness, null);
            }
            append(SemanticEventType.SUBMIT, effectiveSubmit, 0L, 0L, 0L, null, null);
            pendingEnvironment = null;
            publishCurrent(effectiveSubmit);
        }
    }

    private void publishCurrent(long submitIndex) {
        synchronized (eventLock) {
            if (arena.size() == 0) {
                worldEndRequested = false;
                return;
            }
            SemanticEventArena.Frozen frozen = arena.seal();
            arena = new SemanticEventArena();
            sourceRecorder = new SemanticSourceWitness.Recorder();
            frameGenerationWitnesses.clear();
            frameDeclaredResources.clear();
            // Event indices belong to the sealed arena.  Retaining them would
            // let a late shader callback patch a newly opened frame at an old
            // index, corrupting both the package and its source witness.
            pendingPipelineEvents.clear();
            pendingPipelineSignatureEvents.clear();
            pendingPipelineObjects.clear();
            PendingFrame frame = new PendingFrame(nextFrameSequence++, Math.max(0L, submitIndex), frozen);
            worldEndRequested = false;
            sealInFlight.incrementAndGet();
            long retainedBytes = frozen.retainedBytesEstimate();
            boolean oversized = retainedBytes > MAX_PACKAGE_BYTES;
            boolean reserved = !oversized && reservePendingBytes(retainedBytes);
            if (!reserved || !pending.offer(frame)) {
                if (reserved) pendingBytes.addAndGet(-retainedBytes);
                sealInFlight.decrementAndGet();
                dropped.incrementAndGet();
                String reason = oversized ? "semantic package byte bound exceeded: " + retainedBytes
                        : "semantic worker queue overflow";
                publishOrdered(frame.sequence(), SemanticFramePackage.rejected(Math.max(0L, submitIndex), reason), 0L);
                if (HIGH_OBSERVATION) LOGGER.warn("G2 package rejected: worker queue overflow submit={}", submitIndex);
            }
        }
    }

    @Override
    public void resourceOwnerClosed(Object owner, CaptureResourceKind kind) {
        onCaptureThread();
        append(SemanticEventType.RESOURCE_CLOSE, id(owner), kind.ordinal(), 1L, 0L, null, null);
        if (kind == CaptureResourceKind.DEVICE) {
            observeWorkersAtShutdown();
            SemanticFramePackage packageValue = latest.get();
            LOGGER.info("G2 semantic aggregate submitted={} published={} queued={} dropped={} workerFailures={} auditReplaced={} auditFailures={} latestComplete={}",
                    Math.max(0L, nextSubmit), published.get(), pending.size(), dropped.get(),
                    workerFailures.get(), auditReplaced.get(), auditFailures.get(), packageValue != null && packageValue.structurallyComplete());
            if (packageValue != null && !packageValue.structurallyComplete()) {
                LOGGER.warn("G2 latest package incomplete package={} submit={} rejections={} firstRejection={} world={}",
                        packageValue.packageId(), packageValue.submitIndex(), packageValue.rejectionCount(),
                        packageValue.firstRejectionReason(), packageValue.worldPackage());
            }
            if (HIGH_OBSERVATION) LOGGER.info("G2 native-image texture writes={}", nativeImageWrites);
            S3PackagePreviewRuntime.stop();
        }
    }

    private void runWorker() {
        while (!Thread.currentThread().isInterrupted()) {
            PendingFrame frame = null;
            try {
                frame = pending.take();
                // Read-through leases are validated against the captured
                // revision at package consumption; no implicit payload copy
                // is performed by the production seal path.
                SemanticFramePackage packageValue = SemanticFramePackage.seal(frame.submitIndex(), frame.events());
                publishOrdered(frame.sequence(), packageValue, frame.events().retainedBytesEstimate());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable failure) {
                workerFailures.incrementAndGet();
                if (frame != null) {
                    publishOrdered(frame.sequence(), SemanticFramePackage.rejected(frame.submitIndex(),
                            "semantic worker failure: " + failure.getClass().getName()),
                            frame.events().retainedBytesEstimate());
                } else {
                    latest.set(SemanticFramePackage.rejected(nextSubmit,
                            "semantic worker failure: " + failure.getClass().getName()));
                }
                LOGGER.error("G2 worker failed closed", failure);
            } finally {
                if (frame != null) sealInFlight.decrementAndGet();
            }
        }
    }

    /** Publishes one sequence or an explicit rejection while preserving order. */
    private void publishOrdered(long sequence, SemanticFramePackage packageValue, long retainedBytes) {
        synchronized (publishLock) {
            if (completedPackages.size() >= QUEUE_CAPACITY * 2
                    && !completedPackages.containsKey(sequence)) {
                workerFailures.incrementAndGet();
                packageValue = SemanticFramePackage.rejected(packageValue.submitIndex(),
                        "semantic completed-package bound exceeded");
            }
            completedPackages.put(sequence, new CompletedFrame(packageValue, retainedBytes));
            for (;;) {
                CompletedFrame completed = completedPackages.remove(nextPublishSequence);
                if (completed == null) break;
                SemanticFramePackage ordered = completed.packageValue();
                latest.set(ordered);
                published.incrementAndGet();
                publishConfiguredPublication(ordered);
                // The package is the sole S3/G3 input.  Publish only after it
                // is visible through the same latest reference used by all
                // other consumers, preserving package/present association.
                S3PackagePreviewRuntime.acceptPublished(ordered);
                if (HIGH_OBSERVATION) enqueueAuditLatest(ordered);
                // The admission charge covers queued, in-flight and reorder
                // ownership. Release it only after the sequence is visible to
                // consumers. AtomicReference latest keeps at most one
                // published package outside this transient-work budget.
                if (completed.retainedBytes() > 0L) {
                    pendingBytes.addAndGet(-completed.retainedBytes());
                }
                nextPublishSequence++;
            }
        }
    }

    /**
     * Optional capture-only handoff. The property is intentionally absent from ordinary runs;
     * when configured, only the newest complete world package is atomically published for the
     * separate offline G3 preflight process.
     */
    private void publishConfiguredPublication(SemanticFramePackage packageValue) {
        String configured = publicationPath();
        if (configured.isEmpty() || !packageValue.worldPackage() || !packageValue.complete()) return;
        try {
            SemanticPackagePublication.publish(Path.of(configured), packageValue);
            LOGGER.info("G2 semantic publication written path={} package={} submit={}", configured,
                    packageValue.packageId(), packageValue.submitIndex());
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("G2 semantic publication failed path={} package={} reason={}", configured,
                    packageValue.packageId(), failure.toString());
        }
    }

    private static String publicationPath() {
        return System.getProperty("mcvulkanrt.semantic.publicationPath", "").trim();
    }

    private static boolean publicationHandoffEnabled() {
        return !publicationPath().isEmpty();
    }

    /** Keeps only the newest reverse-window candidate; production packages are never discarded. */
    private void enqueueAuditLatest(SemanticFramePackage packageValue) {
        if (auditPending.offer(packageValue)) return;
        auditPending.poll();
        auditReplaced.incrementAndGet();
        if (!auditPending.offer(packageValue)) {
            auditFailures.incrementAndGet();
            LOGGER.warn("G2 latest audit candidate could not be queued package={} submit={}",
                    packageValue.packageId(), packageValue.submitIndex());
        }
    }

    private void runAuditWorker() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                SemanticFramePackage packageValue = auditPending.take();
                // A reverse-window queue is latest-only. A package replaced
                // before audit is a retired observation, not a second
                // production history to retain or report as a failure.
                if (packageValue != latest.get()) continue;
                auditInFlight.incrementAndGet();
                try {
                    SemanticFrameAudit.Result audit = SemanticFrameAudit.audit(packageValue);
                    boolean current = packageValue == latest.get();
                    // Latest-only observation deliberately retires a package
                    // that was superseded while its bounded audit was
                    // running.  It is not a production failure: the same
                    // immutable package was valid at publication time, and
                    // a newer package is now the sole candidate.  Do not let
                    // this normal replacement race poison the high-observation
                    // gate or report a stale lease diagnostic as current.
                    if (!audit.valid() && current) auditFailures.incrementAndGet();
                    boolean reportedValid = audit.valid() || !current;
                    LOGGER.info("G2 semantic package sealed package={} submit={} world={} complete={} submissions=1 rejections={} firstRejection={} events={} auditValid={} auditEvents={} sampledBytes={} verifiedBytes={} failure={}",
                            packageValue.packageId(), packageValue.submitIndex(), packageValue.worldPackage(), packageValue.structurallyComplete(),
                            packageValue.rejectionCount(), packageValue.firstRejectionReason(), packageValue.eventCount(), reportedValid,
                            audit.eventCount(), audit.sampledBytes(), audit.verifiedBytes(), current ? audit.failure() : "retired");
                } finally {
                    auditInFlight.decrementAndGet();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable failure) {
                auditFailures.incrementAndGet();
                LOGGER.error("G2 audit worker failed closed", failure);
            }
        }
    }

    /** Shutdown observation is deliberately non-blocking: Minecraft's render
     * thread must never wait for semantic workers or trigger its watchdog. */
    private void observeWorkersAtShutdown() {
        if (HIGH_OBSERVATION && (sealInFlight.get() != 0L || auditInFlight.get() != 0L
                || !pending.isEmpty() || !auditPending.isEmpty())) {
            LOGGER.info("G2 shutdown snapshot pending={} auditPending={} sealInFlight={} auditInFlight={}",
                    pending.size(), auditPending.size(), sealInFlight.get(), auditInFlight.get());
        }
    }

    private void validateDrawInputs(BorrowedRenderPassView pass) {
        if (pass == null) {
            reject("draw has no render-pass state");
            return;
        }
        // Every bind callback already performs the residency check and emits
        // the corresponding ownership descriptor. Rewalking all pass maps for
        // every draw recreated the old O(draw * bindings) hasKnown/find hot
        // chain. The worker oracle proves the exact draw byte ranges later;
        // this boundary only needs the pass identity and write accounting.
        // Attachment write accounting is finalized once at render-pass end.
        // Recomputing a token and touching every attachment for every draw was
        // a hidden O(draw) render-thread tax and did not add an ownership fact.
    }

    /** Hot-path pass identity: the CFR encoder has one active pass at a time. */
    private long passId(BorrowedRenderPassView pass) {
        return pass == activePass && activePassId > 0L ? activePassId : id(pass);
    }

    private long[] decodeIndirect(ByteBuffer mapped, long bufferSize, long offset, int drawCount, boolean indexed) {
        if (mapped == null || bufferSize < 0L || offset < 0L || offset > Integer.MAX_VALUE) return null;
        int stride = indexed ? 20 : 16;
        long bytes;
        try { bytes = Math.addExact(offset, Math.multiplyExact((long) stride, drawCount)); }
        catch (ArithmeticException overflow) { return null; }
        if (bytes > bufferSize || bytes > mapped.limit() || bytes > mapped.capacity() || bytes > Integer.MAX_VALUE) return null;
        ByteBuffer input = mapped.duplicate();
        try { input.position(Math.toIntExact(offset)); }
        catch (RuntimeException invalidOffset) { return null; }
        long[] result = new long[drawCount * (indexed ? 5 : 4)];
        try {
            for (int i = 0; i < result.length; i++) result[i] = input.getInt() & 0xffffffffL;
        } catch (RuntimeException truncated) {
            return null;
        }
        return result;
    }

    private static SemanticPipelineFacts pipelineFacts(RenderPipeline pipeline) {
        if (pipeline == null || pipeline.getColorTargetStates() == null) {
            return new SemanticPipelineFacts("", "", "", "", false, "", "", false, 0.0f, 0.0f,
                    new SemanticColorTarget[0], "UNKNOWN", "UNKNOWN", 0, false, false, false);
        }
        ColorTargetState[] colors = pipeline.getColorTargetStates();
        SemanticColorTarget[] targets = new SemanticColorTarget[colors.length];
        for (int index = 0; index < colors.length; index++) {
            ColorTargetState color = colors[index];
            targets[index] = color == null ? new SemanticColorTarget("UNUSED", 0, "NONE")
                    : new SemanticColorTarget(color.format().name(), color.writeMask(),
                            color.blendFunction().map(Object::toString).orElse("NONE"));
        }
        DepthStencilState depth = pipeline.getDepthStencilState();
        return new SemanticPipelineFacts(pipeline.getLocation().toString(), pipeline.getVertexShader().toString(),
                pipeline.getFragmentShader().toString(), pipeline.getPrimitiveTopology().name(), pipeline.isCull(),
                pipeline.getPolygonMode().name(), depth == null ? "NONE" : depth.depthTest().name(),
                depth != null && depth.writeDepth(), depth == null ? 0.0f : depth.depthBiasScaleFactor(),
                depth == null ? 0.0f : depth.depthBiasConstant(), targets,
                // RenderPipeline 26.2 exposes no configurable winding, stencil,
                // or sample-shading fields. GlCommandEncoder.applyPipelineState
                // likewise emits no corresponding GL calls; these are therefore
                // explicit physical defaults captured at the G1 boundary, not
                // projection guesses. A future host exposing such state must
                // replace these values with observed facts and set the flag only
                // after capturing them.
                "COUNTER_CLOCKWISE", "DISABLED", 1, false, false, true);
    }

    private NativeReadLease mappedRange(ByteBuffer data, long offset, long length, ResourceState state) {
        if (offset > Integer.MAX_VALUE || length > Integer.MAX_VALUE || offset < 0L || length < 0L) {
            return NativeReadLease.unavailable("mapped range exceeds Java buffer limits");
        }
        if (data == null || offset + length > data.remaining()) {
            return NativeReadLease.unavailable("mapped range is unavailable");
        }
        ByteBuffer view = data.duplicate();
        view.position(view.position() + (int)offset);
        view = view.slice();
        return NativeReadLease.readThrough(view, state.leaseState, offset, (int)length);
    }

    private NativeReadLease stableCopyLease(GpuBufferSlice source, ByteBuffer mapped) {
        ResourceState state = state(source.buffer());
        // A previously promoted generation already proves this exact range.
        // Reusing it avoids copying the same mapped bytes again for repeated
        // GPU copies while preserving the generation/revision gate.
        SemanticOwnedRange owned = ownedRange(source);
        if (owned != null && owned.complete()) {
            NativeReadLease lease = owned.lease();
            if (lease.kind() == NativeReadLease.Kind.READ_THROUGH && !lease.stabilizeInPlace()) {
                return NativeReadLease.unavailable("buffer copy source changed during capture");
            }
            return lease;
        }
        NativeReadLease mappedLease = mapped == null
                ? NativeReadLease.unavailable("buffer copy source mapping is unavailable")
                : mappedRange(mapped, source.offset(), source.length(), state);
        if (mappedLease.readable()) {
            if (source.length() > Integer.MAX_VALUE) {
                return NativeReadLease.unavailable("buffer copy source exceeds bounded payload size");
            }
            // A copy command consumes source bytes as part of this callback;
            // stabilize only the declared source range before the destination
            // package can outlive the mapped revision.
            if (mappedLease.kind() == NativeReadLease.Kind.READ_THROUGH
                    && !mappedLease.stabilizeInPlace()) {
                return NativeReadLease.unavailable("buffer copy source changed during capture");
            }
            return mappedLease;
        }
        return mappedLease;
    }

    private ResourceState state(Object resource) {
        if (resource == null) return new ResourceState();
        ResourceState value = resources.get(resource);
        if (value == null) {
            if (resources.size() >= MAX_LIVE_RESOURCE_ENTRIES) {
                reject("live resource state bound exceeded");
                return new ResourceState();
            }
            value = new ResourceState();
            resources.put(resource, value);
        }
        return value;
    }

    private void markKnown(Object resource) {
        if (resource != null) {
            ResourceState value = state(resource);
            value.known = true;
            if (value.contentFingerprint == 0L) value.contentFingerprint = contentToken(id(resource), value.generation);
        }
    }

    private void markAttachmentWritten(Object resource, long passId) {
        if (resource == null) return;
        ResourceState value = state(resource);
        value.known = true;
        advanceSemanticGeneration(value);
        long writeDigest = value.pendingWriteDigest == 0L ? value.contentFingerprint : value.pendingWriteDigest;
        long writeCount = value.pendingWriteCount == 0L && writeDigest != 0L ? 1L : value.pendingWriteCount;
        value.contentFingerprint = contentToken(writeDigest ^ passId, value.generation);
        value.writeDigest = writeDigest;
        value.writeCount = writeCount;
        NativeReadLease proof = NativeReadLease.emptyOwned();
        value.contentLease = proof;
        value.contentFingerprint = contentToken(value.contentFingerprint ^ proof.contentFingerprint(), value.generation);
        rememberTextureRange(value, 0, 0, value.pendingX, value.pendingY,
                value.pendingWidth, value.pendingHeight, proof);
        value.pendingWriteDigest = 0L;
        value.pendingWriteCount = 0L;
    }

    private void touchKnown(Object resource) {
        if (resource == null) return;
        ResourceState value = state(resource);
        value.known = true;
        advanceSemanticGeneration(value);
        if (value.contentFingerprint == 0L) value.contentFingerprint = contentToken(id(resource), value.generation);
        generationFact(resource);
    }

    /**
     * A resource generation replaces the resource's content witness.  Leases
     * from the previous generation therefore cannot prove current bytes and
     * must leave the live interval index immediately.  Keeping only the
     * current generation is what makes the index bounded under dynamic buffer
     * commits instead of accumulating historical ranges until it rejects all
     * later draws.
     */
    private static void advanceSemanticGeneration(ResourceState value) {
        value.generation = Math.addExact(value.generation, 1L);
        // Range freshness is proved by each lease's invalidation interval.
        // Do not rewrite every segment record on each subrange commit: bytes
        // outside the write retain their lease and remain resident, while the
        // changed interval is replaced below.  This keeps the render-thread
        // path O(number of overlapped segments), rather than O(all segments).
        value.witnessCache.clear();
        value.ownershipSnapshot = null;
    }

    private void markPendingWrite(Object resource, long seed) {
        if (resource == null) return;
        ResourceState value = state(resource);
        value.pendingWriteDigest = contentToken(value.pendingWriteDigest ^ seed, value.generation);
        value.pendingWriteCount++;
    }

    private boolean known(Object resource) {
        return resource != null && state(resource).known;
    }

    private SemanticBufferRange range(GpuBufferSlice slice) {
        return slice == null ? null : cachedRange(slice, slice.offset(), slice.length(), state(slice.buffer()));
    }

    private SemanticOwnedRange ownedRange(GpuBufferSlice slice) {
        return slice == null ? null : ownedRange(range(slice), state(slice.buffer()));
    }

    /**
     * Vertex bindings are declarations over a backing slice, not proof that
     * every byte in that slice is read by a draw. Preserve the bounded set of
     * currently owned segments and let the worker prove each actual draw
     * interval against their union. An unavailable witness is retained when
     * there is no segment so the package remains fail-closed.
     */
    private SemanticOwnedRange[] ownedRanges(SemanticBufferRange declared, ResourceState value, int bindingKind) {
        if (declared == null || value == null) return new SemanticOwnedRange[0];
        BindingKey key = new BindingKey(declared.bufferId(), declared.offset(), declared.length(), declared.generation(), bindingKind);
        SemanticOwnedRange[] cached = value.witnessCache.get(key);
        if (cached != null) {
            boolean valid = true;
            for (SemanticOwnedRange witness : cached) {
                if (!witnessWithinDeclaredRange(witness, declared)) {
                    valid = false;
                    break;
                }
            }
            if (valid) return cached;
            // A witness outside its declaration is never reusable proof.  It
            // indicates stale cache state, so discard it before rebuilding
            // from the current-generation ownership ledger.
            value.witnessCache.remove(key);
        }
        if (!value.witnessCache.containsKey(key) && value.witnessCache.size() >= MAX_SEMANTIC_CACHE_ENTRIES) {
            markOwnershipOverflow(value, "witness-cache-bound");
            return new SemanticOwnedRange[]{new SemanticOwnedRange(declared,
                    NativeReadLease.unavailable("ownership witness cache bound exceeded"))};
        }
        ArrayList<SemanticOwnedRange> result = new ArrayList<>();
        long declaredEnd;
        try {
            declaredEnd = Math.addExact(declared.offset(), declared.length());
        } catch (ArithmeticException overflow) {
            SemanticOwnedRange[] unavailable = new SemanticOwnedRange[]{new SemanticOwnedRange(declared,
                    NativeReadLease.unavailable("vertex binding declaration overflows"))};
            value.witnessCache.put(key, unavailable);
            return unavailable;
        }
        for (OwnedSegment segment : value.ownedSegments) {
            long segmentEnd;
            try {
                segmentEnd = Math.addExact(segment.offset, segment.length);
            } catch (ArithmeticException overflow) {
                continue;
            }
            long start = Math.max(declared.offset(), segment.offset);
            long end = Math.min(declaredEnd, segmentEnd);
            if (end <= start || segment.lease.kind() == NativeReadLease.Kind.UNAVAILABLE) continue;
            SemanticBufferRange witnessRange = new SemanticBufferRange(declared.bufferId(), start,
                    end - start, declared.generation());
            SemanticOwnedRange witness = ownedSegmentRange(segment, witnessRange, value);
            if (witness.complete() && witnessWithinDeclaredRange(witness, declared)) result.add(witness);
        }
        if (result.isEmpty()) {
            StringBuilder segmentSummary = new StringBuilder();
            int sampleCount = 0;
            for (OwnedSegment segment : value.ownedSegments) {
                if (sampleCount++ >= 4) break;
                if (segmentSummary.length() > 0) segmentSummary.append(';');
                segmentSummary.append(segment.offset).append('+').append(segment.length)
                        .append('@').append(segment.generation)
                        .append('/').append(segment.lease.kind())
                        .append('/').append(segment.lease.readable())
                        .append('/').append(segment.lease.failureReason());
            }
            if (HIGH_OBSERVATION && bindingKind == 1 && uniformOwnershipDiagnostics++ < 32L) {
                LOGGER.warn("G2 uniform ownership unavailable id={} offset={} length={} generation={} known={} segments={} detail={}",
                        declared.bufferId(), declared.offset(), declared.length(), declared.generation(), value.known,
                        value.ownedSegments.size(), segmentSummary);
            }
            SemanticOwnedRange[] unavailable = new SemanticOwnedRange[]{new SemanticOwnedRange(declared,
                    NativeReadLease.unavailable("vertex binding has no owned segments:id=" + declared.bufferId()
                            + ":offset=" + declared.offset() + ":length=" + declared.length()
                            + ":generation=" + declared.generation() + ":known=" + value.known
                            + ":segments=" + value.ownedSegments.size() + ":overflow=" + value.ownershipOverflow
                            + ":sample=" + segmentSummary))};
            value.witnessCache.put(key, unavailable);
            return unavailable;
        }
        SemanticOwnedRange[] witnesses = result.toArray(SemanticOwnedRange[]::new);
        value.witnessCache.put(key, witnesses);
        return witnesses;
    }

    private SemanticOwnershipSnapshot ownershipSnapshot(long bufferId, ResourceState value) {
        SemanticOwnershipSnapshot cached = value.ownershipSnapshot;
        if (cached != null && cached.bufferId() == bufferId && cached.generation() == value.generation) return cached;
        SemanticOwnedRange[] segments = new SemanticOwnedRange[value.ownedSegments.size()];
        for (int index = 0; index < value.ownedSegments.size(); index++) {
            OwnedSegment segment = value.ownedSegments.get(index);
            SemanticBufferRange range = new SemanticBufferRange(bufferId, segment.offset, segment.length, value.generation);
            segments[index] = new SemanticOwnedRange(range, segment.lease);
        }
        value.ownershipSnapshot = new SemanticOwnershipSnapshot(bufferId, value.generation, segments);
        return value.ownershipSnapshot;
    }

    private static boolean witnessWithinDeclaredRange(SemanticOwnedRange witness, SemanticBufferRange declared) {
        if (witness == null || declared == null || witness.range().bufferId() != declared.bufferId()
                || witness.range().generation() != declared.generation()
                || witness.range().offset() < declared.offset()) return false;
        try {
            return Math.addExact(witness.range().offset(), witness.range().length())
                    <= Math.addExact(declared.offset(), declared.length());
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    /**
     * Slices the exact ledger segment that produced an intersection.  This is
     * deliberately separate from the general range lookup: overlapping live
     * segments may exist during a mapped-ring transition, and a second global
     * lookup could select a different segment with the same buffer/generation.
     */
    private SemanticOwnedRange ownedSegmentRange(OwnedSegment segment, SemanticBufferRange range,
            ResourceState value) {
        long relative;
        try {
            relative = Math.subtractExact(range.offset(), segment.offset);
        } catch (ArithmeticException overflow) {
            return new SemanticOwnedRange(range, NativeReadLease.unavailable("ownership segment offset overflow"));
        }
        if (relative < 0L || relative > segment.length || range.length() > segment.length - relative
                || segment.lease.kind() == NativeReadLease.Kind.UNAVAILABLE) {
            return new SemanticOwnedRange(range, NativeReadLease.unavailable("ownership segment does not cover range"));
        }
        try {
            if (relative == 0L && range.length() == segment.length) {
                return new SemanticOwnedRange(range, segment.lease);
            }
            // Keep the native read-through lease.  The worker validates its
            // revision before consuming it; if the mapped source changed,
            // package sealing rejects the frame instead of copying on the
            // render thread or replaying stale bytes.
            return new SemanticOwnedRange(range, segment.lease.slice(relative, Math.toIntExact(range.length())));
        } catch (RuntimeException failure) {
            return new SemanticOwnedRange(range,
                    NativeReadLease.unavailable("ownership segment slice failed"));
        }
    }

    private SemanticOwnedRangeSet ownedRangeSet(SemanticBufferRange declared, ResourceState value, String label) {
        if (declared == null) return null;
        SemanticOwnedRange[] ranges = ownedRanges(declared, value, 1);
        if (ranges.length == 1 && !ranges[0].complete()) {
            ranges = new SemanticOwnedRange[]{new SemanticOwnedRange(declared,
                    NativeReadLease.unavailable(ranges[0].lease().failureReason() + ":binding=" + label))};
        }
        return new SemanticOwnedRangeSet(declared, ranges);
    }

    private SemanticOwnershipBinding ownershipBinding(SemanticBufferRange declared, ResourceState value) {
        return new SemanticOwnershipBinding(declared, ownershipSnapshot(declared.bufferId(), value));
    }

    /** Reuses the immutable range descriptor while the backing revision is unchanged. */
    private SemanticBufferRange cachedRange(GpuBufferSlice slice, long offset, long length, ResourceState value) {
        if (slice == null || value == null) return new SemanticBufferRange(0L, offset, length, 0L);
        long bufferId = id(slice.buffer());
        SemanticBufferRange cached = rangeDescriptorCache.get(bufferId, offset, length, value.generation);
        if (cached != null) return cached;
        SemanticBufferRange range = new SemanticBufferRange(bufferId, offset, length, value.generation);
        rangeDescriptorCache.put(bufferId, offset, length, value.generation, range);
        return range;
    }

    private SemanticBufferRange cachedRange(GpuBuffer buffer, long offset, long length, ResourceState value) {
        if (buffer == null || value == null) return new SemanticBufferRange(0L, offset, length, 0L);
        long bufferId = id(buffer);
        SemanticBufferRange cached = rangeDescriptorCache.get(bufferId, offset, length, value.generation);
        if (cached != null) return cached;
        SemanticBufferRange range = new SemanticBufferRange(bufferId, offset, length, value.generation);
        rangeDescriptorCache.put(bufferId, offset, length, value.generation, range);
        return range;
    }

    private SemanticOwnershipBinding cachedOwnershipBinding(long bufferId, long offset, long length,
            ResourceState value) {
        if (value == null) return null;
        SemanticOwnershipBinding cached = ownershipDescriptorCache.get(bufferId, offset, length, value.generation);
        if (!value.ownershipOverflow && cached != null) return cached;
        SemanticBufferRange declared = new SemanticBufferRange(bufferId, offset, length, value.generation);
        SemanticOwnershipBinding binding = ownershipBinding(declared, value);
        ownershipDescriptorCache.put(bufferId, offset, length, value.generation, binding);
        return binding;
    }

    private NativeReadLease ownershipLease(long bufferId, long offset, long length, ResourceState value) {
        if (value != null && !value.ownershipOverflow) {
            for (OwnedSegment segment : value.ownedSegments) {
                if (!segment.lease.readable()) continue;
                long end;
                try { end = Math.addExact(offset, length); }
                catch (ArithmeticException overflow) { return NativeReadLease.unavailable("dynamic uniform range overflows"); }
                long segmentEnd;
                try { segmentEnd = Math.addExact(segment.offset, segment.length); }
                catch (ArithmeticException overflow) { continue; }
                if (offset >= segment.offset && end <= segmentEnd) return segment.lease;
            }
        }
        return NativeReadLease.unavailable("dynamic uniform range has no owned lease");
    }

    private Object deferredOrOwnedUniform(SemanticBufferRange declared, ResourceState value, String name) {
        SemanticOwnedRangeSet set = ownedRangeSet(declared, value, "uniform:" + name);
        if (set.complete() && set.coversDeclaredRange()) return set;
        return new SemanticDeferredUniform(declared.bufferId(), declared.length(), declared.generation());
    }

    private Object cachedDeferredOrOwnedUniform(GpuBuffer buffer, SemanticBufferRange declared,
            ResourceState value, String name) {
        CachedUniformResult cached = uniformBufferResultCache.get(buffer);
        if (!value.ownershipOverflow && cached != null && cached.length() == declared.length()
                && cached.generation() == declared.generation()) return cached.value();
        Object result = deferredOrOwnedUniform(declared, value, name);
        if (cached != null || uniformBufferResultCache.size() < MAX_BINDING_DESCRIPTOR_CACHE_ENTRIES) {
            uniformBufferResultCache.put(buffer,
                    new CachedUniformResult(declared.length(), declared.generation(), result));
        }
        return result;
    }

    private SemanticOwnedRange ownedRange(SemanticBufferRange range, ResourceState value) {
        if (range == null || value == null) {
            return range == null ? null : new SemanticOwnedRange(range, NativeReadLease.unavailable("buffer range has no owned content"));
        }
        if (value.ownershipOverflow || range.length() > Integer.MAX_VALUE) {
            String reason = value.ownershipOverflowReason == null ? "unknown" : value.ownershipOverflowReason;
            return new SemanticOwnedRange(range,
                    NativeReadLease.unavailable("buffer ownership ledger is unavailable:" + reason));
        }
        for (OwnedSegment segment : value.ownedSegments) {
            long relative = range.offset() - segment.offset;
            if (relative >= 0L && relative <= segment.length
                    && range.length() <= segment.length - relative
                    && segment.lease.kind() != NativeReadLease.Kind.UNAVAILABLE) {
                if (relative == 0L && range.length() == segment.length) {
                    return new SemanticOwnedRange(range, segment.lease);
                }
                return new SemanticOwnedRange(range, segment.lease.slice(relative, (int)range.length()));
            }
        }
        return new SemanticOwnedRange(range, NativeReadLease.unavailable(
                "buffer range has no owned content:id=" + range.bufferId()
                        + ":offset=" + range.offset() + ":length=" + range.length()
                        + ":segments=" + value.ownedSegments.size()));
    }

    private static void rememberOwnedRange(ResourceState state, long offset, long length, NativeReadLease lease) {
        rememberOwnedRange(state, offset, length, lease, true);
    }

    private static void rememberOwnedRange(ResourceState state, long offset, long length,
            NativeReadLease lease, boolean invalidateExisting) {
        if (state == null || lease == null || !lease.readable() || offset < 0L || length <= 0L
                || length > Integer.MAX_VALUE) return;
        if (!prepareOwnedRangeReplacement(state, offset, length, invalidateExisting)) return;
        installOwnedRange(state, offset, length, lease);
    }

    /** Installs a lease after the caller has completed overlap preparation. */
    private static void installOwnedRange(ResourceState state, long offset, long length,
            NativeReadLease lease) {
        if (state == null || lease == null || !lease.readable() || offset < 0L || length <= 0L
                || length > Integer.MAX_VALUE || state.ownershipOverflow) return;
        if (state.ownedSegments.size() >= MAX_OWNED_SEGMENTS_PER_RESOURCE) {
            markOwnershipOverflow(state, "owned-segment-bound");
            return;
        }
        if (state.ownedSegments.isEmpty()) {
            state.ownedMinOffset = offset;
            state.ownedMaxEnd = Math.addExact(offset, length);
        } else {
            state.ownedMinOffset = Math.min(state.ownedMinOffset, offset);
            state.ownedMaxEnd = Math.max(state.ownedMaxEnd, Math.addExact(offset, length));
        }
        state.ownedSegments.add(new OwnedSegment(offset, length, state.generation, lease));
    }

    /**
     * Replaces only the bytes actually written.  GPU buffer sub-data updates
     * preserve every byte outside their destination interval, so deleting a
     * whole overlapping ownership segment would make known resident content
     * disappear from G2.  Survivors are sliced before range invalidation; the
     * lease state then keeps them readable because they do not overlap the
     * changed interval.
     */
    private static boolean prepareOwnedRangeReplacement(ResourceState state, long offset, long length,
            boolean invalidateExisting) {
        long end;
        try {
            end = Math.addExact(offset, length);
        } catch (ArithmeticException overflow) {
            markOwnershipOverflow(state, "owned-range-end-overflow");
            return false;
        }
        if (state.ownedSegments.isEmpty()) {
            state.ownedMinOffset = offset;
            state.ownedMaxEnd = end;
        } else if (end <= state.ownedMinOffset || offset >= state.ownedMaxEnd) {
            // Most persistent-ring uploads append outside the currently
            // resident window. The bounds are a conservative spatial index:
            // when the new interval is wholly outside them, overlap is
            // impossible and the expensive segment walk is unnecessary.
            if (offset < state.ownedMinOffset) state.ownedMinOffset = offset;
            if (end > state.ownedMaxEnd) state.ownedMaxEnd = end;
            if (invalidateExisting) state.leaseState.invalidateRange(offset, length);
            return true;
        }
        boolean overlaps = false;
        for (OwnedSegment segment : state.ownedSegments) {
            long segmentEnd;
            try {
                segmentEnd = Math.addExact(segment.offset, segment.length);
            } catch (ArithmeticException overflow) {
                markOwnershipOverflow(state, "owned-segment-end-overflow");
                state.ownedSegments.clear();
                return false;
            }
            if (offset < segmentEnd && segment.offset < end) {
                overlaps = true;
                break;
            }
        }
        if (!overlaps) {
            // The common mapped-ring path writes a disjoint interval.  The
            // bytes already represented by the ledger remain valid; only the
            // resource generation advances.  OwnedSegment is mutable for
            // this exact case, so no survivor list or replacement objects are
            // allocated on the capture thread.
            if (invalidateExisting) state.leaseState.invalidateRange(offset, length);
            return true;
        }
        // Overlap replacement is performed in place.  The former survivor
        // list copied every resident segment and then copied it back, causing
        // periodic allocation spikes on mapped-ring writes.  Existing entries
        // are clipped or removed directly; only a genuine two-sided split
        // needs one additional segment.
        for (int index = state.ownedSegments.size() - 1; index >= 0; index--) {
            OwnedSegment segment = state.ownedSegments.get(index);
            long segmentEnd;
            try {
                segmentEnd = Math.addExact(segment.offset, segment.length);
            } catch (ArithmeticException overflow) {
                markOwnershipOverflow(state, "owned-segment-end-overflow");
                state.ownedSegments.clear();
                return false;
            }
            if (offset >= segmentEnd || segment.offset >= end) {
                // Generation is the state of the complete resource after
                // this write.  Bytes outside the changed interval retain
                // their immutable lease, but must move with the new
                // generation so a later whole-resource binding cannot mix
                // generations merely because an unrelated subrange changed.
                continue;
            }
            // A queued semantic package may still reference this exact
            // read-through lease.  Preserve its bytes before the overlapping
            // mapped write invalidates the source revision.  This is a
            // range-local promotion: disjoint ring writes remain zero-copy,
            // and the backing allocation is never duplicated wholesale.
            if (segment.lease.kind() == NativeReadLease.Kind.READ_THROUGH
                    && !segment.lease.stabilizeInPlace()) {
                markOwnershipOverflow(state, "overlapping mapped lease could not be stabilized");
                state.ownedSegments.clear();
                return false;
            }
            state.promotedSegments.remove(segment.lease.ownershipId());
            boolean hasPrefix = segment.offset < offset;
            boolean hasSuffix = segmentEnd > end;
            if (hasPrefix && hasSuffix) {
                long suffixLength = segmentEnd - end;
                segment.length = offset - segment.offset;
                state.ownedSegments.add(index + 1,
                        new OwnedSegment(end, suffixLength, segment.generation,
                                segment.lease.slice(end - segment.offset, Math.toIntExact(suffixLength))));
            } else if (hasPrefix) {
                long prefixLength = offset - segment.offset;
                segment.length = prefixLength;
            } else if (hasSuffix) {
                long suffixLength = segmentEnd - end;
                segment.offset = end;
                segment.length = suffixLength;
            } else {
                state.ownedSegments.remove(index);
            }
            if (state.ownedSegments.size() >= MAX_OWNED_SEGMENTS_PER_RESOURCE) {
                markOwnershipOverflow(state, "owned-segment-split-bound");
                state.ownedSegments.clear();
                return false;
            }
        }
        if (invalidateExisting) state.leaseState.invalidateRange(offset, length);
        return true;
    }

    private static void markOwnershipOverflow(ResourceState state, String reason) {
        state.ownershipOverflow = true;
        if (state.ownershipOverflowReason == null) state.ownershipOverflowReason = reason;
    }

    private static String ownershipSegmentSummary(ResourceState state) {
        if (state == null || state.ownedSegments.isEmpty()) return "<none>";
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < state.ownedSegments.size() && index < 8; index++) {
            if (index > 0) result.append(';');
            OwnedSegment segment = state.ownedSegments.get(index);
            result.append(segment.offset).append('+').append(segment.length).append('@').append(segment.generation)
                    .append('/').append(segment.lease.kind()).append('/').append(segment.lease.readable());
        }
        if (state.ownedSegments.size() > 8) result.append(";...").append(state.ownedSegments.size());
        return result.toString();
    }

    /** Validates a texture subresource rectangle against the allocated mip extent. */
    private static boolean validTextureRegion(ResourceState state, int mip, int layer,
            int x, int y, int width, int height) {
        if (state == null || state.textureWidth <= 0 || state.textureHeight <= 0
                || state.textureMipLevels <= 0 || state.textureDepthOrLayers <= 0
                || mip < 0 || mip >= state.textureMipLevels || layer < 0
                || layer >= state.textureDepthOrLayers || x < 0 || y < 0 || width <= 0 || height <= 0) {
            return false;
        }
        long mipWidth = Math.max(1L, ((long)state.textureWidth) >> Math.min(mip, 62));
        long mipHeight = Math.max(1L, ((long)state.textureHeight) >> Math.min(mip, 62));
        try {
            return Math.addExact(x, width) <= mipWidth && Math.addExact(y, height) <= mipHeight;
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    private SemanticOwnedRange indexRange(BorrowedRenderPassView pass, IndexType indexType,
            int firstIndex, int count) {
        if (indexType == null || pass.mcvulkanrt$indexBuffer() == null) return null;
        long offset;
        long length;
        try {
            offset = Math.multiplyExact((long)Math.max(0, firstIndex), indexType.bytes);
            length = Math.multiplyExact((long)Math.max(0, count), indexType.bytes);
        } catch (ArithmeticException overflow) {
            return new SemanticOwnedRange(new SemanticBufferRange(id(pass.mcvulkanrt$indexBuffer()), 0L,
                    Long.MAX_VALUE, state(pass.mcvulkanrt$indexBuffer()).generation),
                    NativeReadLease.unavailable("indexed draw range overflow"));
        }
        GpuBuffer index = pass.mcvulkanrt$indexBuffer();
        return ownedRange(new SemanticBufferRange(id(index), offset, length, state(index).generation), state(index));
    }

    private SemanticTextureInput textureInput(GpuTextureView textureView, GpuSampler sampler) {
        if (textureView == null) return null;
        TextureViewFact view = textureViews.get(textureView);
        GpuTexture texture = view == null ? null : view.texture();
        ResourceState value = texture == null ? state(textureView) : state(texture);
        CachedTextureInput cached = textureInputCache.get(textureView);
        if (!value.ownershipOverflow && cached != null && cached.sampler() == sampler
                && cached.generation() == value.generation) return cached.input();
        boolean complete = view != null && textureViewContentComplete(value, view);
        if (view == null || !value.known || value.contentFingerprint == 0L
                || value.textureSegments.isEmpty() || value.textureCoverageOverflow) {
            if (HIGH_OBSERVATION && textureOwnershipDiagnostics++ < 64L) {
                LOGGER.warn("G2 texture ownership unavailable view={} texture={} viewBaseMip={} viewMipLevels={} "
                                + "textureSize={}x{} layers={} mips={} known={} fingerprint={} complete={} "
                                + "baseComplete={} segments={} completeSubresources={} overflow={} writes={}",
                        System.identityHashCode(textureView), texture == null ? 0 : System.identityHashCode(texture),
                        view == null ? -1 : view.baseMipLevel(), view == null ? -1 : view.mipLevels(),
                        value.textureWidth, value.textureHeight, value.textureDepthOrLayers, value.textureMipLevels,
                        value.known, value.contentFingerprint, complete, value.textureContentComplete,
                        value.textureSegments.size(), value.textureCompleteSubresources.size(),
                        value.textureCoverageOverflow, value.writeCount);
            }
            reject("draw texture content has no bounded ownership proof");
            return null;
        }
        // Count first so the descriptor is built at its exact cardinality.
        // The former max-sized arrays followed by Arrays.copyOf(), followed
        // by the record constructor's defensive clone, created three array
        // instances for every cache miss. Texture view churn makes that a
        // measurable GC source even though the semantic payload is unchanged.
        int count = 0;
        for (TextureSegment segment : value.textureSegments) {
            if (viewContains(view, segment.mip(), segment.layer())
                    && segment.lease() != null && segment.lease().kind() != NativeReadLease.Kind.UNAVAILABLE) {
                count++;
            }
        }
        if (count == 0) {
            reject("draw texture content has no readable ownership lease");
            return null;
        }
        NativeReadLease[] leases = new NativeReadLease[count];
        SemanticTextureCoverage[] coverage = new SemanticTextureCoverage[count];
        int index = 0;
        for (TextureSegment segment : value.textureSegments) {
            if (viewContains(view, segment.mip(), segment.layer())
                    && segment.lease() != null && segment.lease().kind() != NativeReadLease.Kind.UNAVAILABLE) {
                leases[index] = segment.lease();
                coverage[index++] = new SemanticTextureCoverage(segment.mip(), segment.layer(), segment.x(),
                        segment.y(), segment.width(), segment.height());
            }
        }
        SamplerFact samplerFact = samplerFacts.get(sampler);
        SemanticTextureInput input = new SemanticTextureInput(id(textureView), value.generation,
                value.contentFingerprint, leases, coverage, complete,
                value.textureWidth, value.textureHeight, value.textureMipLevels,
                samplerFact == null ? 0 : samplerFact.filterEncoding(),
                samplerFact == null ? 0 : samplerFact.addressEncodingU(),
                samplerFact == null ? 0 : samplerFact.addressEncodingV());
        if (HIGH_OBSERVATION && !complete && partialTextureDiagnostics++ < 128L) {
            LOGGER.info("G2 partial texture input texture={} view={} size={}x{} mips={} filter={} address={}/{} coverageCount={} coverage={}",
                    id(texture), id(textureView), value.textureWidth, value.textureHeight, value.textureMipLevels,
                    input.samplerFilter(), input.addressModeU(), input.addressModeV(), count,
                    textureCoverageSummary(value.textureSegments));
        }
        if (cached != null || textureInputCache.size() < MAX_BINDING_DESCRIPTOR_CACHE_ENTRIES) {
            textureInputCache.put(textureView, new CachedTextureInput(sampler, value.generation, input));
        }
        return input;
    }

    private static String textureCoverageSummary(ArrayList<TextureSegment> segments) {
        StringBuilder result = new StringBuilder();
        // High-observation diagnostics are bounded by the texture segment
        // ledger (which itself has a hard capacity); include the complete
        // current set so an atlas coverage rejection can be diagnosed from
        // one log line rather than an opaque prefix.
        for (int index = 0; index < segments.size() && index < 256; index++) {
            TextureSegment segment = segments.get(index);
            if (index > 0) result.append(';');
            result.append(segment.mip()).append('/').append(segment.layer()).append('@')
                    .append(segment.x()).append(',').append(segment.y()).append('+')
                    .append(segment.width()).append('x').append(segment.height());
        }
        if (segments.size() > 256) result.append(";...").append(segments.size());
        return result.toString();
    }

    private static boolean textureViewContentComplete(ResourceState state, TextureViewFact view) {
        long viewMipEnd = view == null ? -1L : (long)view.baseMipLevel() + view.mipLevels();
        if (state == null || view == null || view.texture() == null || view.baseMipLevel() < 0
                || view.mipLevels() <= 0 || viewMipEnd > state.textureMipLevels
                || state.textureDepthOrLayers <= 0 || state.textureCoverageOverflow) return false;
        for (int mip = view.baseMipLevel(); mip < viewMipEnd; mip++) {
            for (int layer = 0; layer < state.textureDepthOrLayers; layer++) {
                if (!Boolean.TRUE.equals(state.textureCompleteSubresources.get(textureSubresourceKey(mip, layer)))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean viewContains(TextureViewFact view, int mip, int layer) {
        long viewMipEnd = view == null ? -1L : (long)view.baseMipLevel() + view.mipLevels();
        return view != null && mip >= view.baseMipLevel() && mip < viewMipEnd && layer >= 0;
    }

    private static long textureSubresourceKey(int mip, int layer) {
        return ((long)mip << 32) ^ (layer & 0xffffffffL);
    }

    private static void rememberTextureRange(ResourceState state, int mip, int layer, int x, int y,
            int width, int height, NativeReadLease lease) {
        if (state == null || lease == null || !lease.readable() || mip < 0 || layer < 0
                || x < 0 || y < 0 || width <= 0 || height <= 0) return;
        long right = (long)x + width;
        long bottom = (long)y + height;
        if (right > Integer.MAX_VALUE || bottom > Integer.MAX_VALUE) return;

        // A repeated full-target write is a replacement, not a new historical
        // ownership segment.  Remove fully covered rectangles first; this is
        // the common render-target path and stays allocation-free.
        for (int index = state.textureSegments.size() - 1; index >= 0; index--) {
            TextureSegment segment = state.textureSegments.get(index);
            if (segment.mip() != mip || segment.layer() != layer) continue;
            long segmentRight = (long)segment.x() + segment.width();
            long segmentBottom = (long)segment.y() + segment.height();
            if (segment.x() >= x && segment.y() >= y
                    && segmentRight <= right && segmentBottom <= bottom) {
                state.textureSegments.remove(index);
            }
        }

        // For partial overlap, split the old rectangle around the new write so
        // no stale lease remains as a witness for bytes that were overwritten.
        boolean partialOverlap = false;
        for (TextureSegment segment : state.textureSegments) {
            if (segment.mip() != mip || segment.layer() != layer) continue;
            long segmentRight = (long)segment.x() + segment.width();
            long segmentBottom = (long)segment.y() + segment.height();
            if (x < segmentRight && segment.x() < right
                    && y < segmentBottom && segment.y() < bottom) {
                partialOverlap = true;
                break;
            }
        }
        if (partialOverlap) {
            ArrayList<TextureSegment> retained = new ArrayList<>(state.textureSegments.size() + 4);
            for (TextureSegment segment : state.textureSegments) {
                if (segment.mip() != mip || segment.layer() != layer) {
                    retained.add(segment);
                    continue;
                }
                long segmentRight = (long)segment.x() + segment.width();
                long segmentBottom = (long)segment.y() + segment.height();
                if (!(x < segmentRight && segment.x() < right
                        && y < segmentBottom && segment.y() < bottom)) {
                    retained.add(segment);
                    continue;
                }
                int clippedLeft = Math.max(segment.x(), x);
                int clippedTop = Math.max(segment.y(), y);
                int clippedRight = (int)Math.min(segmentRight, right);
                int clippedBottom = (int)Math.min(segmentBottom, bottom);
                addTexturePiece(retained, segment, segment.x(), segment.y(),
                        segment.width(), clippedTop - segment.y());
                addTexturePiece(retained, segment, segment.x(), clippedBottom,
                        segment.width(), (int)segmentBottom - clippedBottom);
                addTexturePiece(retained, segment, segment.x(), clippedTop,
                        clippedLeft - segment.x(), clippedBottom - clippedTop);
                addTexturePiece(retained, segment, clippedRight, clippedTop,
                        (int)segmentRight - clippedRight, clippedBottom - clippedTop);
            }
            state.textureSegments.clear();
            state.textureSegments.addAll(retained);
        }
        if (state.textureSegments.size() >= 256) {
            // Do not discard an ownership witness.  A bounded index is a
            // correctness boundary: if the current generation cannot be
            // represented losslessly, fail closed instead of silently using a
            // different texture version.
            state.textureCoverageOverflow = true;
            state.textureContentComplete = false;
            return;
        }
        state.textureSegments.add(new TextureSegment(mip, layer, x, y, width, height, lease));
        updateTextureSubresourceComplete(state, mip, layer);
    }

    private static void addTexturePiece(ArrayList<TextureSegment> retained, TextureSegment source,
            int x, int y, int width, int height) {
        if (width > 0 && height > 0) {
            retained.add(new TextureSegment(source.mip(), source.layer(), x, y, width, height, source.lease()));
        }
    }

    private static void recordTextureClear(ResourceState state, int x, int y, int width, int height, long seed) {
        if (state == null || width <= 0 || height <= 0) {
            if (state != null) state.textureContentComplete = false;
            return;
        }
        NativeReadLease proof = NativeReadLease.emptyOwned();
        state.contentLease = proof;
        boolean full = x == 0 && y == 0 && width == state.textureWidth && height == state.textureHeight;
        state.contentFingerprint = contentToken((full ? 0L : state.contentFingerprint) ^ seed, state.generation);
        if (full) {
            state.textureSegments.clear();
            state.textureCoverageOverflow = false;
            state.textureCompleteSubresources.clear();
        }
        rememberTextureRange(state, 0, 0, x, y, width, height, proof);
    }

    /**
     * Computes coverage only when a texture write changes.  Draw callbacks use
     * the cached boolean and never allocate or scan the ledger.
     */
    private static boolean coversFullBaseTexture(ResourceState state) {
        return coversTextureSubresource(state, 0, 0, state.textureWidth, state.textureHeight);
    }

    private static void updateTextureSubresourceComplete(ResourceState state, int mip, int layer) {
        if (state == null || mip < 0 || layer < 0 || state.textureCoverageOverflow
                || mip >= state.textureMipLevels || layer >= state.textureDepthOrLayers) {
            if (state != null) {
                state.textureCompleteSubresources.remove(textureSubresourceKey(mip, layer));
                state.textureContentComplete = false;
            }
            return;
        }
        int width = mipDimension(state.textureWidth, mip);
        int height = mipDimension(state.textureHeight, mip);
        if (!state.textureCompleteSubresources.containsKey(textureSubresourceKey(mip, layer))
                && state.textureCompleteSubresources.size() >= MAX_TEXTURE_SUBRESOURCES) {
            state.textureCoverageOverflow = true;
            state.textureContentComplete = false;
            return;
        }
        state.textureCompleteSubresources.put(textureSubresourceKey(mip, layer),
                coversTextureSubresource(state, mip, layer, width, height));
        state.textureContentComplete = Boolean.TRUE.equals(
                state.textureCompleteSubresources.get(textureSubresourceKey(0, 0)));
    }

    private static void recomputeTextureSubresourceCompleteness(ResourceState state) {
        if (state == null) return;
        state.textureCompleteSubresources.clear();
        state.textureContentComplete = false;
        if (state.textureCoverageOverflow || state.textureMipLevels <= 0 || state.textureDepthOrLayers <= 0) return;
        long subresourceCount;
        try { subresourceCount = Math.multiplyExact((long)state.textureMipLevels, state.textureDepthOrLayers); }
        catch (ArithmeticException overflow) { state.textureCoverageOverflow = true; return; }
        if (subresourceCount > MAX_TEXTURE_SUBRESOURCES) {
            state.textureCoverageOverflow = true;
            return;
        }
        for (int mip = 0; mip < state.textureMipLevels; mip++) {
            int width = mipDimension(state.textureWidth, mip);
            int height = mipDimension(state.textureHeight, mip);
            for (int layer = 0; layer < state.textureDepthOrLayers; layer++) {
                state.textureCompleteSubresources.put(textureSubresourceKey(mip, layer),
                        coversTextureSubresource(state, mip, layer, width, height));
            }
        }
        state.textureContentComplete = Boolean.TRUE.equals(
                state.textureCompleteSubresources.get(textureSubresourceKey(0, 0)));
    }

    private static int mipDimension(int base, int mip) {
        if (base <= 0 || mip < 0) return 0;
        return Math.max(1, base >> Math.min(30, mip));
    }

    private static boolean coversTextureSubresource(ResourceState state, int mip, int layer,
            int textureWidth, int textureHeight) {
        if (state == null || state.textureCoverageOverflow || mip < 0 || layer < 0
                || textureWidth <= 0 || textureHeight <= 0) return false;
        ArrayList<TextureSegment> segments = new ArrayList<>();
        ArrayList<Integer> xs = new ArrayList<>();
        ArrayList<Integer> ys = new ArrayList<>();
        xs.add(0); xs.add(textureWidth);
        ys.add(0); ys.add(textureHeight);
        for (TextureSegment segment : state.textureSegments) {
            if (segment.mip() != mip || segment.layer() != layer) continue;
            if (segment.lease() == null || !segment.lease().readable()) continue;
            int left = Math.max(0, segment.x());
            int top = Math.max(0, segment.y());
            int right = (int)Math.min((long)textureWidth, (long)segment.x() + segment.width());
            int bottom = (int)Math.min((long)textureHeight, (long)segment.y() + segment.height());
            if (left >= right || top >= bottom) continue;
            TextureSegment clipped = new TextureSegment(mip, layer, left, top, right - left, bottom - top,
                    segment.lease());
            segments.add(clipped);
            xs.add(left); xs.add(right); ys.add(top); ys.add(bottom);
        }
        if (segments.isEmpty()) return false;
        int[] xValues = uniqueSorted(xs);
        int[] yValues = uniqueSorted(ys);
        for (int yi = 0; yi + 1 < yValues.length; yi++) {
            for (int xi = 0; xi + 1 < xValues.length; xi++) {
                boolean covered = false;
                for (TextureSegment segment : segments) {
                    if (segment.x() <= xValues[xi] && segment.x() + segment.width() >= xValues[xi + 1]
                            && segment.y() <= yValues[yi] && segment.y() + segment.height() >= yValues[yi + 1]) {
                        covered = true;
                        break;
                    }
                }
                if (!covered) return false;
            }
        }
        return true;
    }

    private static int[] uniqueSorted(ArrayList<Integer> values) {
        int[] result = new int[values.size()];
        for (int index = 0; index < values.size(); index++) result[index] = values.get(index);
        Arrays.sort(result);
        int count = 0;
        for (int value : result) if (count == 0 || result[count - 1] != value) result[count++] = value;
        return Arrays.copyOf(result, count);
    }

    private static long contentToken(long seed, long generation) {
        long value = seed ^ (generation * 0x9E3779B97F4A7C15L);
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        return value == 0L ? 1L : value;
    }

    /** Neutral vertex encoding used by the oracle for texture-footprint reads. */
    private static int textureUvEncoding(GpuFormat format) {
        if (format == null || format.componentCount() != 2) return -1;
        return switch (format.componentType()) {
            case FLOAT_32 -> 1;
            case FLOAT_16 -> 2;
            default -> -1;
        };
    }

    private static SemanticVertexAttribute[] vertexAttributes(com.mojang.blaze3d.vertex.VertexFormat format) {
        if (format == null || format.getElements() == null || format.getElements().isEmpty()) {
            return new SemanticVertexAttribute[0];
        }
        SemanticVertexAttribute[] result = new SemanticVertexAttribute[format.getElements().size()];
        for (int index = 0; index < result.length; index++) {
            com.mojang.blaze3d.vertex.VertexFormatElement element = format.getElements().get(index);
            result[index] = new SemanticVertexAttribute(element.name(), element.offset(), element.format().name());
        }
        return result;
    }

    private static long packVertexFacts(int stride, int stepRate, int uvOffset, int uvFormat) {
        if ((stride & ~0xffff) != 0 || (stepRate & ~0xffff) != 0
                || (uvOffset < -1 || uvOffset > 0xfffe) || (uvFormat < -1 || uvFormat > 0xfffe)) {
            return -1L;
        }
        return (stride & 0xffffL) | ((stepRate & 0xffffL) << 16)
                | (((uvOffset + 1L) & 0xffffL) << 32) | (((uvFormat + 1L) & 0xffffL) << 48);
    }

    /**
     * CFR validates vertex buffers against the pipeline's declared vertex
     * format bindings. A pipeline with no vertex inputs is a valid draw path
     * (for example a shader driven by gl_VertexID), so the semantic package
     * must preserve that fact instead of requiring a synthetic buffer bind.
     */
    private static long requiredVertexMask(RenderPipeline pipeline) {
        com.mojang.blaze3d.vertex.VertexFormat[] bindings = pipeline.getVertexFormatBindings();
        if (bindings == null) return 0L;
        long mask = 0L;
        for (int slot = 0; slot < bindings.length && slot < Long.SIZE; slot++) {
            if (bindings[slot] != null) mask |= 1L << slot;
        }
        return mask;
    }

    private void generationFact(Object resource) {
        if (resource == null) return;
        // Texture views share the parent's storage and generation.  Publish
        // one witness for the canonical texture so the worker oracle cannot
        // observe a view generation that disagrees with the parent's latest
        // revision when a pass ends.
        Object canonical = resource;
        if (resource instanceof GpuTextureView view) {
            TextureViewFact fact = textureViews.get(view);
            if (fact != null && fact.texture() != null) canonical = fact.texture();
        }
        ResourceState value = state(canonical);
        long resourceId = id(canonical);
        if (!frameGenerationWitnesses.contains(resourceId, value.generation)
                && frameGenerationWitnesses.size() >= MAX_GENERATION_WITNESSES_PER_PACKAGE) {
            reject("package generation witness bound exceeded");
            return;
        }
        if (frameGenerationWitnesses.add(resourceId, value.generation)) {
            append(SemanticEventType.RESOURCE_GENERATION, resourceId, value.generation, 0L, 0L, null, null);
        }
    }

    /** Re-emits a historical buffer descriptor at first use in this package. */
    private void declareBuffer(GpuBuffer buffer) {
        if (buffer == null) return;
        long resourceId = id(buffer);
        if (!frameDeclaredResources.add(resourceId)) return;
        ResourceState value = state(buffer);
        long size = value.bufferSize > 0L ? value.bufferSize : buffer.size();
        if (size < 0L) {
            reject("buffer descriptor size is unavailable");
            return;
        }
        append(SemanticEventType.BUFFER_CREATE, resourceId, value.bufferUsage, size, 0L, null, null);
    }

    private static long shaderFingerprint(String[] names) {
        String[] copy = names.clone();
        java.util.Arrays.sort(copy);
        long value = 0x9E3779B97F4A7C15L;
        for (String name : copy) value = mix(value ^ (name == null ? 0L : name.hashCode()));
        return value == 0L ? 1L : value;
    }

    private static <K> boolean appendBoundedPending(Map<K, ArrayList<Integer>> pending, K key, int eventIndex) {
        ArrayList<Integer> events = pending.get(key);
        if (events == null) {
            if (pending.size() >= MAX_SEMANTIC_CACHE_ENTRIES) return false;
            events = new ArrayList<>();
            pending.put(key, events);
        }
        if (events.size() >= SemanticEventArena.MAX_EVENTS) return false;
        events.add(eventIndex);
        return true;
    }

    private static long mix(long value) {
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        return value ^ value >>> 31;
    }

    private long id(Object object) {
        if (object == null) return 0L;
        Long value = handles.get(object);
        if (value == null) {
            if (handles.size() >= MAX_LIVE_RESOURCE_ENTRIES) {
                reject("semantic handle bound exceeded");
                return 0L;
            }
            value = nextHandle++;
            handles.put(object, value);
        }
        return value;
    }

    private int append(SemanticEventType type, long a, long b, long c, long d, Object ref0, Object ref1) {
        if (HIGH_OBSERVATION) sourceRecorder.record(type, a, b, c, d, 0L, 0L, 0L, ref0, ref1);
        return arena.append(type, a, b, c, d, ref0, ref1);
    }

    private int append(SemanticEventType type, long a, long b, long c, long d, long e, long f, long g,
            Object ref0, Object ref1) {
        if (HIGH_OBSERVATION) sourceRecorder.record(type, a, b, c, d, e, f, g, ref0, ref1);
        return arena.append(type, a, b, c, d, e, f, g, ref0, ref1);
    }

    private int appendDirectDraw(long passId, int baseVertex, int firstIndex, int count,
            int indexType, int instanceCount, int firstInstance) {
        if (HIGH_OBSERVATION) {
            sourceRecorder.record(SemanticEventType.DIRECT_DRAW, passId, baseVertex, firstIndex, count,
                    indexType, instanceCount, firstInstance, null, null);
        }
        return arena.appendDirectDraw(passId, baseVertex, firstIndex, count, indexType,
                instanceCount, firstInstance);
    }

    private int appendDynamicUniform(long passId, long readableLength, long bufferId,
            long offset, long generation, Object name, Object state) {
        if (HIGH_OBSERVATION) {
            sourceRecorder.record(SemanticEventType.DYNAMIC_UNIFORM, passId, readableLength, 0L, 0L,
                    bufferId, offset, generation, name, state);
        }
        return arena.appendDynamicUniform(passId, readableLength, bufferId, offset, generation, name, state);
    }

    private void patchPipelineEvents(int programId, long fingerprint) {
        synchronized (eventLock) {
            ArrayList<Integer> events = pendingPipelineEvents.remove(programId);
            if (events == null) return;
            for (int event : events) arena.patchLong(event, 3, fingerprint);
            PipelineFact fact = linkedPipelineFact(programId);
            if (fact != null) for (int event : events) {
                arena.patchRef(event, 1, pipelineBindingFacts(fact));
            }
        }
    }

    private void patchPipelineEvents(RenderPipeline pipeline, int programId, long fingerprint) {
        synchronized (eventLock) {
            patchPipelineEvents(programId, fingerprint);
            ArrayList<Integer> events = pendingPipelineObjects.remove(pipeline);
            if (events == null) return;
            for (int event : events) arena.patchLong(event, 2, programId);
            for (int event : events) arena.patchLong(event, 3, fingerprint);
            PipelineFact fact = pipelineFacts.get(pipeline);
            for (int event : events) {
                arena.patchRef(event, 1, fact == null ? null : pipelineBindingFacts(fact));
            }
        }
    }

    private PipelineFact linkedPipelineFact(int programId) {
        for (PipelineFact fact : pipelineFacts.values()) if (fact.programId() == programId) return fact;
        return null;
    }

    /** Re-attempts interfaces whose GL callback arrived before shader sources. */
    private void resolvePendingShaderInterfaces() {
        if (pendingShaderInterfaces.isEmpty()) return;
        ArrayList<Integer> resolved = new ArrayList<>();
        for (Map.Entry<Integer, SemanticShaderInterface> entry : pendingShaderInterfaces.entrySet()) {
            if (resolveShaderInterface(entry.getKey(), entry.getValue()) != null) resolved.add(entry.getKey());
        }
        for (int programId : resolved) {
            SemanticShaderInterface value = pendingShaderInterfaces.remove(programId);
            if (value != null) shaderInterfaceLinked(programId, value);
        }
    }

    private void reject(String reason) {
        arena.reject(reason);
    }

    /** Do not let descriptor caches retain a closed native buffer or its leases. */
    private void clearBufferDescriptorCaches(Object resource) {
        if (!(resource instanceof GpuBuffer buffer)) return;
        uniformBufferResultCache.remove(buffer);
        // Slice-keyed caches are bounded and intentionally not scanned here:
        // entrySet().removeIf allocates an iterator entry for every live cache
        // item on every resource close, turning a cleanup path into a large
        // periodic GC source. A closed slice cannot legally be rebound, and a
        // new revision never matches the cached generation, so bounded stale
        // entries are harmless until deterministic capacity replacement.
    }

    private SemanticSourceWitness currentSourceWitness() {
        synchronized (eventLock) {
            SemanticSourceWitness.Recorder recorder = new SemanticSourceWitness.Recorder();
            arena.replay((type, a, b, c, d, e, f, g, ref0, ref1) ->
                    recorder.record(type, a, b, c, d, e, f, g, ref0, ref1));
            return recorder.snapshot();
        }
    }

    private void onCaptureThread() {
        Thread current = Thread.currentThread();
        if (captureThread == null) {
            captureThread = current;
        } else if (captureThread != current) {
            reject("G1 terminal events crossed capture threads");
        }
    }

    private record PendingFrame(long sequence, long submitIndex, SemanticEventArena.Frozen events) {
    }

    private record CompletedFrame(SemanticFramePackage packageValue, long retainedBytes) {
    }

    private static boolean reservePendingBytes(long bytes) {
        if (bytes <= 0L || bytes > MAX_PENDING_BYTES) return false;
        for (;;) {
            long current = INSTANCE.pendingBytes.get();
            if (current > MAX_PENDING_BYTES - bytes) return false;
            if (INSTANCE.pendingBytes.compareAndSet(current, current + bytes)) return true;
        }
    }

    private record BindingKey(long bufferId, long offset, long length, long generation, int bindingKind) {
    }

    private record CachedUniformResult(long length, long generation, Object value) {
    }

    private record CachedTextureInput(GpuSampler sampler, long generation, SemanticTextureInput input) {
    }

    /** Primitive per-pass state used to suppress redundant bind descriptors. */
    private static final class BindingDedupState {
        private static final int MAX_TRACKED_UNIFORM_BUFFERS = 32;
        private final long[] vertexBufferIds = new long[Long.SIZE];
        private final long[] vertexOffsets = new long[Long.SIZE];
        private final long[] vertexLengths = new long[Long.SIZE];
        private final long[] vertexGenerations = new long[Long.SIZE];
        private final long[] vertexFacts = new long[Long.SIZE];
        private final boolean[] vertexSeen = new boolean[Long.SIZE];
        private boolean indexSeen;
        private long indexBufferId;
        private long indexEncoding;
        private long indexSize;
        private long indexGeneration;
        private final String[] uniformBufferNames = new String[MAX_TRACKED_UNIFORM_BUFFERS];
        private final long[] uniformBufferIds = new long[MAX_TRACKED_UNIFORM_BUFFERS];
        private final long[] uniformOffsets = new long[MAX_TRACKED_UNIFORM_BUFFERS];
        private final long[] uniformLengths = new long[MAX_TRACKED_UNIFORM_BUFFERS];
        private final long[] uniformGenerations = new long[MAX_TRACKED_UNIFORM_BUFFERS];
        private final boolean[] uniformSeen = new boolean[MAX_TRACKED_UNIFORM_BUFFERS];
        private int uniformBufferCount;

        private void trackUniformBuffer(String name) {
            if (name == null || name.isBlank()) return;
            for (int index = 0; index < uniformBufferCount; index++) {
                if (name.equals(uniformBufferNames[index])) return;
            }
            if (uniformBufferCount < MAX_TRACKED_UNIFORM_BUFFERS) {
                uniformBufferNames[uniformBufferCount++] = name;
            }
        }

        private boolean uniformChanged(int index, long bufferId, long offset, long length,
                long generation) {
            if (index < 0 || index >= uniformBufferCount) return false;
            if (uniformSeen[index] && uniformBufferIds[index] == bufferId
                    && uniformOffsets[index] == offset && uniformLengths[index] == length
                    && uniformGenerations[index] == generation) return false;
            uniformSeen[index] = true;
            uniformBufferIds[index] = bufferId;
            uniformOffsets[index] = offset;
            uniformLengths[index] = length;
            uniformGenerations[index] = generation;
            return true;
        }

        private boolean vertexChanged(int slot, long bufferId, long offset, long length,
                long generation, long facts) {
            if (slot < 0 || slot >= vertexBufferIds.length) return true;
            if (vertexSeen[slot] && vertexBufferIds[slot] == bufferId && vertexOffsets[slot] == offset
                    && vertexLengths[slot] == length && vertexGenerations[slot] == generation
                    && vertexFacts[slot] == facts) return false;
            vertexSeen[slot] = true;
            vertexBufferIds[slot] = bufferId;
            vertexOffsets[slot] = offset;
            vertexLengths[slot] = length;
            vertexGenerations[slot] = generation;
            vertexFacts[slot] = facts;
            return true;
        }

        private boolean hasBoundVertex() {
            for (int slot = 0; slot < vertexSeen.length; slot++) {
                if (vertexSeen[slot] && vertexBufferIds[slot] > 0L) return true;
            }
            return false;
        }

        private boolean hasBoundVertexSlot(int slot) {
            return slot >= 0 && slot < vertexSeen.length && vertexSeen[slot]
                    && vertexBufferIds[slot] > 0L;
        }

        private boolean indexChanged(long bufferId, long encoding, long size, long generation) {
            if (indexSeen && indexBufferId == bufferId && indexEncoding == encoding
                    && indexSize == size && indexGeneration == generation) return false;
            indexSeen = true;
            indexBufferId = bufferId;
            indexEncoding = encoding;
            indexSize = size;
            indexGeneration = generation;
            return true;
        }
    }

    /**
     * Reuses immutable range descriptors across the short-lived
     * GpuBufferSlice wrappers emitted by CFR.  The key is entirely primitive,
     * so wrapper identity churn cannot turn a stable buffer revision into a
     * per-draw allocation stream.
     */
    private static final class PrimitiveRangeCache {
        private static final int CAPACITY = 1 << 17;
        private final long[] bufferIds = new long[CAPACITY];
        private final long[] offsets = new long[CAPACITY];
        private final long[] lengths = new long[CAPACITY];
        private final long[] generations = new long[CAPACITY];
        private final SemanticBufferRange[] values = new SemanticBufferRange[CAPACITY];

        private SemanticBufferRange get(long bufferId, long offset, long length, long generation) {
            int slot = slot(bufferId, offset, length, generation);
            return bufferIds[slot] == bufferId && offsets[slot] == offset && lengths[slot] == length
                    && generations[slot] == generation ? values[slot] : null;
        }

        private void put(long bufferId, long offset, long length, long generation,
                SemanticBufferRange value) {
            int slot = slot(bufferId, offset, length, generation);
            bufferIds[slot] = bufferId;
            offsets[slot] = offset;
            lengths[slot] = length;
            generations[slot] = generation;
            values[slot] = value;
        }

        private static int slot(long bufferId, long offset, long length, long generation) {
            long value = bufferId * 0x9E3779B97F4A7C15L ^ offset * 0xBF58476D1CE4E5B9L
                    ^ length * 0x94D049BB133111EBL ^ generation;
            value ^= value >>> 29;
            return (int)value & (CAPACITY - 1);
        }
    }

    /** Direct-mapped primitive cache; collisions replace an old descriptor without allocation. */
    private static final class PrimitiveOwnershipCache {
        private static final int CAPACITY = 1 << 16;
        private final long[] bufferIds = new long[CAPACITY];
        private final long[] offsets = new long[CAPACITY];
        private final long[] lengths = new long[CAPACITY];
        private final long[] generations = new long[CAPACITY];
        private final SemanticOwnershipBinding[] values = new SemanticOwnershipBinding[CAPACITY];

        private SemanticOwnershipBinding get(long bufferId, long offset, long length, long generation) {
            int slot = slot(bufferId, offset, length, generation);
            return bufferIds[slot] == bufferId && offsets[slot] == offset && lengths[slot] == length
                    && generations[slot] == generation ? values[slot] : null;
        }

        private void put(long bufferId, long offset, long length, long generation,
                SemanticOwnershipBinding value) {
            int slot = slot(bufferId, offset, length, generation);
            bufferIds[slot] = bufferId;
            offsets[slot] = offset;
            lengths[slot] = length;
            generations[slot] = generation;
            values[slot] = value;
        }

        private static int slot(long bufferId, long offset, long length, long generation) {
            long value = bufferId * 0x9E3779B97F4A7C15L ^ offset * 0xBF58476D1CE4E5B9L
                    ^ length * 0x94D049BB133111EBL ^ generation;
            value ^= value >>> 29;
            return (int)value & (CAPACITY - 1);
        }
    }

    /** Primitive generation witness set reused for every package. */
    private static final class GenerationWitnessSet {
        private long[] resourceIds = new long[128];
        private long[] generations = new long[128];
        private int size;

        private int size() { return size; }

        private boolean contains(long resourceId, long generation) {
            if (resourceId <= 0L) return false;
            int slot = slot(resourceId, generation, resourceIds.length);
            while (resourceIds[slot] != 0L) {
                if (resourceIds[slot] == resourceId && generations[slot] == generation) return true;
                slot = (slot + 1) & (resourceIds.length - 1);
            }
            return false;
        }

        private boolean add(long resourceId, long generation) {
            if (resourceId <= 0L) return false;
            if ((size + 1) * 10 >= resourceIds.length * 7) grow();
            int slot = slot(resourceId, generation, resourceIds.length);
            while (resourceIds[slot] != 0L) {
                if (resourceIds[slot] == resourceId && generations[slot] == generation) return false;
                slot = (slot + 1) & (resourceIds.length - 1);
            }
            resourceIds[slot] = resourceId;
            generations[slot] = generation;
            size++;
            return true;
        }

        private void clear() {
            java.util.Arrays.fill(resourceIds, 0L);
            java.util.Arrays.fill(generations, 0L);
            size = 0;
        }

        private void grow() {
            if (resourceIds.length >= MAX_GENERATION_WITNESSES_PER_PACKAGE * 2) {
                throw new IllegalStateException("generation witness table limit exceeded");
            }
            long[] oldResources = resourceIds;
            long[] oldGenerations = generations;
            resourceIds = new long[oldResources.length << 1];
            generations = new long[oldGenerations.length << 1];
            for (int index = 0; index < oldResources.length; index++) {
                if (oldResources[index] == 0L) continue;
                int slot = slot(oldResources[index], oldGenerations[index], resourceIds.length);
                while (resourceIds[slot] != 0L) slot = (slot + 1) & (resourceIds.length - 1);
                resourceIds[slot] = oldResources[index];
                generations[slot] = oldGenerations[index];
            }
        }

        private static int slot(long resourceId, long generation, int capacity) {
            long value = resourceId * 0x9E3779B97F4A7C15L ^ generation;
            value ^= value >>> 33;
            value *= 0xff51afd7ed558ccdL;
            value ^= value >>> 33;
            return (int)value & (capacity - 1);
        }
    }

    private static final class ResourceState {
        private final NativeReadLease.State leaseState = new NativeReadLease.State();
        private boolean known;
        private int bufferUsage;
        private long bufferSize;
        private long generation;
        private NativeReadLease contentLease;
        private long contentOffset;
        private long contentFingerprint;
        private long pendingWriteDigest;
        private long pendingWriteCount;
        private long writeDigest;
        private long writeCount;
        private final ArrayList<OwnedSegment> ownedSegments = new ArrayList<>(4);
        private long ownedMinOffset = Long.MAX_VALUE;
        private long ownedMaxEnd = Long.MIN_VALUE;
        private final Map<BindingKey, SemanticOwnedRange[]> witnessCache = new HashMap<>();
        private final Map<Long, NativeReadLease> promotedSegments = new HashMap<>();
        private int textureWidth;
        private int textureHeight;
        private int textureDepthOrLayers;
        private int textureMipLevels;
        private SemanticTextureDescription textureDescription;
        private boolean textureContentComplete;
        private boolean textureCoverageOverflow;
        private boolean ownershipOverflow;
        private String ownershipOverflowReason;
        private SemanticOwnershipSnapshot ownershipSnapshot;
        private final ArrayList<TextureSegment> textureSegments = new ArrayList<>(4);
        private final Map<Long, Boolean> textureCompleteSubresources = new HashMap<>();
        private int pendingX;
        private int pendingY;
        private int pendingWidth;
        private int pendingHeight;
    }

    /**
     * Mutable ledger entry.  Generation changes on a disjoint write do not
     * change the leased byte interval, so mutating that scalar avoids cloning
     * every resident segment.  SemanticOwnedRange snapshots copy the current
     * values before they enter an immutable package.
     */
    private static final class OwnedSegment {
        private long offset;
        private long length;
        private long generation;
        private final NativeReadLease lease;

        private OwnedSegment(long offset, long length, long generation, NativeReadLease lease) {
            this.offset = offset;
            this.length = length;
            this.generation = generation;
            this.lease = lease;
        }
    }

    private record TextureSegment(int mip, int layer, int x, int y, int width, int height,
            NativeReadLease lease) {
    }

    private record TextureViewFact(GpuTexture texture, int baseMipLevel, int mipLevels) {
    }

    private record SamplerFact(AddressMode addressModeU, AddressMode addressModeV,
            FilterMode minFilter, FilterMode magFilter) {
        private int filterEncoding() {
            if (minFilter == FilterMode.NEAREST && magFilter == FilterMode.NEAREST) return 1;
            if (minFilter == FilterMode.NEAREST || magFilter == FilterMode.NEAREST
                    || minFilter == FilterMode.LINEAR || magFilter == FilterMode.LINEAR) return 2;
            return 0;
        }

        private int addressEncodingU() {
            return addressModeU == AddressMode.REPEAT ? 1 : addressModeU == AddressMode.CLAMP_TO_EDGE ? 2 : 0;
        }

        private int addressEncodingV() {
            return addressModeV == AddressMode.REPEAT ? 1 : addressModeV == AddressMode.CLAMP_TO_EDGE ? 2 : 0;
        }
    }

    private record PipelineFact(int programId, String vertexSource, String fragmentSource,
            SemanticPipelineFacts facts) {
    }
}
