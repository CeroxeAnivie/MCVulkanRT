package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.GpuQueryPool;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ArrayList;
import java.util.OptionalDouble;
import java.util.Set;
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
import top.ceroxe.mcvulkanrt.semantic.BorrowedByteWindow;
import top.ceroxe.mcvulkanrt.semantic.ContentPromotion;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticBufferSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticLedger;
import top.ceroxe.mcvulkanrt.semantic.SemanticCommandReducer;
import top.ceroxe.mcvulkanrt.semantic.SemanticCommandSink;
import top.ceroxe.mcvulkanrt.semantic.SemanticReplayOracle;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticStateCatalog;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureRegion;
import top.ceroxe.mcvulkanrt.semantic.SynchronousSemanticStream;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;
import top.ceroxe.mcvulkanrt.pipeline.SemanticPackageIngress;

/**
 * Inline adapter from Minecraft's borrowed terminal commands to generic render semantics.
 * It never stores a source buffer or a command packet; every borrowed byte view is closed
 * before the originating OpenGL callback can return.
 */
public final class SemanticSubmissionAdapter implements BorrowedSubmissionObserver {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/Semantics");
    private static final int DEFAULT_MAXIMUM_RESOURCES = 262_144;
    private static final int DEFAULT_MAXIMUM_PIPELINES = 8_192;
    private static final int DEFAULT_MAXIMUM_NAMED_BINDINGS = 256;
    // A fresh fully visible terrain scene legitimately exceeds 1 GiB of distinct live GPU content.
    // This remains a finite guardrail; callers can lower or raise it explicitly for diagnostics.
    private static final long DEFAULT_MAXIMUM_OWNED_BYTES = 2L << 30;
    private static final long DEFAULT_MAXIMUM_TRACE_BYTES = 64L << 20;
    /** Large mapped commits are promoted on demand at the exact binding range. */
    private static final long RANGE_ON_DEMAND_COMMIT_THRESHOLD = 64L * 1024L;
    /** Large persistent writes are detached once at the callback boundary and promoted by ingress. */
    private static final long ORDINARY_DEFERRED_PAYLOAD_THRESHOLD = 4L * 1024L;
    private static final boolean VERIFY_FULL_DRAW_STATE =
            Boolean.getBoolean("mcvulkanrt.capture.verifyBindingState");
    private static final boolean HIGH_OBSERVATION =
            Boolean.getBoolean("mcvulkanrt.semantic.audit");

    private final IdentityResourceTable resources;
    private final OwnedSemanticAssets assets;
    private final SemanticStateCatalog stateCatalog;
    private final SemanticLedger ledger;
    private final SemanticReplayOracle oracle;
    private final int maximumPipelines;
    private final Map<RenderPipeline, PipelineState> pipelines = new IdentityHashMap<>();
    private final PipelineExecutableCatalog executables;
    private final Set<SemanticResourceId> observedUniformBuffers = new HashSet<>();
    private final Map<SemanticContentSlice, Long> uniformOwnershipChecked = new HashMap<>();
    private final Map<SemanticContentSlice, Long> bufferRangeOwnershipChecked = new HashMap<>();
    private final Set<SemanticResourceId> observedBufferRegistrations = new HashSet<>();
    private final Set<SemanticResourceId> observedBufferBindings = new HashSet<>();
    private final Map<SemanticResourceId, Long> bufferWriteObservations = new java.util.HashMap<>();
    private final Set<SemanticResourceId> observedTextureBindings = new HashSet<>();
    private final Map<SemanticResourceId, Long> textureWriteObservations = new java.util.HashMap<>();
    private SemanticPackageIngress packageIngress;
    private final Map<Integer, PhysicalVertexBinding> physicalVertexBindings = new HashMap<>();
    private PhysicalIndexBinding physicalIndexBinding;
    private PipelineState activePipeline;
    private byte[] indexScratchBytes = new byte[0];
    private ByteBuffer indexScratch = ByteBuffer.allocate(0).order(ByteOrder.nativeOrder());
    private long uniformBindingObservations;
    private long physicalRenderPasses;
    private long physicalDirectDraws;
    private long physicalMultiDraws;
    private long physicalIndirectDraws;
    private long physicalPresents;
    private long physicalSubmits;
    private long physicalFenceWaits;
    private long physicalBufferWrites;
    private long physicalBufferCopies;
    private boolean terminalStateReported;

    /** The production ingress is the only reducer. */
    private SemanticCommandReducer semanticReducer() {
        SemanticPackageIngress ingress = packageIngress;
        if (ingress == null) {
            throw new IllegalStateException("semantic package ingress must be attached before capture");
        }
        return ingress;
    }

    /**
     * Descriptors are tiny immutable facts and are reserved before publication so a mapped
     * callback cannot race the worker's registration slot.  Payload bytes and all reducer work
     * remain on the bounded worker ingress.
     */
    private void publishResource(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        assets.reserveForIngress(id, descriptor);
        semanticReducer().registerResource(id, descriptor);
    }

    public SemanticSubmissionAdapter() {
        int maximumResources = positiveIntegerProperty(
                "mcvulkanrt.semantic.maximumResources", DEFAULT_MAXIMUM_RESOURCES);
        maximumPipelines = positiveIntegerProperty(
                "mcvulkanrt.semantic.maximumPipelines", DEFAULT_MAXIMUM_PIPELINES);
        int maximumNamedBindings = positiveIntegerProperty(
                "mcvulkanrt.semantic.maximumNamedBindings", DEFAULT_MAXIMUM_NAMED_BINDINGS);
        long maximumOwnedBytes = nonNegativeLongProperty(
                "mcvulkanrt.semantic.maximumOwnedBytes", DEFAULT_MAXIMUM_OWNED_BYTES);
        Path tracePath = optionalPathProperty("mcvulkanrt.semantic.tracePath");
        long maximumTraceBytes = positiveLongProperty(
                "mcvulkanrt.semantic.maximumTraceBytes", DEFAULT_MAXIMUM_TRACE_BYTES);
        resources = new IdentityResourceTable(maximumResources);
        assets = new OwnedSemanticAssets(maximumResources, maximumOwnedBytes);
        stateCatalog = new SemanticStateCatalog(maximumPipelines);
        ledger = new SemanticLedger();
        oracle = tracePath == null
                ? new SemanticReplayOracle(maximumResources, maximumNamedBindings, VERIFY_FULL_DRAW_STATE)
                : new SemanticReplayOracle(maximumResources, maximumNamedBindings, tracePath, maximumTraceBytes);
        executables = new PipelineExecutableCatalog(maximumPipelines);
    }

    /** Returns the sole persistent semantic asset store used by this capture stream. */
    public OwnedSemanticAssets assets() {
        return assets;
    }

    /** Worker-side scalar telemetry sink; it never receives callbacks on the Render thread. */
    public SemanticLedger workerMetricsSink() {
        return ledger;
    }

    /**
     * Returns the replay oracle for the worker ingress.  When the production ingress is active,
     * the oracle must consume the same reduced command stream as the package; keeping a second
     * Render-thread oracle would both duplicate work and leave its submission seal out of order.
     */
    public SemanticCommandSink workerReplayOracleSink() {
        return oracle;
    }

    /** Called by the ingress worker after SUBMITTED and its submission-tail barrier. */
    public void sealWorkerReplayTrace() {
        oracle.sealCompletedSubmissionTrace();
    }

    /**
     * Emits a bounded aggregate after the worker has reduced a terminal submission.
     *
     * <p>The first worker submission is important even in ordinary mode: the Render-thread
     * callback can publish the submit before the worker has reduced the queued draw slots, so a
     * report made from that callback is legitimately still all zeroes.  Publishing one scalar
     * snapshot after the worker's first reduction gives the smoke gate a real production-path
     * observation without enabling replay, event logging, or per-command allocation.</p>
     */
    public void reportWorkerSubmission() {
        long submissions = ledger.submissions();
        if (submissions == 1L || (submissions & 255L) == 0L) reportState();
    }

    /**
     * Attaches the sole worker-owned package ingress before Minecraft submits its first physical
     * command. There is no synchronous producer fallback: allowing one would reintroduce a
     * second reducer and make ordinary and diagnostic modes observe different ownership paths.
     */
    public void attachSink(SemanticCommandSink sink) {
        SemanticCommandSink checked = Objects.requireNonNull(sink, "sink");
        if (checked instanceof SemanticPackageIngress ingress) {
            if (packageIngress != null && packageIngress != ingress) {
                throw new IllegalStateException("semantic adapter already has a different package ingress");
            }
            packageIngress = ingress;
            // The ingress owns the production reducer. Attaching it to the old synchronous
            // stream would reintroduce a second Render-thread reducer and duplicate every fact.
            return;
        }
        throw new IllegalArgumentException("only the worker-owned SemanticPackageIngress may be attached");
    }

    @Override
    public void bufferCreated(GpuBuffer buffer, int usage, long size, ByteBuffer initialData) {
        SemanticResourceId id = resources.addBuffer(buffer, size);
        publishResource(id, new SemanticResourceDescriptor.Buffer(Integer.toUnsignedLong(usage), size));
        observeBufferRegistration(id, size, usage, "buffer", false,
                initialData == null ? 0 : initialData.remaining());
        if (initialData != null) {
            if (HIGH_OBSERVATION) {
                LOGGER.info("G2 initial buffer payload queued resource={} length={} mapped={}",
                        id.value(), initialData.remaining(), BorrowedCaptureRuntime.borrowedMappedMemory(buffer) != null);
            }
            observeBufferBytes(buffer, 0L, initialData);
        }
    }

    @Override
    public void textureCreated(GpuTexture texture, int usage, GpuFormat format, int width, int height,
            int depthOrLayers, int mipLevels) {
        SemanticResourceId id = resources.add(texture);
        publishResource(id, MinecraftSemanticMappings.textureDescriptor(
                usage, format, width, height, depthOrLayers, mipLevels));
        if (HIGH_OBSERVATION) {
            LOGGER.info("G2 texture registered resource={} usage={} format={} width={} height={} depthOrLayers={} mips={}",
                    id.value(), Integer.toUnsignedLong(usage), format, width, height, depthOrLayers, mipLevels);
        }
    }

    @Override
    public void textureViewCreated(GpuTextureView view, GpuTexture texture, int baseMipLevel, int mipLevels) {
        SemanticResourceId id = resources.add(view);
        SemanticResourceId textureId = resources.require(texture);
        publishResource(id, MinecraftSemanticMappings.textureViewDescriptor(texture, baseMipLevel, mipLevels,
                textureId));
        if (HIGH_OBSERVATION) {
            LOGGER.info("G2 texture view registered resource={} texture={} baseMip={} mips={}",
                    id.value(), textureId.value(), baseMipLevel, mipLevels);
        }
    }

    @Override
    public void samplerCreated(GpuSampler sampler, AddressMode addressModeU, AddressMode addressModeV,
            FilterMode minFilter, FilterMode magFilter, int maxAnisotropy, OptionalDouble maxLod) {
        SemanticResourceId id = resources.add(sampler);
        publishResource(id, MinecraftSemanticMappings.samplerDescriptor(addressModeU, addressModeV,
                minFilter, magFilter, maxAnisotropy, maxLod));
    }

    @Override
    public void queryPoolCreated(GpuQueryPool pool, int size) {
        SemanticResourceId id = resources.add(pool);
        publishResource(id, new SemanticResourceDescriptor.QueryPool(size));
    }

    @Override
    public void transientSliceAllocated(GpuBufferSlice slice, boolean cpuMapped) {
        GpuBuffer buffer = slice.buffer();
        SemanticResourceId id = resources.addTransientBuffer(buffer, slice.offset(), slice.length());
        publishResource(id, new SemanticResourceDescriptor.Buffer(
                Integer.toUnsignedLong(buffer.usage()), slice.length()));
        observeLargeBufferRegistration(id, slice.length(), buffer.usage(), "transient-slice", cpuMapped);
        semanticReducer().observeTransientSlice(id, 0L, slice.length(), cpuMapped);
    }

    @Override
    public void transientBackingCreated(GpuBuffer buffer, int usage, long size) {
        SemanticResourceId id = resources.addTransientBacking(buffer, size);
        publishResource(id, new SemanticResourceDescriptor.Buffer(
                Integer.toUnsignedLong(usage), size));
        observeLargeBufferRegistration(id, size, usage, "transient-backing", false);
    }

    @Override
    public void transientUploaded(List<ByteBuffer> sources, GpuBufferSlice destination,
            List<GpuBufferSlice> destinations, long alignment) {
        if (destination != null) {
            long relativeOffset = 0L;
            for (ByteBuffer source : sources) {
                long length = source.remaining();
                if (relativeOffset > destination.length() - length) {
                    throw new IllegalStateException("Transient upload exceeds its aggregate destination");
                }
                logBufferWrite(destination.buffer(), "transient-upload",
                        bufferOffset(destination, relativeOffset, length), length);
                observeBufferBytes(destination.buffer(), bufferOffset(destination, relativeOffset, length), source);
                relativeOffset = roundUp(Math.addExact(relativeOffset, length), alignment);
            }
            return;
        }
        for (int i = 0; i < sources.size(); ++i) {
            GpuBufferSlice target = destinations.get(i);
            if (sources.get(i).remaining() > target.length()) {
                throw new IllegalStateException("Transient upload exceeds its destination slice");
            }
            logBufferWrite(target.buffer(), "transient-upload", target.offset(), sources.get(i).remaining());
            observeBufferBytes(target.buffer(), bufferOffset(target, 0L, sources.get(i).remaining()),
                    sources.get(i));
        }
    }

    @Override
    public void resourceClosed(Object resource, CaptureResourceKind kind) {
        if (kind == CaptureResourceKind.ENCODER || kind == CaptureResourceKind.DEVICE) {
            throw new IllegalStateException("Command owner was reported as a persistent resource");
        }
        SemanticResourceId id = resources.require(resource);
        semanticReducer().closeResource(id);
        if (HIGH_OBSERVATION) {
            logPhysical("resource-close", "resource=" + id.value() + " kind=" + kind, 0L, true);
        }
        // Remove the identity only after the semantic close has succeeded. If
        // the stream rejects a close while a resource is still referenced, a
        // later real close callback can still reconcile both ownership tables.
        resources.remove(resource);
    }

    @Override
    public void mappedBufferCommitted(GpuBufferSlice slice, ByteBuffer data) {
        if (data.remaining() > slice.length()) {
            throw new IllegalStateException("Mapped commit exceeds its buffer slice");
        }
        logBufferWrite(slice.buffer(), "mapped", slice.offset(), data.remaining());
        if (data.remaining() > RANGE_ON_DEMAND_COMMIT_THRESHOLD) {
            // DynamicUniformStorage commonly commits a large backing mapping while the draw only
            // consumes a small slice. The backing mapping remains available through the borrowed
            // buffer view; promote only the exact uniform/vertex range at bind time. The previous
            // implementation skipped the promotion but also left old owned pages marked known,
            // allowing a later copy to read stale bytes from the preceding mapping revision. A
            // zero-copy semantic invalidation closes that hole; a later binding/copy must promote
            // the exact current range or the package rejects it.
            if (HIGH_OBSERVATION) {
                LOGGER.info("G2 mapped commit deferred-to-range buffer={} offset={} bytes={} threshold={}",
                        resources.require(slice.buffer()).value(), slice.offset(), data.remaining(),
                        RANGE_ON_DEMAND_COMMIT_THRESHOLD);
            }
            SemanticResourceId resource = resources.require(slice.buffer());
            long logicalOffset = bufferOffset(slice, 0L, data.remaining());
            // A large mapped commit is a dirty-range fact, not proof that the entire backing
            // mapping was written. Invalidate that exact logical range and let subsequent draw
            // or uniform bindings enqueue only the bytes they actually address. Falling back to
            // a detached copy of an ambiguous 128 MiB mapping recreates the original memory/FPS
            // failure, while exact draw-range promotion remains fail-closed for unknown bytes.
            semanticReducer().markExternallyModified(new SemanticContentSlice(resource, 0, logicalOffset,
                    data.remaining()));
            return;
        }
        observeBufferBytes(slice.buffer(), bufferOffset(slice, 0L, data.remaining()), data, true);
    }

    @Override
    public void renderPassCreated(RenderPassDescriptor descriptor, BorrowedRenderPassView pass) {
        physicalVertexBindings.clear();
        physicalIndexBinding = null;
        activePipeline = null;
        long observation = HIGH_OBSERVATION ? ++physicalRenderPasses : 0L;
        if (HIGH_OBSERVATION) {
            logPhysical("render-pass-begin", "pass=" + descriptor, observation, false);
        }
        semanticReducer().beginRenderPass(MinecraftSemanticMappings.renderPass(descriptor, resources));
        // GlRenderPass inherits the encoder's default scissor during
        // construction. No enable/disable callback is emitted when that
        // inherited state is already final, so it must enter the semantic stream with the pass.
        semanticReducer().setScissor(pass.mcvulkanrt$scissorEnabled(), pass.mcvulkanrt$scissorX(),
                pass.mcvulkanrt$scissorY(), pass.mcvulkanrt$scissorWidth(), pass.mcvulkanrt$scissorHeight());
    }

    @Override
    public void renderPassEnded() {
        semanticReducer().endRenderPass();
        physicalVertexBindings.clear();
        physicalIndexBinding = null;
        activePipeline = null;
        if (HIGH_OBSERVATION) logPhysical("render-pass-end", "", physicalRenderPasses, true);
    }

    @Override
    public void shaderExecutablePrepared(Identifier shader, ShaderType type, ShaderDefines defines, String source) {
        executables.shaderExecutablePrepared(shader, type, defines, source);
    }

    @Override
    public void pipelineExecutablePrepared(RenderPipeline pipeline, int programId) {
        executables.pipelineExecutablePrepared(pipeline, programId);
        pipelines.remove(pipeline);
    }

    @Override
    public void pipelineCacheCleared() {
        // This is the same lifecycle boundary that destroys Minecraft's GL
        // programs and shaders. Retaining semantic counterparts beyond it
        // would both misrepresent a resource reload and consume bounded slots.
        pipelines.clear();
        executables.clear();
        stateCatalog.clear();
    }

    @Override
    public void pipelineBound(BorrowedRenderPassView pass, RenderPipeline pipeline) {
        activePipeline = pipeline(pipeline);
        semanticReducer().bindPipeline(activePipeline);
    }

    @Override
    public void textureBound(BorrowedRenderPassView pass, String name, GpuTextureView textureView,
            GpuSampler sampler) {
        if (textureView == null || sampler == null) {
            if (textureView != null || sampler != null) {
                throw new IllegalStateException("Texture and sampler binding nullability differs");
            }
            semanticReducer().unbindTexture(name);
            return;
        }
        SemanticResourceId view = resources.require(textureView);
        SemanticResourceId samplerId = resources.require(sampler);
        if (HIGH_OBSERVATION && observedTextureBindings.add(view)) {
            LOGGER.info("G2 texture bound view={} sampler={} name={}", view.value(), samplerId.value(), name);
        }
        semanticReducer().bindTexture(name, view, samplerId);
    }

    @Override
    public void uniformBufferBound(BorrowedRenderPassView pass, String name, GpuBuffer value) {
        SemanticResourceId resource = ensureUniformBufferOwned(name, value, 0L, value.size());
        long length = resources.bufferSize(value);
        semanticReducer().bindUniform(name, resource, 0L, length);
    }

    @Override
    public void uniformSliceBound(BorrowedRenderPassView pass, String name, GpuBufferSlice value) {
        bindUniform(name, value);
    }

    @Override
    public void vertexBufferBound(BorrowedRenderPassView pass, int slot, GpuBufferSlice value) {
        if (value == null) {
            physicalVertexBindings.remove(slot);
            semanticReducer().unbindVertexBuffer(slot);
        } else {
            // A vertex binding names an addressable backing allocation, not the bytes consumed
            // by every future draw. Promoting or rejecting the whole binding here turns sparse
            // dynamic buffers into false failures and recreates the exact large-buffer bug the
            // package range validator is designed to prevent. Ownership is established later
            // from the draw's actual vertex/index access range.
            long logicalOffset = bufferOffset(value, 0L, value.length());
            observeBufferBinding("vertex", value.buffer(), logicalOffset, value.length());
            physicalVertexBindings.put(slot, new PhysicalVertexBinding(value.buffer(), logicalOffset, value.length()));
            semanticReducer().bindVertexBuffer(slot, resources.require(value.buffer()), logicalOffset,
                    value.length());
        }
    }

    @Override
    public void indexBufferBound(BorrowedRenderPassView pass, GpuBuffer value, IndexType indexType) {
        SemanticDrawState.IndexEncoding encoding = indexEncoding(indexType);
        if (value == null) {
            physicalIndexBinding = null;
            semanticReducer().unbindIndexBuffer(encoding);
        } else {
            physicalIndexBinding = new PhysicalIndexBinding(value, encoding);
            observeBufferBinding("index", value, 0L, value.size());
            semanticReducer().bindIndexBuffer(resources.require(value), encoding);
        }
    }

    @Override
    public void scissorChanged(BorrowedRenderPassView pass, boolean enabled, int x, int y, int width,
            int height) {
        semanticReducer().setScissor(enabled, x, y, width, height);
    }

    @Override
    public void clearColor(GpuTexture texture, Vector4fc color) {
        SemanticTextureRegion region = MinecraftSemanticMappings.fullTexture(texture, resources);
        observeTextureWrite(region.texture(), "clear-color", region);
        semanticReducer().clearColor(region, color.x(), color.y(), color.z(), color.w());
    }

    @Override
    public void clearColorAndDepth(GpuTexture colorTexture, Vector4fc color, GpuTexture depthTexture,
            double depth, boolean regional, int x, int y, int width, int height) {
        SemanticTextureRegion colorRegion = regional
                ? MinecraftSemanticMappings.textureMipLayers(colorTexture, 0, x, y, width, height, resources)
                : MinecraftSemanticMappings.fullTexture(colorTexture, resources);
        SemanticTextureRegion depthRegion = regional
                ? MinecraftSemanticMappings.textureMipLayers(depthTexture, 0, x, y, width, height, resources)
                : MinecraftSemanticMappings.fullTexture(depthTexture, resources);
        observeTextureWrite(colorRegion.texture(), "clear-color-depth-color", colorRegion);
        observeTextureWrite(depthRegion.texture(), "clear-color-depth-depth", depthRegion);
        semanticReducer().clearColorAndDepth(colorRegion, color.x(), color.y(), color.z(), color.w(), depthRegion, depth,
                regional, x, y, width, height);
    }

    @Override
    public void clearDepth(GpuTexture texture, double depth) {
        SemanticTextureRegion region = MinecraftSemanticMappings.fullTexture(texture, resources);
        observeTextureWrite(region.texture(), "clear-depth", region);
        semanticReducer().clearDepth(region, depth);
    }

    @Override
    public void bufferWritten(GpuBufferSlice destination, ByteBuffer source) {
        long observation = HIGH_OBSERVATION ? ++physicalBufferWrites : 0L;
        if (HIGH_OBSERVATION) {
            SemanticResourceId resource = resources.require(destination.buffer());
            logPhysical("buffer-write", "resource=" + resource.value() + " offset=" + destination.offset()
                    + " length=" + source.remaining() + " bufferSize=" + resources.bufferSize(destination.buffer()),
                    observation, false);
        }
        logBufferWrite(destination.buffer(), "write", destination.offset(), source.remaining());
        observeBufferBytes(destination.buffer(), bufferOffset(destination, 0L, source.remaining()), source);
    }

    @Override
    public void bufferCopied(GpuBufferSlice source, ByteBuffer sourceMappedMemory, GpuBufferSlice destination) {
        long observation = HIGH_OBSERVATION ? ++physicalBufferCopies : 0L;
        if (HIGH_OBSERVATION) {
            SemanticResourceId sourceResource = resources.require(source.buffer());
            SemanticResourceId destinationResource = resources.require(destination.buffer());
            logPhysical("buffer-copy", "source=" + sourceResource.value() + " sourceOffset=" + source.offset()
                    + " destination=" + destinationResource.value() + " destinationOffset=" + destination.offset()
                    + " length=" + source.length() + " sourceMapped=" + (sourceMappedMemory != null),
                    observation, false);
        }
        SemanticContentSlice sourceSlice = contentSlice(source, source.length());
        SemanticContentSlice destinationSlice = contentSlice(destination, source.length());
        ByteBuffer mappedSource = mappedSourceRange(source, sourceMappedMemory);
        if (mappedSource != null) {
            try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(mappedSource)) {
                semanticReducer().copyFromBorrowedSource(sourceSlice, borrowed, destinationSlice);
            }
            return;
        }
        // No producer-side ownership probe is allowed here. The worker applies a known source
        // copy when available, otherwise records an unknown-source rejection for package seal.
        semanticReducer().copy(sourceSlice, destinationSlice);
    }

    @Override
    public void textureWritten(GpuTexture destination, ByteBuffer source, int mipLevel, int depthOrLayer,
            int destinationX, int destinationY, int width, int height) {
        textureWritten(destination, source, mipLevel, depthOrLayer, destinationX, destinationY, width, height, "write");
    }

    @Override
    public void textureWrittenFromNativeImage(GpuTexture destination, ByteBuffer source, int mipLevel,
            int depthOrLayer, int destinationX, int destinationY, int width, int height) {
        textureWritten(destination, source, mipLevel, depthOrLayer, destinationX, destinationY, width, height,
                "native-image");
    }

    private void textureWritten(GpuTexture destination, ByteBuffer source, int mipLevel, int depthOrLayer,
            int destinationX, int destinationY, int width, int height, String sourceKind) {
        SemanticTextureRegion region = MinecraftSemanticMappings.textureRegion(destination, mipLevel, depthOrLayer,
                destinationX, destinationY, width, height, resources);
        observeTextureWrite(region.texture(), sourceKind, region);
        observeTextureBytes(destination, region, source);
    }

    @Override
    public void bufferCopiedToTexture(GpuBufferSlice source, int sourceX, int sourceY, int sourceWidth,
            int sourceHeight, GpuTexture destination, int destinationX, int destinationY, int copyWidth,
            int copyHeight, int mipLevel, int arrayLayer) {
        SemanticTextureRegion destinationRegion = MinecraftSemanticMappings.textureRegion(destination, mipLevel,
                arrayLayer, destinationX, destinationY, copyWidth, copyHeight, resources);
        if (HIGH_OBSERVATION) {
            SemanticResourceId sourceResource = resources.require(source.buffer());
            LOGGER.info("G2 buffer-to-texture source={} sourceOffset={} sourceLength={} sourceGrid={}x{} "
                            + "sourceXY={}x{} destination={} destinationRegion={}x{}@{}:{} mip={} layer={}",
                    sourceResource.value(), source.offset(), source.length(), sourceWidth, sourceHeight,
                    sourceX, sourceY, destinationRegion.texture().value(), destinationRegion.width(),
                    destinationRegion.height(), destinationRegion.x(), destinationRegion.y(), mipLevel, arrayLayer);
        }
        observeTextureWrite(destinationRegion.texture(), "buffer-copy", destinationRegion);
        semanticReducer().copyBufferToTexture(bufferSlice(source), sourceX, sourceY, sourceWidth, sourceHeight,
                destinationRegion);
    }

    @Override
    public void textureCopiedToBuffer(GpuTexture source, GpuBuffer destination, long offset, Runnable callback,
            int mipLevel, int x, int y, int width, int height) {
        SemanticTextureRegion sourceRegion = MinecraftSemanticMappings.textureRegion(source, mipLevel, 0,
                x, y, width, height, resources);
        long byteLength = Math.multiplyExact(Math.multiplyExact((long)width, height),
                MinecraftSemanticMappings.format(source.getFormat()).byteSize());
        semanticReducer().copyTextureToBuffer(sourceRegion,
                new SemanticBufferSlice(resources.require(destination),
                        resources.bufferOffset(destination, offset, byteLength), byteLength));
    }

    @Override
    public void textureCopied(GpuTexture source, GpuTexture destination, int mipLevel, int destinationX,
            int destinationY, int sourceX, int sourceY, int width, int height) {
        SemanticTextureRegion sourceRegion = MinecraftSemanticMappings.textureRegion(source, mipLevel, 0,
                sourceX, sourceY, width, height, resources);
        SemanticTextureRegion destinationRegion = MinecraftSemanticMappings.textureRegion(destination, mipLevel, 0,
                destinationX, destinationY, width, height, resources);
        semanticReducer().copyTexture(sourceRegion, destinationRegion);
    }

    @Override
    public void dynamicUniformBound(BorrowedRenderPassView pass, String name, GpuBufferSlice value) {
        long offset = bufferOffset(value, 0L, value.length());
        SemanticResourceId resource = ensureUniformBufferOwned(name, value.buffer(), offset, value.length());
        semanticReducer().bindDynamicUniform(name, resource, offset,
                value.length());
    }

    @Override
    public void directDraw(BorrowedRenderPassView pass, int baseVertex, int firstIndex, int count,
            IndexType indexType, int instanceCount, int firstInstance) {
        long observation = HIGH_OBSERVATION ? ++physicalDirectDraws : 0L;
        if (HIGH_OBSERVATION) {
            logPhysical("direct-draw", "baseVertex=" + baseVertex + " firstIndex=" + firstIndex
                    + " count=" + count + " instances=" + instanceCount + " indexed=" + (indexType != null),
                    observation, false);
        }
        boolean indexed = indexType != null;
        // Ownership is derived from the exact draw access, not from the whole bound
        // allocation.  This call is intentionally before the reducer command so the
        // worker sees the index/vertex leases in the same order as the draw fact.
        promoteDrawInputRanges(indexed ? baseVertex : 0, indexed ? firstIndex : baseVertex,
                count, instanceCount, firstInstance, indexed,
                indexed ? indexEncoding(indexType) : null);
        semanticReducer().draw(indexed ? baseVertex : 0, indexed ? firstIndex : baseVertex, count, instanceCount,
                firstInstance, indexed, indexed ? indexEncoding(indexType) : null);
    }

    @Override
    public void multiDraw(BorrowedRenderPassView pass, IndexType indexType, PointerBuffer firstIndexOffsets,
            IntBuffer counts, IntBuffer vertexOffsets, int drawCount) {
        long observation = HIGH_OBSERVATION ? ++physicalMultiDraws : 0L;
        if (HIGH_OBSERVATION) {
            logPhysical("multi-draw", "drawCount=" + drawCount + " indexed=" + (indexType != null)
                    + " offsetPosition=" + firstIndexOffsets.position() + " countPosition=" + counts.position()
                    + " vertexPosition=" + vertexOffsets.position(), observation, false);
        }
        int countPosition = counts.position();
        int vertexPosition = vertexOffsets.position();
        ArrayList<SynchronousSemanticStream.DrawCall> calls = new ArrayList<>(Math.max(0, drawCount));
        if (indexType == null) {
            for (int i = 0; i < drawCount; ++i) {
                int count = counts.get(countPosition + i);
                int first = vertexOffsets.get(vertexPosition + i);
                calls.add(new SynchronousSemanticStream.DrawCall(0, first, count, 1, 0, false, null));
            }
            semanticReducer().multiDraw(calls);
            return;
        }
        int indexBytes = indexType.bytes;
        int offsetPosition = firstIndexOffsets.position();
        SemanticDrawState.IndexEncoding encoding = indexEncoding(indexType);
        for (int i = 0; i < drawCount; ++i) {
            long byteOffset = firstIndexOffsets.get(offsetPosition + i);
            if (byteOffset < 0L || byteOffset % indexBytes != 0L || byteOffset / indexBytes > Integer.MAX_VALUE) {
                throw new IllegalStateException("Multi-draw index offset cannot be represented exactly");
            }
            int baseVertex = vertexOffsets.get(vertexPosition + i);
            int first = (int)(byteOffset / indexBytes);
            int count = counts.get(countPosition + i);
            calls.add(new SynchronousSemanticStream.DrawCall(baseVertex, first, count, 1, 0, true, encoding));
        }
        for (SynchronousSemanticStream.DrawCall call : calls) {
            promoteDrawInputRanges(call.baseVertex(), call.firstElement(), call.elementCount(),
                    call.instanceCount(), call.firstInstance(), call.indexed(), call.indexEncoding());
        }
        semanticReducer().multiDraw(calls);
    }

    @Override
    public void indirectDraw(BorrowedRenderPassView pass, IndexType indexType, GpuBuffer commands, long offset,
            int drawCount) {
        SemanticResourceId commandResource = resources.require(commands);
        long observation = HIGH_OBSERVATION ? ++physicalIndirectDraws : 0L;
        if (HIGH_OBSERVATION) {
            logPhysical("indirect-draw", "resource=" + commandResource.value() + " offset=" + offset
                    + " drawCount=" + drawCount + " indexed=" + (indexType != null), observation, false);
        }
        long commandBytes = Math.multiplyExact((long)drawCount, indexType != null ? 20L : 16L);
        long commandOffset = resources.bufferOffset(commands, offset, commandBytes);
        enqueueMappedRangeIfAvailable(commands,
                new SemanticContentSlice(commandResource, 0, commandOffset, commandBytes),
                assets.contentVersion(commandResource));
        semanticReducer().indirectDraw(commandResource, commandOffset,
                drawCount, indexType != null,
                indexType == null ? null : indexEncoding(indexType));
    }

    @Override
    public void presented(GpuTextureView textureView, int swapchainWidth, int swapchainHeight) {
        SemanticResourceId view = resources.require(textureView);
        long observation = HIGH_OBSERVATION ? ++physicalPresents : 0L;
        if (HIGH_OBSERVATION) {
            logPhysical("present", "view=" + view.value() + " width=" + swapchainWidth + " height=" + swapchainHeight,
                    observation, true);
        }
        semanticReducer().present(view, swapchainWidth, swapchainHeight);
    }

    @Override
    public void timestampWritten(GpuQueryPool pool, int index) {
        semanticReducer().writeTimestamp(resources.require(pool), index);
    }

    @Override
    public void fenceCreated(Object fence) {
        SemanticResourceId id = resources.add(fence);
        publishResource(id, new SemanticResourceDescriptor.Fence());
    }

    @Override
    public void fenceAwaited(long submitIndex, long timeoutNanos, boolean completed) {
        long observation = HIGH_OBSERVATION ? ++physicalFenceWaits : 0L;
        if (HIGH_OBSERVATION) {
            logPhysical("fence-await", "submit=" + submitIndex + " timeoutNanos=" + timeoutNanos
                    + " completed=" + completed, observation, true);
        }
        semanticReducer().awaitFence(submitIndex, timeoutNanos, completed);
    }

    @Override
    public void submitted(long submitIndex) {
        long observation = HIGH_OBSERVATION ? ++physicalSubmits : 0L;
        if (HIGH_OBSERVATION) logPhysical("submit", "submit=" + submitIndex, observation, true);
        semanticReducer().submit(submitIndex);
        while (resources.hasTransientBuffers()) {
            semanticReducer().releaseResourceAfterSubmission(resources.removeLastTransientBuffer());
        }
        semanticReducer().submissionTail();
        // With the bounded ingress the oracle is sealed by the worker after it has consumed the
        // same SUBMITTED + submissionTail sequence as the package.  Calling it here would race
        // or double-seal an empty Render-thread side path.
        if ((ledger.submissions() & 255L) == 0L) reportState();
    }

    @Override
    public void resourceOwnerClosed(Object owner, CaptureResourceKind kind) {
        if (kind != CaptureResourceKind.ENCODER && kind != CaptureResourceKind.DEVICE) {
            throw new IllegalStateException("Persistent resource was reported as a command owner");
        }
        semanticReducer().closeCommandSource(kind == CaptureResourceKind.DEVICE);
        // A short smoke can end before the periodic 256-submit report. Emit one final
        // high-observation aggregate after the device source closes so the verifier has a
        // terminal health snapshot without adding work to normal mode or changing semantics.
        if (HIGH_OBSERVATION && kind == CaptureResourceKind.DEVICE && !terminalStateReported) {
            terminalStateReported = true;
            reportState(true);
        }
    }

    public State state() {
        return new State(resources.size(), pipelines.size(), packageIngress == null ? null : packageIngress.reducerState(), assets.state(), stateCatalog.state(),
                ledger.state(), oracle.state());
    }

    private void bindUniform(String name, GpuBufferSlice value) {
        long offset = bufferOffset(value, 0L, value.length());
        SemanticResourceId resource = ensureUniformBufferOwned(name, value.buffer(), offset, value.length());
        semanticReducer().bindUniform(name, resource, bufferOffset(value, 0L, value.length()), value.length());
    }

    /** Promotes exactly the range consumed by one uniform binding. */
    private SemanticResourceId ensureUniformBufferOwned(String name, GpuBuffer buffer,
            long boundOffset, long boundLength) {
        SemanticResourceId resource = resources.require(buffer);
        long bufferLength = resources.bufferSize(buffer);
        if (boundOffset < 0L || boundLength <= 0L || Math.addExact(boundOffset, boundLength) > bufferLength) {
            throw new IllegalArgumentException("uniform binding range exceeds its buffer");
        }
        SemanticContentSlice requested = new SemanticContentSlice(resource, 0, boundOffset, boundLength);
        long contentVersion = assets.contentVersion(resource);
        Long checkedVersion = uniformOwnershipChecked.get(requested);
        // The worker ingress is the sole ownership reader. The producer only uses the versioned
        // range cache and transfers a mapped range when one is available; package seal remains
        // fail-closed if the source cannot prove this binding's bytes.
        if (checkedVersion != null && checkedVersion.longValue() == contentVersion) return resource;
        uniformOwnershipChecked.put(requested, contentVersion);
        ByteBuffer mapped = BorrowedCaptureRuntime.borrowedMappedMemory(buffer);
        long mappedOffset = resources.bufferPhysicalOffset(buffer, boundOffset, boundLength);
        String promotion = "not-needed";
        if (mapped != null && mappedOffset >= 0L && mappedOffset <= Integer.MAX_VALUE
                && boundLength <= Integer.MAX_VALUE && Math.addExact(mappedOffset, boundLength) <= mapped.capacity()) {
            ByteBuffer whole = mapped.duplicate();
            whole.position(Math.toIntExact(mappedOffset));
            whole.limit(Math.toIntExact(mappedOffset + boundLength));
            try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(whole)) {
                // The immutable draw state and ordinary boundary coverage carry this exact
                // range.  Suppress the redundant per-bind payload event in production mode;
                // high observation keeps it for the independent upload/replay audit.
                var result = deferMappedOrPromoteBufferRange(requested, whole, contentVersion, borrowed);
                promotion = result.changed() ? "changed" : "unchanged";
            }
        } else {
            promotion = mapped == null ? "no-mapping" : "mapping-does-not-cover-range";
        }
        if (HIGH_OBSERVATION) {
            boolean firstForResource = observedUniformBuffers.add(resource);
            long observation = ++uniformBindingObservations;
            if (firstForResource || (observation & 0x3ffL) == 0L) {
                LOGGER.info("G2 uniform binding resource={} name={} offset={} length={} bufferSize={} "
                                + "mapped={} mappedCapacity={} mappedCoversRange={} observation={}",
                        resource.value(), name, boundOffset, boundLength, bufferLength, mapped != null,
                        mapped == null ? -1 : mapped.capacity(),
                        mapped != null && mappedOffset >= 0L && mappedOffset <= mapped.capacity()
                        && Math.addExact(mappedOffset, boundLength) <= mapped.capacity(), observation);
                LOGGER.info("G2 uniform ownership resource={} rangeLength={} promotion={} "
                        + "sourceMapping={} observation={}",
                        resource.value(), boundLength, promotion, mapped != null, observation);
            }
        }
        return resource;
    }

    /** Promotes only a buffer range that a draw can actually read. */
    private boolean ensureBufferRangeOwned(GpuBuffer buffer, long boundOffset, long boundLength,
            boolean allowDeferred) {
        SemanticResourceId resource = resources.require(buffer);
        long bufferLength = resources.bufferSize(buffer);
        if (boundOffset < 0L || boundLength <= 0L || Math.addExact(boundOffset, boundLength) > bufferLength) {
            throw new IllegalArgumentException("buffer binding range exceeds its buffer");
        }
        SemanticContentSlice requested = new SemanticContentSlice(resource, 0, boundOffset, boundLength);
        long contentVersion = assets.contentVersion(resource);
        Long checkedVersion = bufferRangeOwnershipChecked.get(requested);
        // Version is the producer-side ownership key.  Check it before touching the mapped
        // range so a hot draw loop cannot enqueue the same persistent lease once per draw.
        // The worker will still re-check the version before promotion; this fast path only
        // suppresses duplicate work, it never invents residency.
        if (checkedVersion != null && checkedVersion.longValue() == contentVersion) return true;
        bufferRangeOwnershipChecked.put(requested, contentVersion);
        ByteBuffer mapped = BorrowedCaptureRuntime.borrowedMappedMemory(buffer);
        long mappedOffset = resources.bufferPhysicalOffset(buffer, boundOffset, boundLength);
        if (mapped == null || mappedOffset < 0L || mappedOffset > Integer.MAX_VALUE || boundLength > Integer.MAX_VALUE
                || Math.addExact(mappedOffset, boundLength) > mapped.capacity()) {
            return true;
        }
        ByteBuffer whole = mapped.duplicate();
        whole.position(Math.toIntExact(mappedOffset));
        whole.limit(Math.toIntExact(mappedOffset + boundLength));
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(whole)) {
            if (allowDeferred) deferMappedOrPromoteBufferRange(requested, whole,
                    contentVersion, borrowed);
            else deferMappedOrPromoteBufferRange(requested, whole, contentVersion, borrowed);
        }
        return true;
    }

    /**
     * Transfers an exact persistent-mapping range to the worker.  No page lookup or source copy
     * occurs on the Render thread; an unavailable mapping is left for the worker's fail-closed
     * coverage check instead of being replaced with a guessed value.
     */
    private void enqueueMappedRangeIfAvailable(GpuBuffer buffer, SemanticContentSlice requested,
            long contentVersion) {
        ByteBuffer mapped = BorrowedCaptureRuntime.borrowedMappedMemory(buffer);
        if (mapped == null) return;
        long mappedOffset = resources.bufferPhysicalOffset(buffer, requested.offset(), requested.length());
        if (mappedOffset < 0L || mappedOffset > Integer.MAX_VALUE || requested.length() > Integer.MAX_VALUE
                || Math.addExact(mappedOffset, requested.length()) > mapped.capacity()) return;
        ByteBuffer range = mapped.duplicate();
        range.position(Math.toIntExact(mappedOffset));
        range.limit(Math.toIntExact(mappedOffset + requested.length()));
        packageIngress.deferMappedResourceContent(requested, range, contentVersion);
    }

    /**
     * Promotes only the bytes addressable by one draw.  A vertex binding is an addressable
     * allocation, not evidence that the whole allocation is readable; indexed draws first
     * consume their exact index range and derive the minimum/maximum referenced vertex.
     */
    private void promoteDrawInputRanges(int baseVertex, int firstElement, int elementCount,
            int instanceCount, int firstInstance, boolean indexed,
            SemanticDrawState.IndexEncoding encoding) {
        if (elementCount <= 0 || activePipeline == null) return;
        long minimumVertex;
        long maximumVertex;
        if (indexed) {
            PhysicalIndexBinding index = physicalIndexBinding;
            if (index == null || index.encoding() != encoding) return;
            long indexOffset = Math.multiplyExact((long) firstElement, encoding.bytes());
            long indexLength = Math.multiplyExact((long) elementCount, encoding.bytes());
            if (!ensureBufferRangeOwned(index.buffer(), indexOffset, indexLength, false)) return;
            SemanticResourceId indexResource = resources.require(index.buffer());
            SemanticContentSlice indexSlice = new SemanticContentSlice(indexResource, 0, indexOffset, indexLength);
            if (indexLength > Integer.MAX_VALUE || !assets.hasKnownContentIfRetained(indexSlice)) return;
            ensureIndexScratch(Math.toIntExact(indexLength));
            indexScratch.clear();
            indexScratch.limit(Math.toIntExact(indexLength));
            assets.readKnown(indexSlice, indexScratch);
            indexScratch.flip();
            minimumVertex = Long.MAX_VALUE;
            maximumVertex = Long.MIN_VALUE;
            for (int indexValue = 0; indexValue < elementCount; ++indexValue) {
                long value = encoding == SemanticDrawState.IndexEncoding.UINT16
                        ? Short.toUnsignedLong(indexScratch.getShort())
                        : Integer.toUnsignedLong(indexScratch.getInt());
                long vertex = Math.addExact((long) baseVertex, value);
                minimumVertex = Math.min(minimumVertex, vertex);
                maximumVertex = Math.max(maximumVertex, vertex);
            }
        } else {
            minimumVertex = Math.addExact((long) baseVertex, firstElement);
            maximumVertex = Math.addExact(minimumVertex, elementCount - 1L);
        }
        if (minimumVertex < 0L || maximumVertex < minimumVertex) {
            semanticReducer().captureRejected("DRAW_VERTEX_RANGE_INVALID minimum=" + minimumVertex + " maximum=" + maximumVertex);
            return;
        }
        for (PipelineState.VertexBinding layoutBinding : activePipeline.vertexBindings()) {
            PhysicalVertexBinding vertex = physicalVertexBindings.get(layoutBinding.slot());
            if (vertex == null) continue;
            VertexLayout layout = layoutBinding.layout();
            long elementStart = layout.stepRate() == 0
                    ? minimumVertex : Math.floorDiv((long) firstInstance, layout.stepRate());
            long elementEnd = layout.stepRate() == 0
                    ? maximumVertex : Math.floorDiv(Math.addExact((long) firstInstance, instanceCount - 1L),
                            layout.stepRate());
            long attributeEnd = 0L;
            for (VertexLayout.Attribute attribute : layout.attributes()) {
                attributeEnd = Math.max(attributeEnd,
                        Math.addExact((long) attribute.offset(), attribute.format().byteSize()));
            }
            long start = Math.addExact(vertex.offset(), Math.multiplyExact(elementStart, layout.stride()));
            long end = Math.addExact(vertex.offset(), Math.addExact(
                    Math.multiplyExact(elementEnd, layout.stride()), attributeEnd));
            long bindingEnd = Math.addExact(vertex.offset(), vertex.length());
            if (start < vertex.offset() || end > bindingEnd) {
                semanticReducer().captureRejected("DRAW_VERTEX_RANGE_UNAVAILABLE slot=" + layoutBinding.slot()
                        + " requiredStart=" + start + " requiredEnd=" + end + " bindingEnd=" + bindingEnd);
                continue;
            }
            ensureBufferRangeOwned(vertex.buffer(), start, Math.subtractExact(end, start), true);
        }
    }

    private void ensureIndexScratch(int length) {
        if (length <= indexScratchBytes.length) return;
        indexScratchBytes = new byte[length];
        indexScratch = ByteBuffer.wrap(indexScratchBytes).order(ByteOrder.nativeOrder());
    }

    private record PhysicalVertexBinding(GpuBuffer buffer, long offset, long length) {
    }

    private record PhysicalIndexBinding(GpuBuffer buffer, SemanticDrawState.IndexEncoding encoding) {
    }

    private void observeBufferBytes(GpuBuffer buffer, long offset, ByteBuffer source) {
        observeBufferBytes(buffer, offset, source, false);
    }

    private void observeBufferBytes(GpuBuffer buffer, long offset, ByteBuffer source,
            boolean persistentMappedSource) {
        SemanticResourceId resource = resources.require(buffer);
        SemanticContentSlice destination = new SemanticContentSlice(resource, 0, offset, source.remaining());
        if (persistentMappedSource && BorrowedCaptureRuntime.borrowedMappedMemory(buffer) != null) {
            // A persistent GL mapping remains valid after this MappedView closes. Transfer only
            // the exact range to the worker; it performs the one ownership copy off the Render
            // thread. The version is checked again before promotion to reject ring reuse.
            packageIngress.deferMappedResourceContent(destination, source,
                    assets.contentVersion(resource));
            return;
        }
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(source)) {
            // A transient allocation cannot outlive this submit and is consumed
            // inline by the downstream sink. Persistent resources instead keep
            // exactly one current owned value so equal writes do not rebuild
            // downstream assets merely because their ByteBuffer wrapper changed.
            if (resources.isTransientBuffer(buffer)) semanticReducer().borrow(destination, borrowed);
            else if (source.remaining() >= ORDINARY_DEFERRED_PAYLOAD_THRESHOLD) {
                semanticReducer().deferResourceContent(destination, borrowed);
            } else semanticReducer().promote(destination, borrowed);
        }
    }

    private void logBufferWrite(GpuBuffer buffer, String source, long offset, long length) {
        if (!HIGH_OBSERVATION) return;
        SemanticResourceId resource = resources.require(buffer);
        if (!observedBufferRegistrations.contains(resource)) return;
        long observation = bufferWriteObservations.merge(resource, 1L, Long::sum);
        // The first write identifies the source path. Large writes and sparse samples retain
        // coverage without logging every small terrain upload on the render thread.
        if (observation != 1L && length < 1L * 1024L * 1024L && (observation & 0x3ffL) != 0L) return;
        LOGGER.info("G2 buffer write resource={} source={} offset={} length={} bufferSize={} mapped={} observation={}",
                resource.value(), source, offset, length, resources.bufferSize(buffer),
                BorrowedCaptureRuntime.borrowedMappedMemory(buffer) != null, observation);
    }

    private void observeLargeBufferRegistration(SemanticResourceId resource, long size, int usage,
            String source, boolean mapped) {
        observeBufferRegistration(resource, size, usage, source, mapped, 0L);
    }

    private void observeBufferRegistration(SemanticResourceId resource, long size, int usage,
            String source, boolean mapped, long initialBytes) {
        if (!HIGH_OBSERVATION || !observedBufferRegistrations.add(resource)) return;
        LOGGER.info("G2 buffer registered resource={} size={} usage={} source={} mapped={} initialBytes={}",
                resource.value(), size, Integer.toUnsignedLong(usage), source, mapped, initialBytes);
    }

    private void observeBufferBinding(String kind, GpuBuffer buffer, long offset, long length) {
        if (!HIGH_OBSERVATION) return;
        SemanticResourceId resource = resources.require(buffer);
        if (!observedBufferBindings.add(resource)) return;
        LOGGER.info("G2 buffer bound resource={} kind={} offset={} length={} bufferSize={} transient={} mapped={}",
                resource.value(), kind, offset, length, resources.bufferSize(buffer), resources.isTransientBuffer(buffer),
                BorrowedCaptureRuntime.borrowedMappedMemory(buffer) != null);
    }

    private void observeTextureWrite(SemanticResourceId resource, String source, SemanticTextureRegion region) {
        if (!HIGH_OBSERVATION) return;
        long observation = textureWriteObservations.merge(resource, 1L, Long::sum);
        if (observation != 1L && (observation & 0x3ffL) != 0L) return;
        LOGGER.info("G2 texture write resource={} source={} mip={} layer={} layers={} x={} y={} width={} height={} observation={}",
                resource.value(), source, region.mipLevel(), region.layer(), region.layerCount(),
                region.x(), region.y(), region.width(), region.height(), observation);
    }

    private void observeTextureBytes(GpuTexture texture, SemanticTextureRegion destination, ByteBuffer source) {
        long requiredBytes = Math.multiplyExact(Math.multiplyExact((long)destination.width(), destination.height()),
                MinecraftSemanticMappings.format(texture.getFormat()).byteSize());
        if (HIGH_OBSERVATION) {
            LOGGER.info("G2 texture bytes source resource={} mip={} layer={} width={} height={} bytes={} sourceRemaining={}",
                    destination.texture().value(), destination.mipLevel(), destination.layer(), destination.width(),
                    destination.height(), requiredBytes, source.remaining());
        }
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(prefix(source, requiredBytes))) {
            if (requiredBytes >= ORDINARY_DEFERRED_PAYLOAD_THRESHOLD) {
                semanticReducer().deferTextureContent(destination, borrowed);
            } else {
                semanticReducer().promoteTexture(destination, borrowed);
            }
        }
    }

    /** Both modes use the same detached ingress operation; diagnostics only add audit consumers. */
    private ContentPromotion deferOrPromoteBufferRange(SemanticContentSlice destination,
            BorrowedByteWindow source) {
        semanticReducer().deferResourceContent(destination, source);
        return new ContentPromotion(assets.contentVersion(destination.resource()), false, 0L, 0L);
    }

    private ContentPromotion deferMappedOrPromoteBufferRange(SemanticContentSlice destination,
            ByteBuffer mappedRange, long contentVersion, BorrowedByteWindow source) {
        packageIngress.deferMappedResourceContent(destination, mappedRange, contentVersion);
        return new ContentPromotion(contentVersion, false, 0L, 0L);
    }

    /**
     * Physical-entry observation is deliberately sampled and string construction is guarded by
     * the high-observation flag. Terminal lifecycle events are always retained in audit mode;
     * high-frequency draw entries retain the first four and power-of-two samples only.
     */
    private void logPhysical(String kind, String detail, long observation, boolean terminal) {
        if (!HIGH_OBSERVATION) return;
        // Terminal callbacks can be more frequent than draws (fences and resource closes are
        // especially noisy). They are included in the aggregate terminal report; this path only
        // emits logarithmic samples so observation never creates a per-callback log backlog.
        if (observation <= 0L || observation > 2L && (observation & (observation - 1L)) != 0L) return;
        LOGGER.info("G2 physical kind={} observation={} {}", kind, observation, detail);
    }

    private static ByteBuffer prefix(ByteBuffer source, long requiredBytes) {
        if (requiredBytes < 0L || requiredBytes > source.remaining() || requiredBytes > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Source bytes do not cover the requested texture region");
        }
        ByteBuffer view = source.slice();
        view.limit((int)requiredBytes);
        return view;
    }

    private SemanticBufferSlice bufferSlice(GpuBufferSlice source) {
        return new SemanticBufferSlice(resources.require(source.buffer()),
                bufferOffset(source, 0L, source.length()), source.length());
    }

    private SemanticContentSlice contentSlice(GpuBufferSlice source, long length) {
        return new SemanticContentSlice(resources.require(source.buffer()), 0, bufferOffset(source, 0L, length), length);
    }

    private static ByteBuffer mappedSourceRange(GpuBufferSlice source, ByteBuffer mappedMemory) {
        if (mappedMemory == null || source.offset() > Integer.MAX_VALUE || source.length() > Integer.MAX_VALUE) {
            return null;
        }
        long end = Math.addExact(source.offset(), source.length());
        if (end > mappedMemory.capacity()) return null;
        ByteBuffer whole = mappedMemory.duplicate();
        whole.clear();
        whole.position((int)source.offset());
        whole.limit((int)end);
        return whole.slice();
    }

    private long bufferOffset(GpuBufferSlice slice, long relativeOffset, long length) {
        if (relativeOffset < 0L || length < 0L || relativeOffset > slice.length() - length) {
            throw new IllegalArgumentException("Buffer range exceeds its source slice");
        }
        return resources.bufferOffset(slice.buffer(), Math.addExact(slice.offset(), relativeOffset), length);
    }

    private PipelineState pipeline(RenderPipeline source) {
        PipelineState existing = pipelines.get(source);
        if (existing != null) return existing;
        if (pipelines.size() >= maximumPipelines) {
            throw new IllegalStateException("Pipeline identity capacity exceeded: " + maximumPipelines);
        }
        PipelineExecutable executable = executables.resolve(source);
        if (executable == null) {
            throw new IllegalStateException("Pipeline executable was not captured for the active GL cache lifetime");
        }
        PipelineState mapped = MinecraftSemanticMappings.pipeline(source,
                Optional.of(executable.vertexSource()), Optional.of(executable.fragmentSource()));
        Optional<PipelineState.ShaderInterface> shaderInterface = ShaderInterfaceCapture.capture(
                executable.programId(), executable.vertexSource(), executable.fragmentSource(), mapped);
        if (shaderInterface.isPresent()) {
            mapped = MinecraftSemanticMappings.withShaderInterface(mapped, shaderInterface.orElseThrow());
        } else {
            // Keep the physical command flowing so Minecraft remains stable, but make the
            // immutable G2 package fail closed. A missing linked ABI must never be interpreted
            // as a usable pipeline by a future backend.
            semanticReducer().captureRejected("SHADER_INTERFACE_REFLECTION_UNAVAILABLE pipeline=" + source.getLocation());
        }
        pipelines.put(source, mapped);
        return mapped;
    }

    private void reportState() {
        reportState(false);
    }

    private void reportState(boolean terminal) {
        SemanticLedger.State commands = ledger.state();
        OwnedSemanticAssets.State ownership = assets.state();
        SemanticReplayOracle.State replay = oracle.state();
        LOGGER.info("semantic stream: submissions={}, directDraws={}, indirectPackets={}, indirectDraws={}, bindings={}, renderTargetWrites={}, resourcesLive={}, resourcesRegistered={}, resourcesClosed={}, pipelines={}, borrowedWrites={}, borrowedBytes={}, promotedWrites={}, promotedChanges={}, promotedUnchanged={}, sourceBytesCopied={}, ownedBytes={}, history={}, deferred={}, transientLive={}, preparedPipelines={}, replayCommands={}, replayFingerprint={}, replayResources={}, replayDynamicPending={}, terminal={}",
                commands.submissions(), commands.directDraws(), commands.indirectPackets(), commands.indirectDraws(),
                commands.bindingCommands(), commands.renderTargetWrites(), resources.size(),
                commands.resourcesRegistered(), commands.resourcesClosed(),
                pipelines.size(), commands.borrowedWrites(),
                commands.borrowedBytes(), commands.promotedWrites(), ownership.changedPromotions(),
                ownership.unchangedPromotions(), ownership.sourceBytesCopied(), ownership.ownedBytes(),
                commands.retainedHistory(), commands.deferredBorrowers(),
                resources.transientCount(), executables.preparedPipelineCount(), replay.lastSubmissionCommandCount(),
                replay.lastSubmissionFingerprint(), replay.retainedResources(), replay.dynamicUniformPending(), terminal);
        LOGGER.info("semantic owned pages: fullKnown={}, partialKnown={}", ownership.fullKnownPages(),
                ownership.partialKnownPages());
    }

    private static SemanticDrawState.IndexEncoding indexEncoding(IndexType type) {
        return switch (type) {
            case SHORT -> SemanticDrawState.IndexEncoding.UINT16;
            case INT -> SemanticDrawState.IndexEncoding.UINT32;
        };
    }

    private static long roundUp(long value, long alignment) {
        if (alignment <= 0L) throw new IllegalArgumentException("Alignment must be positive");
        long remainder = value % alignment;
        return remainder == 0L ? value : Math.addExact(value, alignment - remainder);
    }

    private static int positiveIntegerProperty(String name, int fallback) {
        int value = Integer.getInteger(name, fallback);
        if (value <= 0) throw new IllegalArgumentException(name + " must be positive");
        return value;
    }

    private static long nonNegativeLongProperty(String name, long fallback) {
        long value = Long.getLong(name, fallback);
        if (value < 0L) throw new IllegalArgumentException(name + " must be non-negative");
        return value;
    }

    private static long positiveLongProperty(String name, long fallback) {
        long value = Long.getLong(name, fallback);
        if (value <= 0L) throw new IllegalArgumentException(name + " must be positive");
        return value;
    }

    private static Path optionalPathProperty(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) return null;
        try {
            return Path.of(value);
        } catch (InvalidPathException invalid) {
            throw new IllegalArgumentException(name + " is not a valid path", invalid);
        }
    }

    public record State(int liveResources, int mappedPipelines, SynchronousSemanticStream.State stream,
            OwnedSemanticAssets.State ownership, SemanticStateCatalog.State catalog, SemanticLedger.State ledger,
            SemanticReplayOracle.State oracle) {
    }
}
