package top.ceroxe.mcvulkanrt.capture;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.NativeImage;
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
import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.joml.Vector4fc;
import org.lwjgl.PointerBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.semantic.SemanticShaderInterface;

/**
 * Synchronous relay for Minecraft's terminal OpenGL submission transaction.
 * It owns only counters and the observer reference; it never owns submitted
 * resources, arrays, buffers, pass state, or deferred work.
 */
public final class BorrowedCaptureRuntime {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/Capture");
    private static final BorrowedCaptureRuntime INSTANCE = new BorrowedCaptureRuntime();
    private static final boolean VERIFY_BINDING_STATE =
            Boolean.getBoolean("mcvulkanrt.capture.verifyBindingState");
    private static final boolean HIGH_OBSERVATION =
            Boolean.getBoolean("mcvulkanrt.capture.highObservation");

    private final long[] surfaceHits = new long[CaptureSurface.values().length];
    private volatile BorrowedSubmissionObserver observer = BorrowedSubmissionObserver.NOOP;
    private volatile boolean installationReported;
    private Thread submissionThread;
    private long borrowedBytes;
    private long rejectedEvents;
    private long verifiedStateChecks;
    // These counters are runtime invariants, not log literals. Any future path that performs a
    // forbidden copy, GPU COW, deferred borrow, or background borrow consumption must increment
    // its corresponding scalar and make the smoke gate fail closed.
    private long borrowedBytesCopied;
    private long gpuCowBytes;
    private long deferredBorrow;
    private long backgroundBorrowConsumer;
    private long physicalObservation;
    private long stagingAppendObservation;
    /**
     * High-observation smoke needs one durable aggregate even when the JVM exits
     * before the historical 256-submit sampling boundary.  This is deliberately
     * a scalar marker: it does not retain payloads or add work in normal mode.
     */
    private long lastTerminalSummarySubmission = -1L;
    private boolean physicalTerminalSummaryReported;
    private final ThreadLocal<NativeImageForward> nativeImageForward = new ThreadLocal<>();
    /** GlDevice consumes createBuffer(ByteBuffer)'s cursor during upload. */
    private final ThreadLocal<InitialBufferData> initialBufferData = new ThreadLocal<>();

    private BorrowedCaptureRuntime() {
    }

    public static BorrowedCaptureRuntime get() {
        return INSTANCE;
    }

    public void bufferCreationStarted(ByteBuffer data) {
        if (data == null) {
            initialBufferData.remove();
        } else {
            initialBufferData.set(new InitialBufferData(data, data.position(), data.limit()));
        }
    }

    public static void install() {
        if (!INSTANCE.installationReported) {
            INSTANCE.installationReported = true;
            LOGGER.info("terminal submission relay active from first mixin hit; borrowedBytesCopied={}, gpuCowBytes={}, deferredBorrow={}, backgroundBorrowConsumer={}, bindingVerification={}",
                    INSTANCE.borrowedBytesCopied, INSTANCE.gpuCowBytes, INSTANCE.deferredBorrow,
                    INSTANCE.backgroundBorrowConsumer, VERIFY_BINDING_STATE);
        }
    }

    public void setObserver(BorrowedSubmissionObserver observer) {
        if (totalSurfaceHits() != 0L) {
            throw new IllegalStateException("Capture observer must be installed before the first terminal event");
        }
        this.observer = Objects.requireNonNull(observer, "observer");
    }

    public void bufferCreated(GpuBuffer buffer, int usage, long size, ByteBuffer initialData) {
        enter(CaptureSurface.BUFFER_CREATE);
        require(buffer != null && size >= 0L, "invalid buffer creation");
        InitialBufferData recorded = initialBufferData.get();
        initialBufferData.remove();
        ByteBuffer submitted = initialData;
        long submittedSize = size;
        if (recorded != null && recorded.source() == initialData && initialData != null) {
            ByteBuffer view = initialData.duplicate();
            try {
                view.position(recorded.position());
                view.limit(recorded.limit());
                submitted = view.slice();
                submittedSize = submitted.remaining();
            } catch (RuntimeException invalidView) {
                throw new IllegalStateException("buffer initialization view changed during createBuffer", invalidView);
            }
        }
        if (submitted != null) borrowedBytes += submitted.remaining();
        observer.bufferCreated(buffer, usage, submittedSize, submitted);
    }

    public void textureCreated(GpuTexture texture, int usage, GpuFormat format, int width, int height,
            int depthOrLayers, int mipLevels) {
        enter(CaptureSurface.TEXTURE_CREATE);
        require(texture != null && format != null && width > 0 && height > 0 && depthOrLayers > 0 && mipLevels > 0,
                "invalid texture creation");
        observer.textureCreated(texture, usage, format, width, height, depthOrLayers, mipLevels);
    }

    public void textureViewCreated(GpuTextureView view, GpuTexture texture, int baseMipLevel, int mipLevels) {
        enter(CaptureSurface.TEXTURE_VIEW_CREATE);
        require(view != null && texture != null && baseMipLevel >= 0 && mipLevels > 0, "invalid texture view creation");
        observer.textureViewCreated(view, texture, baseMipLevel, mipLevels);
    }

    public void samplerCreated(GpuSampler sampler, AddressMode addressModeU, AddressMode addressModeV,
            FilterMode minFilter, FilterMode magFilter, int maxAnisotropy, OptionalDouble maxLod) {
        enter(CaptureSurface.SAMPLER_CREATE);
        require(sampler != null && addressModeU != null && addressModeV != null && minFilter != null
                && magFilter != null && maxAnisotropy > 0 && maxLod != null, "invalid sampler creation");
        observer.samplerCreated(sampler, addressModeU, addressModeV, minFilter, magFilter, maxAnisotropy, maxLod);
    }

    public void queryPoolCreated(GpuQueryPool pool, int size) {
        enter(CaptureSurface.QUERY_POOL_CREATE);
        require(pool != null && size > 0, "invalid query-pool creation");
        observer.queryPoolCreated(pool, size);
    }

    public void transientSliceAllocated(GpuBufferSlice slice, boolean cpuMapped) {
        enter(CaptureSurface.TRANSIENT_SLICE_ALLOCATE);
        require(validSlice(slice), "invalid transient slice");
        physicalSlice("transient-slice-allocate", slice, cpuMapped);
        observer.transientSliceAllocated(slice, cpuMapped);
    }

    /**
     * Fallback transient memory creates its block buffer directly through
     * BufferStorage. Treat that physical allocation as a buffer-creation event
     * so its later Direct.close callback has a matching identity-table entry.
     */
    public void transientBackingCreated(GpuBuffer buffer, int usage, long size) {
        enter(CaptureSurface.BUFFER_CREATE);
        require(buffer != null && size >= 0L, "invalid transient backing creation");
        if (HIGH_OBSERVATION) {
            physical("transient-backing-create", "buffer=" + System.identityHashCode(buffer)
                    + " size=" + size + " usage=" + Integer.toUnsignedLong(usage));
        }
        observer.transientBackingCreated(buffer, usage, size);
    }

    public void transientUploaded(List<ByteBuffer> sources, GpuBufferSlice destination,
            List<GpuBufferSlice> destinations, long alignment) {
        enter(CaptureSurface.TRANSIENT_UPLOAD);
        require(sources != null && alignment > 0L && (destination != null) != (destinations != null),
                "invalid transient upload");
        if (destination != null) {
            require(validSlice(destination), "invalid transient upload destination");
        } else {
            require(destinations.size() == sources.size(), "transient multi-upload cardinality mismatch");
            for (GpuBufferSlice slice : destinations) require(validSlice(slice), "invalid transient upload slice");
        }
        for (ByteBuffer source : sources) {
            require(source != null, "null transient upload source");
            borrowedBytes += source.remaining();
        }
        if (HIGH_OBSERVATION) {
            long total = 0L;
            for (ByteBuffer source : sources) total = Math.addExact(total, source.remaining());
            physical("transient-upload", "sources=" + sources.size() + " totalBytes=" + total
                    + " destination=" + (destination == null ? "multi" : System.identityHashCode(destination.buffer())
                    + "@" + destination.offset() + ":" + destination.length())
                    + " alignment=" + alignment);
        }
        observer.transientUploaded(sources, destination, destinations, alignment);
    }

    /**
     * Records an exact write made through CFR's persistently mapped staging
     * allocator.  The staging append only carries primitive offset/size facts;
     * byte ownership is still published once by the mapped-view close hook.
     */
    public void stagingAppend(Object handle) {
        if (!(handle instanceof BorrowedStagingBufferHandle append)) {
            if (HIGH_OBSERVATION && stagingAppendObservation++ < 32L) {
                LOGGER.warn("G2 staging append hook received non-accessor handle type={}",
                        handle == null ? "null" : handle.getClass().getName());
            }
            return;
        }
        if (append.mcvulkanrt$size() <= 0L) return;
        Object owner = append.mcvulkanrt$owner();
        if (!(owner instanceof BorrowedPersistentStagingState staging)) {
            if (HIGH_OBSERVATION && stagingAppendObservation++ < 32L) {
                LOGGER.info("G2 staging append owner is non-persistent ownerType={} offset={} size={}",
                        owner == null ? "null" : owner.getClass().getName(),
                        append.mcvulkanrt$offset(), append.mcvulkanrt$size());
            }
            return;
        }
        Object mapped = staging.mcvulkanrt$currentMappedView();
        if (mapped instanceof BorrowedMappedViewState view) {
            if (HIGH_OBSERVATION && stagingAppendObservation++ < 16L) {
                LOGGER.info("G2 persistent-staging append offset={} size={} owner={} mappedView=true",
                        append.mcvulkanrt$offset(), append.mcvulkanrt$size(),
                        System.identityHashCode(owner));
            }
            view.mcvulkanrt$recordWrittenRange(append.mcvulkanrt$offset(), append.mcvulkanrt$size());
        } else if (HIGH_OBSERVATION && stagingAppendObservation++ < 16L) {
            LOGGER.warn("G2 persistent-staging append has no mapped view offset={} size={} owner={}",
                    append.mcvulkanrt$offset(), append.mcvulkanrt$size(), System.identityHashCode(owner));
        }
    }

    public void resourceClosed(Object resource, CaptureResourceKind kind) {
        enter(CaptureSurface.RESOURCE_CLOSE);
        require(resource != null && kind != null, "invalid resource close");
        observer.resourceClosed(resource, kind);
    }

    public void mappedBufferCommitted(GpuBufferSlice slice, ByteBuffer data) {
        mappedBufferCommitted(slice, data, true);
    }

    public void mappedBufferCommitted(GpuBufferSlice slice, ByteBuffer data, boolean persistent) {
        enter(CaptureSurface.MAPPED_BUFFER_COMMIT);
        require(validSlice(slice) && data != null && data.capacity() >= slice.length(), "invalid mapped-buffer commit");
        borrowedBytes += data.remaining();
        if (HIGH_OBSERVATION) {
            physical("mapped-buffer-commit", "buffer=" + System.identityHashCode(slice.buffer())
                    + " offset=" + slice.offset() + " length=" + slice.length()
                    + " dataRemaining=" + data.remaining() + " dataCapacity=" + data.capacity()
                    + " persistent=" + persistent);
        }
        observer.mappedBufferCommitted(slice, data, persistent);
    }

    public void renderPassCreated(RenderPassDescriptor descriptor, Object pass) {
        enter(CaptureSurface.RENDER_PASS_CREATE);
        require(descriptor != null && descriptor.renderArea != null && pass instanceof BorrowedRenderPassView,
                "render pass is missing its borrowed state view");
        BorrowedRenderPassView view = (BorrowedRenderPassView)pass;
        if (VERIFY_BINDING_STATE) {
            verify(descriptor.colorAttachments().size() == view.mcvulkanrt$colorAttachmentCount(),
                    "render-pass color attachments diverged from its descriptor");
            verify((descriptor.depthAttachment() != null) == view.mcvulkanrt$hasDepthAttachment(),
                    "render-pass depth attachment diverged from its descriptor");
        }
        observer.renderPassCreated(descriptor, view);
    }

    public void renderPassEnded() {
        enter(CaptureSurface.RENDER_PASS_END);
        observer.renderPassEnded();
    }

    public void shaderExecutablePrepared(Identifier shader, ShaderType type, ShaderDefines defines,
            String source) {
        enter(CaptureSurface.SHADER_EXECUTABLE_PREPARE);
        require(shader != null && type != null && defines != null && source != null,
                "invalid prepared shader executable");
        observer.shaderExecutablePrepared(shader, type, defines, source);
    }

    public void pipelineExecutablePrepared(RenderPipeline pipeline, int programId) {
        enter(CaptureSurface.PIPELINE_EXECUTABLE_PREPARE);
        require(pipeline != null && programId > 0, "invalid prepared pipeline executable");
        observer.pipelineExecutablePrepared(pipeline, programId);
    }

    public void shaderInterfaceLinked(int programId, SemanticShaderInterface shaderInterface) {
        require(programId > 0, "invalid linked shader interface");
        observer.shaderInterfaceLinked(programId, shaderInterface);
    }

    public void pipelineCacheCleared() {
        enter(CaptureSurface.PIPELINE_CACHE_CLEAR);
        observer.pipelineCacheCleared();
    }

    public void pipelineBound(Object pass, RenderPipeline pipeline) {
        enter(CaptureSurface.PIPELINE_BIND);
        BorrowedRenderPassView view = requirePass(pass);
        require(pipeline != null && view.mcvulkanrt$compiledPipeline() != null,
                "pipeline binding did not resolve a compiled pipeline");
        if (VERIFY_BINDING_STATE) {
            verify(view.mcvulkanrt$pipelineDescription() == pipeline,
                    "captured pipeline differs from the compiled pass pipeline");
        }
        observer.pipelineBound(view, pipeline);
    }

    public void textureBound(Object pass, String name, GpuTextureView textureView, GpuSampler sampler) {
        enter(CaptureSurface.TEXTURE_BIND);
        BorrowedRenderPassView view = requirePass(pass);
        require(name != null && (sampler == null || textureView != null), "invalid texture binding");
        if (VERIFY_BINDING_STATE) {
            Object binding = view.mcvulkanrt$textureBindings().get(name);
            if (sampler == null) {
                verify(binding == null, "removed texture binding remains in the render pass");
            } else {
                verify(binding instanceof BorrowedTextureBindingView,
                        "texture binding is missing its borrowed state view");
                BorrowedTextureBindingView bindingView = (BorrowedTextureBindingView)binding;
                verify(bindingView.mcvulkanrt$textureView() == textureView
                                && bindingView.mcvulkanrt$sampler() == sampler,
                        "captured texture/sampler pair differs from the render-pass binding");
            }
        }
        observer.textureBound(view, name, textureView, sampler);
    }

    public void uniformBufferBound(Object pass, String name, GpuBuffer value) {
        enter(CaptureSurface.UNIFORM_BIND);
        BorrowedRenderPassView view = requirePass(pass);
        require(name != null && value != null, "invalid uniform-buffer binding");
        if (VERIFY_BINDING_STATE) {
            GpuBufferSlice bound = view.mcvulkanrt$uniforms().get(name);
            verify(bound != null && bound.buffer() == value && bound.offset() == 0L
                            && bound.length() == value.size(),
                    "captured uniform buffer differs from the render-pass binding");
        }
        observer.uniformBufferBound(view, name, value);
    }

    public void uniformSliceBound(Object pass, String name, GpuBufferSlice value) {
        enter(CaptureSurface.UNIFORM_BIND);
        BorrowedRenderPassView view = requirePass(pass);
        require(name != null && validSlice(value), "invalid uniform-slice binding");
        if (VERIFY_BINDING_STATE) {
            verify(Objects.equals(view.mcvulkanrt$uniforms().get(name), value),
                    "captured uniform slice differs from the render-pass binding");
        }
        observer.uniformSliceBound(view, name, value);
    }

    public void vertexBufferBound(Object pass, int slot, GpuBufferSlice value) {
        enter(CaptureSurface.VERTEX_BUFFER_BIND);
        BorrowedRenderPassView view = requirePass(pass);
        require(slot >= 0 && slot < view.mcvulkanrt$vertexBuffers().length && (value == null || validSlice(value)),
                "invalid vertex-buffer binding");
        if (VERIFY_BINDING_STATE) {
            verify(Objects.equals(view.mcvulkanrt$vertexBuffers()[slot], value),
                    "captured vertex buffer differs from the render-pass binding");
        }
        observer.vertexBufferBound(view, slot, value);
    }

    public void indexBufferBound(Object pass, GpuBuffer value, IndexType indexType) {
        enter(CaptureSurface.INDEX_BUFFER_BIND);
        BorrowedRenderPassView view = requirePass(pass);
        require(indexType != null, "missing index type");
        if (VERIFY_BINDING_STATE) {
            verify(view.mcvulkanrt$indexBuffer() == value && view.mcvulkanrt$indexType() == indexType,
                    "captured index binding differs from the render-pass binding");
        }
        observer.indexBufferBound(view, value, indexType);
    }

    public void scissorChanged(Object pass) {
        enter(CaptureSurface.SCISSOR_CHANGE);
        BorrowedRenderPassView view = requirePass(pass);
        observer.scissorChanged(view, view.mcvulkanrt$scissorEnabled(), view.mcvulkanrt$scissorX(),
                view.mcvulkanrt$scissorY(), view.mcvulkanrt$scissorWidth(), view.mcvulkanrt$scissorHeight());
    }

    public void clearColor(GpuTexture texture, Vector4fc color) {
        enter(CaptureSurface.CLEAR_COLOR);
        require(texture != null && color != null, "invalid color clear");
        observer.clearColor(texture, color);
    }

    public void clearColorAndDepth(GpuTexture colorTexture, Vector4fc color, GpuTexture depthTexture,
            double depth, boolean regional, int x, int y, int width, int height) {
        enter(CaptureSurface.CLEAR_COLOR_DEPTH);
        require(colorTexture != null && color != null && depthTexture != null
                && (!regional || width > 0 && height > 0), "invalid color/depth clear");
        observer.clearColorAndDepth(colorTexture, color, depthTexture, depth, regional, x, y, width, height);
    }

    public void clearDepth(GpuTexture texture, double depth) {
        enter(CaptureSurface.CLEAR_DEPTH);
        require(texture != null, "invalid depth clear");
        observer.clearDepth(texture, depth);
    }

    public void bufferWritten(GpuBufferSlice destination, ByteBuffer source) {
        enter(CaptureSurface.BUFFER_WRITE);
        require(validSlice(destination) && source != null && source.remaining() <= destination.length(),
                "invalid buffer write");
        borrowedBytes += source.remaining();
        if (HIGH_OBSERVATION) {
            physical("buffer-write", "buffer=" + System.identityHashCode(destination.buffer())
                    + " offset=" + destination.offset() + " sliceLength=" + destination.length()
                    + " bytes=" + source.remaining());
        }
        observer.bufferWritten(destination, source);
    }

    /**
     * Publishes a mapped-buffer initialization whose source is copied through
     * native memory (for example BitmapProvider's ImageDataHolder).  This is
     * a G2 semantic fact, not a second G1 terminal callback, so it deliberately
     * does not increment the physical BUFFER_WRITE surface counter.
     */
    public void mappedBufferInitialized(GpuBuffer buffer, ByteBuffer source) {
        require(buffer != null && source != null && source.remaining() > 0
                && source.remaining() <= buffer.size(), "invalid mapped-buffer initialization");
        borrowedBytes += source.remaining();
        observer.bufferWritten(new GpuBufferSlice(buffer, 0L, source.remaining()), source);
    }

    public void bufferCopied(GpuBufferSlice source, GpuBufferSlice destination) {
        enter(CaptureSurface.BUFFER_COPY);
        require(validSlice(source) && validSlice(destination) && source.length() <= destination.length(),
                "invalid buffer copy");
        if (HIGH_OBSERVATION) {
            physical("buffer-copy", "sourceBuffer=" + System.identityHashCode(source.buffer())
                    + " sourceOffset=" + source.offset() + " sourceLength=" + source.length()
                    + " destinationBuffer=" + System.identityHashCode(destination.buffer())
                    + " destinationOffset=" + destination.offset() + " destinationLength=" + destination.length());
        }
        observer.bufferCopied(source, borrowedMappedMemory(source.buffer()), destination);
    }

    public void textureWritten(GpuTexture destination, ByteBuffer source, int mipLevel, int depthOrLayer,
            int destinationX, int destinationY, int width, int height) {
        NativeImageForward forwarded = nativeImageForward.get();
        if (forwarded != null) {
            nativeImageForward.remove();
            if (forwarded.matches(destination, mipLevel, depthOrLayer, destinationX, destinationY, width, height)) {
                return;
            }
        }
        enter(CaptureSurface.TEXTURE_WRITE);
        require(destination != null && source != null && mipLevel >= 0 && depthOrLayer >= 0 && destinationX >= 0
                && destinationY >= 0 && width > 0 && height > 0, "invalid texture write");
        long requiredBytes = textureWriteBytes(destination, width, height);
        require(source.remaining() >= requiredBytes, "texture source does not cover its destination region");
        // OpenGL consumes only the configured rectangle. Accounting an unused
        // suffix as captured input would make the capture ledger overstate the
        // actual submitted transaction and weaken the no-loss audit.
        borrowedBytes += requiredBytes;
        observer.textureWritten(destination, source, mipLevel, depthOrLayer, destinationX, destinationY, width, height);
    }

    /**
     * Captures the validated NativeImage entry before CommandEncoder forwards
     * its pixels to the backend ByteBuffer method. The marker is installed only
     * after the observer succeeds, so a failed capture cannot poison a later
     * direct ByteBuffer upload.
     */
    public void nativeImageTextureWritten(GpuTexture destination, NativeImage source, int mipLevel,
            int depthOrLayer, int destinationX, int destinationY) {
        enter(CaptureSurface.TEXTURE_WRITE);
        require(destination != null && source != null && mipLevel >= 0 && depthOrLayer >= 0
                && destinationX >= 0 && destinationY >= 0, "invalid NativeImage texture write");
        int width = source.getWidth();
        int height = source.getHeight();
        require(width > 0 && height > 0, "NativeImage texture write has no pixels");
        long requiredBytes = textureWriteBytes(destination, width, height);
        ByteBuffer pixels = source.getPixelBytes();
        require(pixels != null && pixels.remaining() >= requiredBytes,
                "NativeImage pixels do not cover the destination region");
        borrowedBytes += requiredBytes;
        if (HIGH_OBSERVATION) {
            LOGGER.info("G1 physical kind=texture-native-image-write texture={} mip={} layer={} x={} y={} width={} height={} bytes={}",
                    System.identityHashCode(destination), mipLevel, depthOrLayer, destinationX, destinationY,
                    width, height, requiredBytes);
        }
        observer.textureWrittenFromNativeImage(
                destination, pixels, mipLevel, depthOrLayer, destinationX, destinationY, width, height);
        nativeImageForward.set(new NativeImageForward(
                destination, mipLevel, depthOrLayer, destinationX, destinationY, width, height));
    }

    /** Clears a forwarding marker if the validated high-level method returned without entering GL. */
    public void nativeImageTextureWriteFinished() {
        nativeImageForward.remove();
    }

    private static long textureWriteBytes(GpuTexture destination, int width, int height) {
        return Math.multiplyExact(Math.multiplyExact((long) width, height), destination.getFormat().blockSize());
    }

    private record InitialBufferData(ByteBuffer source, int position, int limit) {
    }

    public void bufferCopiedToTexture(GpuBufferSlice source, int sourceX, int sourceY, int sourceWidth,
            int sourceHeight, GpuTexture destination, int destinationX, int destinationY, int copyWidth,
            int copyHeight, int mipLevel, int arrayLayer) {
        enter(CaptureSurface.BUFFER_TO_TEXTURE_COPY);
        require(validSlice(source) && destination != null && sourceX >= 0 && sourceY >= 0 && sourceWidth > 0
                && sourceHeight > 0 && destinationX >= 0 && destinationY >= 0 && copyWidth > 0 && copyHeight > 0
                && mipLevel >= 0 && arrayLayer >= 0, "invalid buffer-to-texture copy");
        if (HIGH_OBSERVATION) {
            physical("buffer-to-texture", "source=" + System.identityHashCode(source.buffer()) + "@"
                    + source.offset() + ":" + source.length() + " destination="
                    + System.identityHashCode(destination) + " srcRect=" + sourceX + "," + sourceY + "+"
                    + sourceWidth + "x" + sourceHeight + " dstRect=" + destinationX + "," + destinationY + "+"
                    + copyWidth + "x" + copyHeight + " mip=" + mipLevel + " layer=" + arrayLayer);
        }
        observer.bufferCopiedToTexture(source, sourceX, sourceY, sourceWidth, sourceHeight, destination,
                destinationX, destinationY, copyWidth, copyHeight, mipLevel, arrayLayer);
    }

    public void textureCopiedToBuffer(GpuTexture source, GpuBuffer destination, long offset, Runnable callback,
            int mipLevel, int x, int y, int width, int height) {
        enter(CaptureSurface.TEXTURE_TO_BUFFER_COPY);
        require(source != null && destination != null && callback != null && offset >= 0L && mipLevel >= 0
                && x >= 0 && y >= 0 && width > 0 && height > 0, "invalid texture-to-buffer copy");
        observer.textureCopiedToBuffer(source, destination, offset, callback, mipLevel, x, y, width, height);
    }

    public void textureCopied(GpuTexture source, GpuTexture destination, int mipLevel, int destinationX,
            int destinationY, int sourceX, int sourceY, int width, int height) {
        enter(CaptureSurface.TEXTURE_COPY);
        require(source != null && destination != null && mipLevel >= 0 && destinationX >= 0 && destinationY >= 0
                && sourceX >= 0 && sourceY >= 0 && width > 0 && height > 0, "invalid texture copy");
        observer.textureCopied(source, destination, mipLevel, destinationX, destinationY, sourceX, sourceY, width, height);
    }

    public void dynamicUniformBound(Object pass, String name, GpuBufferSlice value) {
        enter(CaptureSurface.DYNAMIC_UNIFORM_BIND);
        require(pass instanceof BorrowedRenderPassView && name != null && validSlice(value),
                "invalid dynamic uniform binding");
        observer.dynamicUniformBound((BorrowedRenderPassView)pass, name, value);
    }

    public void directDraw(Object pass, Object compiledPipeline, int baseVertex, int firstIndex, int count,
            IndexType indexType, int instanceCount, int firstInstance) {
        enter(CaptureSurface.DIRECT_DRAW);
        BorrowedRenderPassView view = requireDrawState(pass, count, instanceCount);
        require(firstIndex >= 0 && firstInstance >= 0 && view.mcvulkanrt$compiledPipeline() == compiledPipeline,
                "direct draw does not reference the pass's compiled pipeline");
        if (VERIFY_BINDING_STATE) verifiedStateChecks++;
        observer.directDraw(view, baseVertex, firstIndex, count, indexType, instanceCount, firstInstance);
    }

    public void multiDraw(Object pass, IndexType indexType, PointerBuffer firstIndexOffsets, IntBuffer counts,
            IntBuffer vertexOffsets, int drawCount) {
        enter(CaptureSurface.MULTI_DRAW);
        BorrowedRenderPassView view = requireDrawState(pass, drawCount, 1);
        require(counts != null && vertexOffsets != null && drawCount >= 0 && counts.remaining() >= drawCount
                && vertexOffsets.remaining() >= drawCount
                && (indexType == null || firstIndexOffsets != null && firstIndexOffsets.remaining() >= drawCount),
                "invalid multi-draw packet");
        // GL consumes exactly drawCount records from each array.  Counting the
        // unused suffix made the ledger report bytes that were never part of
        // the terminal transaction, which weakened the strict borrowed-input
        // accounting and obscured real coverage in high-observation reports.
        borrowedBytes += Math.multiplyExact((long)drawCount, Integer.BYTES);
        borrowedBytes += Math.multiplyExact((long)drawCount, Integer.BYTES);
        if (firstIndexOffsets != null) {
            borrowedBytes += Math.multiplyExact((long)drawCount, Long.BYTES);
        }
        observer.multiDraw(view, indexType, firstIndexOffsets, counts, vertexOffsets, drawCount);
    }

    public void indirectDraw(Object pass, IndexType indexType, GpuBuffer commands, long offset, int drawCount) {
        enter(CaptureSurface.INDIRECT_DRAW);
        BorrowedRenderPassView view = requireDrawState(pass, drawCount, 1);
        require(commands != null && offset >= 0L, "invalid indirect draw packet");
        observer.indirectDraw(view, indexType, commands, offset, drawCount);
    }

    public void presented(GpuTextureView textureView, int swapchainWidth, int swapchainHeight) {
        enter(CaptureSurface.PRESENT);
        require(textureView != null && swapchainWidth > 0 && swapchainHeight > 0, "invalid presentation packet");
        observer.presented(textureView, swapchainWidth, swapchainHeight);
    }

    public void timestampWritten(GpuQueryPool pool, int index) {
        enter(CaptureSurface.TIMESTAMP_WRITE);
        require(pool != null && index >= 0 && index < pool.size(), "invalid timestamp write");
        observer.timestampWritten(pool, index);
    }

    public void fenceCreated(Object fence) {
        enter(CaptureSurface.FENCE_CREATE);
        require(fence != null, "invalid fence creation");
        observer.fenceCreated(fence);
    }

    public void fenceAwaited(long submitIndex, long timeoutNanos, boolean completed) {
        enter(CaptureSurface.FENCE_AWAIT);
        require(submitIndex >= 0L && timeoutNanos >= 0L, "invalid fence wait");
        observer.fenceAwaited(submitIndex, timeoutNanos, completed);
    }

    public void submitted(long submitIndex) {
        enter(CaptureSurface.SUBMIT);
        require(submitIndex >= 0L, "invalid submit index");
        observer.submitted(submitIndex);
        long submissions = surfaceHits[CaptureSurface.SUBMIT.ordinal()];
        emitTerminalSummary(false, submissions);
    }

    /**
     * Emits the final terminal aggregate from the real encoder/device teardown
     * path.  High observation is intentionally the only mode that enables this
     * diagnostic; the ordinary render path keeps the previous zero-log cost.
     */
    public void flushTerminalSummary() {
        emitTerminalSummary(true, surfaceHits[CaptureSurface.SUBMIT.ordinal()]);
    }

    public void resourceOwnerClosed(Object owner, CaptureResourceKind kind) {
        CaptureSurface surface = kind == CaptureResourceKind.ENCODER
                ? CaptureSurface.ENCODER_CLOSE : CaptureSurface.DEVICE_CLOSE;
        enter(surface);
        require(owner != null, "invalid owner close");
        observer.resourceOwnerClosed(owner, kind);
    }

    public Snapshot snapshot() {
        return new Snapshot(surfaceHits[CaptureSurface.SUBMIT.ordinal()],
                surfaceHits[CaptureSurface.RENDER_PASS_CREATE.ordinal()], drawCount(), borrowedBytes,
                rejectedEvents, borrowedBytesCopied, gpuCowBytes, deferredBorrow, backgroundBorrowConsumer);
    }

    public long surfaceHits(CaptureSurface surface) {
        return surfaceHits[Objects.requireNonNull(surface, "surface").ordinal()];
    }

    /**
     * Returns Minecraft's existing whole-buffer mapping when one is active.
     * The returned view is borrowed and is invalid outside the current callback.
     */
    public static ByteBuffer borrowedMappedMemory(GpuBuffer buffer) {
        return buffer instanceof BorrowedBufferMemoryView view ? view.mcvulkanrt$mappedMemory() : null;
    }

    private BorrowedRenderPassView requireDrawState(Object pass, int count, int instanceCount) {
        require(pass instanceof BorrowedRenderPassView && count >= 0 && instanceCount > 0,
                "draw is missing final render-pass state");
        BorrowedRenderPassView view = (BorrowedRenderPassView)pass;
        require(view.mcvulkanrt$compiledPipeline() != null && view.mcvulkanrt$pipelineDescription() != null
                && view.mcvulkanrt$vertexBuffers() != null && view.mcvulkanrt$uniforms() != null
                && view.mcvulkanrt$textureBindings() != null, "draw state is incomplete");
        return view;
    }

    private BorrowedRenderPassView requirePass(Object pass) {
        require(pass instanceof BorrowedRenderPassView, "render-pass state view is missing");
        return (BorrowedRenderPassView)pass;
    }

    private long drawCount() {
        return surfaceHits[CaptureSurface.DIRECT_DRAW.ordinal()]
                + surfaceHits[CaptureSurface.MULTI_DRAW.ordinal()]
                + surfaceHits[CaptureSurface.INDIRECT_DRAW.ordinal()];
    }

    private long resourceCreateCount() {
        return surfaceHits[CaptureSurface.BUFFER_CREATE.ordinal()]
                + surfaceHits[CaptureSurface.TEXTURE_CREATE.ordinal()]
                + surfaceHits[CaptureSurface.TEXTURE_VIEW_CREATE.ordinal()]
                + surfaceHits[CaptureSurface.SAMPLER_CREATE.ordinal()]
                + surfaceHits[CaptureSurface.QUERY_POOL_CREATE.ordinal()]
                + surfaceHits[CaptureSurface.TRANSIENT_SLICE_ALLOCATE.ordinal()];
    }

    private long resourceWriteCount() {
        return surfaceHits[CaptureSurface.MAPPED_BUFFER_COMMIT.ordinal()]
                + surfaceHits[CaptureSurface.TRANSIENT_UPLOAD.ordinal()]
                + surfaceHits[CaptureSurface.BUFFER_WRITE.ordinal()]
                + surfaceHits[CaptureSurface.BUFFER_COPY.ordinal()]
                + surfaceHits[CaptureSurface.TEXTURE_WRITE.ordinal()]
                + surfaceHits[CaptureSurface.BUFFER_TO_TEXTURE_COPY.ordinal()]
                + surfaceHits[CaptureSurface.TEXTURE_TO_BUFFER_COPY.ordinal()]
                + surfaceHits[CaptureSurface.TEXTURE_COPY.ordinal()];
    }

    private long bindingCount() {
        return surfaceHits[CaptureSurface.PIPELINE_BIND.ordinal()]
                + surfaceHits[CaptureSurface.TEXTURE_BIND.ordinal()]
                + surfaceHits[CaptureSurface.UNIFORM_BIND.ordinal()]
                + surfaceHits[CaptureSurface.DYNAMIC_UNIFORM_BIND.ordinal()]
                + surfaceHits[CaptureSurface.VERTEX_BUFFER_BIND.ordinal()]
                + surfaceHits[CaptureSurface.INDEX_BUFFER_BIND.ordinal()]
                + surfaceHits[CaptureSurface.SCISSOR_CHANGE.ordinal()];
    }

    private void emitTerminalSummary(boolean force, long submissions) {
        if ((!HIGH_OBSERVATION && !force) || submissions <= 0L) return;
        long passes = surfaceHits[CaptureSurface.RENDER_PASS_CREATE.ordinal()];
        long draws = drawCount();
        if (passes <= 0L || draws <= 0L) return;
        boolean sample = force || !physicalTerminalSummaryReported || (submissions & 255L) == 0L;
        if (!sample || lastTerminalSummarySubmission == submissions) return;
        physicalTerminalSummaryReported = true;
        lastTerminalSummarySubmission = submissions;
        LOGGER.info("terminal capture: submissions={}, passes={}, draws={}, direct={}, multi={}, indirect={}, resourceCreates={}, resourceWrites={}, binds={}, presents={}, borrowedBytes={}, rejected={}, copied={}, cow={}, deferred={}, background={}, stateChecks={}",
                submissions, passes, draws,
                surfaceHits[CaptureSurface.DIRECT_DRAW.ordinal()], surfaceHits[CaptureSurface.MULTI_DRAW.ordinal()],
                surfaceHits[CaptureSurface.INDIRECT_DRAW.ordinal()], resourceCreateCount(), resourceWriteCount(),
                bindingCount(), surfaceHits[CaptureSurface.PRESENT.ordinal()], borrowedBytes, rejectedEvents,
                borrowedBytesCopied, gpuCowBytes, deferredBorrow, backgroundBorrowConsumer, verifiedStateChecks);
        LOGGER.info("terminal capture surfaces={}", surfaceHitSummary());
    }

    /**
     * Emits the exact per-surface ledger once per terminal summary.  The
     * summary is deliberately built only at shutdown or at the bounded high
     * observation checkpoints, so ordinary rendering never allocates a second
     * event representation or a diagnostic string per callback.
     */
    private String surfaceHitSummary() {
        StringBuilder summary = new StringBuilder(CaptureSurface.values().length * 20);
        for (CaptureSurface surface : CaptureSurface.values()) {
            if (summary.length() != 0) summary.append(',');
            summary.append(surface.name()).append('=').append(surfaceHits[surface.ordinal()]);
        }
        return summary.toString();
    }

    private void enter(CaptureSurface surface) {
        Thread current = Thread.currentThread();
        if (submissionThread == null) {
            submissionThread = current;
        } else if (submissionThread != current) {
            reject("terminal submission crossed threads");
        }
        ++surfaceHits[surface.ordinal()];
    }

    private void require(boolean condition, String message) {
        if (!condition) reject(message);
    }

    private void verify(boolean condition, String message) {
        require(condition, message);
        verifiedStateChecks++;
    }

    private record NativeImageForward(GpuTexture destination, int mipLevel, int depthOrLayer,
            int destinationX, int destinationY, int width, int height) {
        private boolean matches(GpuTexture actualDestination, int actualMipLevel, int actualDepthOrLayer,
                int actualDestinationX, int actualDestinationY, int actualWidth, int actualHeight) {
            return destination == actualDestination && mipLevel == actualMipLevel
                    && depthOrLayer == actualDepthOrLayer && destinationX == actualDestinationX
                    && destinationY == actualDestinationY && width == actualWidth && height == actualHeight;
        }
    }

    private long totalSurfaceHits() {
        long total = 0L;
        for (long hitCount : surfaceHits) total += hitCount;
        return total;
    }

    private void reject(String message) {
        ++rejectedEvents;
        throw new IllegalStateException("Capture integrity failure: " + message);
    }

    /**
     * Records a physical-chain observation without becoming part of the terminal event stream. The
     * guard is inside this method so ordinary mode pays only one predictable branch at each
     * physical hook and never allocates diagnostic strings.
     */
    private void physical(String kind, String detail) {
        if (!HIGH_OBSERVATION) return;
        long observation = ++physicalObservation;
        // The physical hook is intentionally present on every CFR terminal entry, but writing
        // every callback to Log4j turns observation into an unbounded allocation queue.  Keep a
        // logarithmic chain sample and rely on the terminal aggregate for exact hit counts.
        if (observation > 2L && (observation & (observation - 1L)) != 0L) return;
        LOGGER.info("G1 physical-chain observation={} kind={} {}", observation, kind, detail);
    }

    private void physicalSlice(String kind, GpuBufferSlice slice, boolean cpuMapped) {
        if (!HIGH_OBSERVATION) return;
        physical(kind, "buffer=" + System.identityHashCode(slice.buffer()) + " offset=" + slice.offset()
                + " length=" + slice.length() + " cpuMapped=" + cpuMapped);
    }

    public static boolean highObservationEnabled() {
        return HIGH_OBSERVATION;
    }

    /**
     * Records a copy that crossed the borrowed capture boundary. Normal capture never calls this;
     * it exists as an explicit fail-closed hook for any future physical adapter that would copy
     * a callback window instead of completing the synchronous relay.
     */
    public synchronized void recordBorrowedBytesCopied(long bytes) {
        if (bytes < 0L) throw new IllegalArgumentException("copied borrowed bytes must be non-negative");
        borrowedBytesCopied = Math.addExact(borrowedBytesCopied, bytes);
        physical("invariant-violation", "borrowedBytesCopied=" + bytes);
    }

    /** Records GPU copy-on-write bytes observed at a forbidden capture boundary. */
    public synchronized void recordGpuCowBytes(long bytes) {
        if (bytes < 0L) throw new IllegalArgumentException("GPU COW bytes must be non-negative");
        gpuCowBytes = Math.addExact(gpuCowBytes, bytes);
        physical("invariant-violation", "gpuCowBytes=" + bytes);
    }

    /** Records a borrow that escaped the synchronous callback lifetime. */
    public synchronized void recordDeferredBorrow() {
        deferredBorrow = Math.incrementExact(deferredBorrow);
        physical("invariant-violation", "deferredBorrow=1");
    }

    /** Records a background consumer touching a callback-owned view. */
    public synchronized void recordBackgroundBorrowConsumer() {
        backgroundBorrowConsumer = Math.incrementExact(backgroundBorrowConsumer);
        physical("invariant-violation", "backgroundBorrowConsumer=1");
    }

    public void physicalCommand(String layer, String kind, GpuBufferSlice source, GpuBufferSlice destination,
            int byteCount, String detail) {
        if (!HIGH_OBSERVATION) return;
        StringBuilder value = new StringBuilder(160).append("layer=").append(layer)
                .append(" source=");
        if (source == null) value.append("-");
        else value.append(System.identityHashCode(source.buffer())).append('@').append(source.offset())
                .append(':').append(source.length());
        value.append(" destination=");
        if (destination == null) value.append("-");
        else value.append(System.identityHashCode(destination.buffer())).append('@').append(destination.offset())
                .append(':').append(destination.length());
        value.append(" bytes=").append(byteCount);
        if (detail != null && !detail.isEmpty()) value.append(' ').append(detail);
        physical(kind, value.toString());
    }

    public void physicalTransient(String layer, String operation, long requestedSize, long alignment, int usage,
            int sourceCount, long sourceBytes, GpuBufferSlice result, List<GpuBufferSlice> results) {
        if (!HIGH_OBSERVATION) return;
        StringBuilder detail = new StringBuilder(192).append("layer=").append(layer)
                .append(" operation=").append(operation).append(" requestedSize=").append(requestedSize)
                .append(" alignment=").append(alignment).append(" usage=").append(Integer.toUnsignedLong(usage))
                .append(" sourceCount=").append(sourceCount).append(" sourceBytes=").append(sourceBytes);
        if (result != null) {
            detail.append(" result=").append(System.identityHashCode(result.buffer())).append('@')
                    .append(result.offset()).append(':').append(result.length());
        }
        if (results != null) detail.append(" resultCount=").append(results.size());
        physical("transient-" + operation, detail.toString());
    }

    private static boolean validSlice(GpuBufferSlice slice) {
        return slice != null && slice.buffer() != null && slice.offset() >= 0L && slice.length() >= 0L
                && slice.offset() <= slice.buffer().size() && slice.length() <= slice.buffer().size() - slice.offset();
    }

    public record Snapshot(long submissions, long passes, long draws, long borrowedBytes, long rejected,
            long borrowedBytesCopied, long gpuCowBytes, long deferredBorrow, long backgroundBorrowConsumer) {
        public boolean structurallyValid() {
            return submissions > 0L && passes > 0L && draws > 0L && rejected == 0L
                    && borrowedBytesCopied == 0L && gpuCowBytes == 0L && deferredBorrow == 0L
                    && backgroundBorrowConsumer == 0L;
        }
    }
}
