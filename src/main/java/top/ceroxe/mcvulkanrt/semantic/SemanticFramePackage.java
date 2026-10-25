package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The single platform-neutral G2 input.  It owns the sealed event chunks and
 * never refers to a Minecraft renderer, world category, or RT implementation.
 */
public final class SemanticFramePackage {
    /** Version of the platform-neutral package contract. */
    public static final int SCHEMA_VERSION = 1;
    private static final AtomicLong IDS = new AtomicLong();

    private final long packageId;
    private final long submitIndex;
    private final SemanticEventArena.Frozen events;
    private final boolean structurallyComplete;
    private final boolean worldPackage;
    private final String[] rejectionReasons;
    private final long digest;
    private final NativeReadLease[] leases;
    private final OwnershipProof ownershipProof;
    private final CapturedAssetView assets;
    private final String stabilizationFailure;
    private volatile SemanticReplayOracle.Result oracleResult;

    private SemanticFramePackage(long submitIndex, SemanticEventArena.Frozen events) {
        this(IDS.incrementAndGet(), submitIndex, events);
    }

    private SemanticFramePackage(long packageId, long submitIndex, SemanticEventArena.Frozen events) {
        this.packageId = packageId;
        this.submitIndex = submitIndex;
        this.events = Objects.requireNonNull(events, "events");
        this.rejectionReasons = events.rejectionReasons();
        // Seal performs the package reduction exactly once.  The previous
        // implementation scanned the frozen arena once for the digest and a
        // second time to collect leases, first appending every repeated lease
        // reference to an ArrayList and only then boxing ownership ids into a
        // HashMap.  A package contains many bindings that point at the same
        // generation lease, so that temporary history dominated ordinary-mode
        // allocation.  Digesting and ownership indexing now share one scan;
        // the primitive index de-duplicates a lease at insertion time while
        // retaining the original first-witness semantics.
        LeaseCollector leaseCollector = new LeaseCollector(events.referenceCount());
        IdentityHashMap<Object, Long> stableReferenceCache = new IdentityHashMap<>();
        IdentityHashMap<Object, Boolean> walkedLeaseReferences = new IdentityHashMap<>();
        final long[] hash = {0x9E3779B97F4A7C15L};
        ValidationAccumulator validation = new ValidationAccumulator();
        events.replay((type, a, b, c, d, e, f, g, ref0, ref1) -> {
            hash[0] = mix(hash[0] ^ type.ordinal());
            hash[0] = mix(hash[0] ^ a);
            hash[0] = mix(hash[0] ^ b);
            hash[0] = mix(hash[0] ^ c);
            hash[0] = mix(hash[0] ^ d);
            hash[0] = mix(hash[0] ^ e);
            hash[0] = mix(hash[0] ^ f);
            hash[0] = mix(hash[0] ^ g);
            hash[0] = mix(hash[0] ^ stableRef(ref0, stableReferenceCache));
            hash[0] = mix(hash[0] ^ stableRef(ref1, stableReferenceCache));
            collectLease(ref0, leaseCollector, walkedLeaseReferences);
            collectLease(ref1, leaseCollector, walkedLeaseReferences);
            validation.accept(type, a, b, c, d, e, f, g, ref0, ref1);
        });
        this.digest = hash[0];
        this.structurallyComplete = validation.complete(events.rejectionCount());
        this.worldPackage = validation.worldPackage();
        this.leases = leaseCollector.toArray();
        String failedLease = null;
        for (NativeReadLease lease : leaseCollector.observedLeases()) {
            if (lease.kind() == NativeReadLease.Kind.READ_THROUGH && !lease.stabilizeInPlace()) {
                failedLease = "mapped payload changed before package ownership promotion:lease="
                        + lease.ownershipId();
                break;
            }
        }
        this.stabilizationFailure = failedLease;
        this.ownershipProof = new OwnershipProof(leaseCollector.ownedBytes, leaseCollector.readThroughBytes,
                leases.length, leaseCollector.unavailableCount + (failedLease == null ? 0L : 1L));
        this.assets = new CapturedAssetView(leases, ownershipProof);
    }

    public static SemanticFramePackage seal(long submitIndex, SemanticEventArena.Frozen events) {
        if (submitIndex < 0L) throw new IllegalArgumentException("submitIndex must be non-negative");
        return new SemanticFramePackage(submitIndex, events);
    }

    static SemanticFramePackage reconstitute(long packageId, long submitIndex, SemanticEventArena.Frozen events) {
        if (packageId <= 0L || submitIndex < 0L) throw new IllegalArgumentException("invalid package identity");
        IDS.accumulateAndGet(packageId, Math::max);
        return new SemanticFramePackage(packageId, submitIndex, events);
    }

    public static SemanticFramePackage rejected(long submitIndex, String reason) {
        SemanticEventArena arena = new SemanticEventArena();
        arena.reject(reason);
        arena.append(SemanticEventType.SUBMIT, submitIndex, 0L, 0L, 0L, null, null);
        return seal(submitIndex, arena.seal());
    }

    public long packageId() { return packageId; }
    public int schemaVersion() { return SCHEMA_VERSION; }
    public long submitIndex() { return submitIndex; }
    public int eventCount() { return events.size(); }
    public boolean worldPackage() { return worldPackage; }
    /**
     * A package is complete only after both structural validation and the independent
     * parameter-level replay oracle succeed. The oracle result is cached, so consumers do
     * not repeat the scan. Capture-thread telemetry that must remain cheap can use
     * {@link #structurallyComplete()} explicitly; it is never a publication or execution gate.
     */
    public boolean complete() {
        if (!structurallyComplete()) return false;
        return oracleVerification().valid();
    }

    /** Cheap bounded production check; deliberately weaker than {@link #complete()}. */
    public boolean structurallyComplete() {
        if (!structurallyComplete || stabilizationFailure != null || !ownershipProof.valid()) return false;
        for (NativeReadLease lease : leases) if (!lease.readable()) return false;
        return true;
    }

    /**
     * Runs the independent parameter-level oracle at most once for this immutable package.
     * Structural completeness remains a cheap production check; consumers that can execute or
     * publish the package must explicitly require this stronger proof.
     */
    public SemanticReplayOracle.Result oracleVerification() {
        SemanticReplayOracle.Result cached = oracleResult;
        if (cached != null) return cached;
        synchronized (this) {
            cached = oracleResult;
            if (cached == null) {
                cached = SemanticReplayOracle.verify(this);
                oracleResult = cached;
            }
            return cached;
        }
    }
    public long digest() { return digest; }
    public String[] rejectionReasons() { return rejectionReasons.clone(); }
    public int rejectionCount() { return events.rejectionCount() + (stabilizationFailure == null ? 0 : 1); }
    public String firstRejectionReason() {
        if (rejectionReasons.length > 0) return rejectionReasons[0];
        if (stabilizationFailure != null) return stabilizationFailure;
        if (!structurallyComplete) return "structural package validation failed";
        if (!ownershipProof.valid()) return "ownership proof invalid: unavailableLeases="
                + ownershipProof.unavailableLeases();
        for (NativeReadLease lease : leases) {
            if (!lease.readable()) return "package lease unavailable: " + lease.failureReason();
        }
        SemanticReplayOracle.Result oracle = oracleVerification();
        if (!oracle.valid()) return "semantic oracle rejected: " + oracle.failure();
        return "";
    }
    public OwnershipProof ownershipProof() { return ownershipProof; }
    public CapturedAssetView assets() { return assets; }

    public void replay(SemanticEventArena.EventConsumer consumer) {
        events.replay(consumer);
    }

    /** Explicit name used by independent semantic oracles. */
    public void replayTo(SemanticEventArena.EventConsumer consumer) {
        replay(consumer);
    }

    public String summary() {
        return "package=" + packageId + " submit=" + submitIndex + " events=" + events.size()
                + " complete=" + complete() + " rejections=" + events.rejectionCount()
                + " digest=" + Long.toUnsignedString(digest, 16);
    }

    private static final class ValidationAccumulator {
        private boolean submit;
        private boolean present;
        private boolean draw;
        private boolean worldBegin;
        private boolean worldEnd;
        private boolean view;
        private boolean environment;
        private long submits;
        private long passBegins;
        private long passEnds;
        private long checkpoints;
        private long expectedCheckpoints;
        private long generations;
        private boolean orderingValid = true;
        private int passDepth;
        private long activePassId;
        private final Set<Long> passIds = new HashSet<>();

        private void accept(SemanticEventType type, long a, long b, long c, long d, long e, long f, long g,
                Object ref0, Object ref1) {
            if (submit && type != SemanticEventType.SUBMIT) orderingValid = false;
            if (type == SemanticEventType.SUBMIT && submit) orderingValid = false;
            switch (type) {
                case SUBMIT -> {
                    submit = true;
                    submits++;
                }
                case PRESENT -> present = true;
                case MULTI_DRAW, INDIRECT_DRAW -> {
                    draw = true;
                    if (passDepth != 1 || a != activePassId || a <= 0L) orderingValid = false;
                }
                case RENDER_PASS_BEGIN -> {
                    if (a <= 0L || passDepth != 0 || !passIds.add(a)
                            || !(ref0 instanceof SemanticRenderPassFacts facts) || !facts.complete()) {
                        orderingValid = false;
                    } else {
                        passDepth = 1;
                        activePassId = a;
                    }
                    passBegins++;
                    if (ref0 instanceof SemanticRenderPassFacts facts) {
                        long attachmentCount = 0L;
                        for (long attachment : facts.colorAttachmentIds()) {
                            if (attachment > 0L) attachmentCount++;
                        }
                        if (facts.depthAttachmentId() > 0L) attachmentCount++;
                        try {
                            expectedCheckpoints = Math.addExact(expectedCheckpoints, attachmentCount);
                        } catch (ArithmeticException overflow) {
                            orderingValid = false;
                        }
                    }
                }
                case RENDER_PASS_END -> {
                    if (passDepth != 1 || activePassId <= 0L) orderingValid = false;
                    passDepth = 0;
                    activePassId = 0L;
                    passEnds++;
                }
                case RESOURCE_GENERATION -> generations++;
                case RESOURCE_CONTENT_WITNESS -> {
                    if (a <= 0L || b <= 0L || c == 0L
                            || !(ref0 instanceof SemanticContentWitness witness)
                            || !witness.complete() || witness.resourceId() != a
                            || witness.generation() != b || witness.contentFingerprint() != c) {
                        orderingValid = false;
                    }
                }
                case VIEW_MATRIX -> view = true;
                case ENVIRONMENT -> environment = true;
                case PIPELINE_PREPARE -> {
                    if (a <= 0L || b <= 0L || !(ref0 instanceof SemanticPipelineFacts facts)
                            || !facts.complete()) orderingValid = false;
                }
                case SHADER_PREPARE -> {
                    // c==1 is the linked reflection witness; c==0 is a
                    // source compilation witness. Both forms are explicit
                    // and bounded, never an opaque concatenated debug string.
                    if (c == 0L && (!(ref0 instanceof SemanticShaderSourceFacts source)
                            || !source.complete() || a < 0L)) orderingValid = false;
                    else if (c == 1L && (a <= 0L || !(ref0 instanceof SemanticShaderInterface shader)
                            || !shader.complete() || shader.fingerprint() == 0L)) orderingValid = false;
                    else if (c != 0L && c != 1L) orderingValid = false;
                }
                case TEXTURE_CREATE -> {
                    if (a <= 0L || !(ref0 instanceof SemanticTextureDescription description)
                            || !description.complete()) orderingValid = false;
                }
                case TEXTURE_VIEW_CREATE -> {
                    if (a <= 0L || b <= 0L || c < 0L || d <= 0L
                            || !(ref0 instanceof SemanticTextureDescription description)
                            || !description.complete() || c >= description.mipLevels()
                            || c + d > description.mipLevels()) orderingValid = false;
                }
                case PIPELINE_BIND -> {
                    if (a <= 0L || b <= 0L || c <= 0L || d == 0L
                            || !(ref0 instanceof Long) || !(ref1 instanceof SemanticPipelineBindingFacts binding)
                            || !binding.complete()) {
                        orderingValid = false;
                    }
                }
                case BUFFER_WRITE -> {
                    if (!(ref1 instanceof SemanticOwnedRange range) || !range.complete()) orderingValid = false;
                }
                case VERTEX_BIND -> {
                    // Vertex declarations are encoded in primitive slots to
                    // keep the production path allocation-free. A zero
                    // buffer id is the ordered unbind operation.
                    boolean legacy = ref0 instanceof SemanticVertexBinding;
                    if (a <= 0L || b < 0L || b >= Long.SIZE || c < 0L || d < 0L || e < 0L || f < 0L
                            || !legacy && (c == 0L && (d != 0L || e != 0L || f != 0L)
                            || c > 0L && (e <= 0L || g < 0L))) orderingValid = false;
                }
                case TEXTURE_WRITE, TEXTURE_WRITE_NATIVE_IMAGE -> {
                    if (!(ref1 instanceof NativeReadLease lease) || !lease.readable()
                            || !(ref0 instanceof SemanticTextureWriteFacts facts) || !facts.complete()) {
                        orderingValid = false;
                    }
                }
                case VIEWPORT -> {
                    if (c <= 0L || d <= 0L) orderingValid = false;
                }
                case SCISSOR -> {
                    if (!(ref0 instanceof SemanticScissorFacts facts) || !facts.complete()
                            || facts.enabled() != (b != 0L) || facts.x() != c || facts.y() != d
                            || facts.width() != e || facts.height() != f) orderingValid = false;
                }
                case ATTACHMENT_CHECKPOINT -> {
                    if (!(ref0 instanceof SemanticAttachmentFacts facts) || !facts.complete()) orderingValid = false;
                    checkpoints++;
                }
                case BUFFER_TO_TEXTURE_COPY, TEXTURE_TO_BUFFER_COPY, TEXTURE_COPY -> {
                    if (!(ref0 instanceof SemanticTextureCopyFacts facts) || !facts.complete()) orderingValid = false;
                }
                case DIRECT_DRAW -> {
                    draw = true;
                    if (passDepth != 1 || a != activePassId || a <= 0L || d < 0L || f < 0L || g < 0L
                            || e < -1L || e > 1L) orderingValid = false;
                }
                case TEXTURE_BIND -> {
                    // A null sampler is CFR's explicit unbind operation.  A
                    // non-null sampler must carry the same bounded coverage
                    // proof that the high-observation oracle will inspect.
                    boolean unbind = b == 0L && c == 0L && ref1 == null;
                    // Capture-side textureInput() already rejects a binding
                    // with no readable lease.  Do not re-scan every lease for
                    // every texture bind during ordinary sealing: a frame can
                    // contain millions of repeated binds.  The package-level
                    // unique lease index below checks revision/readability
                    // once, while high-observation oracle performs the
                    // parameter-level footprint verification.
                    boolean bound = b > 0L && c > 0L && ref1 instanceof SemanticTextureInput texture
                            && texture.resourceId() == b && texture.complete();
                    if (!(ref0 instanceof String) || !(unbind || bound)) {
                        orderingValid = false;
                    }
                }
                case DYNAMIC_UNIFORM -> {
                    // Dynamic ring slices are encoded as primitive buffer id,
                    // offset and generation slots.  This keeps the capture
                    // thread allocation-free while retaining an exact range
                    // for the independent worker oracle.
                    boolean noOp = "NO_OP_UNIFORM".equals(ref1)
                            && e == 0L && f == 0L && g == 0L;
                    // Production dynamic uniforms carry only primitive range
                    // slots.  The worker oracle resolves the range against
                    // ordered MAPPED_WRITE/BUFFER_WRITE ownership facts; a
                    // lease reference is accepted for legacy fixtures.
                    boolean range = a > 0L && b > 0L && e > 0L && f >= 0L && g > 0L
                            && (ref1 == null || ref1 instanceof NativeReadLease lease
                            && lease.readable() && lease.contentFingerprint() != 0L && lease.length() >= b
                            || ref1 instanceof SemanticOwnershipBinding binding && binding.complete()
                            && binding.declaredRange().bufferId() == e
                            && binding.declaredRange().offset() <= f
                            && binding.covers(f, b));
                    if (!(a > 0L && ref0 instanceof String) || !(noOp || range)) orderingValid = false;
                }
                case WORLD_BEGIN -> {
                    if (worldBegin || worldEnd) orderingValid = false;
                    worldBegin = true;
                }
                case WORLD_END -> {
                    if (!worldBegin || worldEnd) orderingValid = false;
                    worldEnd = true;
                }
                default -> { }
            }
        }

        private boolean complete(long rejectionCount) {
            // Non-world submits are allowed to be metadata-only. A package with a draw
            // must have a matching present, while all packages need a terminal submit.
            return rejectionCount == 0L && orderingValid && passDepth == 0 && submit && submits == 1L
                    && passBegins == passEnds && checkpoints == expectedCheckpoints
                    && (!draw || present) && (!worldBegin || worldEnd)
                    && (!worldBegin || view && environment && passBegins > 0L && checkpoints > 0L && generations > 0L);
        }

        private boolean worldPackage() {
            return worldBegin;
        }
    }

    /**
     * Collect leases only at ownership-producing commands.  Bind/draw events
     * contain immutable snapshots for validation, but walking those snapshots
     * for every repeated bind recreates the old per-draw reducer hotspot.  The
     * producer events below are the complete lease publication set; all later
     * bindings refer back to one of these revisions.
     */
    private static void collectLease(Object ref, LeaseCollector collector,
            IdentityHashMap<Object, Boolean> walked) {
        if (ref == null) return;
        if (walked.put(ref, Boolean.TRUE) != null) return;
        if (ref instanceof NativeReadLease lease) {
            collector.add(lease);
        } else if (ref instanceof NativeReadLease[] values) {
            for (NativeReadLease lease : values) collector.add(lease);
        } else if (ref instanceof SemanticCopyFacts copy) {
            collector.add(copy.sourceLease());
        } else if (ref instanceof SemanticOwnedRange range) {
            collector.add(range.lease());
        } else if (ref instanceof SemanticOwnedRangeSet set) {
            for (SemanticOwnedRange range : set.segmentsView()) collectLease(range, collector, walked);
        } else if (ref instanceof SemanticOwnershipBinding binding) {
            for (SemanticOwnedRange range : binding.snapshot().segmentsView()) collectLease(range, collector, walked);
        } else if (ref instanceof SemanticVertexBinding binding) {
            for (SemanticOwnedRange range : binding.ownership().segmentsView()) collectLease(range, collector, walked);
        } else if (ref instanceof SemanticTextureInput texture) {
            for (NativeReadLease lease : texture.leasesView()) collector.add(lease);
        } else if (ref instanceof SemanticTextureCopyFacts copy) {
            for (NativeReadLease lease : copy.sourceLeasesView()) collector.add(lease);
        }
    }

    /**
     * Bounded, primitive ownership-id index used during package reduction.
     * Ownership ids are strictly positive, so zero remains an empty slot.
     * The table grows only when the package contains more distinct leases than
     * its event count estimate; no lease is dropped or silently collapsed.
     */
    private static final class LeaseCollector {
        private long[] keys;
        private NativeReadLease[] values;
        private final IdentityHashMap<NativeReadLease, Boolean> observed = new IdentityHashMap<>();
        private int size;
        private long ownedBytes;
        private long readThroughBytes;
        private long unavailableCount;

        private LeaseCollector(int referenceCount) {
            // Reference cardinality is a stable upper estimate for unique
            // leases in this package. Pre-size once so seal never performs a
            // cascade of large array copies while the render thread continues
            // producing the next package.
            int expected = Math.max(64, Math.min(1 << 16, referenceCount / 8));
            int capacity = 64;
            while (capacity < expected && capacity < (1 << 16)) capacity <<= 1;
            keys = new long[capacity];
            values = new NativeReadLease[capacity];
        }

        private void add(NativeReadLease lease) {
            if (lease == null) return;
            observed.put(lease, Boolean.TRUE);
            long ownershipId = lease.ownershipId();
            if (ownershipId <= 0L) throw new IllegalStateException("invalid semantic ownership id");
            if ((size + 1) * 10 >= keys.length * 7) grow();
            int slot = slot(ownershipId, keys.length);
            while (keys[slot] != 0L) {
                if (keys[slot] == ownershipId) return;
                slot = (slot + 1) & (keys.length - 1);
            }
            keys[slot] = ownershipId;
            values[slot] = lease;
            size++;
            switch (lease.kind()) {
                case OWNED_COPY -> ownedBytes += lease.length();
                case READ_THROUGH -> readThroughBytes += lease.length();
                case UNAVAILABLE -> unavailableCount++;
            }
        }

        private NativeReadLease[] toArray() {
            NativeReadLease[] result = new NativeReadLease[size];
            int index = 0;
            for (NativeReadLease lease : values) if (lease != null) result[index++] = lease;
            return result;
        }

        private NativeReadLease[] observedLeases() {
            return observed.keySet().toArray(NativeReadLease[]::new);
        }

        private void grow() {
            if (keys.length >= (1 << 22)) throw new IllegalStateException("semantic lease index limit exceeded");
            long[] previousKeys = keys;
            NativeReadLease[] previousValues = values;
            keys = new long[previousKeys.length << 1];
            values = new NativeReadLease[previousValues.length << 1];
            for (int index = 0; index < previousKeys.length; index++) {
                if (previousKeys[index] == 0L) continue;
                int slot = slot(previousKeys[index], keys.length);
                while (keys[slot] != 0L) slot = (slot + 1) & (keys.length - 1);
                keys[slot] = previousKeys[index];
                values[slot] = previousValues[index];
            }
        }

        private static int slot(long value, int capacity) {
            long mixed = value ^ (value >>> 33);
            mixed *= 0xff51afd7ed558ccdL;
            mixed ^= mixed >>> 33;
            mixed *= 0xc4ceb9fe1a85ec53L;
            mixed ^= mixed >>> 33;
            return (int)mixed & (capacity - 1);
        }
    }

    private static long stableRef(Object ref) {
        if (ref == null) return 0L;
        if (ref instanceof String value) return value.hashCode();
        if (ref instanceof NativeReadLease lease) {
            return lease.contentFingerprint() ^ lease.length() ^ lease.kind().ordinal();
        }
        if (ref instanceof SemanticBufferRange range) return range.stableHash();
        if (ref instanceof SemanticCopyFacts copy) return copy.stableHash();
        if (ref instanceof SemanticOwnedRange range) return range.stableHash();
        if (ref instanceof SemanticOwnedRangeSet set) return set.stableHash();
        if (ref instanceof SemanticOwnershipBinding binding) return binding.stableHash();
        if (ref instanceof SemanticDeferredUniform deferred) return deferred.stableHash();
        if (ref instanceof SemanticVertexBinding binding) return binding.stableHash();
        if (ref instanceof SemanticTextureInput texture) return texture.stableHash();
        if (ref instanceof SemanticTextureDescription texture) return texture.stableHash();
        if (ref instanceof SemanticRenderPassFacts pass) return pass.stableHash();
        if (ref instanceof SemanticAttachmentFacts attachment) return attachment.stableHash();
        if (ref instanceof SemanticSourceWitness witness) return witness.digest() ^ witness.eventCount();
        if (ref instanceof SemanticShaderInterface shader) return shader.stableHash();
        if (ref instanceof SemanticMultiDrawPayload multiDraw) return multiDraw.stableHash();
        if (ref instanceof SemanticPipelineFacts pipeline) return pipeline.stableHash();
        if (ref instanceof SemanticPipelineBindingFacts binding) return binding.stableHash();
        if (ref instanceof SemanticColorTarget color) return color.stableHash();
        if (ref instanceof SemanticTextureCopyFacts copy) return copy.stableHash();
        if (ref instanceof SemanticTextureWriteFacts write) return write.stableHash();
        if (ref instanceof SemanticScissorFacts scissor) return scissor.stableHash();
        if (ref instanceof SemanticViewState view) return view.stableHash();
        if (ref instanceof SemanticEnvironmentState environment) return environment.stableHash();
        if (ref instanceof NativeReadLease[] leases) {
            long result = leases.length;
            for (NativeReadLease lease : leases) result = mix(result ^ stableRef(lease));
            return result;
        }
        if (ref instanceof Object[] values) {
            long result = values.length;
            for (Object value : values) result = mix(result ^ stableRef(value));
            return result;
        }
        if (ref instanceof long[] values) {
            long result = values.length;
            for (long value : values) result = mix(result ^ value);
            return result;
        }
        if (ref instanceof int[] values) {
            long result = values.length;
            for (int value : values) result = mix(result ^ value);
            return result;
        }
        return ref.hashCode();
    }

    /** Stable fact objects are immutable for a package; memoize their digest
     * so repeated bind events do not rescan the same ownership arrays. */
    private static long stableRef(Object ref, IdentityHashMap<Object, Long> cache) {
        if (ref == null) return 0L;
        Long cached = cache.get(ref);
        if (cached != null) return cached;
        long value = stableRef(ref);
        cache.put(ref, value);
        return value;
    }

    private static long mix(long value) {
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        return value ^ value >>> 31;
    }
}
