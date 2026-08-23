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
import java.nio.IntBuffer;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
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
import top.ceroxe.mcvulkanrt.capture.BorrowedTextureBindingView;
import top.ceroxe.mcvulkanrt.capture.CaptureResourceKind;
import top.ceroxe.mcvulkanrt.semantic.BorrowedByteWindow;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.SemanticBufferSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticLedger;
import top.ceroxe.mcvulkanrt.semantic.SemanticCommandFanout;
import top.ceroxe.mcvulkanrt.semantic.SemanticCommandSink;
import top.ceroxe.mcvulkanrt.semantic.SemanticReplayOracle;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticStateCatalog;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureRegion;
import top.ceroxe.mcvulkanrt.semantic.SynchronousSemanticStream;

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
    private static final boolean VERIFY_FULL_DRAW_STATE =
            Boolean.getBoolean("mcvulkanrt.capture.verifyBindingState");
    private static final boolean HIGH_OBSERVATION =
            Boolean.getBoolean("mcvulkanrt.semantic.audit");

    private final IdentityResourceTable resources;
    private final OwnedSemanticAssets assets;
    private final SemanticStateCatalog stateCatalog;
    private final SemanticLedger ledger;
    private final SemanticReplayOracle oracle;
    private final SynchronousSemanticStream stream;
    private final int maximumPipelines;
    private final Map<RenderPipeline, PipelineState> pipelines = new IdentityHashMap<>();
    private final PipelineExecutableCatalog executables;
    private final Set<SemanticResourceId> observedUniformBuffers = new HashSet<>();
    private final Set<SemanticResourceId> uniformOwnershipChecked = new HashSet<>();
    private final Set<SemanticResourceId> mappedBufferOwnershipChecked = new HashSet<>();
    private final Set<SemanticResourceId> observedBufferRegistrations = new HashSet<>();
    private final Set<SemanticResourceId> observedBufferBindings = new HashSet<>();
    private final Map<SemanticResourceId, Long> bufferWriteObservations = new java.util.HashMap<>();
    private final Set<SemanticResourceId> observedTextureBindings = new HashSet<>();
    private final Map<SemanticResourceId, Long> textureWriteObservations = new java.util.HashMap<>();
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
        boolean enableReplayOracle = VERIFY_FULL_DRAW_STATE
                || Boolean.getBoolean("mcvulkanrt.semantic.replay") || tracePath != null;
        SemanticCommandSink sink = enableReplayOracle
                ? new SemanticCommandFanout(ledger, oracle) : ledger;
        stream = new SynchronousSemanticStream(assets, stateCatalog, sink, maximumNamedBindings);
        executables = new PipelineExecutableCatalog(maximumPipelines);
    }

    /** Returns the sole persistent semantic asset store used by this capture stream. */
    public OwnedSemanticAssets assets() {
        return assets;
    }

    /**
     * Attaches a renderer consumer before Minecraft submits its first physical command.
     * The stream remains render-thread synchronous; no borrowed payload is retained by this
     * method or by the fanout wrapper.
     */
    public void attachSink(SemanticCommandSink sink) {
        stream.attachSink(Objects.requireNonNull(sink, "sink"));
    }

    @Override
    public void bufferCreated(GpuBuffer buffer, int usage, long size, ByteBuffer initialData) {
        SemanticResourceId id = resources.addBuffer(buffer, size);
        stream.registerResource(id, new SemanticResourceDescriptor.Buffer(Integer.toUnsignedLong(usage), size));
        observeBufferRegistration(id, size, usage, "buffer", false,
                initialData == null ? 0 : initialData.remaining());
        if (initialData != null) observeBufferBytes(buffer, 0L, initialData);
    }

    @Override
    public void textureCreated(GpuTexture texture, int usage, GpuFormat format, int width, int height,
            int depthOrLayers, int mipLevels) {
        SemanticResourceId id = resources.add(texture);
        stream.registerResource(id, MinecraftSemanticMappings.textureDescriptor(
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
        stream.registerResource(id, MinecraftSemanticMappings.textureViewDescriptor(texture, baseMipLevel, mipLevels,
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
        stream.registerResource(id, MinecraftSemanticMappings.samplerDescriptor(addressModeU, addressModeV,
                minFilter, magFilter, maxAnisotropy, maxLod));
    }

    @Override
    public void queryPoolCreated(GpuQueryPool pool, int size) {
        SemanticResourceId id = resources.add(pool);
        stream.registerResource(id, new SemanticResourceDescriptor.QueryPool(size));
    }

    @Override
    public void transientSliceAllocated(GpuBufferSlice slice, boolean cpuMapped) {
        GpuBuffer buffer = slice.buffer();
        SemanticResourceId id = resources.addTransientBuffer(buffer, slice.offset(), slice.length());
        stream.registerResource(id, new SemanticResourceDescriptor.Buffer(
                Integer.toUnsignedLong(buffer.usage()), slice.length()));
        observeLargeBufferRegistration(id, slice.length(), buffer.usage(), "transient-slice", cpuMapped);
        stream.observeTransientSlice(id, 0L, slice.length(), cpuMapped);
    }

    @Override
    public void transientBackingCreated(GpuBuffer buffer, int usage, long size) {
        SemanticResourceId id = resources.addTransientBacking(buffer, size);
        stream.registerResource(id, new SemanticResourceDescriptor.Buffer(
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
        stream.closeResource(id);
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
        promoteWholeMappedBufferOnce(slice.buffer());
        logBufferWrite(slice.buffer(), "mapped", slice.offset(), data.remaining());
        observeBufferBytes(slice.buffer(), bufferOffset(slice, 0L, data.remaining()), data);
    }

    @Override
    public void renderPassCreated(RenderPassDescriptor descriptor, BorrowedRenderPassView pass) {
        long observation = HIGH_OBSERVATION ? ++physicalRenderPasses : 0L;
        if (HIGH_OBSERVATION) {
            logPhysical("render-pass-begin", "pass=" + descriptor, observation, false);
        }
        stream.beginRenderPass(MinecraftSemanticMappings.renderPass(descriptor, resources));
        // GlRenderPass inherits the encoder's default scissor during
        // construction. No enable/disable callback is emitted when that
        // inherited state is already final, so it must enter the semantic stream with the pass.
        stream.setScissor(pass.mcvulkanrt$scissorEnabled(), pass.mcvulkanrt$scissorX(),
                pass.mcvulkanrt$scissorY(), pass.mcvulkanrt$scissorWidth(), pass.mcvulkanrt$scissorHeight());
    }

    @Override
    public void renderPassEnded() {
        stream.endRenderPass();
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
        stream.bindPipeline(pipeline(pipeline));
    }

    @Override
    public void textureBound(BorrowedRenderPassView pass, String name, GpuTextureView textureView,
            GpuSampler sampler) {
        if (textureView == null || sampler == null) {
            if (textureView != null || sampler != null) {
                throw new IllegalStateException("Texture and sampler binding nullability differs");
            }
            stream.unbindTexture(name);
            return;
        }
        SemanticResourceId view = resources.require(textureView);
        SemanticResourceId samplerId = resources.require(sampler);
        if (HIGH_OBSERVATION && observedTextureBindings.add(view)) {
            LOGGER.info("G2 texture bound view={} sampler={} name={}", view.value(), samplerId.value(), name);
        }
        stream.bindTexture(name, view, samplerId);
    }

    @Override
    public void uniformBufferBound(BorrowedRenderPassView pass, String name, GpuBuffer value) {
        SemanticResourceId resource = ensureUniformBufferOwned(name, value, 0L, value.size());
        long length = resources.bufferSize(value);
        stream.bindUniform(name, resource, 0L, length);
    }

    @Override
    public void uniformSliceBound(BorrowedRenderPassView pass, String name, GpuBufferSlice value) {
        bindUniform(name, value);
    }

    @Override
    public void vertexBufferBound(BorrowedRenderPassView pass, int slot, GpuBufferSlice value) {
        if (value == null) {
            stream.unbindVertexBuffer(slot);
        } else {
            observeBufferBinding("vertex", value.buffer(), bufferOffset(value, 0L, value.length()), value.length());
            stream.bindVertexBuffer(slot, resources.require(value.buffer()), bufferOffset(value, 0L, value.length()),
                    value.length());
        }
    }

    @Override
    public void indexBufferBound(BorrowedRenderPassView pass, GpuBuffer value, IndexType indexType) {
        SemanticDrawState.IndexEncoding encoding = indexEncoding(indexType);
        if (value == null) stream.unbindIndexBuffer(encoding);
        else {
            observeBufferBinding("index", value, 0L, value.size());
            stream.bindIndexBuffer(resources.require(value), encoding);
        }
    }

    @Override
    public void scissorChanged(BorrowedRenderPassView pass, boolean enabled, int x, int y, int width,
            int height) {
        stream.setScissor(enabled, x, y, width, height);
    }

    @Override
    public void clearColor(GpuTexture texture, Vector4fc color) {
        SemanticTextureRegion region = MinecraftSemanticMappings.fullTexture(texture, resources);
        observeTextureWrite(region.texture(), "clear-color", region);
        stream.clearColor(region, color.x(), color.y(), color.z(), color.w());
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
        stream.clearColorAndDepth(colorRegion, color.x(), color.y(), color.z(), color.w(), depthRegion, depth,
                regional, x, y, width, height);
    }

    @Override
    public void clearDepth(GpuTexture texture, double depth) {
        SemanticTextureRegion region = MinecraftSemanticMappings.fullTexture(texture, resources);
        observeTextureWrite(region.texture(), "clear-depth", region);
        stream.clearDepth(region, depth);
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
        // A persistent GL mapping is the authoritative source for a copy that
        // has not otherwise entered the semantic store. Consume it inline in
        // G2; never retain the mapped view and never invent destination bytes.
        // If the source is already known, reuse the owned copy path so an
        // unchanged staging upload does not scan or allocate again.
        if (assets.hasKnownContent(sourceSlice)) {
            stream.copy(sourceSlice, destinationSlice);
            return;
        }
        ByteBuffer mappedSource = mappedSourceRange(source, sourceMappedMemory);
        if (mappedSource != null) {
            try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(mappedSource)) {
                stream.copyFromBorrowedSource(sourceSlice, borrowed, destinationSlice);
            }
            return;
        }
        // No authoritative source bytes are available. Preserve fail-closed
        // behavior so the destination cannot be mistaken for valid geometry.
        stream.copyWithoutOwnership(sourceSlice, destinationSlice);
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
        stream.copyBufferToTexture(bufferSlice(source), sourceX, sourceY, sourceWidth, sourceHeight,
                destinationRegion);
    }

    @Override
    public void textureCopiedToBuffer(GpuTexture source, GpuBuffer destination, long offset, Runnable callback,
            int mipLevel, int x, int y, int width, int height) {
        SemanticTextureRegion sourceRegion = MinecraftSemanticMappings.textureRegion(source, mipLevel, 0,
                x, y, width, height, resources);
        long byteLength = Math.multiplyExact(Math.multiplyExact((long)width, height),
                MinecraftSemanticMappings.format(source.getFormat()).byteSize());
        stream.copyTextureToBuffer(sourceRegion,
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
        stream.copyTexture(sourceRegion, destinationRegion);
    }

    @Override
    public void dynamicUniformBound(BorrowedRenderPassView pass, String name, GpuBufferSlice value) {
        stream.bindDynamicUniform(name, resources.require(value.buffer()), bufferOffset(value, 0L, value.length()),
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
        verifyDrawState(pass);
        boolean indexed = indexType != null;
        stream.draw(indexed ? baseVertex : 0, indexed ? firstIndex : baseVertex, count, instanceCount,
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
        verifyDrawState(pass);
        int countPosition = counts.position();
        int vertexPosition = vertexOffsets.position();
        ArrayList<SynchronousSemanticStream.DrawCall> calls = new ArrayList<>(Math.max(0, drawCount));
        if (indexType == null) {
            for (int i = 0; i < drawCount; ++i) {
                calls.add(new SynchronousSemanticStream.DrawCall(0, vertexOffsets.get(vertexPosition + i),
                        counts.get(countPosition + i), 1, 0, false, null));
            }
            stream.multiDraw(calls);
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
            calls.add(new SynchronousSemanticStream.DrawCall(vertexOffsets.get(vertexPosition + i),
                    (int)(byteOffset / indexBytes), counts.get(countPosition + i), 1, 0, true, encoding));
        }
        stream.multiDraw(calls);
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
        verifyDrawState(pass);
        long commandBytes = Math.multiplyExact((long)drawCount, indexType != null ? 20L : 16L);
        stream.indirectDraw(commandResource, resources.bufferOffset(commands, offset, commandBytes),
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
        stream.present(view, swapchainWidth, swapchainHeight);
    }

    @Override
    public void timestampWritten(GpuQueryPool pool, int index) {
        stream.writeTimestamp(resources.require(pool), index);
    }

    @Override
    public void fenceCreated(Object fence) {
        SemanticResourceId id = resources.add(fence);
        stream.registerResource(id, new SemanticResourceDescriptor.Fence());
    }

    @Override
    public void fenceAwaited(long submitIndex, long timeoutNanos, boolean completed) {
        long observation = HIGH_OBSERVATION ? ++physicalFenceWaits : 0L;
        if (HIGH_OBSERVATION) {
            logPhysical("fence-await", "submit=" + submitIndex + " timeoutNanos=" + timeoutNanos
                    + " completed=" + completed, observation, true);
        }
        stream.awaitFence(submitIndex, timeoutNanos, completed);
    }

    @Override
    public void submitted(long submitIndex) {
        long observation = HIGH_OBSERVATION ? ++physicalSubmits : 0L;
        if (HIGH_OBSERVATION) logPhysical("submit", "submit=" + submitIndex, observation, true);
        stream.submit(submitIndex);
        while (resources.hasTransientBuffers()) {
            stream.releaseResourceAfterSubmission(resources.removeLastTransientBuffer());
        }
        oracle.sealCompletedSubmissionTrace();
        if ((ledger.submissions() & 255L) == 0L) reportState();
    }

    @Override
    public void resourceOwnerClosed(Object owner, CaptureResourceKind kind) {
        if (kind != CaptureResourceKind.ENCODER && kind != CaptureResourceKind.DEVICE) {
            throw new IllegalStateException("Persistent resource was reported as a command owner");
        }
        stream.closeCommandSource(kind == CaptureResourceKind.DEVICE);
    }

    public State state() {
        return new State(resources.size(), pipelines.size(), stream.state(), assets.state(), stateCatalog.state(),
                ledger.state(), oracle.state());
    }

    private void bindUniform(String name, GpuBufferSlice value) {
        SemanticResourceId resource = ensureUniformBufferOwned(name, value.buffer(), value.offset(), value.length());
        stream.bindUniform(name, resource, bufferOffset(value, 0L, value.length()), value.length());
    }

    /**
     * DynamicUniformStorage binds slices of a persistent ring buffer.  The semantic package,
     * however, must prove the complete buffer range because a later frame can legally address
     * any record in that ring.  Promote that range exactly once from Minecraft's existing mapping;
     * subsequent mapped-slice commits update only the changed pages.
     */
    private SemanticResourceId ensureUniformBufferOwned(String name, GpuBuffer buffer,
            long boundOffset, long boundLength) {
        SemanticResourceId resource = resources.require(buffer);
        long bufferLength = resources.bufferSize(buffer);
        if (!uniformOwnershipChecked.add(resource)) return resource;
        SemanticContentSlice fullRange = new SemanticContentSlice(resource, 0, 0L, bufferLength);
        boolean ownedBefore = assets.hasKnownContent(fullRange);
        ByteBuffer mapped = BorrowedCaptureRuntime.borrowedMappedMemory(buffer);
        String promotion = "not-needed";
        if (!ownedBefore && mapped != null && bufferLength <= Integer.MAX_VALUE
                && bufferLength <= mapped.capacity()) {
            ByteBuffer whole = mapped.duplicate();
            whole.clear();
            whole.limit((int)bufferLength);
            try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(whole)) {
                var result = stream.promote(fullRange, borrowed);
                promotion = result.changed() ? "changed" : "unchanged";
            }
        } else if (!ownedBefore) {
            promotion = mapped == null ? "no-mapping" : "mapping-does-not-cover-full-range";
        }
        if (HIGH_OBSERVATION) {
            boolean firstForResource = observedUniformBuffers.add(resource);
            long observation = ++uniformBindingObservations;
            if (firstForResource || (observation & 0x3ffL) == 0L) {
                boolean ownedAfter = assets.hasKnownContent(fullRange);
                LOGGER.info("G2 uniform binding resource={} name={} offset={} length={} bufferSize={} "
                                + "mapped={} mappedCapacity={} mappedCoversBuffer={} ownedBefore={} observation={}",
                        resource.value(), name, boundOffset, boundLength, bufferLength, mapped != null,
                        mapped == null ? -1 : mapped.capacity(),
                        mapped != null && bufferLength <= mapped.capacity(), ownedBefore, observation);
                LOGGER.info("G2 uniform ownership resource={} bufferLength={} promotion={} ownedAfter={} "
                                + "sourceMapping={} observation={}",
                        resource.value(), bufferLength, promotion, ownedAfter, mapped != null, observation);
            }
        }
        return resource;
    }

    /** Promotes a persistent mapping at its first write, independent of later binding order. */
    private void promoteWholeMappedBufferOnce(GpuBuffer buffer) {
        SemanticResourceId resource = resources.require(buffer);
        if (!mappedBufferOwnershipChecked.add(resource)) return;
        long bufferLength = resources.bufferSize(buffer);
        SemanticContentSlice fullRange = new SemanticContentSlice(resource, 0, 0L, bufferLength);
        if (assets.hasKnownContent(fullRange)) return;
        ByteBuffer mapped = BorrowedCaptureRuntime.borrowedMappedMemory(buffer);
        String promotion = "no-mapping";
        if (mapped != null && bufferLength <= Integer.MAX_VALUE && bufferLength <= mapped.capacity()) {
            ByteBuffer whole = mapped.duplicate();
            whole.clear();
            whole.limit((int)bufferLength);
            try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(whole)) {
                var result = stream.promote(fullRange, borrowed);
                promotion = result.changed() ? "changed" : "unchanged";
            }
        } else if (mapped != null) {
            promotion = "mapping-does-not-cover-full-range";
        }
        if (HIGH_OBSERVATION) {
            LOGGER.info("G2 mapped ownership resource={} bufferLength={} mapped={} mappedCapacity={} "
                            + "promotion={} ownedAfter={}",
                    resource.value(), bufferLength, mapped != null, mapped == null ? -1 : mapped.capacity(),
                    promotion, assets.hasKnownContent(fullRange));
        }
    }

    private void observeBufferBytes(GpuBuffer buffer, long offset, ByteBuffer source) {
        SemanticResourceId resource = resources.require(buffer);
        SemanticContentSlice destination = new SemanticContentSlice(resource, 0, offset, source.remaining());
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(source)) {
            // A transient allocation cannot outlive this submit and is consumed
            // inline by the downstream sink. Persistent resources instead keep
            // exactly one current owned value so equal writes do not rebuild
            // downstream assets merely because their ByteBuffer wrapper changed.
            if (resources.isTransientBuffer(buffer)) stream.borrow(destination, borrowed);
            else stream.promote(destination, borrowed);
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
            stream.promoteTexture(destination, borrowed);
        }
    }

    /**
     * Physical-entry observation is deliberately sampled and string construction is guarded by
     * the high-observation flag. Terminal lifecycle events are always retained in audit mode;
     * high-frequency draw entries retain the first four and power-of-two samples only.
     */
    private void logPhysical(String kind, String detail, long observation, boolean terminal) {
        if (!HIGH_OBSERVATION) return;
        if (!terminal && observation > 4L && (observation & (observation - 1L)) != 0L) return;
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
            stream.captureRejected("SHADER_INTERFACE_REFLECTION_UNAVAILABLE pipeline=" + source.getLocation());
        }
        pipelines.put(source, mapped);
        return mapped;
    }

    /**
     * Observational proof that the semantic stream has not omitted or retained a binding while
     * adapting the active physical pass. It reads only original pass maps and
     * arrays during their callback lifetime and stores nothing from them.
     */
    private void verifyDrawState(BorrowedRenderPassView pass) {
        if (!VERIFY_FULL_DRAW_STATE) return;
        PipelineState expectedPipeline = pipeline(pass.mcvulkanrt$pipelineDescription());
        requireObservation(stream.matchesCurrentPipeline(expectedPipeline), "pipeline");

        GpuBufferSlice[] vertexBuffers = pass.mcvulkanrt$vertexBuffers();
        for (int slot = 0; slot < vertexBuffers.length; ++slot) {
            GpuBufferSlice value = vertexBuffers[slot];
            if (value == null) {
                requireObservation(stream.hasNoCurrentVertexBuffer(slot), "vertex buffer " + slot);
            } else {
                requireObservation(stream.matchesCurrentVertexBuffer(slot, resources.require(value.buffer()),
                        bufferOffset(value, 0L, value.length()), value.length()), "vertex buffer " + slot);
            }
        }

        GpuBuffer indexBuffer = pass.mcvulkanrt$indexBuffer();
        if (indexBuffer == null) {
            requireObservation(stream.hasNoCurrentIndexBuffer(), "index buffer");
        } else {
            requireObservation(stream.matchesCurrentIndexBuffer(resources.require(indexBuffer),
                    indexEncoding(pass.mcvulkanrt$indexType())), "index buffer");
        }

        Map<String, GpuBufferSlice> uniforms = pass.mcvulkanrt$uniforms();
        Map<String, ?> textures = pass.mcvulkanrt$textureBindings();
        requireObservation(stream.matchesCurrentPersistentBindingCounts(uniforms.size(), textures.size()),
                "named binding count");
        for (Map.Entry<String, GpuBufferSlice> entry : uniforms.entrySet()) {
            GpuBufferSlice value = entry.getValue();
            requireObservation(value != null && stream.matchesCurrentPersistentUniform(entry.getKey(),
                    resources.require(value.buffer()), bufferOffset(value, 0L, value.length()), value.length()),
                    "uniform " + entry.getKey());
        }
        for (Map.Entry<String, ?> entry : textures.entrySet()) {
            if (!(entry.getValue() instanceof BorrowedTextureBindingView value)) {
                throw new IllegalStateException("Observed texture binding does not expose its resolved pair");
            }
            requireObservation(stream.matchesCurrentTexture(entry.getKey(), resources.require(value.mcvulkanrt$textureView()),
                    resources.require(value.mcvulkanrt$sampler())), "texture " + entry.getKey());
        }
        requireObservation(stream.matchesCurrentScissor(pass.mcvulkanrt$scissorEnabled(), pass.mcvulkanrt$scissorX(),
                pass.mcvulkanrt$scissorY(), pass.mcvulkanrt$scissorWidth(), pass.mcvulkanrt$scissorHeight()),
                "scissor");
    }

    private static void requireObservation(boolean matches, String subject) {
        if (!matches) throw new IllegalStateException("Semantic state diverged from the active OpenGL pass: " + subject);
    }

    private void reportState() {
        SemanticLedger.State commands = ledger.state();
        OwnedSemanticAssets.State ownership = assets.state();
        SemanticReplayOracle.State replay = oracle.state();
        LOGGER.info("semantic stream: submissions={}, directDraws={}, indirectPackets={}, indirectDraws={}, bindings={}, renderTargetWrites={}, resourcesLive={}, resourcesRegistered={}, resourcesClosed={}, pipelines={}, borrowedWrites={}, borrowedBytes={}, promotedWrites={}, promotedChanges={}, promotedUnchanged={}, sourceBytesCopied={}, ownedBytes={}, history=0, deferred=0, transientLive={}, preparedPipelines={}, replayCommands={}, replayFingerprint={}, replayResources={}, replayDynamicPending={}",
                commands.submissions(), commands.directDraws(), commands.indirectPackets(), commands.indirectDraws(),
                commands.bindingCommands(), commands.renderTargetWrites(), resources.size(),
                commands.resourcesRegistered(), commands.resourcesClosed(),
                pipelines.size(), commands.borrowedWrites(),
                commands.borrowedBytes(), commands.promotedWrites(), ownership.changedPromotions(),
                ownership.unchangedPromotions(), ownership.sourceBytesCopied(), ownership.ownedBytes(),
                resources.transientCount(), executables.preparedPipelineCount(), replay.lastSubmissionCommandCount(),
                replay.lastSubmissionFingerprint(), replay.retainedResources(), replay.dynamicUniformPending());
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
