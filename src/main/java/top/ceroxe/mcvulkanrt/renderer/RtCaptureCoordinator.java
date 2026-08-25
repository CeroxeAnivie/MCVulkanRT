package top.ceroxe.mcvulkanrt.renderer;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.RejectedExecutionException;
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
import top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticFrameAudit;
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
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;
import top.ceroxe.mcvulkanrt.pipeline.SemanticPackageIngress;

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
    private static final boolean HIGH_OBSERVATION = Boolean.getBoolean("mcvulkanrt.semantic.audit");
    private static final int DEFAULT_MAXIMUM_DRAWS = 1_000_000;
    private static final int DEFAULT_MAXIMUM_PENDING_AUDITS = 1;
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
    private DrawBuffer currentDraws;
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
    /** High-observation-only resource lifetime correlation; ordinary capture pays no set cost. */
    private final HashSet<SemanticResourceId> observedCaptureResources = new HashSet<>();
    private long observedWorldDraws;
    /** Holds transferred to generations that are sealing off-thread. */
    private final Map<Long, Set<SemanticResourceId>> sealingCaptureHolds = new HashMap<>();
    private SemanticWorldFrame latest;
    /** Private worker handoff; never consumed by the public latest-frame polling API. */
    private SemanticWorldFrame pendingWorld;
    private SemanticFramePackage latestPackage;
    private SemanticFramePackage.Builder packageBuilder;
    private SemanticPackageIngress packageIngress;
    /** Receives a sealed package from the ingress worker without blocking the Render thread. */
    private Consumer<SemanticFramePackage> packageReadyConsumer;
    /** Optional high-observation consumer of the already sealed package. */
    private Consumer<SemanticFramePackage> packageAuditConsumer;
    private boolean worldActive;
    /** World commands have ended, but the native encoder's terminal submit is still pending. */
    private boolean awaitingTerminalSubmission;
    /** Extent retained until the worker has reduced the terminal submit and can freeze the world. */
    private int pendingWorldWidth;
    private int pendingWorldHeight;
    /** Backpressure from the serialized RT worker; false skips an expensive candidate frame. */
    private boolean captureAdmissionAllowed = true;
    private boolean closed;
    private String rejection;
    private long worldSequence;
    private long submissions;
    private SemanticViewState viewState;
    private float[] capturedModelViewMatrix;
    /** Bounded terminal evidence used by ordinary-mode smoke without per-frame log I/O. */
    private long sealedPackageCount;
    private long completePackageCount;
    private long incompletePackageCount;
    private long lastSealedPackageSequence = -1L;
    private boolean lastSealedPackageComplete;
    private int lastSealedPackageRejections;
    private int lastSealedPackageSubmissions;
    private boolean packageSummaryReported;
    /** A submit may be reduced before its queued BEGIN marker reaches the package worker. */
    private boolean semanticSubmitPending;
    /**
     * The immutable world transaction waiting for its terminal submit/package seal.  This is
     * deliberately separate from the producer's current draw buffer: the Render thread may enter
     * the next host frame while the semantic worker is still reducing this transaction.
     */
    private boolean semanticPackageSealPending;
    private boolean semanticPackageSealInProgress;
    /** Seal is deliberately separate from ingress reduction; ownership scans must not stall it. */
    private final ExecutorService packageSealExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "mcvulkanrt-semantic-seal-worker");
        thread.setDaemon(true);
        return thread;
    });
    /**
     * High observation verifies the already-published package; it never runs on the Render
     * thread.  The queue is deliberately bounded: every queued task retains an immutable package
     * and its owned payload slabs, so an unbounded executor turns a slow verifier into an
     * unbounded heap leak.  When the single verifier is busy, the seal worker runs the current
     * audit inline.  That applies backpressure outside the Render thread while preserving the
     * rule that no package is silently discarded.
     */
    private final ThreadPoolExecutor packageAuditExecutor = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(positiveProperty("mcvulkanrt.semantic.audit.pendingPackages",
                    DEFAULT_MAXIMUM_PENDING_AUDITS)),
            runnable -> {
                Thread thread = new Thread(runnable, "mcvulkanrt-semantic-audit-worker");
                thread.setDaemon(true);
                return thread;
            },
            new BoundedAuditRejectedExecutionHandler());
    private long auditedPackageCount;
    private long failedPackageAuditCount;

    private static int positiveProperty(String name, int fallback) {
        int value = Integer.getInteger(name, fallback);
        if (value <= 0) throw new IllegalArgumentException(name + " must be positive");
        return value;
    }

    /** Never drops an audit while running; only executor shutdown is a hard rejection. */
    private static final class BoundedAuditRejectedExecutionHandler implements RejectedExecutionHandler {
        @Override
        public void rejectedExecution(Runnable task, ThreadPoolExecutor executor) {
            if (executor.isShutdown()) {
                throw new RejectedExecutionException("semantic audit executor is shut down");
            }
            task.run();
        }
    }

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
        packageSummaryReported = false;
    }

    /** Disables capture and drops the pending world slot when the RT consumer is closed. */
    public synchronized void disable() {
        guard();
        enabled = false;
        worldActive = false;
        currentDraws.clear();
        usedResources.clear();
        releaseAllCaptureHolds();
        latest = null;
        pendingWorld = null;
        closePackage(latestPackage);
        latestPackage = null;
        previousFrozenDraws = null;
        closedDuringWorld.clear();
        captureHeldResources.clear();
        observedCaptureResources.clear();
        observedWorldDraws = 0L;
        awaitingTerminalSubmission = false;
        pendingWorldWidth = 0;
        pendingWorldHeight = 0;
        viewState = null;
        capturedModelViewMatrix = null;
        rejection = null;
        submissions = 0L;
        packageSummaryReported = false;
        semanticSubmitPending = false;
        semanticPackageSealPending = false;
        semanticPackageSealInProgress = false;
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

    /** Attaches the ordered worker ingress that owns package-builder event materialization. */
    public synchronized void attachPackageIngress(SemanticPackageIngress ingress) {
        guard();
        if (worldActive) throw new IllegalStateException("cannot attach package ingress during world capture");
        SemanticPackageIngress value = Objects.requireNonNull(ingress, "ingress");
        if (packageIngress != null && packageIngress != value) {
            throw new IllegalStateException("RT capture coordinator already has a different package ingress");
        }
        packageIngress = value;
    }

    /**
     * Attaches the asynchronous package handoff. The callback owns the package and must either
     * enqueue it for backend work or close it. Keeping this handoff outside the Render thread is
     * what prevents a terminal submit from waiting for semantic event reduction.
     */
    public synchronized void attachPackageReadyConsumer(Consumer<SemanticFramePackage> consumer) {
        guard();
        if (worldActive) throw new IllegalStateException("cannot attach package consumer during world capture");
        Consumer<SemanticFramePackage> value = Objects.requireNonNull(consumer, "consumer");
        if (packageReadyConsumer != null && packageReadyConsumer != value) {
            throw new IllegalStateException("RT capture coordinator already has a package consumer");
        }
        packageReadyConsumer = value;
        SemanticFramePackage pending = latestPackage;
        latestPackage = null;
        if (pending != null) value.accept(pending);
    }

    /**
     * Installs the post-publication verifier hook. It is invoked only by the bounded audit
     * executor after the immutable package has been sealed, so diagnostics cannot alter the
     * production reducer or Render-thread latency.
     */
    public synchronized void attachPackageAuditConsumer(Consumer<SemanticFramePackage> consumer) {
        guard();
        if (worldActive || semanticPackageSealPending || semanticPackageSealInProgress) {
            throw new IllegalStateException("cannot attach package audit consumer during world capture");
        }
        if (packageAuditConsumer != null && packageAuditConsumer != consumer) {
            throw new IllegalStateException("RT capture coordinator already has a package audit consumer");
        }
        packageAuditConsumer = Objects.requireNonNull(consumer, "consumer");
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
        // A previous immutable world transaction is still owned by the semantic worker.  Starting
        // another builder interval here would reuse the same Builder while it is active and either
        // throw or, worse, mix the next frame's events into the pending package.  Admission is
        // reopened only by semanticIngressSubmitted after the old package has sealed.
        // A detached generation is sealed independently of the live producer.  Only an
        // undetached world transaction blocks admission; an in-flight seal must never turn a
        // slow verifier/ownership scan into a global frame-capture stall.
        if (semanticPackageSealPending || pendingWorld != null) {
            captureAdmissionAllowed = false;
            return;
        }
        // A frame that was not consumed before the next vanilla world interval is stale.  Release
        // its explicit G2 holds before beginning a new bounded capture window.
        releaseAllCaptureHolds();
        latest = null;
        closePackage(latestPackage);
        latestPackage = null;
        worldActive = true;
        viewState = view;
        capturedModelViewMatrix = null;
        currentDraws.clear();
        usedResources.clear();
        closedDuringWorld.clear();
        captureHeldResources.clear();
        observedCaptureResources.clear();
        observedWorldDraws = 0L;
        awaitingTerminalSubmission = false;
        rejection = null;
        submissions = 0L;
        worldSequence = Math.addExact(worldSequence, 1L);
        if (packageIngress != null) packageIngress.beginFrame(worldSequence);
        else if (packageBuilder != null) packageBuilder.begin(worldSequence);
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
        if (!worldActive && !awaitingTerminalSubmission) return;
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("world extent must be positive");
        worldActive = false;
        awaitingTerminalSubmission = true;
        pendingWorldWidth = width;
        pendingWorldHeight = height;
        if (packageIngress != null) packageIngress.closeCommandInterval();
        else if (packageBuilder != null) packageBuilder.closeCommandInterval();
        if (viewState == null) reject("world capture has no camera view state");
        if (packageIngress != null) {
            // Draw facts are reduced by the ingress worker. Freezing here would race that worker
            // and publish an empty or mixed world. The terminal submit callback freezes the same
            // producer after every queued command has been reduced.  A submit can, however, be
            // reduced before this boundary (the native encoder is allowed to submit inside
            // LevelRenderer.render).  In that ordering submitted() records semanticSubmitPending
            // while worldActive is still true, then this method used to return without ever
            // re-entering the worker.  The next render interval consequently reused one open
            // generation and its events grew without a seal.  Lock admission here and enqueue a
            // control retry after CLOSE_INTERVAL; the retry is ordered behind the already queued
            // submit/tail events and therefore freezes only the complete worker-reduced world.
            captureAdmissionAllowed = false;
            if (semanticSubmitPending || submissions > 0L) {
                packageIngress.requestSubmitRetry();
            }
            return;
        }
        currentDraws.observeProbe();
        // Probe-only smoke derives shader-pack facts from the still-live flat capture arrays.
        // Freezing those arrays would manufacture a frame-sized object graph with no consumer.
        // Normal callers, including the isolated coordinator tests, retain the public completed
        // frame contract even before a runtime is registered.
        // A SemanticFramePackage is the G2 product even while G3 is dormant.  The old probe/
        // runtime-only condition skipped freezing here when the backend was isolated, leaving
        // the package builder with no world snapshot to seal and silently removing the ordinary
        // G2 input path. Freeze whenever a package builder owns the active interval; the optional
        // capture probe and the active renderer runtime remain additional consumers, not gates.
        boolean packageCaptureRequested = packageIngress != null || packageBuilder != null;
        if (packageCaptureRequested || !RendererApiCaptureProbe.enabled() || RendererApiRuntime.current().active()) {
            Map<SemanticResourceId, ResourceFact> capturedResources = snapshotResources();
            DrawBuffer completedDraws = currentDraws;
            long structureSignature = completedDraws.structureSignature();
            FrozenDrawList reusableFrozenDraws = previousFrozenDraws;
            List<Draw> frozenDraws = completedDraws.freeze(reusableFrozenDraws, assets);
            previousFrozenDraws = (FrozenDrawList) frozenDraws;
            if (((FrozenDrawList) frozenDraws).coverageFailure() != null) {
                reject("DRAW_INPUT_COVERAGE_FAILED: " + ((FrozenDrawList) frozenDraws).coverageFailure());
            }
            latest = new SemanticWorldFrame(
                    worldSequence,
                    width,
                    height,
                    viewState,
                    rejection == null,
                    rejection,
                    frozenDraws,
                    capturedResources,
                    structureSignature,
                    submissions
            );
            if (packageCaptureRequested) pendingWorld = latest;
            // FrozenDrawList owns completedDraws' flat arrays until every package consumer
            // releases it.  The producer must not clear or append to those arrays after
            // publication.  Reusing the mutable arena for an identical frame used to mutate a
            // pending package behind the seal worker, producing the observed "events=5 world=20"
            // split.  Replacing the arena is an ownership handoff, not an Arrays.copyOf.
            currentDraws = new DrawBuffer(maximumDraws);
            if (packageCaptureRequested && submissions > 0L) {
                semanticPackageSealPending = true;
                captureAdmissionAllowed = false;
                if (packageIngress != null) packageIngress.requestSubmitRetry();
            }
        } else {
            currentDraws.clear();
        }
        usedResources.clear();
        viewState = null;
    }

    /** Returns and consumes the newest world snapshot exactly once. */
    public synchronized Optional<SemanticWorldFrame> pollLatestWorldFrame() {
        guard();
        if (!enabled) return Optional.empty();
        // The worker-owned snapshot is deliberately private. Returning it would let a caller
        // release capture holds while package sealing is still reading the same immutable frame.
        if (latest != null && pendingWorld != null && latest.sequence() == pendingWorld.sequence()) {
            SemanticWorldFrame value = latest;
            latest = null;
            // Public consumers receive a detached immutable view. The worker keeps the original
            // pending frame and its capture holds until package seal, so releaseCapturedFrame on
            // this copy cannot invalidate package ownership.
            return Optional.of(new SemanticWorldFrame(value.sequence(), value.width(), value.height(),
                    value.view(), value.complete(), value.rejection(), value.draws(), value.resources(),
                    value.structureSignature(), value.submissions()));
        }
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
        // A pending worker frame is not a public package result. It is handed off only after seal.
        // An ingress-backed package is sealed by the worker after its terminal SUBMITTED event.
        // Never seal it speculatively on the Render thread: doing so races the worker and either
        // throws a false submission mismatch or forces the entire reducer back onto the hot path.
        if (packageIngress != null) {
            SemanticFramePackage value = latestPackage;
            latestPackage = null;
            return Optional.ofNullable(value);
        }
        if (latestPackage == null && latest != null && packageBuilder != null && assets != null
                && packageBuilder.activeFor(latest.sequence())) {
            latestPackage = packageBuilder.seal(latest, assets);
        }
        SemanticFramePackage value = latestPackage;
        latestPackage = null;
        return Optional.ofNullable(value);
    }

    /** Called by the semantic worker after the ordered submit event has been reduced. */
    public void semanticIngressSubmitted() {
        synchronized (this) {
            if (HIGH_OBSERVATION) LOGGER.info("G2 ingress submit state pendingWorld={} latestPackage={} builder={} active={} worldSubmissions={} pending={}",
                    pendingWorld == null ? -1L : pendingWorld.sequence(), latestPackage != null,
                    packageBuilder != null, packageBuilder != null && pendingWorld != null
                            && packageBuilder.activeFor(pendingWorld.sequence()), submissions, semanticSubmitPending);
            if (semanticPackageSealInProgress) {
                return;
            }
            // The native encoder may submit before LevelRenderer returns.  submitted() then
            // records semanticSubmitPending while worldActive is still true; endWorldFrame()
            // closes the interval and queues RETRY_SUBMITTED behind every already-produced
            // command.  At this point the retry is running on the ingress worker, so all draw,
            // tail and close events preceding it have been reduced and it is safe to freeze the
            // coordinator's worker-owned draw arena exactly once.
            if (semanticSubmitPending && !worldActive && awaitingTerminalSubmission
                    && pendingWorld == null && packageIngress != null
                    && pendingWorldWidth > 0 && pendingWorldHeight > 0 && assets != null) {
                freezeWorkerReducedWorld();
                semanticSubmitPending = false;
            }
            if (!semanticPackageSealPending || pendingWorld == null || packageBuilder == null || assets == null) {
                semanticSubmitPending = true;
                return;
            }
            if (pendingWorld.submissions() != submissions) {
                pendingWorld = new SemanticWorldFrame(pendingWorld.sequence(), pendingWorld.width(),
                        pendingWorld.height(), pendingWorld.view(), pendingWorld.complete(),
                        pendingWorld.rejection(), pendingWorld.draws(), pendingWorld.resources(),
                        pendingWorld.structureSignature(), submissions);
                if (latest != null && latest.sequence() == pendingWorld.sequence()) latest = pendingWorld;
            }
            SemanticFramePackage.Builder builder = packageBuilder;
            SemanticWorldFrame frame = pendingWorld;
            if (!builder.activeFor(frame.sequence())) {
                semanticSubmitPending = true;
                return;
            }
            // The terminal submit/tail has now been reduced by the worker.  From this exact
            // ordered point onward, producer callbacks belong to neither the sealed package
            // nor the next generation and are therefore rejected without allocation.  Closing
            // earlier would swallow the current frame's terminal evidence.
            if (packageIngress != null) packageIngress.setAccepting(false);
            semanticPackageSealInProgress = true;
        }
        try {
            packageSealExecutor.execute(this::sealPendingPackage);
        } catch (RejectedExecutionException rejected) {
            synchronized (this) {
                semanticPackageSealInProgress = false;
                captureAdmissionAllowed = false;
                rejection = "SEMANTIC_PACKAGE_SEAL_REJECTED";
            }
        }
    }

    /** Performs the expensive immutable package seal without blocking ingress reduction. */
    private void sealPendingPackage() {
        SemanticWorldFrame frame;
        SemanticFramePackage.Builder builder;
        OwnedSemanticAssets sourceAssets;
        Consumer<SemanticFramePackage> consumer;
        SemanticPackageIngress ingress;
        synchronized (this) {
            if (!semanticPackageSealInProgress || pendingWorld == null || packageBuilder == null || assets == null) {
                return;
            }
            frame = pendingWorld;
            // The producer can deliver the terminal callback and the reducer can finish the
            // matching SUBMITTED event in adjacent worker turns.  Rebind the immutable frame
            // snapshot to the committed generation count at the handoff itself; otherwise the
            // package constructor sees world{submissions=0} beside one or more SUBMITTED events
            // and aborts the entire package instead of publishing an explicit incomplete result.
            if (frame.submissions() != submissions) {
                frame = new SemanticWorldFrame(frame.sequence(), frame.width(), frame.height(), frame.view(),
                        frame.complete(), frame.rejection(), frame.draws(), frame.resources(),
                        frame.structureSignature(), submissions);
                pendingWorld = frame;
                if (latest != null && latest.sequence() == frame.sequence()) latest = frame;
            }
            builder = packageBuilder;
            sourceAssets = assets;
            consumer = packageReadyConsumer;
            ingress = packageIngress;
        }
        SemanticFramePackage ready;
        SemanticFramePackage.Builder sealingBuilder = null;
        try {
            // The submit callback is raised from the ingress worker, but it may still be reducing
            // the remainder of that producer chunk while the seal executor starts. FRAME_SEALING
            // is itself the ordered barrier after the current producer/ready queue; an idle poll
            // immediately before it would create a new race window for Render-thread callbacks.
            if (ingress != null) {
                // Builder.seal() intentionally accepts post-submit callbacks into pendingEvents
                // while it scans the immutable package. Freeze the recorder at the same logical
                // point so those callbacks are excluded from the current audit prefix too.
                ingress.frameSealing();
                if (HIGH_OBSERVATION) {
                    LOGGER.info("G2 package seal barrier passed sequence={} worldDraws={} worldSubmissions={} "
                                    + "pendingWorld={} ingressIdle={}",
                            frame.sequence(), frame.draws().size(), frame.submissions(),
                            pendingWorld != null && pendingWorld.sequence() == frame.sequence(),
                            ingress.idle());
                }
            }
            // Detach the completed generation before doing any expensive ownership/checkpoint
            // work. The live builder can now be reopened for the next world generation while this
            // detached builder is sealed on this executor.
            sealingBuilder = builder.detachForSeal();
            synchronized (this) {
                sealingCaptureHolds.put(frame.sequence(), new HashSet<>(captureHeldResources));
                captureHeldResources.clear();
                if (pendingWorld != null && pendingWorld.sequence() == frame.sequence()) pendingWorld = null;
                if (latest != null && latest.sequence() == frame.sequence()) latest = null;
                semanticPackageSealPending = false;
                semanticPackageSealInProgress = false;
                semanticSubmitPending = false;
            }
            // This boundary is ordered ahead of the next BEGIN_FRAME. It is the point at which the
            // live ingress becomes reusable; the detached seal never receives subsequent events.
            if (ingress != null) ingress.frameSealed();
            synchronized (this) {
                captureAdmissionAllowed = true;
                if (ingress != null) ingress.setAccepting(true);
            }
            ready = sealingBuilder.seal(frame, sourceAssets);
        } catch (RuntimeException failure) {
            LOGGER.error("G2 semantic package seal failed sequence={} reason={}",
                    frame == null ? -1L : frame.sequence(), failure.toString());
            synchronized (this) {
                semanticPackageSealInProgress = false;
                captureAdmissionAllowed = false;
                rejection = "SEMANTIC_PACKAGE_SEAL_FAILED: " + failure.getMessage();
                if (sealingBuilder != null) sealingBuilder.abort();
                else builder.abort();
                releaseSealingCaptureHolds(frame.sequence());
                if (pendingWorld != null && pendingWorld.sequence() == frame.sequence()) pendingWorld = null;
                if (latest != null && latest.sequence() == frame.sequence()) latest = null;
                semanticPackageSealPending = false;
                semanticSubmitPending = false;
                if (sealingBuilder == null && ingress != null) ingress.frameAborted();
            }
            return;
        }
        synchronized (this) {
            sealedPackageCount = Math.addExact(sealedPackageCount, 1L);
            if (ready.complete()) {
                completePackageCount = Math.addExact(completePackageCount, 1L);
            } else {
                incompletePackageCount = Math.addExact(incompletePackageCount, 1L);
            }
            lastSealedPackageSequence = ready.world().sequence();
            lastSealedPackageComplete = ready.complete();
            lastSealedPackageRejections = ready.rejections().size();
            lastSealedPackageSubmissions = ready.submissions().size();
            // The package now owns its immutable payload view. Release only the capture hold for
            // the completed source transaction, then make the next frame admissible. No Render
            // thread waits for this worker; it observes the state on its next frame boundary.
            releaseSealingCaptureHolds(frame.sequence());
            if (pendingWorld != null && pendingWorld.sequence() == frame.sequence()) pendingWorld = null;
            if (latest != null && latest.sequence() == frame.sequence()) latest = null;
            // Admission was reopened immediately after the generation detach above.  Do not close
            // it again while the asynchronous audit/consumer handles this immutable package.
            if (!enabled || closed) {
                ready.close();
                return;
            }
        }
        scheduleHighObservationAudit(ready);
        if (HIGH_OBSERVATION) {
            LOGGER.info("G2 semantic package sealed sequence={} complete={} events={} baselineEvents={}"
                            + " submissions={} rejections={} uniquePayloads={} capturedPayloadReferences={}",
                    ready.world().sequence(), ready.complete(), ready.eventCount(),
                    ready.baselineEventCount(), ready.submissions().size(), ready.rejections().size(),
                    ready.ownership().uniqueCapturedPayloads(), ready.ownership().capturedPayloadReferences());
        }
        if (consumer == null) {
            synchronized (this) {
                if (latestPackage == null) latestPackage = ready;
                else closePackage(ready);
            }
            return;
        }
        try {
            consumer.accept(ready);
        } catch (RuntimeException failure) {
            ready.close();
            throw failure;
        }
    }

    /**
     * Runs the strict reverse proof over the same immutable production package.  The package is
     * retained for the audit consumer, so the backend/isolated consumer can close its reference
     * immediately without invalidating the verifier.  Ordinary mode does not allocate this task.
     */
    private void scheduleHighObservationAudit(SemanticFramePackage ready) {
        if (!HIGH_OBSERVATION) return;
        ready.retain();
        try {
            packageAuditExecutor.execute(() -> {
                try {
                    SemanticFrameAudit.verify(ready);
                    Consumer<SemanticFramePackage> auditConsumer;
                    synchronized (RtCaptureCoordinator.this) {
                        auditConsumer = packageAuditConsumer;
                    }
                    if (auditConsumer != null) auditConsumer.accept(ready);
                    synchronized (RtCaptureCoordinator.this) {
                        auditedPackageCount = Math.addExact(auditedPackageCount, 1L);
                    }
                    LOGGER.info("G2 semantic package audit passed sequence={} complete={} events={} draws={} indirect={} rejections={}",
                            ready.world().sequence(), ready.complete(), ready.eventCount(),
                            ready.world().draws().size(), ready.eventCount(SemanticFramePackage.Kind.INDIRECT_DRAW),
                            ready.rejections().size());
                } catch (RuntimeException failure) {
                    synchronized (RtCaptureCoordinator.this) {
                        failedPackageAuditCount = Math.addExact(failedPackageAuditCount, 1L);
                    }
                    LOGGER.error("G2 semantic package audit failed sequence={} reason={}",
                            safeSequence(ready), failure.toString());
                } finally {
                    ready.close();
                }
            });
        } catch (RejectedExecutionException rejected) {
            ready.close();
            synchronized (this) {
                failedPackageAuditCount = Math.addExact(failedPackageAuditCount, 1L);
            }
            LOGGER.error("G2 semantic package audit could not be scheduled sequence={}", safeSequence(ready), rejected);
        }
    }

    private static long safeSequence(SemanticFramePackage frame) {
        try {
            return frame.world().sequence();
        } catch (RuntimeException closed) {
            return -1L;
        }
    }

    /** Retries a submit seal after the worker has installed the queued BEGIN marker. */
    public void semanticIngressFrameBegan() {
        synchronized (this) {
            if (HIGH_OBSERVATION) LOGGER.info("G2 ingress begin state pendingWorld={} latestPackage={} builder={} active={} pending={}",
                    pendingWorld == null ? -1L : pendingWorld.sequence(), latestPackage != null,
                    packageBuilder != null, packageBuilder != null && pendingWorld != null
                            && packageBuilder.activeFor(pendingWorld.sequence()), semanticSubmitPending);
            if (!semanticSubmitPending || semanticPackageSealPending) return;
            semanticSubmitPending = false;
        }
        semanticIngressSubmitted();
    }

    /** Emits one ordinary-mode package summary at teardown; no per-frame logging is performed. */
    public synchronized void flushTerminalSummary() {
        if (!enabled || packageSummaryReported || sealedPackageCount == 0L) return;
        packageSummaryReported = true;
        LOGGER.info("G2 package summary: sealed={} complete={} incomplete={} lastSequence={}"
                        + " lastComplete={} lastRejections={} lastSubmissions={}",
                sealedPackageCount, completePackageCount, incompletePackageCount,
                lastSealedPackageSequence, lastSealedPackageComplete,
                lastSealedPackageRejections, lastSealedPackageSubmissions);
        if (HIGH_OBSERVATION) {
            LOGGER.info("G2 semantic audit summary passed={} failed={}", auditedPackageCount, failedPackageAuditCount);
        }
    }

    /** Queue exhaustion is a frame-local integrity failure, never a reason to drop history. */
    public synchronized void semanticIngressOverflow() {
        if (worldActive) reject("SEMANTIC_INGRESS_QUEUE_OVERFLOW");
        captureAdmissionAllowed = false;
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
            if (HIGH_OBSERVATION) {
                LOGGER.info("G2 semantic package sealed sequence={} complete={} events={} baselineEvents={}"
                                + " submissions={} rejections={} uniquePayloads={} capturedPayloadReferences={}",
                        frame.world().sequence(), frame.complete(), frame.eventCount(),
                        frame.baselineEventCount(), frame.submissions().size(), frame.rejections().size(),
                        frame.ownership().uniqueCapturedPayloads(),
                        frame.ownership().capturedPayloadReferences());
                if (!frame.rejections().isEmpty()) {
                    LOGGER.info("G2 semantic package rejection samples sequence={} reasons={}", frame.world().sequence(),
                            frame.rejections().stream().limit(3).map(SemanticFramePackage.Rejection::reason).toList());
                }
            }
        } finally {
            frame.close();
        }
    }

    public synchronized boolean worldCaptureActive() {
        return worldActive;
    }

    /** Returns the active world sequence for bounded high-observation boundary diagnostics. */
    public synchronized long activeWorldSequence() {
        return worldActive ? worldSequence : -1L;
    }

    /** Publishes the exact LevelRenderer model-view argument into the active immutable view fact. */
    public synchronized void publishCapturedModelViewMatrix(float[] matrix) {
        guard();
        Objects.requireNonNull(matrix, "matrix");
        if (matrix.length != 16) throw new IllegalArgumentException("model-view matrix must contain 16 values");
        capturedModelViewMatrix = matrix.clone();
        if (!worldActive || viewState == null) return;
        viewState = new SemanticViewState(viewState.x(), viewState.y(), viewState.z(), viewState.xRotation(),
                viewState.yRotation(), viewState.fieldOfView(), viewState.depthFar(), viewState.medium(),
                viewState.detached(), capturedModelViewMatrix, viewState.matrixLayout(), viewState.viewRotation(),
                viewState.viewRotationProjection(), viewState.projectionMatrix(), viewState.depthConvention(),
                viewState.framebufferOrigin(), viewState.viewport(), viewState.environment());
    }

    /**
     * Publishes the environment facts after the LevelRenderer world command interval has run.
     * Fog setup is allowed to mutate the camera render state during that interval, so reading it
     * only at renderLevel HEAD would capture a provisional value and make the package's frame
     * fingerprint disagree with the visible world.
     */
    public synchronized void publishCapturedEnvironment(SemanticEnvironmentState environment) {
        guard();
        Objects.requireNonNull(environment, "environment");
        if (!worldActive || viewState == null) return;
        viewState = new SemanticViewState(viewState.x(), viewState.y(), viewState.z(), viewState.xRotation(),
                viewState.yRotation(), viewState.fieldOfView(), viewState.depthFar(), viewState.medium(),
                viewState.detached(), viewState.viewMatrix(), viewState.matrixLayout(), viewState.viewRotation(),
                viewState.viewRotationProjection(), viewState.projectionMatrix(), viewState.depthConvention(),
                viewState.framebufferOrigin(), viewState.viewport(), environment);
    }

    /** Diagnostic read used only by the boundary self-check; returns a detached matrix copy. */
    public synchronized float[] capturedModelViewMatrix() {
        return capturedModelViewMatrix == null ? null : capturedModelViewMatrix.clone();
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
        // SynchronousSemanticStream owns the single change-detecting promotion now. Keeping a
        // second promotion here would advance the shared resource revision twice for one
        // physical upload and make the coordinator disagree with the package event stream.
        observeContent(slice.resource(), contentVersion);
    }

    @Override
    public synchronized void textureContentObserved(SemanticTextureRegion region, ContentPromotion promotion) {
        observeContent(region.texture(), promotion.resourceVersion());
    }

    @Override
    public synchronized void textureContentBorrowed(SemanticTextureRegion region, BorrowedByteWindow source,
            long contentVersion) {
        // See resourceContentBorrowed: promotion is performed exactly once by the synchronous
        // semantic stream before this fanout callback is delivered.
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
        if (HIGH_OBSERVATION && (observedCaptureResources.contains(checked)
                || (observedWorldDraws < 16L && resources.containsKey(checked)))) {
            LOGGER.info("G2 capture lifetime close resource={} worldActive={} awaitingSubmit={} used={} held={} descriptorLive={}",
                    checked.value(), worldActive, awaitingTerminalSubmission, usedResources.contains(checked),
                    captureHeldResources.contains(checked), resources.containsKey(checked));
        }
        // A resource can be closed after the world command interval but before the terminal
        // present/submit has been reduced.  The asset store already retains both a texture view
        // and its parent texture for the captured package; mirror that dependency here so the
        // immutable resource facts cannot disappear between endWorldFrame() and terminal seal.
        // Once the capture hold is released, a later close removes the descriptor normally.
        if ((worldActive && usedResources.contains(checked)) || isCaptureHeldOrDependency(checked)) {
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
        if (!awaitingTerminalSubmission && !worldActive && latest == null && pendingWorld == null) return;
        Objects.requireNonNull(textureView, "textureView");
        SemanticWorldFrame extentFrame = pendingWorld != null ? pendingWorld : latest;
        if (extentFrame != null && (width != extentFrame.width() || height != extentFrame.height())) {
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
        updateTerminalSnapshot(snapshotResources());
    }

    @Override
    public synchronized void draw(SemanticDrawState state, int baseVertex, int firstElement, int elementCount,
            int instanceCount, int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        guard();
        if (!worldActive && !awaitingTerminalSubmission) return;
        try {
            int drawIndex = currentDraws.append(state, baseVertex, firstElement, elementCount,
                    instanceCount, firstInstance, indexed, indexEncoding);
            markDrawResources(drawIndex);
            if (HIGH_OBSERVATION && observedWorldDraws++ < 16L) {
                SemanticResourceId index = currentDraws.indexResource(drawIndex);
                LOGGER.info("G2 capture draw index={} indexed={} indexResource={} indexHeld={} sourceRetained={} sequence={} worldActive={} awaitingSubmit={}",
                        drawIndex, indexed, index == null ? -1L : index.value(),
                        index != null && captureHeldResources.contains(index),
                        index != null && assets != null && assets.contentVersionIfRetained(index) >= 0L,
                        worldSequence, worldActive, awaitingTerminalSubmission);
            }
        } catch (RuntimeException failure) {
            reject("draw capture rejected: " + failure.getMessage());
        }
    }

    @Override
    public synchronized void indirectDraw(SemanticDrawState state, SemanticResourceId commandBuffer, long offset,
            int drawCount, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
        guard();
        if (!worldActive && !awaitingTerminalSubmission) return;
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
            if (packageBuilder != null) packageBuilder.enrichLastIndirectDraw(decodedPackets, true);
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
            // The terminal count is part of the generation snapshot.  Commit it before freezing
            // a submit-before-end world; freezing first created a world{submissions=0} paired
            // with an event stream that already contained SUBMITTED, so package validation threw
            // and the incomplete package disappeared instead of being published fail-closed.
            submissions = Math.addExact(submissions, 1L);
            if (!worldActive && pendingWorld == null && packageIngress != null
                    && pendingWorldWidth > 0 && pendingWorldHeight > 0) {
                freezeWorkerReducedWorld();
            }
            awaitingTerminalSubmission = false;
            if (pendingWorld != null) {
                pendingWorld = new SemanticWorldFrame(pendingWorld.sequence(), pendingWorld.width(),
                        pendingWorld.height(), pendingWorld.view(), pendingWorld.complete(),
                        pendingWorld.rejection(), pendingWorld.draws(), pendingWorld.resources(),
                        pendingWorld.structureSignature(), submissions);
                if (latest != null && latest.sequence() == pendingWorld.sequence()) latest = pendingWorld;
                semanticPackageSealPending = true;
                captureAdmissionAllowed = false;
            } else {
                // submit-before-end is reduced on the worker before the world snapshot exists;
                // endWorldFrame() will arm the seal once it publishes that snapshot.
                semanticSubmitPending = true;
            }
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
        releaseAllCaptureHolds();
        resources.clear();
        latest = null;
        pendingWorld = null;
        closePackage(latestPackage);
        latestPackage = null;
        previousFrozenDraws = null;
        closedDuringWorld.clear();
        captureHeldResources.clear();
        viewState = null;
        capturedModelViewMatrix = null;
        semanticPackageSealPending = false;
        semanticPackageSealInProgress = false;
        packageSealExecutor.shutdownNow();
        packageAuditExecutor.shutdownNow();
    }

    /** Freezes the worker-owned draw arena only after the ordered terminal command is reduced. */
    private void freezeWorkerReducedWorld() {
        currentDraws.observeProbe();
        Map<SemanticResourceId, ResourceFact> capturedResources = snapshotResources();
        DrawBuffer completedDraws = currentDraws;
        long structureSignature = completedDraws.structureSignature();
        FrozenDrawList reusableFrozenDraws = previousFrozenDraws;
        List<Draw> frozenDraws = completedDraws.freeze(reusableFrozenDraws, assets);
        previousFrozenDraws = (FrozenDrawList) frozenDraws;
        if (((FrozenDrawList) frozenDraws).coverageFailure() != null) {
            reject("DRAW_INPUT_COVERAGE_FAILED: " + ((FrozenDrawList) frozenDraws).coverageFailure());
        }
        latest = new SemanticWorldFrame(worldSequence, pendingWorldWidth, pendingWorldHeight, viewState,
                rejection == null, rejection, frozenDraws, capturedResources, structureSignature, submissions);
        pendingWorld = latest;
        // The frozen list owns the arrays transferred by DrawBuffer.freeze().  Even when an
        // identical immutable list is reused, its mutable source remains detached from the next
        // producer interval.
        currentDraws = new DrawBuffer(maximumDraws);
        usedResources.clear();
        viewState = null;
        pendingWorldWidth = 0;
        pendingWorldHeight = 0;
        semanticPackageSealPending = true;
        captureAdmissionAllowed = false;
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
        if (HIGH_OBSERVATION && observedCaptureResources.add(id)) {
            LOGGER.info("G2 capture hold resource={} sequence={} worldActive={} awaitingSubmit={} sourceRetained={}",
                    id.value(), worldSequence, worldActive, awaitingTerminalSubmission,
                    assets != null && assets.contentVersionIfRetained(id) >= 0L);
        }
    }

    /**
     * Checks the coordinator's logical capture holds, including a texture view's parent storage.
     * {@link OwnedSemanticAssets#retainForCapture(SemanticResourceId)} retains that parent
     * implicitly, so recording the dependency here must not acquire a second asset-store hold.
     */
    private boolean isCaptureHeldOrDependency(SemanticResourceId id) {
        if (captureHeldResources.contains(id)) return true;
        for (SemanticResourceId held : captureHeldResources) {
            ResourceState state = resources.get(held);
            if (state != null && state.descriptor() instanceof SemanticResourceDescriptor.TextureView view
                    && view.texture().equals(id)) {
                return true;
            }
        }
        for (Set<SemanticResourceId> generation : sealingCaptureHolds.values()) {
            if (generation.contains(id)) return true;
            for (SemanticResourceId held : generation) {
                ResourceState state = resources.get(held);
                if (state != null && state.descriptor() instanceof SemanticResourceDescriptor.TextureView view
                        && view.texture().equals(id)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Releases only the explicit G2 holds belonging to one consumed frame.  The API projector has
     * its own in-flight retirement ledger; releasing here therefore cannot invalidate a provider
     * generation that was already assembled from the promoted bytes.
     */
    public synchronized void releaseCapturedFrame(SemanticWorldFrame frame) {
        Objects.requireNonNull(frame, "frame");
        if (pendingWorld == frame) {
            throw new IllegalStateException("pending semantic frame is owned by the package worker");
        }
        if (pendingWorld != null && frame.sequence() == pendingWorld.sequence()) return;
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

    private void releaseAllCaptureHolds() {
        if (assets == null) return;
        for (SemanticResourceId id : new HashSet<>(captureHeldResources)) {
            assets.releaseCapture(id);
            if (closedDuringWorld.remove(id)) resources.remove(id);
        }
        captureHeldResources.clear();
        for (Long sequence : new ArrayList<>(sealingCaptureHolds.keySet())) {
            releaseSealingCaptureHolds(sequence);
        }
    }

    private void releaseSealingCaptureHolds(long sequence) {
        Set<SemanticResourceId> holds = sealingCaptureHolds.remove(sequence);
        if (assets == null || holds == null) return;
        for (SemanticResourceId id : holds) {
            assets.releaseCapture(id);
            if (!captureHeldResources.contains(id) && !isHeldByOtherSealingGeneration(id)
                    && closedDuringWorld.remove(id)) {
                resources.remove(id);
            }
        }
    }

    private boolean isHeldByOtherSealingGeneration(SemanticResourceId id) {
        for (Set<SemanticResourceId> holds : sealingCaptureHolds.values()) {
            if (holds.contains(id)) return true;
        }
        return false;
    }

    /** Rebuilds both public and worker snapshots from the same terminal resource facts. */
    private void updateTerminalSnapshot(Map<SemanticResourceId, ResourceFact> capturedResources) {
        Map<SemanticResourceId, ResourceFact> mergedResources = new HashMap<>();
        SemanticWorldFrame base = pendingWorld != null ? pendingWorld : latest;
        if (base != null) mergedResources.putAll(base.resources());
        mergedResources.putAll(capturedResources);
        Map<SemanticResourceId, ResourceFact> immutableResources = Map.copyOf(mergedResources);
        if (pendingWorld != null) {
            pendingWorld = new SemanticWorldFrame(pendingWorld.sequence(), pendingWorld.width(),
                    pendingWorld.height(), pendingWorld.view(), pendingWorld.complete(), pendingWorld.rejection(),
                    pendingWorld.draws(), immutableResources, pendingWorld.structureSignature(),
                    pendingWorld.submissions());
        }
        if (latest != null && latest != pendingWorld) {
            latest = new SemanticWorldFrame(latest.sequence(), latest.width(), latest.height(), latest.view(),
                    latest.complete(), latest.rejection(), latest.draws(), immutableResources,
                    latest.structureSignature(), latest.submissions());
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
        /**
         * Most Minecraft draws are runs over one unchanged pipeline/binding tuple.  The old
         * reducer copied every binding row into the flat arrays for every draw, even when the
         * next callback described the exact same state.  This cache is only an optimization of
         * immutable fact storage: it is accepted only after a field-for-field comparison, and
         * each draw still receives its own primitive draw arguments and ownership marker.
         */
        private int lastBindingStateDraw = -1;
        private long lastBindingStateToken = Long.MIN_VALUE;
        /**
         * Exact input ranges are indexed as primitive tuples while callbacks arrive.  This is
         * deliberately separate from the public lazy Draw records: ordinary package sealing can
         * consume the index without reconstructing every draw just to rediscover its bindings.
         */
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
            long bindingToken = source.bindingStateToken();
            boolean reusedBindingState = bindingToken != Long.MIN_VALUE
                    ? bindingToken == lastBindingStateToken
                    : sameBindingState(source, vertexCount, uniformCount, textureCount);
            if (reusedBindingState) {
                int previous = lastBindingStateDraw;
                vertexStart = vertexStarts[previous];
                uniformStart = uniformStarts[previous];
                textureStart = textureStarts[previous];
            } else {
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
            lastBindingStateDraw = draw;
            lastBindingStateToken = bindingToken;
            if (indexed && indexResources[draw] != null && elementCount > 0) {
                long indexBytes = Math.multiplyExact((long) elementCount, encoding.bytes());
                long indexOffset = Math.multiplyExact((long) firstElement, encoding.bytes());
            }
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

        private List<Draw> freeze(FrozenDrawList previous, OwnedSemanticAssets assets) {
            if (previous != null && previous.matches(this)) return previous;
            CoverageBuild coverage = buildInputCoverage(assets);
            return new FrozenDrawList(new Frozen(
                    pipelines, vertexStarts, vertexCounts, uniformStarts, uniformCounts,
                    textureStarts, textureCounts, indexResources, indexEncodings, scissors, scissorX,
                    scissorY, scissorWidth, scissorHeight, baseVertices, firstElements, elementCounts,
                    instanceCounts, firstInstances, indexed, vertexSlots, vertexResources, vertexOffsets,
                    vertexLengths, uniformNames, uniformResources, uniformOffsets, uniformLengths,
                    uniformDynamics, uniformArrayElements, textureNames, textureViews, samplers,
                    textureArrayElements, drawCount, vertexSize, uniformSize, textureSize,
                    coverage.value(), coverage.failure()));
        }

        /**
         * Builds the producer-side ownership index once, after the primitive draw arena has
         * reached the worker boundary.  The index contains only exact ranges that a draw can
         * read; it never promotes a whole backing allocation merely because a binding names it.
         */
        private CoverageBuild buildInputCoverage(OwnedSemanticAssets assets) {
            ContentRangeSet ranges = new ContentRangeSet();
            LinkedHashSet<SemanticResourceId> textureViewSet = new LinkedHashSet<>();
            ByteBuffer indexBytes = null;
            try {
                for (int draw = 0; draw < drawCount; ++draw) {
                    if (elementCounts[draw] <= 0 || instanceCounts[draw] <= 0) continue;
                    long minimum;
                    long maximum;
                    boolean conservativeIndexed = false;
                    if (indexed[draw]) {
                        SemanticResourceId indexResource = indexResources[draw];
                        int bytesPerIndex = indexEncodings[draw] == 0 ? 2 : indexEncodings[draw] == 1 ? 4 : -1;
                        if (indexResource == null || bytesPerIndex < 0) {
                            return CoverageBuild.failure("indexed draw has no index resource or encoding");
                        }
                        long indexOffset = Math.multiplyExact((long) firstElements[draw], bytesPerIndex);
                        long indexLength = Math.multiplyExact((long) elementCounts[draw], bytesPerIndex);
                        SemanticContentSlice indexSlice = new SemanticContentSlice(indexResource, 0,
                                indexOffset, indexLength);
                        ranges.add(indexResource, 0, indexOffset, indexLength);
                        if (assets == null) {
                            // Isolated fixtures may not attach a store. The exact production path
                            // always has one; retaining the binding is conservative for fixtures.
                            conservativeIndexed = true;
                            minimum = 0L;
                            maximum = 0L;
                        } else {
                            if (indexLength > Integer.MAX_VALUE || !assets.hasKnownContentIfRetained(indexSlice)) {
                                return CoverageBuild.failure("indexed draw index bytes are not owned: " + indexSlice);
                            }
                            int length = Math.toIntExact(indexLength);
                            if (indexBytes == null || indexBytes.capacity() < length) {
                                indexBytes = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
                            }
                            indexBytes.clear();
                            indexBytes.limit(length);
                            assets.readKnown(indexSlice, indexBytes);
                            indexBytes.flip();
                            minimum = Long.MAX_VALUE;
                            maximum = Long.MIN_VALUE;
                            for (int index = 0; index < elementCounts[draw]; ++index) {
                                long value = bytesPerIndex == 2
                                        ? Short.toUnsignedLong(indexBytes.getShort())
                                        : Integer.toUnsignedLong(indexBytes.getInt());
                                long vertex = Math.addExact((long) baseVertices[draw], value);
                                minimum = Math.min(minimum, vertex);
                                maximum = Math.max(maximum, vertex);
                            }
                        }
                    } else {
                        minimum = Math.addExact((long) baseVertices[draw], firstElements[draw]);
                        maximum = Math.addExact(minimum, elementCounts[draw] - 1L);
                    }
                    if (minimum < 0L || maximum < minimum) {
                        return CoverageBuild.failure("draw addresses a negative vertex index");
                    }
                    for (int index = 0; index < vertexCounts[draw]; ++index) {
                        int source = vertexStarts[draw] + index;
                        PipelineState.VertexBinding binding = null;
                        for (PipelineState.VertexBinding candidate : pipelines[draw].vertexBindings()) {
                            if (candidate.slot() == vertexSlots[source]) {
                                binding = candidate;
                                break;
                            }
                        }
                        if (binding == null) {
                            return CoverageBuild.failure("draw vertex slot is absent from pipeline: "
                                    + vertexSlots[source]);
                        }
                        VertexLayout layout = binding.layout();
                        if (conservativeIndexed) {
                            ranges.add(vertexResources[source], 0, vertexOffsets[source], vertexLengths[source]);
                            continue;
                        }
                        long elementStart;
                        long elementEnd;
                        if (layout.stepRate() == 0) {
                            elementStart = minimum;
                            elementEnd = maximum;
                        } else {
                            elementStart = Math.floorDiv((long) firstInstances[draw], layout.stepRate());
                            elementEnd = Math.floorDiv(Math.addExact((long) firstInstances[draw],
                                    instanceCounts[draw] - 1L), layout.stepRate());
                        }
                        long attributeEnd = 0L;
                        for (VertexLayout.Attribute attribute : layout.attributes()) {
                            attributeEnd = Math.max(attributeEnd,
                                    Math.addExact((long) attribute.offset(), attribute.format().byteSize()));
                        }
                        long bindingOffset = vertexOffsets[source];
                        long start = Math.addExact(bindingOffset,
                                Math.multiplyExact(elementStart, layout.stride()));
                        long end = Math.addExact(bindingOffset,
                                Math.addExact(Math.multiplyExact(elementEnd, layout.stride()), attributeEnd));
                        long bindingEnd = Math.addExact(bindingOffset, vertexLengths[source]);
                        if (start < bindingOffset || end > bindingEnd || end <= start) {
                            return CoverageBuild.failure("draw reads beyond vertex binding: slot="
                                    + vertexSlots[source]);
                        }
                        ranges.add(vertexResources[source], 0, start, Math.subtractExact(end, start));
                    }
                    for (int index = 0; index < uniformCounts[draw]; ++index) {
                        int source = uniformStarts[draw] + index;
                        ranges.add(uniformResources[source], 0, uniformOffsets[source], uniformLengths[source]);
                    }
                    for (int index = 0; index < textureCounts[draw]; ++index) {
                        textureViewSet.add(this.textureViews[textureStarts[draw] + index]);
                    }
                }
                return new CoverageBuild(new SemanticWorldFrame.InputCoverage(ranges.toSlices(),
                        List.copyOf(textureViewSet)), null);
            } catch (RuntimeException failure) {
                return CoverageBuild.failure(failure.getMessage() == null
                        ? failure.getClass().getSimpleName() : failure.getMessage());
            }
        }

        private record CoverageBuild(SemanticWorldFrame.InputCoverage value, String failure) {
            private CoverageBuild {
                Objects.requireNonNull(value, "value");
            }

            private static CoverageBuild failure(String reason) {
                return new CoverageBuild(SemanticWorldFrame.InputCoverage.empty(), reason);
            }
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
            lastBindingStateDraw = -1;
            lastBindingStateToken = Long.MIN_VALUE;
        }

        private boolean sameBindingState(SemanticDrawState source, int vertexCount, int uniformCount,
                int textureCount) {
            if (lastBindingStateDraw < 0) return false;
            int previous = lastBindingStateDraw;
            if (!Objects.equals(pipelines[previous], source.pipeline())
                    || vertexCounts[previous] != vertexCount
                    || uniformCounts[previous] != uniformCount
                    || textureCounts[previous] != textureCount
                    || !Objects.equals(indexResources[previous], source.indexBuffer())
                    || (indexEncodings[previous] == 0) != (source.indexEncoding() == SemanticDrawState.IndexEncoding.UINT16)
                    || (indexEncodings[previous] == 1) != (source.indexEncoding() == SemanticDrawState.IndexEncoding.UINT32)
                    || scissors[previous] != source.scissorEnabled()
                    || scissorX[previous] != source.scissorX() || scissorY[previous] != source.scissorY()
                    || scissorWidth[previous] != source.scissorWidth()
                    || scissorHeight[previous] != source.scissorHeight()) return false;
            int vertexStart = vertexStarts[previous];
            for (int index = 0; index < vertexCount; ++index) {
                int at = vertexStart + index;
                if (vertexSlots[at] != source.vertexBufferSlot(index)
                        || !Objects.equals(vertexResources[at], source.vertexBufferResource(index))
                        || vertexOffsets[at] != source.vertexBufferOffset(index)
                        || vertexLengths[at] != source.vertexBufferLength(index)) return false;
            }
            int uniformStart = uniformStarts[previous];
            for (int index = 0; index < uniformCount; ++index) {
                int at = uniformStart + index;
                if (!Objects.equals(uniformNames[at], source.uniformName(index))
                        || !Objects.equals(uniformResources[at], source.uniformResource(index))
                        || uniformOffsets[at] != source.uniformOffset(index)
                        || uniformLengths[at] != source.uniformLength(index)
                        || uniformDynamics[at] != source.uniformDynamic(index)
                        || uniformArrayElements[at] != source.uniformArrayElement(index)) return false;
            }
            int textureStart = textureStarts[previous];
            for (int index = 0; index < textureCount; ++index) {
                int at = textureStart + index;
                if (!Objects.equals(textureNames[at], source.textureName(index))
                        || !Objects.equals(textureViews[at], source.textureView(index))
                        || !Objects.equals(samplers[at], source.sampler(index))
                        || textureArrayElements[at] != source.textureArrayElement(index)) return false;
            }
            return true;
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
            private final int drawCount;
            private final int vertexSize;
            private final int uniformSize;
            private final int textureSize;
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
                    int[] textureArrayElements, int drawCount, int vertexSize, int uniformSize,
                    int textureSize, SemanticWorldFrame.InputCoverage inputCoverage,
                    String coverageFailure) {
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
                this.drawCount = drawCount;
                this.vertexSize = vertexSize;
                this.uniformSize = uniformSize;
                this.textureSize = textureSize;
                this.inputCoverage = Objects.requireNonNull(inputCoverage, "inputCoverage");
                this.coverageFailure = coverageFailure;
                this.cache = new Draw[drawCount];
            }

            private final SemanticWorldFrame.InputCoverage inputCoverage;
            private final String coverageFailure;

            @Override
            public Draw get(int index) {
                if (index < 0 || index >= drawCount) throw new IndexOutOfBoundsException(index);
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
            public int size() { return drawCount; }

            private boolean matches(DrawBuffer source) {
                Objects.requireNonNull(source, "source");
                if (drawCount != source.drawCount
                        || vertexSize != source.vertexSize
                        || uniformSize != source.uniformSize
                        || textureSize != source.textureSize) return false;
                if (!Arrays.equals(pipelines, 0, drawCount,
                        source.pipelines, 0, source.drawCount)
                        || !Arrays.equals(vertexStarts, 0, drawCount,
                                source.vertexStarts, 0, source.drawCount)
                        || !Arrays.equals(vertexCounts, 0, drawCount,
                                source.vertexCounts, 0, source.drawCount)
                        || !Arrays.equals(uniformStarts, 0, drawCount,
                                source.uniformStarts, 0, source.drawCount)
                        || !Arrays.equals(uniformCounts, 0, drawCount,
                                source.uniformCounts, 0, source.drawCount)
                        || !Arrays.equals(textureStarts, 0, drawCount,
                                source.textureStarts, 0, source.drawCount)
                        || !Arrays.equals(textureCounts, 0, source.drawCount,
                                source.textureCounts, 0, source.drawCount)
                        || !Arrays.equals(indexResources, 0, drawCount,
                                source.indexResources, 0, source.drawCount)
                        || !Arrays.equals(indexEncodings, 0, drawCount,
                                source.indexEncodings, 0, source.drawCount)
                        || !Arrays.equals(scissors, 0, drawCount,
                                source.scissors, 0, source.drawCount)
                        || !Arrays.equals(scissorX, 0, drawCount,
                                source.scissorX, 0, source.drawCount)
                        || !Arrays.equals(scissorY, 0, drawCount,
                                source.scissorY, 0, source.drawCount)
                        || !Arrays.equals(scissorWidth, 0, drawCount,
                                source.scissorWidth, 0, source.drawCount)
                        || !Arrays.equals(scissorHeight, 0, drawCount,
                                source.scissorHeight, 0, source.drawCount)
                        || !Arrays.equals(baseVertices, 0, drawCount,
                                source.baseVertices, 0, source.drawCount)
                        || !Arrays.equals(firstElements, 0, drawCount,
                                source.firstElements, 0, source.drawCount)
                        || !Arrays.equals(elementCounts, 0, drawCount,
                                source.elementCounts, 0, source.drawCount)
                        || !Arrays.equals(instanceCounts, 0, drawCount,
                                source.instanceCounts, 0, source.drawCount)
                        || !Arrays.equals(firstInstances, 0, drawCount,
                                source.firstInstances, 0, source.drawCount)
                        || !Arrays.equals(indexed, 0, drawCount,
                                source.indexed, 0, source.drawCount)) return false;
                return Arrays.equals(vertexSlots, 0, vertexSize,
                                source.vertexSlots, 0, source.vertexSize)
                        && Arrays.equals(vertexResources, 0, vertexSize,
                                source.vertexResources, 0, source.vertexSize)
                        && Arrays.equals(vertexOffsets, 0, vertexSize,
                                source.vertexOffsets, 0, source.vertexSize)
                        && Arrays.equals(vertexLengths, 0, vertexSize,
                                source.vertexLengths, 0, source.vertexSize)
                        && Arrays.equals(uniformNames, 0, uniformSize,
                                source.uniformNames, 0, source.uniformSize)
                        && Arrays.equals(uniformResources, 0, uniformSize,
                                source.uniformResources, 0, source.uniformSize)
                        && Arrays.equals(uniformOffsets, 0, uniformSize,
                                source.uniformOffsets, 0, source.uniformSize)
                        && Arrays.equals(uniformLengths, 0, uniformSize,
                                source.uniformLengths, 0, source.uniformSize)
                        && Arrays.equals(uniformDynamics, 0, uniformSize,
                                source.uniformDynamics, 0, source.uniformSize)
                        && Arrays.equals(uniformArrayElements, 0, uniformSize,
                                source.uniformArrayElements, 0, source.uniformSize)
                        && Arrays.equals(textureNames, 0, textureSize,
                                source.textureNames, 0, source.textureSize)
                        && Arrays.equals(textureViews, 0, textureSize,
                                source.textureViews, 0, source.textureSize)
                        && Arrays.equals(samplers, 0, textureSize,
                                source.samplers, 0, source.textureSize)
                        && Arrays.equals(textureArrayElements, 0, textureSize,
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

        @Override
        public SemanticWorldFrame.InputCoverage inputCoverage() {
            return delegate.inputCoverage;
        }

        @Override
        public boolean hasInputCoverage() {
            return true;
        }

        private String coverageFailure() {
            return delegate.coverageFailure;
        }

        private boolean matches(DrawBuffer source) {
            return delegate.matches(source);
        }

    }

    /**
     * Small open-addressed set for exact content tuples.  It avoids one Range/Key object per
     * draw while retaining the immutable range facts needed by the ordinary package path.
     */
    private static final class ContentRangeSet {
        private static final int INITIAL_CAPACITY = 1024;
        private int size;
        private int mask = INITIAL_CAPACITY - 1;
        private long[] resourceValues = new long[INITIAL_CAPACITY];
        private SemanticResourceId[] resources = new SemanticResourceId[INITIAL_CAPACITY];
        private int[] planes = new int[INITIAL_CAPACITY];
        private long[] offsets = new long[INITIAL_CAPACITY];
        private long[] lengths = new long[INITIAL_CAPACITY];
        private boolean[] used = new boolean[INITIAL_CAPACITY];

        private void add(SemanticResourceId resource, int plane, long offset, long length) {
            Objects.requireNonNull(resource, "resource");
            if (plane < 0 || offset < 0L || length <= 0L) {
                throw new IllegalArgumentException("invalid ownership range");
            }
            Math.addExact(offset, length);
            if (size * 2 >= used.length) grow();
            int slot = slot(resource.value(), plane, offset, length);
            while (used[slot]) {
                if (resourceValues[slot] == resource.value() && planes[slot] == plane
                        && offsets[slot] == offset && lengths[slot] == length) return;
                slot = (slot + 1) & mask;
            }
            used[slot] = true;
            resourceValues[slot] = resource.value();
            resources[slot] = resource;
            planes[slot] = plane;
            offsets[slot] = offset;
            lengths[slot] = length;
            ++size;
        }

        private List<SemanticContentSlice> toSlices() {
            ArrayList<SemanticContentSlice> result = new ArrayList<>(size);
            for (int slot = 0; slot < used.length; ++slot) {
                if (used[slot]) {
                    result.add(new SemanticContentSlice(resources[slot], planes[slot], offsets[slot], lengths[slot]));
                }
            }
            return List.copyOf(result);
        }

        private void clear() {
            Arrays.fill(used, false);
            Arrays.fill(resources, null);
            size = 0;
        }

        private void grow() {
            long[] oldValues = resourceValues;
            SemanticResourceId[] oldResources = resources;
            int[] oldPlanes = planes;
            long[] oldOffsets = offsets;
            long[] oldLengths = lengths;
            boolean[] oldUsed = used;
            int capacity = oldUsed.length << 1;
            mask = capacity - 1;
            resourceValues = new long[capacity];
            resources = new SemanticResourceId[capacity];
            planes = new int[capacity];
            offsets = new long[capacity];
            lengths = new long[capacity];
            used = new boolean[capacity];
            size = 0;
            for (int slot = 0; slot < oldUsed.length; ++slot) {
                if (!oldUsed[slot]) continue;
                add(oldResources[slot], oldPlanes[slot], oldOffsets[slot], oldLengths[slot]);
            }
        }

        private int slot(long resource, int plane, long offset, long length) {
            long value = resource * 0x9E3779B97F4A7C15L;
            value ^= Integer.toUnsignedLong(plane) * 0xC2B2AE3D27D4EB4FL;
            value ^= offset * 0x165667B19E3779F9L;
            value ^= length * 0x85EBCA77C2B2AE63L;
            value ^= value >>> 33;
            value *= 0xFF51AFD7ED558CCDL;
            value ^= value >>> 33;
            return ((int) value) & mask;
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
