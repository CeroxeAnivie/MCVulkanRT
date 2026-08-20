package top.ceroxe.mcvulkanrt.renderer;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import top.ceroxe.mcvulkanrt.semantic.BorrowedByteWindow;
import top.ceroxe.mcvulkanrt.semantic.ContentPromotion;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.RenderPassState;
import top.ceroxe.mcvulkanrt.semantic.SemanticBufferSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticCommandSink;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureRegion;

/**
 * Render-thread capture boundary for the world portion of one Minecraft frame.
 *
 * <p>This class deliberately stops at immutable, platform-neutral draw facts. It does not own a
 * RendererAPI session, compile a shader, build an acceleration structure, or classify a draw as a
 * block/entity/particle. That keeps the capture boundary useful while the backend contract is
 * negotiated independently. Only the latest world snapshot is retained; every borrowed callback
 * is consumed before it returns and no background reader is created.</p>
 */
public final class RtCaptureCoordinator implements SemanticCommandSink, AutoCloseable {
    private static final int DEFAULT_MAXIMUM_DRAWS = 1_000_000;
    private static final RtCaptureCoordinator INSTANCE = new RtCaptureCoordinator(
            Integer.getInteger("mcvulkanrt.rt.capture.maximumDraws", DEFAULT_MAXIMUM_DRAWS),
            Boolean.getBoolean("mcvulkanrt.rt.capture.coordinator.enabled"));

    private final int maximumDraws;
    private volatile boolean enabled;
    private OwnedSemanticAssets assets;
    private final Map<SemanticResourceId, ResourceState> resources = new HashMap<>();
    private final DrawBuffer currentDraws;
    private final HashSet<SemanticResourceId> usedResources = new HashSet<>();
    /** Source-close notifications are delayed until the captured frame has been consumed. */
    private final HashSet<SemanticResourceId> closedDuringWorld = new HashSet<>();
    /** One G2 ownership hold per resource used by the current world interval. */
    private final HashSet<SemanticResourceId> captureHeldResources = new HashSet<>();
    private CapturedWorldFrame latest;
    private boolean worldActive;
    private boolean closed;
    private String rejection;
    private long worldSequence;
    private long submissions;
    private CapturedViewState viewState;

    public static RtCaptureCoordinator get() {
        return INSTANCE;
    }

    public RtCaptureCoordinator(int maximumDraws) {
        this(maximumDraws, true);
    }

    private RtCaptureCoordinator(int maximumDraws, boolean enabled) {
        if (maximumDraws <= 0) throw new IllegalArgumentException("maximumDraws must be positive");
        this.maximumDraws = maximumDraws;
        this.enabled = enabled;
        this.currentDraws = new DrawBuffer(maximumDraws);
    }

    /**
     * The coordinator is dormant until a real renderer consumer opts in.  A static renderer build before
     * the backend exists must not pay for a complete immutable world copy that nobody can consume.
     */
    public boolean enabled() {
        return enabled;
    }

    /** Enables capture after a renderer consumer has completed its startup handshake. */
    public synchronized void enable() {
        guard();
        enabled = true;
    }

    /** Disables capture and drops the pending world slot when the RT consumer is closed. */
    public synchronized void disable() {
        guard();
        enabled = false;
        worldActive = false;
        currentDraws.clear();
        usedResources.clear();
        releaseCaptureHolds(latest);
        latest = null;
        closedDuringWorld.clear();
        captureHeldResources.clear();
        viewState = null;
        rejection = null;
        submissions = 0L;
    }

    /** Binds the one ownership store used to decode exact indirect command bytes. */
    public synchronized void attachAssets(OwnedSemanticAssets assets) {
        guard();
        if (worldActive) throw new IllegalStateException("cannot attach assets during world capture");
        OwnedSemanticAssets value = Objects.requireNonNull(assets, "assets");
        if (this.assets != null && this.assets != value) {
            throw new IllegalStateException("RT capture coordinator already has a different asset store");
        }
        this.assets = value;
    }

    /** Starts a new world capture interval on the Minecraft render thread. */
    public synchronized void beginWorldFrame() {
        beginWorldFrame(null);
    }

    /** Starts a world interval with the exact camera facts used by that interval. */
    public synchronized void beginWorldFrame(CapturedViewState view) {
        guard();
        if (!enabled) return;
        if (worldActive) throw new IllegalStateException("world capture is already active");
        // A frame that was not consumed before the next vanilla world interval is stale.  Release
        // its explicit G2 holds before beginning a new bounded capture window.
        releaseCaptureHolds(latest);
        latest = null;
        worldActive = true;
        viewState = view;
        currentDraws.clear();
        usedResources.clear();
        closedDuringWorld.clear();
        captureHeldResources.clear();
        rejection = null;
        submissions = 0L;
    }

    /**
     * Ends the current world interval and atomically replaces the previous snapshot.
     *
     * <p>The snapshot is intentionally replaced even when capture was rejected. A consumer must
     * observe the rejection instead of accidentally reusing an older world frame.</p>
     */
    public synchronized void endWorldFrame(int width, int height) {
        guard();
        if (!enabled) return;
        if (!worldActive) return;
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("world extent must be positive");
        worldActive = false;
        if (viewState == null) reject("world capture has no camera view state");
        currentDraws.observeProbe();
        // Probe-only smoke derives shader-pack facts from the still-live flat capture arrays.
        // Freezing those arrays would manufacture a frame-sized object graph with no consumer.
        // Normal callers, including the isolated coordinator tests, retain the public completed
        // frame contract even before a runtime is registered.
        if (!RendererApiCaptureProbe.enabled() || RendererApiRuntime.current().active()) {
            Map<SemanticResourceId, ResourceSnapshot> capturedResources = snapshotResources();
            latest = new CapturedWorldFrame(
                    ++worldSequence,
                    width,
                    height,
                    viewState,
                    rejection == null,
                    rejection,
                    currentDraws.freeze(),
                    capturedResources,
                    submissions
            );
        }
        currentDraws.clear();
        usedResources.clear();
        viewState = null;
    }

    /** Returns and consumes the newest world snapshot exactly once. */
    public synchronized Optional<CapturedWorldFrame> pollLatestWorldFrame() {
        guard();
        if (!enabled) return Optional.empty();
        CapturedWorldFrame value = latest;
        latest = null;
        return Optional.ofNullable(value);
    }

    public synchronized boolean worldCaptureActive() {
        return worldActive;
    }

    @Override
    public synchronized void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        guard();
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(descriptor, "descriptor");
        if (resources.putIfAbsent(id, new ResourceState(descriptor, -1L)) != null) {
            reject("resource registered twice: " + id);
        }
    }

    @Override
    public synchronized void resourceContentObserved(SemanticContentSlice slice, ContentPromotion promotion) {
        observeContent(slice.resource(), promotion.resourceVersion());
    }

    @Override
    public synchronized void resourceContentBorrowed(SemanticContentSlice slice, BorrowedByteWindow source,
            long contentVersion) {
        observeContent(slice.resource(), contentVersion);
    }

    @Override
    public synchronized void textureContentObserved(SemanticTextureRegion region, ContentPromotion promotion) {
        observeContent(region.texture(), promotion.resourceVersion());
    }

    @Override
    public synchronized void textureContentBorrowed(SemanticTextureRegion region, BorrowedByteWindow source,
            long contentVersion) {
        observeContent(region.texture(), contentVersion);
    }

    @Override
    public synchronized void resourceCopied(SemanticContentSlice source, SemanticContentSlice destination,
            long contentVersion) {
        observeContent(destination.resource(), contentVersion);
        markUsed(source.resource());
        markUsed(destination.resource());
    }

    @Override
    public synchronized void resourceContentCopied(SemanticContentSlice source, SemanticContentSlice destination,
            ContentPromotion promotion) {
        resourceCopied(source, destination, promotion.resourceVersion());
    }

    @Override
    public synchronized void resourceExternallyModified(SemanticResourceId id, long contentVersion) {
        observeContent(id, contentVersion);
    }

    @Override
    public synchronized void colorCleared(SemanticTextureRegion region, float red, float green, float blue,
            float alpha, long contentVersion) {
        observeContent(region.texture(), contentVersion);
        markUsed(region.texture());
    }

    @Override
    public synchronized void colorAndDepthCleared(SemanticTextureRegion colorRegion, float red, float green,
            float blue, float alpha, SemanticTextureRegion depthRegion, double depth, boolean regional,
            int x, int y, int width, int height, long colorVersion, long depthVersion) {
        observeContent(colorRegion.texture(), colorVersion);
        observeContent(depthRegion.texture(), depthVersion);
        markUsed(colorRegion.texture());
        markUsed(depthRegion.texture());
    }

    @Override
    public synchronized void depthCleared(SemanticTextureRegion region, double depth, long contentVersion) {
        observeContent(region.texture(), contentVersion);
        markUsed(region.texture());
    }

    @Override
    public synchronized void bufferToTextureCopied(SemanticBufferSlice source, int sourceX, int sourceY,
            int sourceWidth, int sourceHeight, SemanticTextureRegion destination, long contentVersion) {
        observeContent(destination.texture(), contentVersion);
        markUsed(source.buffer());
        markUsed(destination.texture());
    }

    @Override
    public synchronized void textureToBufferCopied(SemanticTextureRegion source, SemanticBufferSlice destination,
            long contentVersion) {
        observeContent(destination.buffer(), contentVersion);
        markUsed(source.texture());
        markUsed(destination.buffer());
    }

    @Override
    public synchronized void textureCopied(SemanticTextureRegion source, SemanticTextureRegion destination,
            long contentVersion) {
        observeContent(destination.texture(), contentVersion);
        markUsed(source.texture());
        markUsed(destination.texture());
    }

    @Override
    public synchronized void resourceClosed(SemanticResourceId id) {
        guard();
        SemanticResourceId checked = Objects.requireNonNull(id, "id");
        if (worldActive && usedResources.contains(checked)) {
            closedDuringWorld.add(checked);
            return;
        }
        resources.remove(checked);
    }

    @Override
    public synchronized void resourceReleasedAfterSubmission(SemanticResourceId id) {
        resourceClosed(id);
    }

    @Override
    public synchronized void renderPassStarted(RenderPassState pass) {
        guard();
        Objects.requireNonNull(pass, "pass");
        for (RenderPassState.ColorAttachment attachment : pass.colorAttachments()) {
            attachment.textureView().ifPresent(this::markUsed);
            attachment.lifecycle().flatMap(RenderPassState.AttachmentLifecycle::resolveTextureView)
                    .ifPresent(this::markUsed);
        }
        pass.depthAttachment().ifPresent(attachment -> markUsed(attachment.textureView()));
    }

    @Override
    public synchronized void renderTargetWritten(SemanticResourceId textureView, RenderTargetAspect aspect,
            int colorAttachmentIndex, RenderTargetWriteOrigin origin, long contentVersion) {
        markUsed(textureView);
        ResourceState state = resources.get(textureView);
        if (state != null && state.descriptor() instanceof SemanticResourceDescriptor.TextureView view) {
            observeContent(view.texture(), contentVersion);
        }
    }

    @Override
    public synchronized void draw(SemanticDrawState state, int baseVertex, int firstElement, int elementCount,
            int instanceCount, int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        guard();
        if (!worldActive) return;
        try {
            int drawIndex = currentDraws.append(state, baseVertex, firstElement, elementCount,
                    instanceCount, firstInstance, indexed, indexEncoding);
            markDrawResources(drawIndex);
        } catch (RuntimeException failure) {
            reject("draw capture rejected: " + failure.getMessage());
        }
    }

    @Override
    public synchronized void indirectDraw(SemanticDrawState state, SemanticResourceId commandBuffer, long offset,
            int drawCount, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        guard();
        if (!worldActive) return;
        markUsed(commandBuffer);
        if (drawCount < 0 || (indexed && indexEncoding == null) || (!indexed && indexEncoding != null)) {
            reject("indirect draw has invalid count or index mode");
            return;
        }
        if (drawCount == 0) return;
        if (assets == null) {
            reject("indirect draw has no owned command-buffer source");
            return;
        }
        long stride = indexed ? 20L : 16L;
        long byteCount;
        try {
            byteCount = Math.multiplyExact((long)drawCount, stride);
            SemanticResourceDescriptor descriptor = resources.get(commandBuffer).descriptor();
            if (!(descriptor instanceof SemanticResourceDescriptor.Buffer buffer)
                    || offset < 0L || offset > buffer.byteSize() - byteCount) {
                reject("indirect command range is outside its captured buffer");
                return;
            }
            SemanticContentSlice source = new SemanticContentSlice(commandBuffer, 0, offset, byteCount);
            if (!assets.hasKnownContent(source) || byteCount > Integer.MAX_VALUE) {
                reject("indirect command bytes are not fully owned");
                return;
            }
            ByteBuffer bytes = ByteBuffer.allocate(Math.toIntExact(byteCount)).order(ByteOrder.nativeOrder());
            assets.readKnown(source, bytes);
            bytes.flip();
            for (int index = 0; index < drawCount; ++index) {
                long count = Integer.toUnsignedLong(bytes.getInt());
                long instances = Integer.toUnsignedLong(bytes.getInt());
                long first = Integer.toUnsignedLong(bytes.getInt());
                long baseVertex = indexed ? bytes.getInt() : 0L;
                long firstInstance = indexed ? Integer.toUnsignedLong(bytes.getInt()) : Integer.toUnsignedLong(bytes.getInt());
                if (count == 0L || instances == 0L) continue;
                if (count > Integer.MAX_VALUE || instances > Integer.MAX_VALUE || first > Integer.MAX_VALUE
                        || firstInstance > Integer.MAX_VALUE || baseVertex < Integer.MIN_VALUE
                        || baseVertex > Integer.MAX_VALUE) {
                    reject("indirect draw field exceeds semantic integer range");
                    return;
                }
                int drawIndex = currentDraws.append(state, Math.toIntExact(baseVertex), Math.toIntExact(first),
                        Math.toIntExact(count), Math.toIntExact(instances), Math.toIntExact(firstInstance),
                        indexed, indexEncoding);
                markDrawResources(drawIndex);
            }
        } catch (RuntimeException failure) {
            reject("indirect command decode failed: " + failure.getMessage());
        }
    }

    @Override
    public synchronized void submitted(long submitIndex, long commandCount) {
        if (worldActive) submissions = Math.addExact(submissions, 1L);
    }

    @Override
    public synchronized void commandSourceClosed(boolean device) {
        if (device && worldActive) reject("command source closed during world capture");
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        worldActive = false;
        currentDraws.clear();
        usedResources.clear();
        releaseCaptureHolds(latest);
        resources.clear();
        latest = null;
        closedDuringWorld.clear();
        captureHeldResources.clear();
        viewState = null;
    }

    private void markDrawResources(int drawIndex) {
        for (int index = 0; index < currentDraws.vertexCount(drawIndex); ++index) {
            markUsed(currentDraws.vertexResource(drawIndex, index));
        }
        markUsed(currentDraws.indexResource(drawIndex));
        for (int index = 0; index < currentDraws.uniformCount(drawIndex); ++index) {
            markUsed(currentDraws.uniformResource(drawIndex, index));
        }
        for (int index = 0; index < currentDraws.textureCount(drawIndex); ++index) {
            markUsed(currentDraws.textureView(drawIndex, index));
            markUsed(currentDraws.sampler(drawIndex, index));
        }
    }

    private Map<SemanticResourceId, ResourceSnapshot> snapshotResources() {
        HashMap<SemanticResourceId, ResourceSnapshot> result = new HashMap<>();
        for (SemanticResourceId id : usedResources) {
            ResourceState state = resources.get(id);
            if (state == null) {
                reject("draw references a resource that closed before world capture ended: " + id);
                continue;
            }
            result.put(id, new ResourceSnapshot(id, state.descriptor(), state.contentVersion()));
            if (state.descriptor() instanceof SemanticResourceDescriptor.TextureView view) {
                ResourceState texture = resources.get(view.texture());
                if (texture == null) {
                    reject("texture view parent closed before world capture ended: " + id);
                } else {
                    result.putIfAbsent(view.texture(), new ResourceSnapshot(view.texture(), texture.descriptor(),
                            texture.contentVersion()));
                }
            }
        }
        return Map.copyOf(result);
    }

    private void observeContent(SemanticResourceId id, long version) {
        guard();
        if (version < 0L) throw new IllegalArgumentException("content version must be non-negative");
        ResourceState state = resources.get(Objects.requireNonNull(id, "id"));
        if (state == null) {
            reject("content update references an unknown resource: " + id);
            return;
        }
        if (version < state.contentVersion()) {
            reject("content version regressed for resource: " + id);
            return;
        }
        state.contentVersion(version);
    }

    private void markUsed(SemanticResourceId id) {
        if (!worldActive || id == null || !usedResources.add(id)) return;
        if (assets != null && captureHeldResources.add(id)) assets.retainForCapture(id);
    }

    /**
     * Releases only the explicit G2 holds belonging to one consumed frame.  The API projector has
     * its own in-flight retirement ledger; releasing here therefore cannot invalidate a provider
     * generation that was already assembled from the promoted bytes.
     */
    public synchronized void releaseCapturedFrame(CapturedWorldFrame frame) {
        Objects.requireNonNull(frame, "frame");
        releaseCaptureHolds(frame);
        if (latest == frame) latest = null;
    }

    private void releaseCaptureHolds(CapturedWorldFrame frame) {
        if (frame == null || assets == null) return;
        for (SemanticResourceId id : frame.resources().keySet()) {
            assets.releaseCapture(id);
            captureHeldResources.remove(id);
            if (closedDuringWorld.remove(id)) resources.remove(id);
        }
    }

    private void reject(String reason) {
        if (rejection == null) rejection = Objects.requireNonNull(reason, "reason");
    }

    private void guard() {
        if (closed) throw new IllegalStateException("RT capture coordinator is closed");
    }

    /**
     * Flat render-thread storage for one world interval.  It deliberately contains no per-draw
     * object graph: the borrowed callback writes primitive ranges and stable semantic identities
     * into these arrays, then {@link #freeze()} performs one ownership lift at the frame boundary.
     * Consumers materialize the public record view only when they actually read a draw.
     */
    private static final class DrawBuffer {
        private static final int INITIAL_FLAT_CAPACITY = 256;
        private final int maximumDraws;
        private int drawCount;
        private PipelineState[] pipelines;
        private int[] vertexStarts;
        private int[] vertexCounts;
        private int[] uniformStarts;
        private int[] uniformCounts;
        private int[] textureStarts;
        private int[] textureCounts;
        private SemanticResourceId[] indexResources;
        private byte[] indexEncodings;
        private boolean[] scissors;
        private int[] scissorX;
        private int[] scissorY;
        private int[] scissorWidth;
        private int[] scissorHeight;
        private int[] baseVertices;
        private int[] firstElements;
        private int[] elementCounts;
        private int[] instanceCounts;
        private int[] firstInstances;
        private boolean[] indexed;

        private int vertexSize;
        private int uniformSize;
        private int textureSize;
        private int[] vertexSlots = new int[INITIAL_FLAT_CAPACITY];
        private SemanticResourceId[] vertexResources = new SemanticResourceId[INITIAL_FLAT_CAPACITY];
        private long[] vertexOffsets = new long[INITIAL_FLAT_CAPACITY];
        private long[] vertexLengths = new long[INITIAL_FLAT_CAPACITY];
        private String[] uniformNames = new String[INITIAL_FLAT_CAPACITY];
        private SemanticResourceId[] uniformResources = new SemanticResourceId[INITIAL_FLAT_CAPACITY];
        private long[] uniformOffsets = new long[INITIAL_FLAT_CAPACITY];
        private long[] uniformLengths = new long[INITIAL_FLAT_CAPACITY];
        private String[] textureNames = new String[INITIAL_FLAT_CAPACITY];
        private SemanticResourceId[] textureViews = new SemanticResourceId[INITIAL_FLAT_CAPACITY];
        private SemanticResourceId[] samplers = new SemanticResourceId[INITIAL_FLAT_CAPACITY];

        private DrawBuffer(int maximumDraws) {
            this.maximumDraws = maximumDraws;
            growDrawArrays(Math.min(maximumDraws, 256));
        }

        private int append(SemanticDrawState source, int baseVertex, int firstElement, int elementCount,
                int instanceCount, int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding encoding) {
            Objects.requireNonNull(source, "state");
            if (indexed != (encoding != null)) throw new IllegalArgumentException("draw index mode mismatch");
            if (drawCount >= maximumDraws) throw new IllegalStateException("world draw limit exceeded");
            int vertexCount = source.vertexBufferCount();
            int uniformCount = source.uniformCount();
            int textureCount = source.textureCount();
            if (vertexCount < 0 || uniformCount < 0 || textureCount < 0) {
                throw new IllegalArgumentException("negative draw binding count");
            }
            int draw = drawCount++;
            ensureDrawCapacity(drawCount);
            int vertexStart = vertexSize;
            int uniformStart = uniformSize;
            int textureStart = textureSize;
            ensureVertexCapacity(Math.addExact(vertexSize, vertexCount));
            ensureUniformCapacity(Math.addExact(uniformSize, uniformCount));
            ensureTextureCapacity(Math.addExact(textureSize, textureCount));
            for (int index = 0; index < vertexCount; ++index) {
                int target = vertexSize++;
                vertexSlots[target] = source.vertexBufferSlot(index);
                vertexResources[target] = Objects.requireNonNull(source.vertexBufferResource(index),
                        "vertex buffer resource");
                vertexOffsets[target] = source.vertexBufferOffset(index);
                vertexLengths[target] = source.vertexBufferLength(index);
            }
            for (int index = 0; index < uniformCount; ++index) {
                int target = uniformSize++;
                uniformNames[target] = Objects.requireNonNull(source.uniformName(index), "uniform name");
                uniformResources[target] = Objects.requireNonNull(source.uniformResource(index),
                        "uniform resource");
                uniformOffsets[target] = source.uniformOffset(index);
                uniformLengths[target] = source.uniformLength(index);
            }
            for (int index = 0; index < textureCount; ++index) {
                int target = textureSize++;
                textureNames[target] = Objects.requireNonNull(source.textureName(index), "texture name");
                textureViews[target] = Objects.requireNonNull(source.textureView(index), "texture view");
                samplers[target] = Objects.requireNonNull(source.sampler(index), "sampler");
            }
            pipelines[draw] = Objects.requireNonNull(source.pipeline(), "pipeline");
            vertexStarts[draw] = vertexStart;
            vertexCounts[draw] = vertexCount;
            uniformStarts[draw] = uniformStart;
            uniformCounts[draw] = uniformCount;
            textureStarts[draw] = textureStart;
            textureCounts[draw] = textureCount;
            indexResources[draw] = source.indexBuffer();
            indexEncodings[draw] = encoding == null ? -1 : (byte)(encoding == SemanticDrawState.IndexEncoding.UINT16
                    ? 0 : 1);
            scissors[draw] = source.scissorEnabled();
            scissorX[draw] = source.scissorX();
            scissorY[draw] = source.scissorY();
            scissorWidth[draw] = source.scissorWidth();
            scissorHeight[draw] = source.scissorHeight();
            baseVertices[draw] = baseVertex;
            firstElements[draw] = firstElement;
            elementCounts[draw] = elementCount;
            instanceCounts[draw] = instanceCount;
            firstInstances[draw] = firstInstance;
            this.indexed[draw] = indexed;
            return draw;
        }

        private List<CapturedDraw> freeze() {
            return new FrozenDrawList(new Frozen(
                    Arrays.copyOf(pipelines, drawCount),
                    Arrays.copyOf(vertexStarts, drawCount), Arrays.copyOf(vertexCounts, drawCount),
                    Arrays.copyOf(uniformStarts, drawCount), Arrays.copyOf(uniformCounts, drawCount),
                    Arrays.copyOf(textureStarts, drawCount), Arrays.copyOf(textureCounts, drawCount),
                    Arrays.copyOf(indexResources, drawCount), Arrays.copyOf(indexEncodings, drawCount),
                    Arrays.copyOf(scissors, drawCount), Arrays.copyOf(scissorX, drawCount),
                    Arrays.copyOf(scissorY, drawCount), Arrays.copyOf(scissorWidth, drawCount),
                    Arrays.copyOf(scissorHeight, drawCount), Arrays.copyOf(baseVertices, drawCount),
                    Arrays.copyOf(firstElements, drawCount), Arrays.copyOf(elementCounts, drawCount),
                    Arrays.copyOf(instanceCounts, drawCount), Arrays.copyOf(firstInstances, drawCount),
                    Arrays.copyOf(indexed, drawCount),
                    Arrays.copyOf(vertexSlots, vertexSize), Arrays.copyOf(vertexResources, vertexSize),
                    Arrays.copyOf(vertexOffsets, vertexSize), Arrays.copyOf(vertexLengths, vertexSize),
                    Arrays.copyOf(uniformNames, uniformSize), Arrays.copyOf(uniformResources, uniformSize),
                    Arrays.copyOf(uniformOffsets, uniformSize), Arrays.copyOf(uniformLengths, uniformSize),
                    Arrays.copyOf(textureNames, textureSize), Arrays.copyOf(textureViews, textureSize),
                    Arrays.copyOf(samplers, textureSize)));
        }

        private void clear() {
            Arrays.fill(pipelines, 0, drawCount, null);
            Arrays.fill(indexResources, 0, drawCount, null);
            Arrays.fill(vertexResources, 0, vertexSize, null);
            Arrays.fill(uniformNames, 0, uniformSize, null);
            Arrays.fill(uniformResources, 0, uniformSize, null);
            Arrays.fill(textureNames, 0, textureSize, null);
            Arrays.fill(textureViews, 0, textureSize, null);
            Arrays.fill(samplers, 0, textureSize, null);
            drawCount = 0;
            vertexSize = 0;
            uniformSize = 0;
            textureSize = 0;
        }

        /** Emits bounded metadata while the flat arrays are still valid; it does not freeze draws. */
        private void observeProbe() {
            if (!RendererApiCaptureProbe.enabled()) return;
            for (int draw = 0; draw < drawCount; ++draw) {
                ArrayList<String> uniforms = new ArrayList<>(uniformCounts[draw]);
                for (int index = 0; index < uniformCounts[draw]; ++index) {
                    uniforms.add(uniformNames[uniformStarts[draw] + index]);
                }
                ArrayList<String> textures = new ArrayList<>(textureCounts[draw]);
                for (int index = 0; index < textureCounts[draw]; ++index) {
                    textures.add(textureNames[textureStarts[draw] + index]);
                }
                RendererApiCaptureProbe.observe(pipelines[draw], uniforms, textures, indexed[draw],
                        baseVertices[draw], firstElements[draw], elementCounts[draw], instanceCounts[draw],
                        firstInstances[draw]);
            }
        }

        private int vertexCount(int draw) { return vertexCounts[draw]; }
        private SemanticResourceId vertexResource(int draw, int index) {
            return vertexResources[vertexStarts[draw] + index];
        }
        private SemanticResourceId indexResource(int draw) { return indexResources[draw]; }
        private int uniformCount(int draw) { return uniformCounts[draw]; }
        private SemanticResourceId uniformResource(int draw, int index) {
            return uniformResources[uniformStarts[draw] + index];
        }
        private int textureCount(int draw) { return textureCounts[draw]; }
        private SemanticResourceId textureView(int draw, int index) {
            return textureViews[textureStarts[draw] + index];
        }
        private SemanticResourceId sampler(int draw, int index) {
            return samplers[textureStarts[draw] + index];
        }

        private void ensureDrawCapacity(int required) {
            if (required <= pipelines.length) return;
            growDrawArrays(Math.min(maximumDraws, grow(pipelines.length, required)));
        }

        private void growDrawArrays(int capacity) {
            pipelines = pipelines == null ? new PipelineState[capacity] : Arrays.copyOf(pipelines, capacity);
            vertexStarts = vertexStarts == null ? new int[capacity] : Arrays.copyOf(vertexStarts, capacity);
            vertexCounts = vertexCounts == null ? new int[capacity] : Arrays.copyOf(vertexCounts, capacity);
            uniformStarts = uniformStarts == null ? new int[capacity] : Arrays.copyOf(uniformStarts, capacity);
            uniformCounts = uniformCounts == null ? new int[capacity] : Arrays.copyOf(uniformCounts, capacity);
            textureStarts = textureStarts == null ? new int[capacity] : Arrays.copyOf(textureStarts, capacity);
            textureCounts = textureCounts == null ? new int[capacity] : Arrays.copyOf(textureCounts, capacity);
            indexResources = indexResources == null ? new SemanticResourceId[capacity]
                    : Arrays.copyOf(indexResources, capacity);
            indexEncodings = indexEncodings == null ? new byte[capacity] : Arrays.copyOf(indexEncodings, capacity);
            scissors = scissors == null ? new boolean[capacity] : Arrays.copyOf(scissors, capacity);
            scissorX = scissorX == null ? new int[capacity] : Arrays.copyOf(scissorX, capacity);
            scissorY = scissorY == null ? new int[capacity] : Arrays.copyOf(scissorY, capacity);
            scissorWidth = scissorWidth == null ? new int[capacity] : Arrays.copyOf(scissorWidth, capacity);
            scissorHeight = scissorHeight == null ? new int[capacity] : Arrays.copyOf(scissorHeight, capacity);
            baseVertices = baseVertices == null ? new int[capacity] : Arrays.copyOf(baseVertices, capacity);
            firstElements = firstElements == null ? new int[capacity] : Arrays.copyOf(firstElements, capacity);
            elementCounts = elementCounts == null ? new int[capacity] : Arrays.copyOf(elementCounts, capacity);
            instanceCounts = instanceCounts == null ? new int[capacity] : Arrays.copyOf(instanceCounts, capacity);
            firstInstances = firstInstances == null ? new int[capacity] : Arrays.copyOf(firstInstances, capacity);
            indexed = indexed == null ? new boolean[capacity] : Arrays.copyOf(indexed, capacity);
        }

        private void ensureVertexCapacity(int required) {
            if (required <= vertexSlots.length) return;
            int capacity = grow(vertexSlots.length, required);
            vertexSlots = Arrays.copyOf(vertexSlots, capacity);
            vertexResources = Arrays.copyOf(vertexResources, capacity);
            vertexOffsets = Arrays.copyOf(vertexOffsets, capacity);
            vertexLengths = Arrays.copyOf(vertexLengths, capacity);
        }

        private void ensureUniformCapacity(int required) {
            if (required <= uniformNames.length) return;
            int capacity = grow(uniformNames.length, required);
            uniformNames = Arrays.copyOf(uniformNames, capacity);
            uniformResources = Arrays.copyOf(uniformResources, capacity);
            uniformOffsets = Arrays.copyOf(uniformOffsets, capacity);
            uniformLengths = Arrays.copyOf(uniformLengths, capacity);
        }

        private void ensureTextureCapacity(int required) {
            if (required <= textureNames.length) return;
            int capacity = grow(textureNames.length, required);
            textureNames = Arrays.copyOf(textureNames, capacity);
            textureViews = Arrays.copyOf(textureViews, capacity);
            samplers = Arrays.copyOf(samplers, capacity);
        }

        private static int grow(int current, int required) {
            int candidate = current < 1 ? 1 : current;
            while (candidate < required) {
                int next = candidate << 1;
                if (next <= candidate) return required;
                candidate = next;
            }
            return candidate;
        }

        private static final class Frozen extends AbstractList<CapturedDraw> {
            private final PipelineState[] pipelines;
            private final int[] vertexStarts, vertexCounts, uniformStarts, uniformCounts, textureStarts, textureCounts;
            private final SemanticResourceId[] indexResources;
            private final byte[] indexEncodings;
            private final boolean[] scissors, indexed;
            private final int[] scissorX, scissorY, scissorWidth, scissorHeight, baseVertices, firstElements,
                    elementCounts, instanceCounts, firstInstances;
            private final int[] vertexSlots;
            private final SemanticResourceId[] vertexResources;
            private final long[] vertexOffsets, vertexLengths;
            private final String[] uniformNames;
            private final SemanticResourceId[] uniformResources;
            private final long[] uniformOffsets, uniformLengths;
            private final String[] textureNames;
            private final SemanticResourceId[] textureViews, samplers;
            private final CapturedDraw[] cache;

            private Frozen(PipelineState[] pipelines, int[] vertexStarts, int[] vertexCounts, int[] uniformStarts,
                    int[] uniformCounts, int[] textureStarts, int[] textureCounts,
                    SemanticResourceId[] indexResources, byte[] indexEncodings, boolean[] scissors,
                    int[] scissorX, int[] scissorY, int[] scissorWidth, int[] scissorHeight, int[] baseVertices,
                    int[] firstElements, int[] elementCounts, int[] instanceCounts, int[] firstInstances,
                    boolean[] indexed, int[] vertexSlots, SemanticResourceId[] vertexResources, long[] vertexOffsets,
                    long[] vertexLengths, String[] uniformNames, SemanticResourceId[] uniformResources,
                    long[] uniformOffsets, long[] uniformLengths, String[] textureNames,
                    SemanticResourceId[] textureViews, SemanticResourceId[] samplers) {
                this.pipelines = pipelines;
                this.vertexStarts = vertexStarts;
                this.vertexCounts = vertexCounts;
                this.uniformStarts = uniformStarts;
                this.uniformCounts = uniformCounts;
                this.textureStarts = textureStarts;
                this.textureCounts = textureCounts;
                this.indexResources = indexResources;
                this.indexEncodings = indexEncodings;
                this.scissors = scissors;
                this.scissorX = scissorX;
                this.scissorY = scissorY;
                this.scissorWidth = scissorWidth;
                this.scissorHeight = scissorHeight;
                this.baseVertices = baseVertices;
                this.firstElements = firstElements;
                this.elementCounts = elementCounts;
                this.instanceCounts = instanceCounts;
                this.firstInstances = firstInstances;
                this.indexed = indexed;
                this.vertexSlots = vertexSlots;
                this.vertexResources = vertexResources;
                this.vertexOffsets = vertexOffsets;
                this.vertexLengths = vertexLengths;
                this.uniformNames = uniformNames;
                this.uniformResources = uniformResources;
                this.uniformOffsets = uniformOffsets;
                this.uniformLengths = uniformLengths;
                this.textureNames = textureNames;
                this.textureViews = textureViews;
                this.samplers = samplers;
                this.cache = new CapturedDraw[pipelines.length];
            }

            @Override
            public CapturedDraw get(int index) {
                if (index < 0 || index >= pipelines.length) throw new IndexOutOfBoundsException(index);
                CapturedDraw value = cache[index];
                if (value != null) return value;
                ArrayList<BufferBinding> vertices = new ArrayList<>(vertexCounts[index]);
                for (int i = 0; i < vertexCounts[index]; ++i) {
                    int source = vertexStarts[index] + i;
                    vertices.add(new BufferBinding(vertexSlots[source], vertexResources[source],
                            vertexOffsets[source], vertexLengths[source]));
                }
                ArrayList<UniformBinding> uniforms = new ArrayList<>(uniformCounts[index]);
                for (int i = 0; i < uniformCounts[index]; ++i) {
                    int source = uniformStarts[index] + i;
                    uniforms.add(new UniformBinding(uniformNames[source], uniformResources[source],
                            uniformOffsets[source], uniformLengths[source]));
                }
                ArrayList<TextureBinding> textures = new ArrayList<>(textureCounts[index]);
                for (int i = 0; i < textureCounts[index]; ++i) {
                    int source = textureStarts[index] + i;
                    textures.add(new TextureBinding(textureNames[source], textureViews[source], samplers[source]));
                }
                SemanticDrawState.IndexEncoding encoding = indexEncodings[index] < 0 ? null
                        : indexEncodings[index] == 0 ? SemanticDrawState.IndexEncoding.UINT16
                        : SemanticDrawState.IndexEncoding.UINT32;
                value = new CapturedDraw(pipelines[index], List.copyOf(vertices), indexResources[index], encoding,
                        List.copyOf(uniforms), List.copyOf(textures), scissors[index], scissorX[index], scissorY[index],
                        scissorWidth[index], scissorHeight[index], baseVertices[index], firstElements[index],
                        elementCounts[index], instanceCounts[index], firstInstances[index], indexed[index]);
                cache[index] = value;
                return value;
            }

            @Override
            public int size() { return pipelines.length; }
        }
    }

    private static final class FrozenDrawList extends AbstractList<CapturedDraw> {
        private final DrawBuffer.Frozen delegate;

        private FrozenDrawList(DrawBuffer.Frozen delegate) {
            this.delegate = delegate;
        }

        @Override
        public CapturedDraw get(int index) { return delegate.get(index); }

        @Override
        public int size() { return delegate.size(); }
    }

    private static final class ResourceState {
        private final SemanticResourceDescriptor descriptor;
        private long contentVersion;

        private ResourceState(SemanticResourceDescriptor descriptor, long contentVersion) {
            this.descriptor = descriptor;
            this.contentVersion = contentVersion;
        }

        SemanticResourceDescriptor descriptor() { return descriptor; }
        long contentVersion() { return contentVersion; }
        void contentVersion(long value) { contentVersion = value; }
    }

    public record ResourceSnapshot(SemanticResourceId id, SemanticResourceDescriptor descriptor,
            long contentVersion) {
        public ResourceSnapshot {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(descriptor, "descriptor");
            if (contentVersion < -1L) throw new IllegalArgumentException("contentVersion must be at least -1");
        }
    }

    public record CapturedWorldFrame(long sequence, int width, int height, CapturedViewState view,
            boolean complete,
            String rejection, List<CapturedDraw> draws, Map<SemanticResourceId, ResourceSnapshot> resources,
            long submissions) {
        public CapturedWorldFrame {
            if (sequence < 0L || width <= 0 || height <= 0 || submissions < 0L) {
                throw new IllegalArgumentException("invalid captured world frame metadata");
            }
            if (view == null && complete) throw new IllegalArgumentException("complete frame has no camera view");
            if (complete == (rejection != null)) {
                throw new IllegalArgumentException("complete frame and rejection must be mutually exclusive");
            }
            Objects.requireNonNull(draws, "draws");
            draws = draws instanceof FrozenDrawList ? draws : List.copyOf(draws);
            resources = Map.copyOf(Objects.requireNonNull(resources, "resources"));
        }
    }

    public record CapturedDraw(PipelineState pipeline, List<BufferBinding> vertexBuffers,
            SemanticResourceId indexBuffer, SemanticDrawState.IndexEncoding indexEncoding,
            List<UniformBinding> uniforms, List<TextureBinding> textures, boolean scissorEnabled,
            int scissorX, int scissorY, int scissorWidth, int scissorHeight, int baseVertex,
            int firstElement, int elementCount, int instanceCount, int firstInstance, boolean indexed) {
        public CapturedDraw {
            pipeline = Objects.requireNonNull(pipeline, "pipeline");
            vertexBuffers = List.copyOf(Objects.requireNonNull(vertexBuffers, "vertexBuffers"));
            uniforms = List.copyOf(Objects.requireNonNull(uniforms, "uniforms"));
            textures = List.copyOf(Objects.requireNonNull(textures, "textures"));
            if (indexed != (indexEncoding != null)) throw new IllegalArgumentException("draw index mode mismatch");
        }

        static CapturedDraw copy(SemanticDrawState source, int baseVertex, int firstElement, int elementCount,
                int instanceCount, int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding encoding) {
            Objects.requireNonNull(source, "state");
            ArrayList<BufferBinding> vertices = new ArrayList<>(source.vertexBufferCount());
            for (int i = 0; i < source.vertexBufferCount(); i++) {
                vertices.add(new BufferBinding(source.vertexBufferSlot(i), source.vertexBufferResource(i),
                        source.vertexBufferOffset(i), source.vertexBufferLength(i)));
            }
            ArrayList<UniformBinding> uniforms = new ArrayList<>(source.uniformCount());
            for (int i = 0; i < source.uniformCount(); i++) {
                uniforms.add(new UniformBinding(source.uniformName(i), source.uniformResource(i),
                        source.uniformOffset(i), source.uniformLength(i)));
            }
            ArrayList<TextureBinding> textures = new ArrayList<>(source.textureCount());
            for (int i = 0; i < source.textureCount(); i++) {
                textures.add(new TextureBinding(source.textureName(i), source.textureView(i), source.sampler(i)));
            }
            return new CapturedDraw(source.pipeline(), vertices, source.indexBuffer(), encoding, uniforms, textures,
                    source.scissorEnabled(), source.scissorX(), source.scissorY(), source.scissorWidth(),
                    source.scissorHeight(), baseVertex, firstElement, elementCount, instanceCount, firstInstance,
                    indexed);
        }
    }

    public record BufferBinding(int slot, SemanticResourceId resource, long offset, long length) {
        public BufferBinding {
            if (slot < 0 || slot >= 16 || offset < 0L || length <= 0L) {
                throw new IllegalArgumentException("invalid captured vertex buffer binding");
            }
            Objects.requireNonNull(resource, "resource");
        }
    }

    public record UniformBinding(String name, SemanticResourceId resource, long offset, long length) {
        public UniformBinding {
            if (name == null || name.isBlank() || offset < 0L || length <= 0L) {
                throw new IllegalArgumentException("invalid captured uniform binding");
            }
            Objects.requireNonNull(resource, "resource");
        }
    }

    public record TextureBinding(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
        public TextureBinding {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("invalid captured texture name");
            Objects.requireNonNull(textureView, "textureView");
            Objects.requireNonNull(sampler, "sampler");
        }
    }
}
