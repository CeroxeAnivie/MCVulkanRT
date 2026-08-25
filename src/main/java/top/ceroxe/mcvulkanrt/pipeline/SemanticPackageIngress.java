package top.ceroxe.mcvulkanrt.pipeline;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import top.ceroxe.mcvulkanrt.semantic.BorrowedByteWindow;
import top.ceroxe.mcvulkanrt.semantic.BorrowedPayloadLease;
import top.ceroxe.mcvulkanrt.semantic.ContentPromotion;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.RenderPassState;
import top.ceroxe.mcvulkanrt.semantic.SemanticBufferSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticCommandSink;
import top.ceroxe.mcvulkanrt.semantic.SemanticCommandReducer;
import top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawPacket;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticEventSequenceRecorder;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticIndirectDrawPacket;
import top.ceroxe.mcvulkanrt.semantic.SemanticMultiDrawPacket;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureRegion;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;
import top.ceroxe.mcvulkanrt.semantic.SynchronousSemanticStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bounded producer/consumer ingress for the semantic package in every mode.
 *
 * <p>The Render thread only writes immutable semantic references, primitive facts, and bounded
 * native leases into preallocated chunks. Package event materialization, payload indexing and
 * draw-marker updates run on the worker. A full chunk is an integrity failure: the producer never
 * drops a command or overwrites an older frame.</p>
 */
public final class SemanticPackageIngress implements SemanticCommandSink, SemanticCommandReducer, AutoCloseable {
    private static final int DEFAULT_CHUNK_SLOTS = 4096;
    private static final int DEFAULT_CHUNKS = 64;
    private static final boolean HIGH_OBSERVATION = Boolean.getBoolean("mcvulkanrt.semantic.audit")
            || Boolean.getBoolean("mcvulkanrt.semantic.replay");
    /** A malformed producer must not keep a terminal submit pending forever. */
    private static final int MAX_SUBMITTED_RETRIES = 3;
    private static final Logger OBSERVATION_LOGGER = LoggerFactory.getLogger("MCVulkanRT/G2Ingress");

    private final SemanticFramePackage.Builder target;
    private final SemanticCommandSink workerObserver;
    private final SemanticCommandSink dispatchTarget;
    /** Non-null in production: all semantic reduction runs on this worker thread. */
    private final SemanticCommandReducer workerReducer;
    private final ArrayBlockingQueue<Chunk> ready;
    private final ArrayBlockingQueue<Chunk> free;
    /** Counts chunks published but not fully reduced; this closes the poll/inFlight race. */
    private final AtomicInteger pendingChunks = new AtomicInteger();
    /** Monotonic worker acknowledgements for seal/abort control barriers. */
    private final AtomicLong boundarySequence = new AtomicLong();
    private final AtomicLong boundaryApplied = new AtomicLong();
    private final AtomicReference<RuntimeException> failure = new AtomicReference<>();
    /** High-observation-only physical dispatch ledger; ordinary mode pays no counter cost. */
    private final long[] sealDispatchCounts = HIGH_OBSERVATION ? new long[Op.values().length] : null;
    private boolean dispatchLedgerOpen;
    private final Runnable overflowHandler;
    private final Runnable beganHandler;
    private final Runnable submittedHandler;
    /**
     * The sole worker-side ownership store. Ordinary producers never mutate this store while
     * native leases are in flight; the ingress worker applies them in publication order. This is
     * the ownership handoff that keeps the Render thread from performing a second copy into the
     * PagedByteStore.
     */
    private volatile OwnedSemanticAssets sourceAssets;
    /** Holds keep resources alive from producer enqueue until worker promotion completes. */
    private final java.util.HashMap<SemanticResourceId, Integer> deferredHolds = new java.util.HashMap<>();
    private final Thread worker;
    private Chunk producer;
    private final Slot dropped = new Slot();
    private volatile boolean closing;
    private volatile boolean closed;
    /**
     * World-command admission is disabled while the previous immutable package is sealing.
     * Resource/payload admission is deliberately independent: a native upload may complete
     * after the command interval closes, and dropping that payload would leave a registered
     * resource with an unverifiable initial revision.
     */
    private volatile boolean accepting = true;
    private volatile boolean payloadAccepting = true;
    /** Worker-confined frame gate: terminal callbacks are legal only after BEGIN_FRAME. */
    private boolean frameOpen;
    /** Submit and tail are separate physical facts; seal only after both are reduced. */
    private boolean submittedObserved;
    private boolean submissionTailObserved;
    private long preFrameSubmitCount;
    /** High-observation-only reduction totals used to prove the seal barrier consumed all draws. */
    private long observedReducedDraws;
    private long observedReducedDrawBatches;
    private long observedReducedMultiChildren;
    /** High-observation-only payload handoff counters for diagnosing initial-content gaps. */
    private long observedPayloadQueued;
    private long observedPayloadReduced;
    private long observedPayloadBytes;
    private long observedLargePayloadStates;
    /*
     * Persistent binding commands are state transitions. Re-emitting the same transition for
     * every terrain draw creates a queue item and a package Event without changing replay state.
     * Ordinary mode keeps the last transition per binding and suppresses only an exact duplicate;
     * high observation deliberately retains the physical callback sequence for its audit.
     */
    private long ordinaryPendingDraws;
    private final LinkedHashMap<TargetKey, PendingTargetWrite> ordinaryPendingTargetWrites = new LinkedHashMap<>();
    /** Primitive draw facts transferred as one worker-owned run; no per-draw command object. */
    private int[] reducerBaseVertices = new int[1024];
    private int[] reducerFirstElements = new int[1024];
    private int[] reducerElementCounts = new int[1024];
    private int[] reducerInstanceCounts = new int[1024];
    private int[] reducerFirstInstances = new int[1024];
    private boolean[] reducerIndexed = new boolean[1024];
    private SemanticDrawState.IndexEncoding[] reducerEncodings = new SemanticDrawState.IndexEncoding[1024];
    private int reducerDrawCount;
    /*
     * Persistent binding transitions are state, not per-draw facts.  The producer keeps this
     * small canonical cache so terrain batches do not enqueue the same transition millions of
     * times.  Dynamic uniforms intentionally stay uncached: SynchronousSemanticStream clears
     * them after each draw, so every dynamic range is a real draw input.
     */
    private PipelineState reducerPipeline;
    private final java.util.HashMap<Integer, VertexBindingFact> reducerVertexBindings = new java.util.HashMap<>();
    private SemanticResourceId reducerIndexBuffer;
    private SemanticDrawState.IndexEncoding reducerIndexEncoding;
    private final java.util.HashMap<String, RangeBindingFact> reducerUniformBindings = new java.util.HashMap<>();
    private final java.util.HashMap<String, TextureBindingFact> reducerTextureBindings = new java.util.HashMap<>();
    private ScissorFact reducerScissor;

    public SemanticPackageIngress(SemanticFramePackage.Builder target) {
        this(target, DEFAULT_CHUNKS, DEFAULT_CHUNK_SLOTS, () -> { }, () -> { });
    }

    public SemanticPackageIngress(SemanticFramePackage.Builder target, int chunks, int slotsPerChunk,
            Runnable overflowHandler, Runnable submittedHandler) {
        this(target, chunks, slotsPerChunk, overflowHandler, () -> { }, submittedHandler);
    }

    public SemanticPackageIngress(SemanticFramePackage.Builder target, int chunks, int slotsPerChunk,
            Runnable overflowHandler, Runnable beganHandler, Runnable submittedHandler) {
        this(target, chunks, slotsPerChunk, overflowHandler, beganHandler, submittedHandler, null);
    }

    /**
     * Adds an optional worker-side observer. It consumes the same ordered slots as the package
     * builder, so its frame boundary cannot drift ahead of asynchronous reduction.
     */
    public SemanticPackageIngress(SemanticFramePackage.Builder target, int chunks, int slotsPerChunk,
            Runnable overflowHandler, Runnable beganHandler, Runnable submittedHandler,
            SemanticCommandSink workerObserver) {
        this(target, null, chunks, slotsPerChunk, overflowHandler, beganHandler, submittedHandler, workerObserver);
    }

    /**
     * Production constructor.  The reducer is deliberately created here, beside the bounded
     * queue, so the native callback path cannot accidentally call it synchronously again.
     */
    public SemanticPackageIngress(SemanticFramePackage.Builder target, OwnedSemanticAssets assets,
            int chunks, int slotsPerChunk, Runnable overflowHandler, Runnable beganHandler,
            Runnable submittedHandler, SemanticCommandSink workerObserver) {
        this.target = Objects.requireNonNull(target, "target");
        if (chunks <= 0 || slotsPerChunk <= 0) throw new IllegalArgumentException("invalid ingress capacity");
        this.ready = new ArrayBlockingQueue<>(chunks);
        this.free = new ArrayBlockingQueue<>(chunks);
        this.overflowHandler = Objects.requireNonNull(overflowHandler, "overflowHandler");
        this.beganHandler = Objects.requireNonNull(beganHandler, "beganHandler");
        this.submittedHandler = Objects.requireNonNull(submittedHandler, "submittedHandler");
        this.workerObserver = workerObserver;
        this.dispatchTarget = workerObserver == null ? this.target
                : new top.ceroxe.mcvulkanrt.semantic.SemanticCommandFanout(this.target, workerObserver);
        this.workerReducer = assets == null ? null : new top.ceroxe.mcvulkanrt.semantic.SynchronousSemanticStream(
                assets, new top.ceroxe.mcvulkanrt.semantic.SemanticStateCatalog(
                        Integer.getInteger("mcvulkanrt.semantic.maximumPipelines", 8_192)),
                this.dispatchTarget,
                Integer.getInteger("mcvulkanrt.semantic.maximumNamedBindings", 256));
        for (int index = 0; index < chunks; ++index) free.add(new Chunk(slotsPerChunk));
        worker = new Thread(this::run, "mcvulkanrt-semantic-worker");
        worker.setDaemon(true);
        worker.start();
    }

    /** Called by the frame coordinator before the first physical event of a frame. */
    public void beginFrame(long sequence) {
        if (sequence < 0L) throw new IllegalArgumentException("frame sequence must be non-negative");
        clearPendingSummaries();
        accepting = true;
        payloadAccepting = true;
        Slot slot = put(Op.BEGIN_FRAME);
        slot.p = sequence;
    }

    public boolean accepting() {
        return accepting && !closing && !closed && failure.get() == null;
    }

    /** Returns whether resource metadata and payload leases may still enter the worker queue. */
    public boolean payloadAccepting() {
        return payloadAccepting && !closing && !closed && failure.get() == null;
    }

    public void setAccepting(boolean value) {
        if (!closing && !closed) accepting = value;
    }

    /** Attaches the asset store before deferred payloads are published. */
    public void attachSourceAssets(OwnedSemanticAssets assets) {
        Objects.requireNonNull(assets, "assets");
        synchronized (this) {
            if (sourceAssets != null && sourceAssets != assets) {
                throw new IllegalStateException("semantic ingress already has a different asset store");
            }
            sourceAssets = assets;
        }
    }

    @FunctionalInterface
    private interface BytesReducer {
        void apply(BorrowedByteWindow bytes);
    }

    private static void withPayload(Slot slot, BytesReducer reducer) {
        ByteBuffer payload = slot.lease != null
                ? slot.lease.duplicate()
                : slot.bytes == null ? null : ByteBuffer.wrap(slot.bytes).asReadOnlyBuffer();
        if (payload == null) throw new IllegalStateException("reducer payload slot was published without payload");
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(payload)) {
            reducer.apply(bytes);
        }
    }

    private void reducePayload(Slot slot, BytesReducer reducer) {
        withPayload(slot, reducer);
    }

    private static BorrowedPayloadLease transfer(BorrowedByteWindow source) {
        return Objects.requireNonNull(source, "source").transferToWorker();
    }

    /**
     * Transfers a callback payload only after the bounded slot has been admitted.
     *
     * <p>The lease is deliberately installed with a failure-safe handoff.  Queue exhaustion,
     * shutdown, or a producer race must never strand a native-backed view after ownership has
     * moved out of the callback.  In the dropped-slot case the lease is closed immediately;
     * otherwise {@link Slot#clear()} owns it until the worker has reduced the chunk.</p>
     */
    private Slot putWithLease(Op op, BorrowedByteWindow source) {
        BorrowedPayloadLease lease = transfer(source);
        try {
            Slot slot = put(op);
            if (slot == dropped) {
                lease.close();
            } else {
                slot.lease = lease;
            }
            return slot;
        } catch (RuntimeException | Error failure) {
            lease.close();
            throw failure;
        }
    }

    private static byte[] materialize(Slot slot) {
        if (slot.bytes != null) return slot.bytes;
        BorrowedPayloadLease lease = slot.lease;
        if (lease == null) throw new IllegalStateException("payload slot has no lease or bytes");
        slot.bytes = lease.copyToArray();
        return slot.bytes;
    }

    @Override public void registerResource(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
        if (workerReducer == null) { dispatchTarget.resourceRegistered(id, descriptor); return; }
        Slot s=put(Op.REDUCER_REGISTER);s.a=id;s.b=descriptor;
    }
    @Override public ContentPromotion promote(SemanticContentSlice destination, BorrowedByteWindow source) {
        if (!payloadAccepting()) {
            if (HIGH_OBSERVATION) OBSERVATION_LOGGER.warn("G2 payload admission dropped kind=promote slice={}", destination);
            return new ContentPromotion(0L, false, 0L, 0L);
        }
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        int length = source.length();
        Slot s=putWithLease(Op.REDUCER_PROMOTE, source);s.a=destination;
        if (HIGH_OBSERVATION) ++observedPayloadQueued;
        return new ContentPromotion(0L, true, 0L, length);
    }
    @Override public ContentPromotion promoteDrawInput(SemanticContentSlice destination, BorrowedByteWindow source) {
        if (!payloadAccepting()) return new ContentPromotion(0L, false, 0L, 0L);
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        int length = source.length();
        Slot s=putWithLease(Op.REDUCER_PROMOTE_DRAW, source);s.a=destination;
        if (HIGH_OBSERVATION) ++observedPayloadQueued;
        return new ContentPromotion(0L, true, 0L, length);
    }
    @Override public void deferResourceContent(SemanticContentSlice destination, BorrowedByteWindow source) {
        if (!payloadAccepting()) {
            if (HIGH_OBSERVATION) OBSERVATION_LOGGER.warn("G2 payload admission dropped kind=defer-resource slice={}", destination);
            return;
        }
        if (workerReducer == null) {
            Slot slot = putWithLease(Op.DEFERRED_RESOURCE_BYTES, source); slot.a = destination; return;
        }
        Slot s=putWithLease(Op.REDUCER_PROMOTE, source);s.a=destination;
        if (HIGH_OBSERVATION) ++observedPayloadQueued;
    }
    @Override public void deferTextureContent(SemanticTextureRegion destination, BorrowedByteWindow source) {
        if (!payloadAccepting()) {
            if (HIGH_OBSERVATION) OBSERVATION_LOGGER.warn("G2 payload admission dropped kind=defer-texture region={}", destination);
            return;
        }
        if (workerReducer == null) {
            Slot slot = putWithLease(Op.DEFERRED_TEXTURE_BYTES, source); slot.a = destination; return;
        }
        Slot s=putWithLease(Op.REDUCER_PROMOTE_TEXTURE, source);s.a=destination;
    }
    @Override public long borrow(SemanticContentSlice destination, BorrowedByteWindow source) {
        if (!payloadAccepting()) return 0L;
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=putWithLease(Op.REDUCER_BORROW, source);s.a=destination;
        return 0L;
    }
    @Override public ContentPromotion promoteTexture(SemanticTextureRegion destination, BorrowedByteWindow source) {
        if (!payloadAccepting()) return new ContentPromotion(0L, false, 0L, 0L);
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        int length = source.length();
        Slot s=putWithLease(Op.REDUCER_PROMOTE_TEXTURE, source);s.a=destination;
        return new ContentPromotion(0L, true, 0L, length);
    }
    @Override public long borrowTexture(SemanticTextureRegion destination, BorrowedByteWindow source) {
        if (!payloadAccepting()) return 0L;
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=putWithLease(Op.REDUCER_BORROW_TEXTURE, source);s.a=destination;
        return 0L;
    }
    @Override public ContentPromotion copy(SemanticContentSlice source, SemanticContentSlice destination) {
        if (!payloadAccepting()) return new ContentPromotion(0L, false, 0L, 0L);
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=put(Op.REDUCER_COPY);s.a=source;s.b=destination;
        return new ContentPromotion(0L, true, 0L, destination.length());
    }
    @Override public ContentPromotion copyFromBorrowedSource(SemanticContentSlice source,
            BorrowedByteWindow sourceBytes, SemanticContentSlice destination) {
        if (!payloadAccepting()) return new ContentPromotion(0L, false, 0L, 0L);
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        int length = sourceBytes.length();
        Slot s=putWithLease(Op.REDUCER_COPY_BORROWED, sourceBytes);s.a=source;s.b=destination;
        return new ContentPromotion(0L, true, 0L, length);
    }
    @Override public long copyWithoutOwnership(SemanticContentSlice source, SemanticContentSlice destination) {
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=put(Op.REDUCER_COPY_UNOWNED);s.a=source;s.b=destination;
        return 0L;
    }
    @Override public long markExternallyModified(SemanticResourceId id) {
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=put(Op.REDUCER_EXTERNAL_RESOURCE);s.a=id; return 0L;
    }
    @Override public long markExternallyModified(SemanticContentSlice slice) {
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=put(Op.REDUCER_EXTERNAL_SLICE);s.a=slice; return 0L;
    }
    @Override public void clearColor(SemanticTextureRegion region, float red, float green, float blue, float alpha) {
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=put(Op.REDUCER_CLEAR_COLOR);s.a=region;s.fa=red;s.fb=green;s.fc=blue;s.fd=alpha;
    }
    @Override public void clearColorAndDepth(SemanticTextureRegion colorRegion, float red, float green, float blue,
            float alpha, SemanticTextureRegion depthRegion, double depth, boolean regional, int x, int y, int width, int height) {
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=put(Op.REDUCER_CLEAR_COLOR_DEPTH);s.a=colorRegion;s.b=depthRegion;s.fa=red;s.fb=green;s.fc=blue;s.fd=alpha;s.da=depth;s.ba=regional;s.i=x;s.j=y;s.k=width;s.l=height;
    }
    @Override public void clearDepth(SemanticTextureRegion region, double depth) {
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=put(Op.REDUCER_CLEAR_DEPTH);s.a=region;s.da=depth;
    }
    @Override public void copyBufferToTexture(SemanticBufferSlice source, int sourceX, int sourceY, int sourceWidth,
            int sourceHeight, SemanticTextureRegion destination) {
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=put(Op.REDUCER_BUFFER_TEXTURE);s.a=source;s.b=destination;s.i=sourceX;s.j=sourceY;s.k=sourceWidth;s.l=sourceHeight;
    }
    @Override public void copyTextureToBuffer(SemanticTextureRegion source, SemanticBufferSlice destination) {
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=put(Op.REDUCER_TEXTURE_BUFFER);s.a=source;s.b=destination;
    }
    @Override public void copyTexture(SemanticTextureRegion source, SemanticTextureRegion destination) {
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=put(Op.REDUCER_TEXTURE_COPY);s.a=source;s.b=destination;
    }
    @Override public void closeResource(SemanticResourceId id) {
        if (workerReducer == null) { dispatchTarget.resourceClosed(id); return; }
        Slot s=put(Op.REDUCER_CLOSE_RESOURCE);s.a=id;
    }
    @Override public void releaseResourceAfterSubmission(SemanticResourceId id) {
        if (workerReducer == null) { dispatchTarget.resourceReleasedAfterSubmission(id); return; }
        Slot s=put(Op.REDUCER_RELEASE_RESOURCE);s.a=id;
    }
    @Override public void observeTransientSlice(SemanticResourceId buffer, long offset, long length, boolean cpuMapped) {
        if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured");
        Slot s=put(Op.REDUCER_TRANSIENT);s.a=buffer;s.p=offset;s.q=length;s.ba=cpuMapped;
    }
    @Override public void beginRenderPass(RenderPassState pass) {
        if (workerReducer == null) { dispatchTarget.renderPassStarted(pass); return; }
        clearReducerBindingCache();
        Slot s=put(Op.REDUCER_PASS);s.a=pass;
    }
    @Override public void bindPipeline(PipelineState value) {
        if (workerReducer == null) { dispatchTarget.pipelineBound(value); return; }
        if (Objects.equals(reducerPipeline, value)) return;
        Slot s=put(Op.REDUCER_PIPELINE);s.a=value;
        reducerPipeline = value;
    }
    @Override public void bindVertexBuffer(int slot, SemanticResourceId resource, long offset, long length) {
        if (workerReducer == null) { dispatchTarget.vertexBufferBound(slot, resource, offset, length); return; }
        VertexBindingFact next = new VertexBindingFact(resource, offset, length);
        if (next.equals(reducerVertexBindings.get(slot))) return;
        Slot s=put(Op.REDUCER_VERTEX);s.i=slot;s.a=resource;s.p=offset;s.q=length;
        reducerVertexBindings.put(slot, next);
    }
    @Override public void unbindVertexBuffer(int slot) {
        if (workerReducer == null) { dispatchTarget.vertexBufferUnbound(slot); return; }
        if (!reducerVertexBindings.containsKey(slot)) return;
        Slot s=put(Op.REDUCER_VERTEX_UNBIND);s.i=slot;
        reducerVertexBindings.remove(slot);
    }
    @Override public void bindIndexBuffer(SemanticResourceId value, SemanticDrawState.IndexEncoding encoding) {
        if (workerReducer == null) { dispatchTarget.indexBufferBound(value, encoding); return; }
        if (Objects.equals(reducerIndexBuffer, value) && reducerIndexEncoding == encoding) return;
        Slot s=put(Op.REDUCER_INDEX);s.a=value;s.b=encoding;
        reducerIndexBuffer = value;
        reducerIndexEncoding = encoding;
    }
    @Override public void unbindIndexBuffer(SemanticDrawState.IndexEncoding encoding) {
        if (workerReducer == null) { dispatchTarget.indexBufferUnbound(encoding); return; }
        if (reducerIndexBuffer == null && reducerIndexEncoding == null) return;
        Slot s=put(Op.REDUCER_INDEX_UNBIND);s.a=encoding;
        reducerIndexBuffer = null;
        reducerIndexEncoding = null;
    }
    @Override public void bindUniform(String name, SemanticResourceId resource, long offset, long length) {
        if (workerReducer == null) { dispatchTarget.uniformBound(name, resource, offset, length); return; }
        RangeBindingFact next = new RangeBindingFact(resource, offset, length);
        if (next.equals(reducerUniformBindings.get(name))) return;
        Slot s=put(Op.REDUCER_UNIFORM);s.a=name;s.b=resource;s.p=offset;s.q=length;
        reducerUniformBindings.put(name, next);
    }
    @Override public void bindDynamicUniform(String name, SemanticResourceId resource, long offset, long length) { if (workerReducer == null) { dispatchTarget.dynamicUniformBound(name, resource, offset, length); return; } Slot s=put(Op.REDUCER_DYNAMIC_UNIFORM);s.a=name;s.b=resource;s.p=offset;s.q=length; }
    @Override public void bindTexture(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
        if (workerReducer == null) { dispatchTarget.textureBound(name, textureView, sampler); return; }
        TextureBindingFact next = new TextureBindingFact(textureView, sampler);
        if (next.equals(reducerTextureBindings.get(name))) return;
        Slot s=put(Op.REDUCER_TEXTURE);s.a=name;s.b=textureView;s.c=sampler;
        reducerTextureBindings.put(name, next);
    }
    @Override public void unbindTexture(String name) {
        if (workerReducer == null) { dispatchTarget.textureUnbound(name); return; }
        if (!reducerTextureBindings.containsKey(name)) return;
        Slot s=put(Op.REDUCER_TEXTURE_UNBIND);s.a=name;
        reducerTextureBindings.remove(name);
    }
    @Override public void setScissor(boolean enabled, int x, int y, int width, int height) {
        if (workerReducer == null) { dispatchTarget.scissorChanged(enabled, x, y, width, height); return; }
        ScissorFact next = new ScissorFact(enabled, x, y, width, height);
        if (next.equals(reducerScissor)) return;
        Slot s=put(Op.REDUCER_SCISSOR);s.ba=enabled;s.i=x;s.j=y;s.k=width;s.l=height;
        reducerScissor = next;
    }
    @Override public void draw(int baseVertex, int firstElement, int elementCount, int instanceCount, int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        if (workerReducer == null) { target.drawDeferredCount(1); return; }
        synchronized (this) {
            checkOpen();
            ensureReducerDrawCapacity(reducerDrawCount + 1);
            int index = reducerDrawCount++;
            reducerBaseVertices[index] = baseVertex;
            reducerFirstElements[index] = firstElement;
            reducerElementCounts[index] = elementCount;
            reducerInstanceCounts[index] = instanceCount;
            reducerFirstInstances[index] = firstInstance;
            reducerIndexed[index] = indexed;
            reducerEncodings[index] = indexEncoding;
        }
    }
    @Override public void multiDraw(List<SynchronousSemanticStream.DrawCall> calls) { if (workerReducer == null) { dispatchTarget.multiDraw(new SemanticMultiDrawPacket(List.of())); return; } Slot slot = put(Op.REDUCER_MULTI_DRAW); slot.a = List.copyOf(calls); }
    @Override public void indirectDraw(SemanticResourceId commandBuffer, long offset, int drawCount, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) { if (workerReducer == null) throw new IllegalStateException("semantic reducer is not configured"); Slot slot = put(Op.REDUCER_INDIRECT); slot.a = commandBuffer; slot.b = indexEncoding; slot.p = offset; slot.i = drawCount; slot.ba = indexed; }
    @Override public void endRenderPass() {
        if (workerReducer == null) { dispatchTarget.renderPassEnded(); return; }
        put(Op.REDUCER_PASS_END);
        clearReducerBindingCache();
    }
    @Override public void present(SemanticResourceId textureView, int width, int height) { if (workerReducer == null) { dispatchTarget.presented(textureView, width, height); return; } Slot slot = put(Op.REDUCER_PRESENT); slot.a = textureView; slot.i = width; slot.j = height; }
    @Override public void submit(long submitIndex) { if (workerReducer == null) { dispatchTarget.submitted(submitIndex, 0L); return; } Slot slot = put(Op.REDUCER_SUBMIT); slot.p = submitIndex; publishProducer(); }
    @Override public void writeTimestamp(SemanticResourceId queryPool, int index) { if (workerReducer == null) { dispatchTarget.timestampWritten(queryPool, index); return; } Slot slot = put(Op.REDUCER_TIMESTAMP); slot.a = queryPool; slot.i = index; }
    @Override public void awaitFence(long submitIndex, long timeoutNanos, boolean completed) { if (workerReducer == null) { dispatchTarget.fenceAwaited(submitIndex, timeoutNanos, completed); return; } Slot slot = put(Op.REDUCER_FENCE); slot.p = submitIndex; slot.q = timeoutNanos; slot.ba = completed; }
    @Override public void closeCommandSource(boolean device) { if (workerReducer == null) { dispatchTarget.commandSourceClosed(device); return; } Slot slot = put(Op.REDUCER_SOURCE_CLOSED); slot.ba = device; publishProducer(); }

    /**
     * Queues a range from an already persistent mapping without copying it on the producer
     * thread.  CFR's OpenGL buffers keep their mapping alive for the lifetime of the buffer;
     * the slot therefore carries a read-only range plus the semantic content version rather
     * than a callback-owned {@link BorrowedByteWindow}.  The worker performs the one ownership
     * copy before the next version is admitted.  A changed producer version is rejected by the
     * worker instead of turning a possibly overwritten ring-buffer range into semantic bytes.
     */
    public void deferMappedResourceContent(SemanticContentSlice slice, ByteBuffer source,
            long contentVersion) {
        if (!payloadAccepting()) return;
        Objects.requireNonNull(slice, "slice");
        Objects.requireNonNull(source, "source");
        if (contentVersion < 0L || source.remaining() != slice.length()) {
            throw new IllegalArgumentException("mapped payload range/version mismatch");
        }
        synchronized (this) {
            retainDeferred(slice.resource());
            try {
                // A mapped view is backed by native storage whose lifetime ends at MappedView.close
                // or resource close. Transfer it through the same bounded lease as every other
                // callback payload; the worker must never retain a raw native ByteBuffer.
                Slot slot;
                try (BorrowedByteWindow window = BorrowedByteWindow.open(source.slice())) {
                    slot = putWithLease(Op.MAPPED_RESOURCE_BYTES, window);
                    slot.a = slice;
                }
                slot.p = contentVersion;
            } catch (RuntimeException failure) {
                releaseDeferred(slice.resource());
                throw failure;
            }
        }
    }

    @Override
    public void resourceContentDeferred(SemanticContentSlice slice, BorrowedByteWindow source, long contentVersion) {
        deferResourceContent(slice, source);
    }

    @Override
    public void textureContentDeferred(SemanticTextureRegion region, BorrowedByteWindow source, long contentVersion) {
        deferTextureContent(region, source);
    }

    /** Enqueues the exact world-command interval close in stream order. */
    public void closeCommandInterval() {
        enqueue(Op.CLOSE_INTERVAL);
    }

    /**
     * Replays the coordinator's terminal barrier after a submit was reduced before the world
     * snapshot existed. This is a control event only; it never enters the semantic event stream.
     */
    public void requestSubmitRetry() {
        if (HIGH_OBSERVATION) {
            OBSERVATION_LOGGER.info("G2 ingress retry enqueue pendingChunks={} producerSlots={} accepting={}",
                    pendingChunks.get(), producer == null ? 0 : producer.count, accepting);
        }
        enqueue(Op.RETRY_SUBMITTED);
        // This is a control barrier, not an ordinary producer fact.  Publish it immediately so
        // the worker cannot wait for a future BEGIN_FRAME (which is deliberately blocked while
        // the previous generation is pending) before retrying the terminal freeze.
        publishProducer();
    }

    /**
     * Publishes the seal boundary after the package worker has read the immutable frame.
     * The control slot is ordered with all producer slots, so the independent recorder cannot
     * advance to the next frame until the current package has finished auditing.
     */
    public void frameSealed() {
        awaitBoundary(enqueueBoundary(Op.FRAME_SEALED));
    }

    /** Freezes the independent audit prefix before the asynchronous builder seal begins. */
    public void frameSealing() {
        awaitBoundary(enqueueBoundary(Op.FRAME_SEALING));
    }

    /** Publishes the matching abort boundary when package sealing fails. */
    public void frameAborted() {
        awaitBoundary(enqueueBoundary(Op.FRAME_ABORTED));
    }

    private long enqueueBoundary(Op op) {
        synchronized (this) {
            long sequence = Math.addExact(boundarySequence.get(), 1L);
            boundarySequence.set(sequence);
            Slot slot = put(op);
            slot.p = sequence;
            publishProducerLocked();
            return sequence;
        }
    }

    /** A seal worker must not reopen the next frame until the ingress worker applied the barrier. */
    private void awaitBoundary(long sequence) {
        while (boundaryApplied.get() < sequence) {
            RuntimeException error = failure.get();
            if (error != null) throw error;
            if (closed || closing) throw new IllegalStateException("semantic ingress closed before boundary acknowledgement");
            Thread.onSpinWait();
        }
    }

    /** Returns whether the worker has consumed every producer chunk. */
    public boolean idle() {
        return (producer == null || producer.count == 0) && pendingChunks.get() == 0;
    }

    /** Worker reducer state for diagnostics; production callers never reduce on the producer. */
    public SynchronousSemanticStream.State reducerState() {
        if (!(workerReducer instanceof SynchronousSemanticStream stream)) return null;
        return stream.state();
    }

    /** Waits only for already queued semantic work; it never creates a second frame consumer. */
    public void awaitIdle() {
        publishProducer();
        while (true) {
            RuntimeException error = failure.get();
            if (error != null) throw error;
            if (pendingChunks.get() == 0 && ready.isEmpty()) return;
            Thread.onSpinWait();
        }
    }

    private void run() {
        try {
            while (!closing || pendingChunks.get() != 0) {
                Chunk chunk = ready.poll();
                if (chunk == null) {
                    Thread.onSpinWait();
                    continue;
                }
                try {
                    for (int index = 0; index < chunk.count; ++index) {
                        Slot slot = chunk.slots[index];
                        try {
                            dispatch(slot);
                        } catch (RuntimeException error) {
                            /*
                             * A native source can disappear before its worker lease is consumed.
                             * That is a semantic completeness failure, not permission to kill the
                             * reducer or leak the remaining chunk leases.  Record one bounded
                             * rejection and continue in stream order; the package seal remains
                             * fail-closed while later terminal events still reach the coordinator.
                             */
                            String detail = error.getMessage();
                            String reason = "INGRESS_REDUCTION_FAILED op=" + slot.op
                                    + " type=" + error.getClass().getSimpleName()
                                    + " reason=" + (detail == null ? "<no-message>" : detail);
                            if (HIGH_OBSERVATION) {
                                OBSERVATION_LOGGER.error("G2 ingress reducer rejected op={} type={} reason={} "
                                                + "pendingChunks={} frameOpen={} submitted={} tail={}",
                                        slot.op, error.getClass().getSimpleName(),
                                        detail == null ? "<no-message>" : detail,
                                        pendingChunks.get(), frameOpen, submittedObserved,
                                        submissionTailObserved);
                            }
                            try {
                                dispatchTarget.captureRejected(reason);
                            } catch (RuntimeException rejectionFailure) {
                                failure.compareAndSet(null, rejectionFailure);
                                closing = true;
                                break;
                            }
                        }
                    }
                } finally {
                    chunk.clear();
                    if (!free.offer(chunk)) {
                        failure.compareAndSet(null, new IllegalStateException("semantic ingress free pool corrupted"));
                        closing = true;
                    }
                    pendingChunks.decrementAndGet();
                }
            }
        } catch (RuntimeException error) {
            failure.compareAndSet(null, error);
        }
    }

    private void dispatch(Slot slot) {
        if (HIGH_OBSERVATION) {
            if (slot.op == Op.FRAME_SEALING) {
                Arrays.fill(sealDispatchCounts, 0L);
                dispatchLedgerOpen = true;
            }
            if (dispatchLedgerOpen) sealDispatchCounts[slot.op.ordinal()]++;
        }
        switch (slot.op) {
            case BEGIN_FRAME -> {
                if (Boolean.getBoolean("mcvulkanrt.semantic.audit")) OBSERVATION_LOGGER.info("G2 ingress begin sequence={}", slot.p);
                target.begin(slot.p);
                frameOpen = true;
                submittedObserved = false;
                submissionTailObserved = false;
                if (HIGH_OBSERVATION) {
                    observedReducedDraws = 0L;
                    observedReducedDrawBatches = 0L;
                    observedReducedMultiChildren = 0L;
                }
                beganHandler.run();
            }
            case REDUCER_REGISTER -> workerReducer.registerResource((SemanticResourceId) slot.a, (SemanticResourceDescriptor) slot.b);
            case REDUCER_PROMOTE -> {
                if (HIGH_OBSERVATION) logReducedPayload("promote", slot);
                reducePayload(slot, window -> workerReducer.promote((SemanticContentSlice) slot.a, window));
                logOwnedPayloadIfLarge("promote", (SemanticContentSlice) slot.a);
            }
            case REDUCER_PROMOTE_DRAW -> {
                if (HIGH_OBSERVATION) logReducedPayload("promote-draw", slot);
                reducePayload(slot, window -> workerReducer.promoteDrawInput((SemanticContentSlice) slot.a, window));
                logOwnedPayloadIfLarge("promote-draw", (SemanticContentSlice) slot.a);
            }
            case REDUCER_BORROW -> {
                if (HIGH_OBSERVATION) logReducedPayload("borrow", slot);
                reducePayload(slot, window -> workerReducer.borrow((SemanticContentSlice) slot.a, window));
            }
            case REDUCER_PROMOTE_TEXTURE -> {
                if (HIGH_OBSERVATION) logReducedPayload("promote-texture", slot);
                reducePayload(slot, window -> workerReducer.promoteTexture((SemanticTextureRegion) slot.a, window));
            }
            case REDUCER_BORROW_TEXTURE -> {
                if (HIGH_OBSERVATION) logReducedPayload("borrow-texture", slot);
                reducePayload(slot, window -> workerReducer.borrowTexture((SemanticTextureRegion) slot.a, window));
            }
            case REDUCER_COPY -> workerReducer.copy((SemanticContentSlice) slot.a, (SemanticContentSlice) slot.b);
            case REDUCER_COPY_BORROWED -> reducePayload(slot, window -> workerReducer.copyFromBorrowedSource((SemanticContentSlice) slot.a, window, (SemanticContentSlice) slot.b));
            case REDUCER_COPY_UNOWNED -> workerReducer.copyWithoutOwnership((SemanticContentSlice) slot.a, (SemanticContentSlice) slot.b);
            case REDUCER_EXTERNAL_RESOURCE -> workerReducer.markExternallyModified((SemanticResourceId) slot.a);
            case REDUCER_EXTERNAL_SLICE -> workerReducer.markExternallyModified((SemanticContentSlice) slot.a);
            case REDUCER_CLEAR_COLOR -> workerReducer.clearColor((SemanticTextureRegion) slot.a,slot.fa,slot.fb,slot.fc,slot.fd);
            case REDUCER_CLEAR_COLOR_DEPTH -> workerReducer.clearColorAndDepth((SemanticTextureRegion) slot.a,slot.fa,slot.fb,slot.fc,slot.fd,(SemanticTextureRegion) slot.b,slot.da,slot.ba,slot.i,slot.j,slot.k,slot.l);
            case REDUCER_CLEAR_DEPTH -> workerReducer.clearDepth((SemanticTextureRegion) slot.a,slot.da);
            case REDUCER_BUFFER_TEXTURE -> workerReducer.copyBufferToTexture((SemanticBufferSlice) slot.a,slot.i,slot.j,slot.k,slot.l,(SemanticTextureRegion) slot.b);
            case REDUCER_TEXTURE_BUFFER -> workerReducer.copyTextureToBuffer((SemanticTextureRegion) slot.a,(SemanticBufferSlice) slot.b);
            case REDUCER_TEXTURE_COPY -> workerReducer.copyTexture((SemanticTextureRegion) slot.a,(SemanticTextureRegion) slot.b);
            case REDUCER_CLOSE_RESOURCE -> workerReducer.closeResource((SemanticResourceId) slot.a);
            case REDUCER_RELEASE_RESOURCE -> workerReducer.releaseResourceAfterSubmission((SemanticResourceId) slot.a);
            case REDUCER_TRANSIENT -> workerReducer.observeTransientSlice((SemanticResourceId) slot.a,slot.p,slot.q,slot.ba);
            case REDUCER_PASS -> { if (frameOpen) workerReducer.beginRenderPass((RenderPassState) slot.a); }
            case REDUCER_PIPELINE -> { if (frameOpen) workerReducer.bindPipeline((PipelineState) slot.a); }
            case REDUCER_VERTEX -> { if (frameOpen) workerReducer.bindVertexBuffer(slot.i, (SemanticResourceId) slot.a, slot.p, slot.q); }
            case REDUCER_VERTEX_UNBIND -> { if (frameOpen) workerReducer.unbindVertexBuffer(slot.i); }
            case REDUCER_INDEX -> { if (frameOpen) workerReducer.bindIndexBuffer((SemanticResourceId) slot.a, (SemanticDrawState.IndexEncoding) slot.b); }
            case REDUCER_INDEX_UNBIND -> { if (frameOpen) workerReducer.unbindIndexBuffer((SemanticDrawState.IndexEncoding) slot.a); }
            case REDUCER_UNIFORM -> { if (frameOpen) workerReducer.bindUniform((String) slot.a, (SemanticResourceId) slot.b, slot.p, slot.q); }
            case REDUCER_DYNAMIC_UNIFORM -> { if (frameOpen) workerReducer.bindDynamicUniform((String) slot.a, (SemanticResourceId) slot.b, slot.p, slot.q); }
            case REDUCER_TEXTURE -> { if (frameOpen) workerReducer.bindTexture((String) slot.a, (SemanticResourceId) slot.b, (SemanticResourceId) slot.c); }
            case REDUCER_TEXTURE_UNBIND -> { if (frameOpen) workerReducer.unbindTexture((String) slot.a); }
            case REDUCER_SCISSOR -> { if (frameOpen) workerReducer.setScissor(slot.ba, slot.i, slot.j, slot.k, slot.l); }
            case REDUCER_PASS_END -> { if (frameOpen) workerReducer.endRenderPass(); }
            case REDUCER_DRAW -> {
                if (!frameOpen) break;
                workerReducer.draw(slot.i, slot.j, slot.k, slot.l,
                        Math.toIntExact(slot.p), slot.ba, (SemanticDrawState.IndexEncoding) slot.a);
            }
            case REDUCER_DRAW_BATCH -> {
                // The producer can observe hand/UI draws after the world submit while the
                // terminal package is sealing. They are outside this frame's command interval;
                // applying them to the worker reducer would call draw() after endRenderPass and
                // crash the host. The immutable world snapshot already owns the world draws.
                if (!frameOpen) break;
                DrawBatch batch = (DrawBatch) slot.a;
                if (HIGH_OBSERVATION) {
                    observedReducedDrawBatches = Math.addExact(observedReducedDrawBatches, 1L);
                    observedReducedDraws = Math.addExact(observedReducedDraws, batch.count());
                }
                for (int index = 0; index < batch.count(); ++index) {
                    workerReducer.draw(batch.baseVertices()[index], batch.firstElements()[index],
                            batch.elementCounts()[index], batch.instanceCounts()[index],
                            batch.firstInstances()[index], batch.indexed()[index], batch.encodings()[index]);
                }
            }
            case REDUCER_MULTI_DRAW -> {
                List<SynchronousSemanticStream.DrawCall> calls = (List<SynchronousSemanticStream.DrawCall>) slot.a;
                if (HIGH_OBSERVATION) {
                    observedReducedMultiChildren = Math.addExact(observedReducedMultiChildren, calls.size());
                }
                workerReducer.multiDraw(calls);
            }
            case REDUCER_INDIRECT -> workerReducer.indirectDraw((SemanticResourceId) slot.a, slot.p, slot.i,
                    slot.ba, (SemanticDrawState.IndexEncoding) slot.b);
            case REDUCER_PRESENT -> workerReducer.present((SemanticResourceId) slot.a, slot.i, slot.j);
            case REDUCER_SUBMIT -> {
                workerReducer.submit(slot.p);
                frameOpen = false;
                submittedObserved = true;
                completeSubmittedIfTailObserved();
            }
            case REDUCER_SUBMISSION_TAIL -> {
                workerReducer.submissionTail();
                submissionTailObserved = true;
                completeSubmittedIfTailObserved();
            }
            case REDUCER_TIMESTAMP -> workerReducer.writeTimestamp((SemanticResourceId) slot.a, slot.i);
            case REDUCER_FENCE -> workerReducer.awaitFence(slot.p, slot.q, slot.ba);
            case REDUCER_SOURCE_CLOSED -> workerReducer.closeCommandSource(slot.ba);
            case RESOURCE_REGISTERED -> dispatchTarget.resourceRegistered((SemanticResourceId) slot.a,
                    (SemanticResourceDescriptor) slot.b);
            case REJECT -> dispatchTarget.captureRejected((String) slot.a);
            case RESOURCE_OBSERVED -> dispatchTarget.resourceContentObserved((SemanticContentSlice) slot.a,
                    (ContentPromotion) slot.b);
            case RESOURCE_PROMOTED_BYTES -> dispatchResourcePromotedBytes(slot);
            case RESOURCE_BORROWED_BYTES -> dispatchResourceBorrowedBytes(slot);
            case DEFERRED_RESOURCE_BYTES -> dispatchDeferredResourceBytes(slot);
            case MAPPED_RESOURCE_BYTES -> dispatchMappedResourceBytes(slot);
            case TEXTURE_OBSERVED -> dispatchTarget.textureContentObserved((SemanticTextureRegion) slot.a,
                    (ContentPromotion) slot.b);
            case TEXTURE_PROMOTED_BYTES -> dispatchTexturePromotedBytes(slot);
            case TEXTURE_BORROWED_BYTES -> dispatchTextureBorrowedBytes(slot);
            case DEFERRED_TEXTURE_BYTES -> dispatchDeferredTextureBytes(slot);
            case RESOURCE_COPIED -> dispatchTarget.resourceCopied((SemanticContentSlice) slot.a,
                    (SemanticContentSlice) slot.b, slot.p);
            case RESOURCE_CONTENT_COPIED -> dispatchTarget.resourceContentCopied((SemanticContentSlice) slot.a,
                    (SemanticContentSlice) slot.b, (ContentPromotion) slot.c);
            case EXTERNAL_MODIFIED -> dispatchTarget.resourceExternallyModified((SemanticResourceId) slot.a, slot.p);
            case COLOR_CLEAR -> dispatchTarget.colorCleared((SemanticTextureRegion) slot.a, slot.fa, slot.fb, slot.fc,
                    slot.fd, slot.p);
            case COLOR_DEPTH_CLEAR -> dispatchTarget.colorAndDepthCleared((SemanticTextureRegion) slot.a, slot.fa, slot.fb,
                    slot.fc, slot.fd, (SemanticTextureRegion) slot.b, slot.da, slot.ba, slot.i, slot.j, slot.k,
                    slot.l, slot.p, slot.q);
            case DEPTH_CLEAR -> dispatchTarget.depthCleared((SemanticTextureRegion) slot.a, slot.da, slot.p);
            case BUFFER_TO_TEXTURE -> dispatchTarget.bufferToTextureCopied((SemanticBufferSlice) slot.a, slot.i, slot.j,
                    slot.k, slot.l, (SemanticTextureRegion) slot.b, slot.p);
            case TEXTURE_TO_BUFFER -> dispatchTarget.textureToBufferCopied((SemanticTextureRegion) slot.a,
                    (SemanticBufferSlice) slot.b, slot.p);
            case TEXTURE_COPY -> dispatchTarget.textureCopied((SemanticTextureRegion) slot.a,
                    (SemanticTextureRegion) slot.b, slot.p);
            case RESOURCE_CLOSED -> dispatchTarget.resourceClosed((SemanticResourceId) slot.a);
            case RESOURCE_RELEASED -> dispatchTarget.resourceReleasedAfterSubmission((SemanticResourceId) slot.a);
            case TRANSIENT -> dispatchTarget.transientSliceObserved((SemanticResourceId) slot.a, slot.p, slot.q, slot.ba);
            case PASS_STARTED -> dispatchTarget.renderPassStarted((RenderPassState) slot.a);
            case TARGET_WRITTEN -> dispatchTarget.renderTargetWritten((SemanticResourceId) slot.a,
                    (SemanticCommandSink.RenderTargetAspect) slot.b, slot.i,
                    (SemanticCommandSink.RenderTargetWriteOrigin) slot.c, slot.p);
            case PIPELINE -> dispatchTarget.pipelineBound((PipelineState) slot.a);
            case VERTEX_BOUND -> dispatchTarget.vertexBufferBound(slot.i, (SemanticResourceId) slot.a, slot.p, slot.q);
            case VERTEX_UNBOUND -> dispatchTarget.vertexBufferUnbound(slot.i);
            case INDEX_BOUND -> dispatchTarget.indexBufferBound((SemanticResourceId) slot.a,
                    (SemanticDrawState.IndexEncoding) slot.b);
            case INDEX_UNBOUND -> dispatchTarget.indexBufferUnbound((SemanticDrawState.IndexEncoding) slot.a);
            case UNIFORM_BOUND -> dispatchTarget.uniformBound((String) slot.a, (SemanticResourceId) slot.b, slot.p, slot.q);
            case DYNAMIC_UNIFORM_BOUND -> dispatchTarget.dynamicUniformBound((String) slot.a,
                    (SemanticResourceId) slot.b, slot.p, slot.q);
            case TEXTURE_BOUND -> dispatchTarget.textureBound((String) slot.a, (SemanticResourceId) slot.b,
                    (SemanticResourceId) slot.c);
            case TEXTURE_UNBOUND -> dispatchTarget.textureUnbound((String) slot.a);
            case SCISSOR -> dispatchTarget.scissorChanged(slot.ba, slot.i, slot.j, slot.k, slot.l);
            case DRAW_RUN -> {
                target.drawDeferredCount(slot.i);
                if (workerObserver instanceof SemanticEventSequenceRecorder recorder) recorder.drawRun(slot.i);
            }
            case DRAW_CAPTURED -> dispatchDrawCaptured((SemanticDrawPacket) slot.a);
            case MULTI_DRAW -> dispatchTarget.multiDraw((SemanticMultiDrawPacket) slot.a);
            case INDIRECT_DRAW -> dispatchIndirectCaptured((SemanticIndirectDrawPacket) slot.a);
            case PASS_ENDED -> dispatchTarget.renderPassEnded();
            case PRESENTED -> dispatchTarget.presented((SemanticResourceId) slot.a, slot.i, slot.j);
            case SUBMITTED -> {
                if (Boolean.getBoolean("mcvulkanrt.semantic.audit")) OBSERVATION_LOGGER.info("G2 ingress submit index={} commands={}", slot.p, slot.q);
                if (!frameOpen) {
                    ++preFrameSubmitCount;
                    return;
                }
                dispatchTarget.submitted(slot.p, slot.q);
                frameOpen = false;
                submittedObserved = true;
                completeSubmittedIfTailObserved();
            }
            case SUBMISSION_TAIL -> {
                if (!frameOpen && !submittedObserved) return;
                submissionTailObserved = true;
                completeSubmittedIfTailObserved();
            }
            case TIMESTAMP -> dispatchTarget.timestampWritten((SemanticResourceId) slot.a, slot.i);
            case FENCE -> dispatchTarget.fenceAwaited(slot.p, slot.q, slot.ba);
            case SOURCE_CLOSED -> dispatchTarget.commandSourceClosed(slot.ba);
            case CLOSE_INTERVAL -> target.closeCommandInterval();
            case FRAME_SEALING -> {
                // The builder and independent recorder must switch classification in one worker
                // slot. Calling Builder.beginSeal() later on the seal executor leaves a window
                // where the two observers assign the same callback to different frames.
                target.beginSeal();
                beginObservedSeal(slot);
                if (HIGH_OBSERVATION) {
                    OBSERVATION_LOGGER.info("G2 ingress seal barrier consumed sequence={} reducedDrawBatches={} "
                                    + "reducedDirectDraws={} reducedMultiChildren={} pendingChunks={} frameOpen={}",
                            slot.p, observedReducedDrawBatches, observedReducedDraws,
                            observedReducedMultiChildren, pendingChunks.get(), frameOpen);
                }
            }
            case FRAME_SEALED -> {
                if (HIGH_OBSERVATION) {
                    OBSERVATION_LOGGER.info("G2 ingress seal dispatch ledger sequence={} counts={}",
                            slot.p, dispatchKindSummary());
                    OBSERVATION_LOGGER.info("G2 payload handoff sequence={} queued={} reduced={} bytes={}",
                            slot.p, observedPayloadQueued, observedPayloadReduced, observedPayloadBytes);
                    dispatchLedgerOpen = false;
                }
                target.finishSealBoundary();
                finishObservedFrame(slot);
            }
            case FRAME_ABORTED -> finishObservedFrame(slot);
            case RETRY_SUBMITTED -> {
                if (HIGH_OBSERVATION) {
                    OBSERVATION_LOGGER.info("G2 ingress retry dispatch pendingChunks={} frameOpen={} submittedObserved={} tailObserved={}",
                            pendingChunks.get(), frameOpen, submittedObserved, submissionTailObserved);
                }
                submittedHandler.run();
            }
        }
    }

    private String dispatchKindSummary() {
        StringBuilder result = new StringBuilder();
        for (Op op : Op.values()) {
            long count = sealDispatchCounts[op.ordinal()];
            if (count == 0L) continue;
            if (result.length() != 0) result.append(',');
            result.append(op).append('=').append(count);
        }
        return result.toString();
    }

    private void logReducedPayload(String kind, Slot slot) {
        int length = slot.lease == null ? slot.bytes == null ? 0 : slot.bytes.length : slot.lease.length();
        ++observedPayloadReduced;
        observedPayloadBytes = Math.addExact(observedPayloadBytes, length);
        // Keep this diagnostic bounded: large initial buffers are the ownership boundary under
        // investigation, while ordinary high-observation runs must not emit one line per draw.
        if (length >= 4096 && observedPayloadReduced <= 128) {
            Object destination = slot.a;
            OBSERVATION_LOGGER.info("G2 payload reducer consumed kind={} destination={} length={} queued={} reduced={} bytes={}",
                    kind, destination, length, observedPayloadQueued, observedPayloadReduced, observedPayloadBytes);
        }
    }

    private void logOwnedPayloadIfLarge(String kind, SemanticContentSlice slice) {
        if (!HIGH_OBSERVATION || slice.length() < 16_384L || sourceAssets == null
                || observedLargePayloadStates >= 512L) return;
        ++observedLargePayloadStates;
        boolean known = sourceAssets.hasKnownContentIfRetained(slice);
        OBSERVATION_LOGGER.info("G2 payload asset state kind={} resource={} offset={} length={} known={}",
                kind, slice.resource().value(), slice.offset(), slice.length(), known);
    }

    private void finishObservedFrame(Slot slot) {
        if (workerObserver instanceof SemanticEventSequenceRecorder recorder) {
            recorder.finishFrame();
        }
        boundaryApplied.accumulateAndGet(slot.p, Math::max);
    }

    private void beginObservedSeal(Slot slot) {
        if (workerObserver instanceof SemanticEventSequenceRecorder recorder) {
            recorder.beginSeal();
        }
        boundaryApplied.accumulateAndGet(slot.p, Math::max);
    }

    private void dispatchResourcePromotedBytes(Slot slot) {
        SemanticContentSlice slice = (SemanticContentSlice) slot.a;
        ContentPromotion promotion = (ContentPromotion) slot.b;
        byte[] bytes = materialize(slot);
        target.resourceContentPromotedBytes(slice, promotion, bytes);
        if (workerObserver != null) {
            try (BorrowedByteWindow window = BorrowedByteWindow.open(ByteBuffer.wrap(bytes).asReadOnlyBuffer())) {
                workerObserver.resourceContentPromoted(slice, promotion, window);
            }
        }
    }

    private void dispatchResourceBorrowedBytes(Slot slot) {
        SemanticContentSlice slice = (SemanticContentSlice) slot.a;
        byte[] bytes = materialize(slot);
        target.resourceContentBorrowedBytes(slice, slot.p, bytes);
        if (workerObserver != null) {
            try (BorrowedByteWindow window = BorrowedByteWindow.open(ByteBuffer.wrap(bytes).asReadOnlyBuffer())) {
                workerObserver.resourceContentBorrowed(slice, window, slot.p);
            }
        }
    }

    private void dispatchDeferredResourceBytes(Slot slot) {
        SemanticContentSlice slice = (SemanticContentSlice) slot.a;
        byte[] bytes = materialize(slot);
        OwnedSemanticAssets assets = sourceAssets;
        if (assets == null) throw new IllegalStateException("deferred resource payload has no asset store");
        try {
            ContentPromotion promotion;
            try (BorrowedByteWindow window = BorrowedByteWindow.open(ByteBuffer.wrap(bytes).asReadOnlyBuffer())) {
                promotion = assets.promoteForCapture(slice, window);
            }
            target.resourceContentBorrowedBytes(slice, promotion.resourceVersion(), bytes);
            if (workerObserver != null) {
                try (BorrowedByteWindow window = BorrowedByteWindow.open(ByteBuffer.wrap(bytes).asReadOnlyBuffer())) {
                    workerObserver.resourceContentBorrowed(slice, window, promotion.resourceVersion());
                }
            }
        } finally {
            releaseDeferred(slice.resource());
        }
    }

    private void dispatchMappedResourceBytes(Slot slot) {
        SemanticContentSlice slice = (SemanticContentSlice) slot.a;
        OwnedSemanticAssets assets = sourceAssets;
        if (assets == null) throw new IllegalStateException("mapped payload has no asset store");
        try {
            // The lease is an immutable snapshot taken at the producer boundary. Its source
            // version is descriptive metadata, not the worker's current version: several ordered
            // mapped writes can legitimately be queued before the worker reduces the first one.
            // Comparing slot.p with the current store version therefore rejected valid writes
            // merely because an earlier lease had already advanced the store. Resource lifetime
            // remains fail-closed, and the exact lease length is validated at enqueue time.
            if (assets.contentVersionIfRetained(slice.resource()) < 0L) {
                target.captureRejected("MAPPED_PAYLOAD_RESOURCE_NOT_RETAINED resource="
                        + slice.resource().value() + " sourceVersion=" + slot.p);
                return;
            }
            ContentPromotion promotion;
            byte[] bytes = materialize(slot);
            try (BorrowedByteWindow window = BorrowedByteWindow.open(ByteBuffer.wrap(bytes).asReadOnlyBuffer())) {
                promotion = assets.promoteForCapture(slice, window);
            }
            try (BorrowedByteWindow window = BorrowedByteWindow.open(ByteBuffer.wrap(bytes).asReadOnlyBuffer())) {
                target.resourceContentBorrowed(slice, window, promotion.resourceVersion());
            }
            if (workerObserver != null) {
                try (BorrowedByteWindow window = BorrowedByteWindow.open(ByteBuffer.wrap(bytes).asReadOnlyBuffer())) {
                    workerObserver.resourceContentBorrowed(slice, window, promotion.resourceVersion());
                }
            }
        } finally {
            releaseDeferred(slice.resource());
        }
    }

    private void dispatchTexturePromotedBytes(Slot slot) {
        SemanticTextureRegion region = (SemanticTextureRegion) slot.a;
        ContentPromotion promotion = (ContentPromotion) slot.b;
        byte[] bytes = materialize(slot);
        target.textureContentPromotedBytes(region, promotion, bytes);
        if (workerObserver != null) {
            try (BorrowedByteWindow window = BorrowedByteWindow.open(ByteBuffer.wrap(bytes).asReadOnlyBuffer())) {
                workerObserver.textureContentPromoted(region, promotion, window);
            }
        }
    }

    private void dispatchTextureBorrowedBytes(Slot slot) {
        SemanticTextureRegion region = (SemanticTextureRegion) slot.a;
        byte[] bytes = materialize(slot);
        target.textureContentBorrowedBytes(region, slot.p, bytes);
        if (workerObserver != null) {
            try (BorrowedByteWindow window = BorrowedByteWindow.open(ByteBuffer.wrap(bytes).asReadOnlyBuffer())) {
                workerObserver.textureContentBorrowed(region, window, slot.p);
            }
        }
    }

    private void dispatchDeferredTextureBytes(Slot slot) {
        SemanticTextureRegion region = (SemanticTextureRegion) slot.a;
        byte[] bytes = materialize(slot);
        OwnedSemanticAssets assets = sourceAssets;
        if (assets == null) throw new IllegalStateException("deferred texture payload has no asset store");
        try {
            ContentPromotion promotion;
            try (BorrowedByteWindow window = BorrowedByteWindow.open(ByteBuffer.wrap(bytes).asReadOnlyBuffer())) {
                promotion = assets.promoteTextureForCapture(region, window);
            }
            target.textureContentBorrowedBytes(region, promotion.resourceVersion(), bytes);
            if (workerObserver != null) {
                try (BorrowedByteWindow window = BorrowedByteWindow.open(ByteBuffer.wrap(bytes).asReadOnlyBuffer())) {
                    workerObserver.textureContentBorrowed(region, window, promotion.resourceVersion());
                }
            }
        } finally {
            releaseDeferred(region.texture());
        }
    }

    private void retainDeferred(SemanticResourceId resource) {
        OwnedSemanticAssets assets = sourceAssets;
        if (assets == null) throw new IllegalStateException("deferred payload has no asset store");
        assets.retainForCapture(resource);
        deferredHolds.merge(resource, 1, Math::addExact);
    }

    /**
     * Releases a producer hold after the worker has reduced the deferred slot.
     *
     * <p>The producer retains under the ingress monitor while publishing a slot, whereas the
     * worker reaches this method from its reduction loop.  Keeping the decrement under the same
     * monitor is required for the map itself and for the paired asset hold: a concurrent
     * {@code HashMap.merge}/{@code remove} otherwise corrupts the hold ledger and can crash the
     * Render thread while dynamic uniforms are committed.</p>
     */
    private synchronized void releaseDeferred(SemanticResourceId resource) {
        Integer count = deferredHolds.get(resource);
        if (count == null) return;
        OwnedSemanticAssets assets = sourceAssets;
        if (assets != null) assets.releaseCapture(resource);
        if (count == 1) deferredHolds.remove(resource);
        else deferredHolds.put(resource, count - 1);
    }

    private void dispatchDrawCaptured(SemanticDrawPacket packet) {
        target.drawCaptured(packet);
        if (workerObserver != null) {
            workerObserver.draw(packet.stateView(), packet.baseVertex(), packet.firstElement(), packet.elementCount(),
                    packet.instanceCount(), packet.firstInstance(), packet.indexed(), packet.indexEncoding());
        }
    }

    private void dispatchIndirectCaptured(SemanticIndirectDrawPacket packet) {
        target.indirectCaptured(packet);
        if (workerObserver != null) {
            SemanticDrawPacket state = packet.state();
            workerObserver.indirectDraw(state.stateView(), packet.commandBuffer(), packet.offset(), packet.drawCount(),
                    state.indexed(), state.indexEncoding(), packet.decodedDraws(), packet.decodeComplete());
        }
    }

    private void completeSubmittedIfTailObserved() {
        if (!submittedObserved || !submissionTailObserved) return;
        submittedObserved = false;
        submissionTailObserved = false;
        if (HIGH_OBSERVATION) OBSERVATION_LOGGER.info("G2 ingress submitted handler dispatch");
        submittedHandler.run();
    }

    private void enqueue(Op op) {
        checkOpen();
        put(op);
    }

    private Slot slot(Op op) {
        synchronized (this) {
            if (producer == null) producer = free.poll();
            if (producer == null) return null;
            if (producer.count == producer.slots.length) {
                publishProducerLocked();
                producer = free.poll();
                if (producer == null) return null;
            }
            Slot slot = producer.slots[producer.count++];
            slot.op = op;
            return slot;
        }
    }

    private void publishProducer() {
        synchronized (this) {
            flushOrdinaryPending();
            publishProducerLocked();
        }
    }

    private void publishProducerLocked() {
        if (producer == null || producer.count == 0) return;
        Chunk published = producer;
        pendingChunks.incrementAndGet();
        while (!ready.offer(published)) {
            pendingChunks.decrementAndGet();
            overflow();
            return;
        }
        producer = null;
    }

    private void overflow() {
        RuntimeException error = new IllegalStateException("semantic ingress queue exhausted; frame rejected");
        failure.compareAndSet(null, error);
        overflowHandler.run();
        throw error;
    }

    private void checkOpen() {
        RuntimeException error = failure.get();
        if (error != null) throw error;
        if (closed || closing) throw new IllegalStateException("semantic ingress is closed");
    }

    private Slot put(Op op) {
        checkOpen();
        flushOrdinaryPending();
        return putRaw(op);
    }

    private Slot putRaw(Op op) {
        if (!payloadAccepting()) {
            dropped.clear();
            dropped.op = op;
            return dropped;
        }
        if (!accepting && requiresWorldCommandAdmission(op)) {
            dropped.clear();
            dropped.op = op;
            return dropped;
        }
        for (;;) {
            Slot value = slot(op);
            if (value != null) return value;
            overflow();
        }
    }

    /**
     * Commands that mutate the current world interval must stop at its close boundary.  All
     * other operations are resource facts, terminal evidence, or control barriers and remain
     * admissible while the previous package is being detached/sealed.
     */
    private static boolean requiresWorldCommandAdmission(Op op) {
        return switch (op) {
            case BEGIN_FRAME, REDUCER_PASS, REDUCER_PIPELINE, REDUCER_VERTEX,
                    REDUCER_VERTEX_UNBIND, REDUCER_INDEX, REDUCER_INDEX_UNBIND,
                    REDUCER_UNIFORM, REDUCER_DYNAMIC_UNIFORM, REDUCER_TEXTURE,
                    REDUCER_TEXTURE_UNBIND, REDUCER_SCISSOR, REDUCER_PASS_END,
                    REDUCER_DRAW, REDUCER_DRAW_BATCH, REDUCER_MULTI_DRAW, REDUCER_INDIRECT,
                    PASS_STARTED, PIPELINE, VERTEX_BOUND, VERTEX_UNBOUND, INDEX_BOUND,
                    INDEX_UNBOUND, UNIFORM_BOUND, DYNAMIC_UNIFORM_BOUND, TEXTURE_BOUND,
                    TEXTURE_UNBOUND, SCISSOR, DRAW_RUN, DRAW_CAPTURED, MULTI_DRAW,
                    INDIRECT_DRAW, PASS_ENDED -> true;
            default -> false;
        };
    }

    @Override public void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor d) { Slot s=put(Op.RESOURCE_REGISTERED); s.a=id; s.b=d; }
    @Override public void frameView(SemanticViewState view) { /* Frame facts are carried by SemanticWorldFrame. */ }
    @Override public void captureRejected(String reason) { Slot s=put(Op.REJECT); s.a=reason; }
    @Override public void resourceContentObserved(SemanticContentSlice s, ContentPromotion p) { Slot x=put(Op.RESOURCE_OBSERVED); x.a=s; x.b=p; }
    @Override public void resourceContentPromoted(SemanticContentSlice s, ContentPromotion p, BorrowedByteWindow b) {
        if (!payloadAccepting()) return;
        if (!p.changed()) { Slot x=put(Op.RESOURCE_OBSERVED); x.a=s; x.b=p; return; }
        synchronized (this) { Slot x=putWithLease(Op.RESOURCE_PROMOTED_BYTES, b); x.a=s; x.b=p; }
    }
    @Override public void resourceContentBorrowed(SemanticContentSlice s, BorrowedByteWindow b, long v) {
        if (!payloadAccepting()) return;
        synchronized (this) { Slot x=putWithLease(Op.RESOURCE_BORROWED_BYTES, b); x.a=s; x.p=v; }
    }
    @Override public void textureContentObserved(SemanticTextureRegion r, ContentPromotion p) { Slot x=put(Op.TEXTURE_OBSERVED); x.a=r; x.b=p; }
    @Override public void textureContentPromoted(SemanticTextureRegion r, ContentPromotion p, BorrowedByteWindow b) {
        if (!payloadAccepting()) return;
        if (!p.changed()) { Slot x=put(Op.TEXTURE_OBSERVED); x.a=r; x.b=p; return; }
        synchronized (this) { Slot x=putWithLease(Op.TEXTURE_PROMOTED_BYTES, b); x.a=r; x.b=p; }
    }
    @Override public void textureContentBorrowed(SemanticTextureRegion r, BorrowedByteWindow b, long v) {
        if (!payloadAccepting()) return;
        synchronized (this) { Slot x=putWithLease(Op.TEXTURE_BORROWED_BYTES, b); x.a=r; x.p=v; }
    }
    @Override public void resourceCopied(SemanticContentSlice s, SemanticContentSlice d, long v) { Slot x=put(Op.RESOURCE_COPIED); x.a=s; x.b=d; x.p=v; }
    @Override public void resourceContentCopied(SemanticContentSlice s, SemanticContentSlice d, ContentPromotion p) { Slot x=put(Op.RESOURCE_CONTENT_COPIED); x.a=s; x.b=d; x.c=p; }
    @Override public void resourceExternallyModified(SemanticResourceId id, long v) { Slot x=put(Op.EXTERNAL_MODIFIED); x.a=id; x.p=v; }
    @Override public void colorCleared(SemanticTextureRegion r,float a,float b,float c,float d,long v){Slot x=put(Op.COLOR_CLEAR);x.a=r;x.fa=a;x.fb=b;x.fc=c;x.fd=d;x.p=v;}
    @Override public void colorAndDepthCleared(SemanticTextureRegion c,float r,float g,float b,float a,SemanticTextureRegion d,double depth,boolean reg,int x,int y,int w,int h,long cv,long dv){Slot s=put(Op.COLOR_DEPTH_CLEAR);s.a=c;s.b=d;s.fa=r;s.fb=g;s.fc=b;s.fd=a;s.da=depth;s.ba=reg;s.i=x;s.j=y;s.k=w;s.l=h;s.p=cv;s.q=dv;}
    @Override public void depthCleared(SemanticTextureRegion r,double d,long v){Slot s=put(Op.DEPTH_CLEAR);s.a=r;s.da=d;s.p=v;}
    @Override public void bufferToTextureCopied(SemanticBufferSlice s,int x,int y,int w,int h,SemanticTextureRegion d,long v){Slot q=put(Op.BUFFER_TO_TEXTURE);q.a=s;q.b=d;q.i=x;q.j=y;q.k=w;q.l=h;q.p=v;}
    @Override public void textureToBufferCopied(SemanticTextureRegion s,SemanticBufferSlice d,long v){Slot q=put(Op.TEXTURE_TO_BUFFER);q.a=s;q.b=d;q.p=v;}
    @Override public void textureCopied(SemanticTextureRegion s,SemanticTextureRegion d,long v){Slot q=put(Op.TEXTURE_COPY);q.a=s;q.b=d;q.p=v;}
    @Override public void resourceClosed(SemanticResourceId id){Slot s=put(Op.RESOURCE_CLOSED);s.a=id;}
    @Override public void resourceReleasedAfterSubmission(SemanticResourceId id){Slot s=put(Op.RESOURCE_RELEASED);s.a=id;}
    @Override public void transientSliceObserved(SemanticResourceId b,long o,long l,boolean cpu){Slot s=put(Op.TRANSIENT);s.a=b;s.p=o;s.q=l;s.ba=cpu;}
    @Override public void renderPassStarted(RenderPassState p){
        // Flush the previous pass before resetting the ordinary coalescing state. Resetting first
        // used to erase the last pass's pending target writes before the worker saw them.
        Slot s=put(Op.PASS_STARTED);s.a=p;
    }
    @Override public void renderTargetWritten(SemanticResourceId v,RenderTargetAspect a,int i,RenderTargetWriteOrigin o,long c){
        if (!accepting) return;
        if (o == RenderTargetWriteOrigin.DRAW) {
            checkOpen();
            synchronized (this) {
                ordinaryPendingTargetWrites.put(new TargetKey(v, a, i, o),
                        new PendingTargetWrite(v, a, i, o, c));
            }
            return;
        }
        Slot s=put(Op.TARGET_WRITTEN);s.a=v;s.b=a;s.i=i;s.c=o;s.p=c;
    }
    @Override public void pipelineBound(PipelineState p){
        // Canonical reducer event only; high observation samples the same package after seal.
    }
    @Override public void vertexBufferBound(int i,SemanticResourceId b,long o,long l){
        // Canonical reducer event only.
    }
    @Override public void vertexBufferUnbound(int i){
        // Canonical reducer event only.
    }
    @Override public void indexBufferBound(SemanticResourceId b,SemanticDrawState.IndexEncoding e){
        // Canonical reducer event only.
    }
    @Override public void indexBufferUnbound(SemanticDrawState.IndexEncoding e){
        // Canonical reducer event only.
    }
    @Override public void uniformBound(String n,SemanticResourceId b,long o,long l){
        // Canonical reducer event only.
    }
    @Override public void dynamicUniformBound(String n,SemanticResourceId b,long o,long l){
        // Dynamic uniforms are carried by the immutable draw state and canonical reducer event.
    }
    @Override public void textureBound(String n,SemanticResourceId v,SemanticResourceId s){
        // Canonical reducer event only.
    }
    @Override public void textureUnbound(String n){
        // Canonical reducer event only.
    }
    @Override public void scissorChanged(boolean e,int x,int y,int w,int h){
        // Canonical reducer event only.
    }
    @Override public void draw(SemanticDrawState state,int b,int f,int n,int i,int fi,boolean ix,SemanticDrawState.IndexEncoding e){
        if (!accepting) return;
        // Both modes use the same compact producer fact. The immutable world snapshot owns the
        // exact draw state; high observation compares that state during seal instead of making the
        // Render thread enqueue one object per physical draw.
        checkOpen();
        synchronized (this) { ordinaryPendingDraws = Math.addExact(ordinaryPendingDraws, 1L); }
    }
    @Override public void multiDraw(SemanticMultiDrawPacket p){Slot s=put(Op.MULTI_DRAW);s.a=p;}
    @Override public void indirectDraw(SemanticDrawState state,SemanticResourceId b,long o,int n,boolean ix,SemanticDrawState.IndexEncoding e,List<SemanticDrawPacket> decoded,boolean complete){Slot s=put(Op.INDIRECT_DRAW);s.a=new SemanticIndirectDrawPacket(SemanticDrawPacket.capture(state,0,0,0,1,0,ix,e),b,o,n,decoded,complete);}
    @Override public void renderPassEnded(){put(Op.PASS_ENDED);clearPendingSummaries();}
    @Override public void presented(SemanticResourceId v,int w,int h){Slot s=put(Op.PRESENTED);s.a=v;s.i=w;s.j=h;}
    @Override public void submitted(long i,long c){Slot s=put(Op.SUBMITTED);s.p=i;s.q=c;publishProducer();}
    @Override public void submissionTail(){put(Op.SUBMISSION_TAIL);publishProducer();}
    @Override public void timestampWritten(SemanticResourceId q,int i){Slot s=put(Op.TIMESTAMP);s.a=q;s.i=i;}
    @Override public void fenceAwaited(long i,long t,boolean c){Slot s=put(Op.FENCE);s.p=i;s.q=t;s.ba=c;}
    @Override public void commandSourceClosed(boolean d){Slot s=put(Op.SOURCE_CLOSED);s.ba=d;publishProducer();}

    private void clearPendingSummaries() {
        if (reducerDrawCount != 0) {
            throw new IllegalStateException("semantic reducer draw arena crossed a frame boundary");
        }
        ordinaryPendingDraws = 0L;
        ordinaryPendingTargetWrites.clear();
        clearReducerBindingCache();
    }

    private void clearReducerBindingCache() {
        reducerPipeline = null;
        reducerVertexBindings.clear();
        reducerIndexBuffer = null;
        reducerIndexEncoding = null;
        reducerUniformBindings.clear();
        reducerTextureBindings.clear();
        reducerScissor = null;
    }

    /** Emits one ordered ordinary draw summary before the next non-draw command. */
    private void flushOrdinaryPending() {
        synchronized (this) {
            flushReducerDraws();
            if (ordinaryPendingDraws == 0L && ordinaryPendingTargetWrites.isEmpty()) return;
            if (ordinaryPendingDraws != 0L) {
                if (ordinaryPendingDraws > Integer.MAX_VALUE) {
                    throw new IllegalStateException("ordinary draw run exceeds semantic counter range");
                }
                Slot draw = putRaw(Op.DRAW_RUN);
                draw.i = Math.toIntExact(ordinaryPendingDraws);
            }
            for (PendingTargetWrite write : ordinaryPendingTargetWrites.values()) {
                Slot target = putRaw(Op.TARGET_WRITTEN);
                target.a = write.textureView;
                target.b = write.aspect;
                target.i = write.attachmentIndex;
                target.c = write.origin;
                target.p = write.contentVersion;
            }
            ordinaryPendingDraws = 0L;
            ordinaryPendingTargetWrites.clear();
        }
    }

    private void ensureReducerDrawCapacity(int required) {
        if (required <= reducerBaseVertices.length) return;
        int capacity = reducerBaseVertices.length;
        while (capacity < required) {
            int next = capacity << 1;
            if (next <= capacity || next > 16_777_216) {
                throw new IllegalStateException("semantic reducer draw arena exhausted");
            }
            capacity = next;
        }
        reducerBaseVertices = Arrays.copyOf(reducerBaseVertices, capacity);
        reducerFirstElements = Arrays.copyOf(reducerFirstElements, capacity);
        reducerElementCounts = Arrays.copyOf(reducerElementCounts, capacity);
        reducerInstanceCounts = Arrays.copyOf(reducerInstanceCounts, capacity);
        reducerFirstInstances = Arrays.copyOf(reducerFirstInstances, capacity);
        reducerIndexed = Arrays.copyOf(reducerIndexed, capacity);
        reducerEncodings = Arrays.copyOf(reducerEncodings, capacity);
    }

    private void flushReducerDraws() {
        if (reducerDrawCount == 0) return;
        Slot slot = putRaw(Op.REDUCER_DRAW_BATCH);
        slot.a = new DrawBatch(reducerBaseVertices, reducerFirstElements, reducerElementCounts,
                reducerInstanceCounts, reducerFirstInstances, reducerIndexed, reducerEncodings, reducerDrawCount);
        int capacity = reducerBaseVertices.length;
        reducerBaseVertices = new int[capacity];
        reducerFirstElements = new int[capacity];
        reducerElementCounts = new int[capacity];
        reducerInstanceCounts = new int[capacity];
        reducerFirstInstances = new int[capacity];
        reducerIndexed = new boolean[capacity];
        reducerEncodings = new SemanticDrawState.IndexEncoding[capacity];
        reducerDrawCount = 0;
    }

    @Override public void close(){
        if (closed) return;
        closing = true;
        accepting = false;
        payloadAccepting = false;
        publishProducer();
        try {
            worker.join(5000L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("semantic worker close interrupted", interrupted);
        }
        if (worker.isAlive()) {
            RuntimeException timeout = new IllegalStateException("semantic worker did not terminate");
            failure.compareAndSet(null, timeout);
            throw timeout;
        }
        closed = true;
        synchronized (this) {
            if (sourceAssets != null) {
                for (SemanticResourceId resource : new java.util.ArrayList<>(deferredHolds.keySet())) {
                    Integer count = deferredHolds.get(resource);
                    for (int index = 0; index < count; ++index) sourceAssets.releaseCapture(resource);
                }
            }
            deferredHolds.clear();
        }
        RuntimeException error = failure.get();
        if (error != null) throw error;
    }

    private enum Op { BEGIN_FRAME,REDUCER_REGISTER,REDUCER_PROMOTE,REDUCER_PROMOTE_DRAW,REDUCER_BORROW,REDUCER_PROMOTE_TEXTURE,REDUCER_BORROW_TEXTURE,REDUCER_COPY,REDUCER_COPY_BORROWED,REDUCER_COPY_UNOWNED,REDUCER_EXTERNAL_RESOURCE,REDUCER_EXTERNAL_SLICE,REDUCER_CLEAR_COLOR,REDUCER_CLEAR_COLOR_DEPTH,REDUCER_CLEAR_DEPTH,REDUCER_BUFFER_TEXTURE,REDUCER_TEXTURE_BUFFER,REDUCER_TEXTURE_COPY,REDUCER_CLOSE_RESOURCE,REDUCER_RELEASE_RESOURCE,REDUCER_TRANSIENT,REDUCER_PASS,REDUCER_PIPELINE,REDUCER_VERTEX,REDUCER_VERTEX_UNBIND,REDUCER_INDEX,REDUCER_INDEX_UNBIND,REDUCER_UNIFORM,REDUCER_DYNAMIC_UNIFORM,REDUCER_TEXTURE,REDUCER_TEXTURE_UNBIND,REDUCER_SCISSOR,REDUCER_PASS_END,REDUCER_DRAW,REDUCER_DRAW_BATCH,REDUCER_MULTI_DRAW,REDUCER_INDIRECT,REDUCER_PRESENT,REDUCER_SUBMIT,REDUCER_SUBMISSION_TAIL,REDUCER_TIMESTAMP,REDUCER_FENCE,REDUCER_SOURCE_CLOSED,RESOURCE_REGISTERED,REJECT,RESOURCE_OBSERVED,RESOURCE_PROMOTED_BYTES,RESOURCE_BORROWED_BYTES,DEFERRED_RESOURCE_BYTES,MAPPED_RESOURCE_BYTES,TEXTURE_OBSERVED,TEXTURE_PROMOTED_BYTES,TEXTURE_BORROWED_BYTES,DEFERRED_TEXTURE_BYTES,RESOURCE_COPIED,RESOURCE_CONTENT_COPIED,EXTERNAL_MODIFIED,COLOR_CLEAR,COLOR_DEPTH_CLEAR,DEPTH_CLEAR,BUFFER_TO_TEXTURE,TEXTURE_TO_BUFFER,TEXTURE_COPY,RESOURCE_CLOSED,RESOURCE_RELEASED,TRANSIENT,PASS_STARTED,TARGET_WRITTEN,PIPELINE,VERTEX_BOUND,VERTEX_UNBOUND,INDEX_BOUND,INDEX_UNBOUND,UNIFORM_BOUND,DYNAMIC_UNIFORM_BOUND,TEXTURE_BOUND,TEXTURE_UNBOUND,SCISSOR,DRAW_RUN,DRAW_CAPTURED,MULTI_DRAW,INDIRECT_DRAW,PASS_ENDED,PRESENTED,SUBMITTED,SUBMISSION_TAIL,TIMESTAMP,FENCE,SOURCE_CLOSED,CLOSE_INTERVAL,FRAME_SEALING,FRAME_SEALED,FRAME_ABORTED,RETRY_SUBMITTED }
    private static final class Chunk { final Slot[] slots; int count; Chunk(int capacity){slots=new Slot[capacity];for(int i=0;i<capacity;++i)slots[i]=new Slot();} void clear(){for(int i=0;i<count;++i)slots[i].clear();count=0;} }
    private static final class Slot {
        Op op; Object a,b,c; byte[] bytes; ByteBuffer mapped; BorrowedPayloadLease lease;
        long p,q; int i,j,k,l; float fa,fb,fc,fd; double da; boolean ba;
        void clear() {
            if (lease != null) lease.close();
            lease = null; op=null; a=b=c=null; bytes=null; mapped=null; p=q=0L;
            i=j=k=l=0; fa=fb=fc=fd=0f; da=0d; ba=false;
        }
    }
    private record TargetKey(SemanticResourceId textureView, SemanticCommandSink.RenderTargetAspect aspect,
            int attachmentIndex, SemanticCommandSink.RenderTargetWriteOrigin origin) { }
    private record PendingTargetWrite(SemanticResourceId textureView, SemanticCommandSink.RenderTargetAspect aspect,
            int attachmentIndex, SemanticCommandSink.RenderTargetWriteOrigin origin, long contentVersion) { }
    private record DrawBatch(int[] baseVertices, int[] firstElements, int[] elementCounts, int[] instanceCounts,
            int[] firstInstances, boolean[] indexed, SemanticDrawState.IndexEncoding[] encodings, int count) { }
    private record VertexBindingFact(SemanticResourceId resource, long offset, long length) { }
    private record RangeBindingFact(SemanticResourceId resource, long offset, long length) { }
    private record TextureBindingFact(SemanticResourceId view, SemanticResourceId sampler) { }
    private record ScissorFact(boolean enabled, int x, int y, int width, int height) { }
}
