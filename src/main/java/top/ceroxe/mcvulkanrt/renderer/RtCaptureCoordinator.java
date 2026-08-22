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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.semantic.BorrowedByteWindow;
import top.ceroxe.mcvulkanrt.semantic.ContentPromotion;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.RenderPassState;
import top.ceroxe.mcvulkanrt.semantic.SemanticBufferSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticCommandSink;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureRegion;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame.BufferBinding;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame.Draw;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame.ResourceFact;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame.TextureBinding;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame.UniformBinding;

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
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G2");
    private static final int DEFAULT_MAXIMUM_DRAWS = 1_000_000;
    /*
     * G3 is intentionally isolated while the platform-neutral G2 contract is audited.  Keeping
     * this production singleton dormant prevents a diagnostic/property typo from turning the
     * semantic capture stream into an RT-specific side path.  Tests may still construct an
     * explicitly enabled coordinator to exercise G2 capture facts in isolation.
     */
    private static final RtCaptureCoordinator INSTANCE = new RtCaptureCoordinator(
            Integer.getInteger("mcvulkanrt.rt.capture.maximumDraws", DEFAULT_MAXIMUM_DRAWS), false);

    private final int maximumDraws;
    private volatile boolean enabled;
    private OwnedSemanticAssets assets;
    private final Map<SemanticResourceId, ResourceState> resources = new HashMap<>();
    private final DrawBuffer currentDraws;
    /**
     * Last immutable draw transaction. CapturedDraw records contain only semantic identities and ranges;
     * they never retain a borrowed OpenGL payload. A byte-for-byte equal terminal transaction can
     * therefore reuse this owned list without rebuilding hundreds of thousands of objects.
     */
    private FrozenDrawList previousFrozenDraws;
    private final HashSet<SemanticResourceId> usedResources = new HashSet<>();
    /** Source-close notifications are delayed until the captured frame has been consumed. */
    private final HashSet<SemanticResourceId> closedDuringWorld = new HashSet<>();
    /** One G2 ownership hold per resource used by the current world interval. */
    private final HashSet<SemanticResourceId> captureHeldResources = new HashSet<>();
    private SemanticWorldFrame latest;
    private SemanticFramePackage latestPackage;
    private SemanticFramePackage.Builder packageBuilder;
    private boolean worldActive;
    /** World commands have ended, but the native encoder's terminal submit is still pending. */
    private boolean awaitingTerminalSubmission;
    /** Backpressure from the serialized RT worker; false skips an expensive candidate frame. */
    private boolean captureAdmissionAllowed = true;
    private boolean closed;
    private String rejection;
    private long worldSequence;
    private long submissions;
    private SemanticViewState viewState;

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
        closePackage(latestPackage);
        latestPackage = null;
        previousFrozenDraws = null;
        closedDuringWorld.clear();
        captureHeldResources.clear();
        awaitingTerminalSubmission = false;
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

    /** Attaches the sole immutable G2 package sink before the first world interval. */
    public synchronized void attachPackageBuilder(SemanticFramePackage.Builder builder) {
        guard();
        if (worldActive) throw new IllegalStateException("cannot attach package builder during world capture");
        if (packageBuilder != null && packageBuilder != builder) {
            throw new IllegalStateException("RT capture coordinator already has a different package builder");
        }
        packageBuilder = Objects.requireNonNull(builder, "builder");
    }

    /** Starts a new world capture interval on the Minecraft render thread. */
    public synchronized void beginWorldFrame() {
        beginWorldFrame(null);
    }

    /** Starts a world interval with the exact camera facts used by that interval. */
    public synchronized void beginWorldFrame(SemanticViewState view) {
        guard();
        if (!enabled) return;
        if (!captureAdmissionAllowed) return;
        if (worldActive) throw new IllegalStateException("world capture is already active");
        // A frame that was not consumed before the next vanilla world interval is stale.  Release
        // its explicit G2 holds before beginning a new bounded capture window.
        releaseCaptureHolds(latest);
        latest = null;
        closePackage(latestPackage);
        latestPackage = null;
        worldActive = true;
        viewState = view;
        currentDraws.clear();
        usedResources.clear();
        closedDuringWorld.clear();
        captureHeldResources.clear();
        awaitingTerminalSubmission = false;
        rejection = null;
        submissions = 0L;
        worldSequence = Math.addExact(worldSequence, 1L);
        if (packageBuilder != null) packageBuilder.begin(worldSequence);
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
        awaitingTerminalSubmission = true;
        if (packageBuilder != null) packageBuilder.closeCommandInterval();
        if (viewState == null) reject("world capture has no camera view state");
        currentDraws.observeProbe();
        // Probe-only smoke derives shader-pack facts from the still-live flat capture arrays.
        // Freezing those arrays would manufacture a frame-sized object graph with no consumer.
        // Normal callers, including the isolated coordinator tests, retain the public completed
        // frame contract even before a runtime is registered.
        if (!RendererApiCaptureProbe.enabled() || RendererApiRuntime.current().active()) {
            Map<SemanticResourceId, ResourceFact> capturedResources = snapshotResources();
            List<Draw> frozenDraws = currentDraws.freeze(previousFrozenDraws);
            previousFrozenDraws = (FrozenDrawList) frozenDraws;
            latest = new SemanticWorldFrame(
                    worldSequence,
                    width,
                    height,
                    viewState,
                    rejection == null,
                    rejection,
                    frozenDraws,
                    capturedResources,
                    currentDraws.structureSignature(),
                    submissions
            );
        }
        currentDraws.clear();
        usedResources.clear();
        viewState = null;
    }

    /** Returns and consumes the newest world snapshot exactly once. */
    public synchronized Optional<SemanticWorldFrame> pollLatestWorldFrame() {
        guard();
        if (!enabled) return Optional.empty();
        SemanticWorldFrame value = latest;
        latest = null;
        return Optional.ofNullable(value);
    }

    /** Returns and consumes the immutable G2 product exactly once. */
    public synchronized Optional<SemanticFramePackage> pollLatestSemanticFramePackage() {
        guard();
        if (!enabled) return Optional.empty();
        if (latest != null && latest.submissions() != submissions) {
            latest = new SemanticWorldFrame(latest.sequence(), latest.width(), latest.height(), latest.view(),
                    latest.complete(), latest.rejection(), latest.draws(), latest.resources(),
                    latest.structureSignature(), submissions);
        }
        if (latestPackage == null && latest != null && packageBuilder != null && assets != null
                && packageBuilder.activeFor(latest.sequence())) {
            latestPackage = packageBuilder.seal(latest, assets);
        }
        SemanticFramePackage value = latestPackage;
        latestPackage = null;
        return Optional.ofNullable(value);
    }

    /**
     * Seals and consumes one package when G3 is isolated. This keeps the production G2 boundary
     * live and observable without constructing a renderer backend or retaining a frame after the
     * terminal submit callback.
     */
    public synchronized void consumeLatestSemanticFramePackageForG2Audit() {
        SemanticFramePackage frame = pollLatestSemanticFramePackage().orElse(null);
        if (frame == null) return;
        try {
            LOGGER.info("G2 semantic package sealed sequence={} complete={} events={} baselineEvents={}"
                            + " submissions={} rejections={} uniquePayloads={} capturedPayloadReferences={}",
                    frame.world().sequence(), frame.complete(), frame.events().size(),
                    frame.baselineEvents().size(), frame.submissions().size(), frame.rejections().size(),
                    frame.ownership().uniqueCapturedPayloads(),
                    frame.ownership().capturedPayloadReferences());
            if (!frame.rejections().isEmpty()) {
                LOGGER.info("G2 semantic package rejection samples sequence={} reasons={}", frame.world().sequence(),
                        frame.rejections().stream().limit(3).map(SemanticFramePackage.Rejection::reason).toList());
            }
        } finally {
            frame.close();
        }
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
        // Transient uploads expire at the native callback boundary. During an admitted RT world
        // interval they are part of the immutable candidate frame, so promote them while the
        // borrowed window is still valid; otherwise worker-side geometry decoding can never prove
        // the source bytes and the first RT frame is doomed to fail closed.
        if (worldActive && assets != null && source != null) {
            try {
                assets.promote(slice, source);
            } catch (RuntimeException failure) {
                reject("borrowed RT source promotion failed: " + failure.getMessage());
            }
        }
        observeContent(slice.resource(), contentVersion);
    }

    @Override
    public synchronized void textureContentObserved(SemanticTextureRegion region, ContentPromotion promotion) {
        observeContent(region.texture(), promotion.resourceVersion());
    }

    @Override
    public synchronized void textureContentBorrowed(SemanticTextureRegion region, BorrowedByteWindow source,
            long contentVersion) {
        if (worldActive && assets != null && source != null) {
            ResourceState state = resources.get(region.texture());
            if (state != null && state.descriptor() instanceof SemanticResourceDescriptor.Texture) {
                try {
                    assets.promoteTexture(region, source);
                } catch (RuntimeException failure) {
                    reject("borrowed RT texture promotion failed: " + failure.getMessage());
                }
            }
        }
        observeContent(region.texture(), contentVersion);
    }

    /** Applies the serialized worker's per-frame admission decision before capture begins. */
    public synchronized void setCaptureAdmissionAllowed(boolean allowed) {
        guard();
        captureAdmissionAllowed = allowed;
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
        pass.depthAttachment().ifPresent(attachment -> {
            markUsed(attachment.textureView());
            attachment.lifecycle().resolveTextureView().ifPresent(this::markUsed);
        });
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
    public synchronized void presented(SemanticResourceId textureView, int width, int height) {
        guard();
        if (!awaitingTerminalSubmission && !worldActive && latest == null) return;
        Objects.requireNonNull(textureView, "textureView");
        if (latest != null && (width != latest.width() || height != latest.height())) {
            reject("presentation extent does not match captured world extent");
            return;
        }
        markUsed(textureView);
        ResourceState state = resources.get(textureView);
        if (!(state != null && state.descriptor() instanceof SemanticResourceDescriptor.TextureView view)) {
            reject("presentation references an unknown texture view: " + textureView);
            return;
        }
        ResourceState parent = resources.get(view.texture());
        if (parent == null) {
            reject("presentation texture parent is not live: " + view.texture());
            return;
        }
        if (latest != null) {
            latest = new SemanticWorldFrame(latest.sequence(), latest.width(), latest.height(), latest.view(),
                    latest.complete(), latest.rejection(), latest.draws(), snapshotResources(),
                    latest.structureSignature(), latest.submissions());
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
        ArrayList<top.ceroxe.mcvulkanrt.semantic.SemanticDrawPacket> decodedPackets = new ArrayList<>();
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
                decodedPackets.add(top.ceroxe.mcvulkanrt.semantic.SemanticDrawPacket.capture(state,
                        Math.toIntExact(baseVertex), Math.toIntExact(first), Math.toIntExact(count),
                        Math.toIntExact(instances), Math.toIntExact(firstInstance), indexed, indexEncoding));
                markDrawResources(drawIndex);
            }
            if (packageBuilder != null) packageBuilder.enrichLastIndirectDraw(decodedPackets);
        } catch (RuntimeException failure) {
            reject("indirect command decode failed: " + failure.getMessage());
        }
    }

    @Override
    public synchronized void submitted(long submitIndex, long commandCount) {
        if (worldActive || awaitingTerminalSubmission) {
            if (submissions != 0L) {
                reject("multiple terminal submits observed for one world capture");
                return;
            }
            submissions = Math.addExact(submissions, 1L);
            awaitingTerminalSubmission = false;
        }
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
        awaitingTerminalSubmission = false;
        currentDraws.clear();
        usedResources.clear();
        releaseCaptureHolds(latest);
        resources.clear();
        latest = null;
        closePackage(latestPackage);
        latestPackage = null;
        previousFrozenDraws = null;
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

    private Map<SemanticResourceId, ResourceFact> snapshotResources() {
        HashMap<SemanticResourceId, ResourceFact> result = new HashMap<>();
        for (SemanticResourceId id : usedResources) {
            ResourceState state = resources.get(id);
            if (state == null) {
                reject("draw references a resource that closed before world capture ended: " + id);
                continue;
            }
            result.put(id, new ResourceFact(id, state.descriptor(), state.contentVersion()));
            if (state.descriptor() instanceof SemanticResourceDescriptor.TextureView view) {
                ResourceState texture = resources.get(view.texture());
                if (texture == null) {
                    reject("texture view parent closed before world capture ended: " + id);
                } else {
                    result.putIfAbsent(view.texture(), new ResourceFact(view.texture(), texture.descriptor(),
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
        if ((!worldActive && !awaitingTerminalSubmission) || id == null || !usedResources.add(id)) return;
        if (assets != null && captureHeldResources.add(id)) assets.retainForCapture(id);
    }

    /**
     * Releases only the explicit G2 holds belonging to one consumed frame.  The API projector has
     * its own in-flight retirement ledger; releasing here therefore cannot invalidate a provider
     * generation that was already assembled from the promoted bytes.
     */
    public synchronized void releaseCapturedFrame(SemanticWorldFrame frame) {
        Objects.requireNonNull(frame, "frame");
        releaseCaptureHolds(frame);
        if (latest == frame) latest = null;
    }

    private void releaseCaptureHolds(SemanticWorldFrame frame) {
        if (frame == null || assets == null) return;
        for (SemanticResourceId id : frame.resources().keySet()) {
            assets.releaseCapture(id);
            captureHeldResources.remove(id);
            if (closedDuringWorld.remove(id)) resources.remove(id);
        }
    }

    private void reject(String reason) {
        String checked = Objects.requireNonNull(reason, "reason");
        if (rejection == null) rejection = checked;
        if (packageBuilder != null) packageBuilder.reject(checked);
        if (latest != null && latest.complete()) {
            latest = new SemanticWorldFrame(latest.sequence(), latest.width(), latest.height(), latest.view(),
                    false, rejection, latest.draws(), latest.resources(), latest.structureSignature(),
                    latest.submissions());
        }
    }

    private static void closePackage(SemanticFramePackage value) {
        if (value != null) value.close();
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
        private long structureSignature = 0xcbf29ce484222325L;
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
        private boolean[] uniformDynamics = new boolean[INITIAL_FLAT_CAPACITY];
        private int[] uniformArrayElements = filledArray(INITIAL_FLAT_CAPACITY, -1);
        private String[] textureNames = new String[INITIAL_FLAT_CAPACITY];
        private SemanticResourceId[] textureViews = new SemanticResourceId[INITIAL_FLAT_CAPACITY];
        private SemanticResourceId[] samplers = new SemanticResourceId[INITIAL_FLAT_CAPACITY];
        private int[] textureArrayElements = filledArray(INITIAL_FLAT_CAPACITY, -1);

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
                uniformDynamics[target] = source.uniformDynamic(index);
                uniformArrayElements[target] = source.uniformArrayElement(index);
            }
            for (int index = 0; index < textureCount; ++index) {
                int target = textureSize++;
                textureNames[target] = Objects.requireNonNull(source.textureName(index), "texture name");
                textureViews[target] = Objects.requireNonNull(source.textureView(index), "texture view");
                samplers[target] = Objects.requireNonNull(source.sampler(index), "sampler");
                textureArrayElements[target] = source.textureArrayElement(index);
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
            structureSignature = mix(structureSignature, source.pipeline().label().hashCode());
            structureSignature = mix(structureSignature, source.pipeline().shaders().vertexModule().hashCode());
            structureSignature = mix(structureSignature, source.pipeline().shaders().fragmentModule().hashCode());
            structureSignature = mix(structureSignature, vertexCount);
            for (int index = vertexStart; index < vertexSize; ++index) {
                structureSignature = mix(structureSignature, vertexSlots[index]);
                structureSignature = mix(structureSignature, vertexResources[index].value());
                structureSignature = mix(structureSignature, vertexOffsets[index]);
                structureSignature = mix(structureSignature, vertexLengths[index]);
            }
            for (int index = uniformStart; index < uniformSize; ++index) {
                structureSignature = mix(structureSignature, uniformNames[index].hashCode());
                structureSignature = mix(structureSignature, uniformResources[index].value());
                structureSignature = mix(structureSignature, uniformOffsets[index]);
                structureSignature = mix(structureSignature, uniformLengths[index]);
                structureSignature = mix(structureSignature, uniformArrayElements[index]);
                structureSignature = mix(structureSignature, uniformDynamics[index] ? 1L : 0L);
            }
            for (int index = textureStart; index < textureSize; ++index) {
                structureSignature = mix(structureSignature, textureNames[index].hashCode());
                structureSignature = mix(structureSignature, textureViews[index].value());
                structureSignature = mix(structureSignature, samplers[index].value());
                structureSignature = mix(structureSignature, textureArrayElements[index]);
            }
            structureSignature = mix(structureSignature, indexResources[draw] == null ? 0L : indexResources[draw].value());
            structureSignature = mix(structureSignature, indexEncodings[draw]);
            structureSignature = mix(structureSignature, baseVertex);
            structureSignature = mix(structureSignature, firstElement);
            structureSignature = mix(structureSignature, elementCount);
            structureSignature = mix(structureSignature, instanceCount);
            structureSignature = mix(structureSignature, firstInstance);
            structureSignature = mix(structureSignature, indexed ? 1L : 0L);
            return draw;
        }

        private static long mix(long value, long component) {
            return (value ^ component) * 0x100000001b3L;
        }

        private long structureSignature() {
            return mix(structureSignature, drawCount);
        }

        private List<Draw> freeze(FrozenDrawList previous) {
            if (previous != null && previous.matches(this)) return previous;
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
                    Arrays.copyOf(uniformDynamics, uniformSize),
                    Arrays.copyOf(uniformArrayElements, uniformSize),
                    Arrays.copyOf(textureNames, textureSize), Arrays.copyOf(textureViews, textureSize),
                    Arrays.copyOf(samplers, textureSize), Arrays.copyOf(textureArrayElements, textureSize)));
        }

        private void clear() {
            Arrays.fill(pipelines, 0, drawCount, null);
            Arrays.fill(indexResources, 0, drawCount, null);
            Arrays.fill(vertexResources, 0, vertexSize, null);
            Arrays.fill(uniformNames, 0, uniformSize, null);
            Arrays.fill(uniformResources, 0, uniformSize, null);
            Arrays.fill(uniformDynamics, 0, uniformSize, false);
            Arrays.fill(uniformArrayElements, 0, uniformSize, -1);
            Arrays.fill(textureNames, 0, textureSize, null);
            Arrays.fill(textureViews, 0, textureSize, null);
            Arrays.fill(samplers, 0, textureSize, null);
            Arrays.fill(textureArrayElements, 0, textureSize, -1);
            drawCount = 0;
            structureSignature = 0xcbf29ce484222325L;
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
            uniformDynamics = Arrays.copyOf(uniformDynamics, capacity);
            uniformArrayElements = Arrays.copyOf(uniformArrayElements, capacity);
        }

        private void ensureTextureCapacity(int required) {
            if (required <= textureNames.length) return;
            int capacity = grow(textureNames.length, required);
            textureNames = Arrays.copyOf(textureNames, capacity);
            textureViews = Arrays.copyOf(textureViews, capacity);
            samplers = Arrays.copyOf(samplers, capacity);
            textureArrayElements = Arrays.copyOf(textureArrayElements, capacity);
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

        private static int[] filledArray(int length, int value) {
            int[] result = new int[length];
            Arrays.fill(result, value);
            return result;
        }

        private static final class Frozen extends AbstractList<Draw> {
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
            private final boolean[] uniformDynamics;
            private final int[] uniformArrayElements;
            private final String[] textureNames;
            private final SemanticResourceId[] textureViews, samplers;
            private final int[] textureArrayElements;
            private final Draw[] cache;

            private Frozen(PipelineState[] pipelines, int[] vertexStarts, int[] vertexCounts, int[] uniformStarts,
                    int[] uniformCounts, int[] textureStarts, int[] textureCounts,
                    SemanticResourceId[] indexResources, byte[] indexEncodings, boolean[] scissors,
                    int[] scissorX, int[] scissorY, int[] scissorWidth, int[] scissorHeight, int[] baseVertices,
                    int[] firstElements, int[] elementCounts, int[] instanceCounts, int[] firstInstances,
                    boolean[] indexed, int[] vertexSlots, SemanticResourceId[] vertexResources, long[] vertexOffsets,
                    long[] vertexLengths, String[] uniformNames, SemanticResourceId[] uniformResources,
                    long[] uniformOffsets, long[] uniformLengths, boolean[] uniformDynamics,
                    int[] uniformArrayElements, String[] textureNames,
                    SemanticResourceId[] textureViews, SemanticResourceId[] samplers,
                    int[] textureArrayElements) {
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
                this.uniformDynamics = uniformDynamics;
                this.uniformArrayElements = uniformArrayElements;
                this.textureNames = textureNames;
                this.textureViews = textureViews;
                this.samplers = samplers;
                this.textureArrayElements = textureArrayElements;
                this.cache = new Draw[pipelines.length];
            }

            @Override
            public Draw get(int index) {
                if (index < 0 || index >= pipelines.length) throw new IndexOutOfBoundsException(index);
                Draw value = cache[index];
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
                            uniformOffsets[source], uniformLengths[source], uniformDynamics[source],
                            uniformArrayElements[source]));
                }
                ArrayList<TextureBinding> textures = new ArrayList<>(textureCounts[index]);
                for (int i = 0; i < textureCounts[index]; ++i) {
                    int source = textureStarts[index] + i;
                    textures.add(new TextureBinding(textureNames[source], textureViews[source], samplers[source],
                            textureArrayElements[source]));
                }
                SemanticDrawState.IndexEncoding encoding = indexEncodings[index] < 0 ? null
                        : indexEncodings[index] == 0 ? SemanticDrawState.IndexEncoding.UINT16
                        : SemanticDrawState.IndexEncoding.UINT32;
                value = new Draw(pipelines[index], List.copyOf(vertices), indexResources[index], encoding,
                        List.copyOf(uniforms), List.copyOf(textures), scissors[index], scissorX[index], scissorY[index],
                        scissorWidth[index], scissorHeight[index], baseVertices[index], firstElements[index],
                        elementCounts[index], instanceCounts[index], firstInstances[index], indexed[index]);
                cache[index] = value;
                return value;
            }

            @Override
            public int size() { return pipelines.length; }

            private boolean matches(DrawBuffer source) {
                Objects.requireNonNull(source, "source");
                if (pipelines.length != source.drawCount
                        || vertexResources.length != source.vertexSize
                        || uniformResources.length != source.uniformSize
                        || textureViews.length != source.textureSize) return false;
                if (!Arrays.equals(pipelines, 0, pipelines.length,
                        source.pipelines, 0, source.drawCount)
                        || !Arrays.equals(vertexStarts, 0, vertexStarts.length,
                                source.vertexStarts, 0, source.drawCount)
                        || !Arrays.equals(vertexCounts, 0, vertexCounts.length,
                                source.vertexCounts, 0, source.drawCount)
                        || !Arrays.equals(uniformStarts, 0, uniformStarts.length,
                                source.uniformStarts, 0, source.drawCount)
                        || !Arrays.equals(uniformCounts, 0, uniformCounts.length,
                                source.uniformCounts, 0, source.drawCount)
                        || !Arrays.equals(textureStarts, 0, textureStarts.length,
                                source.textureStarts, 0, source.drawCount)
                        || !Arrays.equals(textureCounts, 0, textureCounts.length,
                                source.textureCounts, 0, source.drawCount)
                        || !Arrays.equals(indexResources, 0, indexResources.length,
                                source.indexResources, 0, source.drawCount)
                        || !Arrays.equals(indexEncodings, 0, indexEncodings.length,
                                source.indexEncodings, 0, source.drawCount)
                        || !Arrays.equals(scissors, 0, scissors.length,
                                source.scissors, 0, source.drawCount)
                        || !Arrays.equals(scissorX, 0, scissorX.length,
                                source.scissorX, 0, source.drawCount)
                        || !Arrays.equals(scissorY, 0, scissorY.length,
                                source.scissorY, 0, source.drawCount)
                        || !Arrays.equals(scissorWidth, 0, scissorWidth.length,
                                source.scissorWidth, 0, source.drawCount)
                        || !Arrays.equals(scissorHeight, 0, scissorHeight.length,
                                source.scissorHeight, 0, source.drawCount)
                        || !Arrays.equals(baseVertices, 0, baseVertices.length,
                                source.baseVertices, 0, source.drawCount)
                        || !Arrays.equals(firstElements, 0, firstElements.length,
                                source.firstElements, 0, source.drawCount)
                        || !Arrays.equals(elementCounts, 0, elementCounts.length,
                                source.elementCounts, 0, source.drawCount)
                        || !Arrays.equals(instanceCounts, 0, instanceCounts.length,
                                source.instanceCounts, 0, source.drawCount)
                        || !Arrays.equals(firstInstances, 0, firstInstances.length,
                                source.firstInstances, 0, source.drawCount)
                        || !Arrays.equals(indexed, 0, indexed.length,
                                source.indexed, 0, source.drawCount)) return false;
                return Arrays.equals(vertexSlots, 0, vertexSlots.length,
                                source.vertexSlots, 0, source.vertexSize)
                        && Arrays.equals(vertexResources, 0, vertexResources.length,
                                source.vertexResources, 0, source.vertexSize)
                        && Arrays.equals(vertexOffsets, 0, vertexOffsets.length,
                                source.vertexOffsets, 0, source.vertexSize)
                        && Arrays.equals(vertexLengths, 0, vertexLengths.length,
                                source.vertexLengths, 0, source.vertexSize)
                        && Arrays.equals(uniformNames, 0, uniformNames.length,
                                source.uniformNames, 0, source.uniformSize)
                        && Arrays.equals(uniformResources, 0, uniformResources.length,
                                source.uniformResources, 0, source.uniformSize)
                        && Arrays.equals(uniformOffsets, 0, uniformOffsets.length,
                                source.uniformOffsets, 0, source.uniformSize)
                        && Arrays.equals(uniformLengths, 0, uniformLengths.length,
                                source.uniformLengths, 0, source.uniformSize)
                        && Arrays.equals(uniformDynamics, 0, uniformDynamics.length,
                                source.uniformDynamics, 0, source.uniformSize)
                        && Arrays.equals(uniformArrayElements, 0, uniformArrayElements.length,
                                source.uniformArrayElements, 0, source.uniformSize)
                        && Arrays.equals(textureNames, 0, textureNames.length,
                                source.textureNames, 0, source.textureSize)
                        && Arrays.equals(textureViews, 0, textureViews.length,
                                source.textureViews, 0, source.textureSize)
                        && Arrays.equals(samplers, 0, samplers.length,
                                source.samplers, 0, source.textureSize)
                        && Arrays.equals(textureArrayElements, 0, textureArrayElements.length,
                                source.textureArrayElements, 0, source.textureSize);
            }
        }
    }

    private static final class FrozenDrawList extends AbstractList<Draw>
            implements SemanticWorldFrame.ImmutableDrawList {
        private final DrawBuffer.Frozen delegate;

        private FrozenDrawList(DrawBuffer.Frozen delegate) {
            this.delegate = delegate;
        }

        @Override
        public Draw get(int index) { return delegate.get(index); }

        @Override
        public int size() { return delegate.size(); }

        private boolean matches(DrawBuffer source) {
            return delegate.matches(source);
        }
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

}
