package top.ceroxe.mcvulkanrt.integration.api;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedGeometryRuntime;
import top.ceroxe.mcvulkanrt.integration.capture.RtResolvedTexture;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameCoordinator;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameGateway;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameLeaseSink;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameBlockReason;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.DepthProjectionState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;
import top.ceroxe.rt.renderer.api.LightmapState;

/** Optional G4 host adapter; it translates a complete scene but never starts a provider or GPU. */
public final class RtRendererApiSceneRuntime {
    public static final String ENABLE_PROPERTY = "mcvulkanrt.captureFirst.apiTranslation";
    public static final String PROVIDER_ENABLE_PROPERTY = "mcvulkanrt.captureFirst.provider";
    private static final long REPORT_INTERVAL_NANOS = 5_000_000_000L;
    private static final long PROVIDER_FRAME_REPORT_INTERVAL_NANOS = 5_000_000_000L;
    private static final long PROVIDER_RETRY_DELAY_MILLIS = 2L;
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");
    private static final boolean CAPTURE_FIRST_G6 =
            RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION;
    private static final boolean ENABLED = CAPTURE_FIRST_G6 || Boolean.getBoolean(ENABLE_PROPERTY);
    private static final boolean PROVIDER_ENABLED =
            CAPTURE_FIRST_G6 || Boolean.getBoolean(PROVIDER_ENABLE_PROPERTY);
    private static final RtRendererApiSceneTranslator TRANSLATOR =
            new RtRendererApiSceneTranslator();
    private static RtCaptureFrameBundle lastAttemptedBundle;
    private static TranslationRequest pendingRequest;
    private static boolean workerScheduled;
    private static long worldEpoch;
    /** Accessed only by the single translation worker. */
    private static long workerEpoch = -1L;
    private static long lastReportNanos;
    private static long lastQueueReportNanos;
    private static long lastProviderHandoffReportNanos;
    private static State lastState;
    private static RtApiSceneFailureCode lastFailureCode;
    private static String lastFailureDetail;
    private static long queuedRequests;
    private static long coalescedRequests;
    private static long contentReuseSkips;
    private static RtRendererApiProviderHandoff providerHandoff;
    private static RtFrameCoordinator providerFrameCoordinator;
    private static ProviderFrameInput pendingProviderFrame;
    private static long acceptedProviderSceneRevision = -1L;
    private static long providerSceneResetCount;
    private static long providerFrameCoalesced;
    private static long providerFrameInputRejected;
    private static String lastProviderFrameInputRejection = "none";
    private static boolean providerPumpScheduled;
    private static long lastProviderFrameReportNanos;
    private static boolean providerCloseRequested;
    private static boolean providerCloseFailed;
    private static String providerCloseFailureDetail = "none";
    private static long lastCaptureDemandCompletedSequence = -1L;

    private RtRendererApiSceneRuntime() {
    }

    public static boolean enabled() {
        return ENABLED;
    }

    public static boolean providerEnabled() {
        return ENABLED && PROVIDER_ENABLED;
    }

    /**
     * Submits the complete terrain/dynamic publication produced at the extraction boundary.
     *
     * <p>G4 and G5 have no prepared-world-geometry dependency, so this is their authoritative
     * scene submission point. G6 must wait until {@code FeatureRenderDispatcher.prepareFrame}
     * has completed; admitting it here would pair the current terrain closure with the previous
     * prepared-geometry frame.</p>
     */
    public static void submitAtExtractionBoundary() {
        if (!acceptsExtractionBoundary(RtClientRuntimeProfile.current())) return;
        submit();
    }

    static boolean acceptsExtractionBoundary(RtClientRuntimeProfile profile) {
        return profile != RtClientRuntimeProfile.G6_WORLD_COMPOSITION;
    }

    /** Installs the G5 Provider handoff; all calls after installation stay on the translator worker. */
    public static synchronized void installProvider(
            RtSceneApplyGateway gateway,
            RtFrameGateway frameGateway
    ) {
        installProvider(gateway, frameGateway, RtFrameLeaseSink.unavailable());
    }

    /** Installs the Provider lane with an explicit downstream lease owner for G6 composition. */
    public static synchronized void installProvider(
            RtSceneApplyGateway gateway,
            RtFrameGateway frameGateway,
            RtFrameLeaseSink leaseSink
    ) {
        if (!providerEnabled()) {
            throw new IllegalStateException(
                    "G5 Provider requires both " + ENABLE_PROPERTY + " and "
                            + PROVIDER_ENABLE_PROPERTY);
        }
        if (providerHandoff != null) {
            throw new IllegalStateException("G5 Provider handoff was installed twice");
        }
        providerCloseRequested = false;
        providerCloseFailed = false;
        providerCloseFailureDetail = "none";
        providerHandoff = new RtRendererApiProviderHandoff(gateway);
        providerFrameCoordinator = new RtFrameCoordinator(
                frameGateway, java.util.Objects.requireNonNull(leaseSink, "leaseSink"));
        pendingProviderFrame = null;
        acceptedProviderSceneRevision = -1L;
        providerSceneResetCount = 0L;
        providerFrameCoalesced = 0L;
        providerFrameInputRejected = 0L;
        lastProviderFrameInputRejection = "none";
        lastProviderFrameReportNanos = 0L;
        lastCaptureDemandCompletedSequence = -1L;
        scheduleWorker();
    }

    /** Records malformed camera input without allowing a render-thread diagnostic to crash MC. */
    public static synchronized void rejectFrameInput(String detail) {
        providerFrameInputRejected = increment(providerFrameInputRejected);
        lastProviderFrameInputRejection = detail == null || detail.isBlank() ? "unknown" : detail;
        if (providerFrameInputRejected <= 4L
                || (providerFrameInputRejected & (providerFrameInputRejected - 1L)) == 0L) {
            LOGGER.warn("MCVulkanRT capture-first Provider frame input rejected: count={} detail={}",
                    providerFrameInputRejected, lastProviderFrameInputRejection);
        }
    }

    /** Offers the newest real Minecraft camera; one immutable input is retained while busy. */
    public static synchronized void submitFrame(int width, int height, CameraState camera) {
        submitFrame(
                width, height, camera,
                EnvironmentState.neutral(), LightmapState.fullIntensity(),
                DistanceFogState.disabled(), DepthProjectionState.unknown(),
                0L, 0L
        );
    }

    /**
     * Offers one complete immutable Minecraft frame environment to the Provider lane.
     *
     * <p>Sky, lightmap, fog and camera-medium semantics are frame inputs, not scene assets. They
     * therefore travel with the newest coalesced frame and never manufacture a scene
     * transaction.</p>
     */
    public static synchronized void submitFrame(
            int width,
            int height,
            CameraState camera,
            EnvironmentState environment,
            LightmapState lightmap,
            DistanceFogState fog,
            DepthProjectionState depthProjection,
            long environmentLevelEpoch,
            long environmentRevision
    ) {
        if (!providerEnabled() || providerFrameCoordinator == null) return;
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("G5 Provider frame dimensions must be positive");
        }
        boolean identifiesEnvironment = environmentLevelEpoch != 0L || environmentRevision != 0L;
        if (identifiesEnvironment
                && (environmentLevelEpoch <= 0L || environmentRevision <= 0L)) {
            throw new IllegalArgumentException(
                    "environment epoch and revision must both be positive"
            );
        }
        pendingProviderFrame = new ProviderFrameInput(
                width, height,
                java.util.Objects.requireNonNull(camera, "camera"),
                java.util.Objects.requireNonNull(environment, "environment"),
                java.util.Objects.requireNonNull(lightmap, "lightmap"),
                java.util.Objects.requireNonNull(fog, "fog"),
                java.util.Objects.requireNonNull(depthProjection, "depthProjection"),
                environmentLevelEpoch, environmentRevision
        );
        providerFrameCoalesced = increment(providerFrameCoalesced);
        scheduleWorker();
    }

    /** Schedules handoff closure on the same worker that owns Provider admission state. */
    public static synchronized void closeProvider() {
        if (providerHandoff == null) return;
        providerCloseRequested = true;
        scheduleWorker();
    }

    /** Stops new G5 admissions and proves that the handoff released every retained reference. */
    public static boolean closeProviderAndAwait(Duration timeout) {
        if (timeout == null || timeout.isNegative()) {
            throw new IllegalArgumentException("Provider handoff close timeout must be non-negative");
        }
        long remaining = timeout.toNanos();
        long started = System.nanoTime();
        synchronized (RtRendererApiSceneRuntime.class) {
            if (providerHandoff == null) return !providerCloseFailed;
            providerCloseRequested = true;
            scheduleWorker();
            while (providerHandoff != null) {
                if (remaining <= 0L) return false;
                try {
                    long millis = remaining / 1_000_000L;
                    int nanos = (int) (remaining % 1_000_000L);
                    RtRendererApiSceneRuntime.class.wait(millis, nanos);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                long elapsed = System.nanoTime() - started;
                remaining = elapsed < 0L ? 0L : timeout.toNanos() - elapsed;
            }
            return !providerCloseFailed;
        }
    }

    public static synchronized void reset() {
        if (!ENABLED) return;
        worldEpoch = worldEpoch == Long.MAX_VALUE ? 0L : worldEpoch + 1L;
        // The caller publishes a reset-only request and advances the epoch immediately. An
        // in-flight worker may finish decoding the old immutable publication, but its epoch check
        // below makes that result non-publishable; no compiler owner is mutated from this thread.
        pendingRequest = new TranslationRequest(worldEpoch, null, true);
        lastAttemptedBundle = null;
        providerSceneResetCount = increment(providerSceneResetCount);
        acceptedProviderSceneRevision = -1L;
        pendingProviderFrame = null;
        lastReportNanos = 0L;
        lastQueueReportNanos = 0L;
        lastProviderHandoffReportNanos = 0L;
        lastState = null;
        lastFailureCode = null;
        lastFailureDetail = null;
        queuedRequests = 0L;
        coalescedRequests = 0L;
        contentReuseSkips = 0L;
        lastCaptureDemandCompletedSequence = -1L;
        scheduleWorker();
    }

    /** Attempts one atomic translation only when one of the three source publications changed. */
    public static synchronized void submit() {
        if (!ENABLED) return;
        RtCaptureFrameBundle bundle = RtCaptureFrameBundle.capture();
        long now = System.nanoTime();
        if (!bundle.complete()) {
            if (lastState != State.WAITING
                    || lastReportNanos == 0L || now - lastReportNanos >= REPORT_INTERVAL_NANOS) {
                LOGGER.info("MCVulkanRT capture-first API translation: state=WAITING reason={} "+
                                "persistent={} dynamic={} texture={} prepared={}",
                        bundle.persistent() == null ? "persistent_snapshot" : bundle.dynamic() == null
                                ? "dynamic_snapshot" : bundle.texture() == null
                                ? "block_atlas_payload" : "prepared_geometry",
                        bundle.persistent() != null, bundle.dynamic() != null,
                        bundle.texture() != null, bundle.preparedGeometry() != null);
                lastReportNanos = now;
                lastState = State.WAITING;
            }
            return;
        }
        if (bundle.sameTranslatableContent(lastAttemptedBundle)) {
            contentReuseSkips = increment(contentReuseSkips);
            return;
        }
        lastAttemptedBundle = bundle;
        if (pendingRequest != null && !pendingRequest.resetOnly()) {
            coalescedRequests = increment(coalescedRequests);
        }
        pendingRequest = new TranslationRequest(worldEpoch, bundle, false);
        queuedRequests = increment(queuedRequests);
        if (lastQueueReportNanos == 0L
                || now - lastQueueReportNanos >= REPORT_INTERVAL_NANOS) {
            LOGGER.info("MCVulkanRT capture-first API translation: state=QUEUED sourceFrame={} "
                            + "persistentRevision={} dynamicRevision={} epoch={} queued={} "
                            + "coalesced={} contentReuseSkips={} pendingCapacity=1",
                    bundle.persistent().frameSequence(), bundle.persistent().sceneRevision(),
                    bundle.dynamic().dynamicSceneRevision(), worldEpoch, queuedRequests,
                    coalescedRequests, contentReuseSkips);
            lastQueueReportNanos = now;
        }
        scheduleWorker();
    }

    private static void scheduleWorker() {
        if (workerScheduled) return;
        workerScheduled = true;
        WorkerHolder.EXECUTOR.execute(RtRendererApiSceneRuntime::drain);
    }

    /** Drains only the newest immutable publication; intermediate snapshots are coalesced. */
    private static void drain() {
        while (true) {
            TranslationRequest request;
            synchronized (RtRendererApiSceneRuntime.class) {
                closeProviderOnWorkerLocked();
                driveProviderFramesLocked();
                request = pendingRequest;
                boolean providerBlocked = providerHandoff != null && providerHandoff.blocksTranslation();
                boolean frameBlocked = request != null && blocksG6TranslationLocked();
                if (request != null && (providerBlocked || frameBlocked)) {
                    if (providerHandoff != null) {
                        scheduleProviderPumpLocked();
                    }
                    workerScheduled = false;
                    return;
                }
                pendingRequest = null;
                if (request == null) {
                    driveProviderFramesLocked();
                    closeProviderOnWorkerLocked();
                    workerScheduled = false;
                    return;
                }
            }
            if (workerEpoch != request.epoch()) {
                TRANSLATOR.reset();
                workerEpoch = request.epoch();
            }
            if (request.resetOnly()) continue;
            translate(request);
        }
    }

    private static void translate(TranslationRequest request) {
        long started = System.nanoTime();
        RtApiSceneTranslation result;
        try {
            RtCaptureFrameBundle bundle = request.bundle();
            result = TRANSLATOR.translate(
                    bundle.persistent(), bundle.dynamic(), bundle.texture(),
                    bundle.preparedGeometry());
        } catch (RuntimeException failure) {
            String detail = failure.getMessage() == null
                    ? failure.getClass().getSimpleName() : failure.getMessage();
            result = RtApiSceneTranslation.blocked(
                    RtApiSceneFailureCode.API_CONTRACT_REJECTION,
                    "translation worker failed without publishing: " + detail);
        }
        long elapsed = System.nanoTime() - started;
        synchronized (RtRendererApiSceneRuntime.class) {
            // A completed translation from a replaced world must never publish evidence or state.
            if (request.epoch() != worldEpoch) {
                return;
            }
            RtRendererApiSceneJfrEvent.emit(
                    request.bundle().persistent(), request.bundle().dynamic(), result, elapsed);
            RtRendererApiProviderHandoff.HandoffResult handoffResult = null;
            if (providerHandoff != null && result.passed()) {
                handoffResult = providerHandoff.submit(result);
                recordHandoffCompletionLocked();
                if (providerHandoff.blocksTranslation()) scheduleProviderPumpLocked();
            }
            driveProviderFramesLocked();
            report(request, result, elapsed, System.nanoTime(), handoffResult);
        }
    }

    private static void report(
            TranslationRequest request,
            RtApiSceneTranslation result,
            long elapsed,
            long now,
            RtRendererApiProviderHandoff.HandoffResult handoffResult
    ) {
        if (result.passed()) {
            if (lastState != State.READY || lastReportNanos == 0L
                    || now - lastReportNanos >= REPORT_INTERVAL_NANOS) {
                LOGGER.info("MCVulkanRT capture-first API translation: state=READY sourceFrame={} "+
                                "apiRevision={} textureUpserts={} materialUpserts={} meshUpserts={} " +
                                "instanceUpserts={} decodedVertexBytes={} translateNanos={} queued={} " +
                                "coalesced={} contentReuseSkips={} preparedOnly={} pendingCapacity=1",
                        request.bundle().persistent().frameSequence(), result.transaction().revision(),
                        result.textureUpserts(), result.materialUpserts(), result.meshUpserts(),
                        result.instanceUpserts(), result.decodedVertexBytes(), elapsed, queuedRequests,
                        coalescedRequests, contentReuseSkips, TRANSLATOR.preparedOnlyTranslations());
                lastReportNanos = now;
            }
            if (handoffResult != null) {
                reportProviderHandoffLocked(handoffResult, now);
            }
            lastState = State.READY;
            lastFailureCode = null;
            lastFailureDetail = null;
        } else if (lastState != State.BLOCKED
                || result.failureCode() != lastFailureCode
                || !result.detail().equals(lastFailureDetail)
                || lastReportNanos == 0L || now - lastReportNanos >= REPORT_INTERVAL_NANOS) {
            LOGGER.error("MCVulkanRT capture-first API translation: state=BLOCKED sourceFrame={} "+
                            "code={} detail={} translateNanos={}",
                    request.bundle().persistent().frameSequence(), result.failureCode(), result.detail(), elapsed);
            lastReportNanos = now;
            lastState = State.BLOCKED;
            lastFailureCode = result.failureCode();
            lastFailureDetail = result.detail();
        }
    }

    private static void runProviderPump() {
        synchronized (RtRendererApiSceneRuntime.class) {
            providerPumpScheduled = false;
            if (providerHandoff == null) return;
            if (providerCloseRequested) {
                closeProviderOnWorkerLocked();
                return;
            }
            RtRendererApiProviderHandoff.HandoffResult result = providerHandoff.pump();
            recordHandoffCompletionLocked();
            driveProviderFramesLocked();
            boolean pendingTranslationReady = pendingRequest != null
                    && !providerHandoff.blocksTranslation()
                    && !blocksG6TranslationLocked();
            if (pendingTranslationReady) {
                scheduleWorker();
            } else if (providerHandoff.blocksTranslation()
                    || blocksG6TranslationLocked()
                    || pendingProviderFrame != null
                    || providerFrameCoordinator != null && providerFrameCoordinator.hasPendingWork()) {
                scheduleProviderPumpLocked();
            }
            reportProviderHandoffLocked(result, System.nanoTime());
        }
    }

    private static void scheduleProviderPumpLocked() {
        if (providerPumpScheduled || providerHandoff == null || providerCloseRequested) return;
        providerPumpScheduled = true;
        WorkerHolder.EXECUTOR.schedule(
                RtRendererApiSceneRuntime::runProviderPump,
                PROVIDER_RETRY_DELAY_MILLIS,
                TimeUnit.MILLISECONDS
        );
    }

    private static void closeProviderOnWorkerLocked() {
        if (providerHandoff == null || !providerCloseRequested) return;
        if (providerFrameCoordinator != null) {
            try {
                providerFrameCoordinator.close();
                RtFrameGateSnapshot closedFrameOwner = providerFrameCoordinator.snapshot();
                reportClosedProviderFrame(closedFrameOwner);
                if (closedFrameOwner.gateFailed()) {
                    recordProviderCloseFailureLocked(
                            "frame owner closed with " + closedFrameOwner.lastFailureCode()
                                    + ": " + closedFrameOwner.lastFailureMessage(),
                            null
                    );
                }
            } catch (Throwable failure) {
                recordProviderCloseFailureLocked("frame owner close threw", failure);
            }
            providerFrameCoordinator = null;
        }
        RtRendererApiProviderHandoff.Snapshot provider = providerHandoff.snapshot();
        LOGGER.info("MCVulkanRT capture-first Provider handoff: state=CLOSED "
                        + "admitted={} completed={} retries={} notReady={} queueFull={}",
                provider.admittedTransactions(), provider.completedTransactions(),
                provider.retriedTransactions(), provider.rejectedNotReady(),
                provider.rejectedQueueFull());
        try {
            providerHandoff.close();
        } catch (Throwable failure) {
            recordProviderCloseFailureLocked("Provider handoff close threw", failure);
        }
        providerHandoff = null;
        providerCloseRequested = false;
        pendingRequest = null;
        pendingProviderFrame = null;
        lastCaptureDemandCompletedSequence = -1L;
        lastAttemptedBundle = null;
        LOGGER.info("MCVulkanRT capture-first API translation: state=CLOSED queued={} "
                        + "coalesced={} contentReuseSkips={} preparedOnly={} pendingCapacity=0",
                queuedRequests, coalescedRequests, contentReuseSkips,
                TRANSLATOR.preparedOnlyTranslations());
        TRANSLATOR.reset();
        RtRendererApiSceneRuntime.class.notifyAll();
    }

    /**
     * Emits the authoritative post-close frame ledger. This is deliberately distinct from the
     * periodic READY sample: a bounded smoke ends by closing the owner, so the zero-debt proof is
     * only valid after {@link RtFrameCoordinator#close()} has drained and discarded its ledger.
     */
    private static void reportClosedProviderFrame(RtFrameGateSnapshot frame) {
        if (frame == null) return;
        LOGGER.info("MCVulkanRT capture-first Provider frame: state=CLOSED "
                        + "framesScheduled={} completedLeases={} leasesClosed={} "
                        + "scheduledDebt={} maximumScheduledDebt={} pollCommands={} "
                        + "pollNotReady={} lastCompletedSequence={} lastRenderedSceneRevision={} "
                        + "submitP95Nanos={} pollP95Nanos={} gateFailed={}",
                frame.framesScheduled(), frame.completedLeases(), frame.leasesClosed(),
                frame.scheduledDebt(), frame.maximumScheduledDebt(), frame.pollCommands(),
                frame.pollNotReady(), frame.lastCompletedSequence(), frame.lastRenderedSceneRevision(),
                frame.submitP95Nanos(), frame.pollP95Nanos(), frame.gateFailed());
    }

    private static void recordProviderCloseFailureLocked(String detail, Throwable failure) {
        providerCloseFailed = true;
        providerCloseFailureDetail = detail == null || detail.isBlank() ? "unknown" : detail;
        if (failure == null) {
            LOGGER.error("MCVulkanRT capture-first Provider close: state=BLOCKED detail={}",
                    providerCloseFailureDetail);
        } else {
            LOGGER.error("MCVulkanRT capture-first Provider close: state=BLOCKED detail={}",
                    providerCloseFailureDetail, failure);
        }
    }

    private static void recordHandoffCompletionLocked() {
        if (providerHandoff != null) {
            long completed = providerHandoff.lastCompletedRevision();
            if (completed >= 0L) {
                acceptedProviderSceneRevision = completed;
            }
        }
    }

    private static void reportProviderHandoffLocked(
            RtRendererApiProviderHandoff.HandoffResult result,
            long now
    ) {
        if (result == null || providerHandoff == null) return;
        if (result.state() == RtRendererApiProviderHandoff.State.BLOCKED) {
            LOGGER.error("MCVulkanRT capture-first Provider handoff: state=BLOCKED code={} detail={}",
                    result.failureCode(), result.detail());
            return;
        }
        if (lastProviderHandoffReportNanos != 0L
                && now - lastProviderHandoffReportNanos < REPORT_INTERVAL_NANOS) return;
        lastProviderHandoffReportNanos = now;
        RtRendererApiProviderHandoff.Snapshot provider = providerHandoff.snapshot();
        LOGGER.info("MCVulkanRT capture-first Provider handoff: state={} revision={} detail={} "
                        + "admitted={} completed={} retries={} notReady={} queueFull={}",
                result.state(), result.revision(), result.detail(),
                provider.admittedTransactions(), provider.completedTransactions(),
                provider.retriedTransactions(), provider.rejectedNotReady(),
                provider.rejectedQueueFull());
    }

    private static void driveProviderFramesLocked() {
        if (providerFrameCoordinator == null || providerHandoff == null
                || providerHandoff.blocksTranslation()
                ) return;
        providerFrameCoordinator.maintenance();
        reportProviderFrameLocked();
        RtFrameGateSnapshot frame = providerFrameCoordinator.snapshot();
        requestPreparedCaptureAfterCompletionLocked(frame);
        if (pendingRequest != null && !blocksG6TranslationLocked()) return;
        if (pendingProviderFrame == null || acceptedProviderSceneRevision < 0L
                || providerFrameCoordinator.hasFailed()) return;
        ProviderFrameInput input = pendingProviderFrame;
        boolean owned = providerFrameCoordinator.capture(
                input.width(), input.height(), input.camera(),
                input.environment(), input.lightmap(), input.fog(),
                acceptedProviderSceneRevision, providerSceneResetCount,
                RtFrameBlockReason.NONE, false,
                FramePrimitiveBatch.empty(), 0L,
                input.environmentLevelEpoch(), input.environmentRevision(),
                input.depthProjection()
        );
        if (owned) pendingProviderFrame = null;
        providerFrameCoordinator.maintenance();
        requestPreparedCaptureAfterCompletionLocked(providerFrameCoordinator.snapshot());
        reportProviderFrameLocked();
    }

    private static boolean blocksG6TranslationLocked() {
        if (providerFrameCoordinator == null) return false;
        RtFrameGateSnapshot frame = providerFrameCoordinator.snapshot();
        return RtProviderSceneFramePacer.blocksNextScene(
                CAPTURE_FIRST_G6, providerFrameCoordinator.hasPendingWork(),
                acceptedProviderSceneRevision, frame.completedLeases(),
                frame.lastRenderedSceneRevision()
        );
    }

    private static void requestPreparedCaptureAfterCompletionLocked(RtFrameGateSnapshot frame) {
        if (!CAPTURE_FIRST_G6 || frame.completedLeases() == 0L
                || frame.lastCompletedSequence() == lastCaptureDemandCompletedSequence) return;
        lastCaptureDemandCompletedSequence = frame.lastCompletedSequence();
        RtPreparedGeometryRuntime.requestCapture();
    }

    /** Emits G5 completion and lease evidence without reusing the old G9 marker. */
    private static void reportProviderFrameLocked() {
        if (providerFrameCoordinator == null) return;
        var frame = providerFrameCoordinator.snapshot();
        long now = System.nanoTime();
        if (frame.gateFailed()) {
            LOGGER.error("MCVulkanRT capture-first Provider frame: state=BLOCKED "
                            + "completedLeases={} scheduledDebt={} maximumScheduledDebt={} "
                            + "lastFailure={}/{}/{}",
                    frame.completedLeases(), frame.scheduledDebt(), frame.maximumScheduledDebt(),
                    frame.lastFailureCode(), frame.lastFailureType(), frame.lastFailureMessage());
            return;
        }
        if (frame.completedLeases() == 0L
                || lastProviderFrameReportNanos != 0L
                && now - lastProviderFrameReportNanos < PROVIDER_FRAME_REPORT_INTERVAL_NANOS) {
            return;
        }
        lastProviderFrameReportNanos = now;
        LOGGER.info("MCVulkanRT capture-first Provider frame: state=READY "
                        + "framesScheduled={} completedLeases={} leasesClosed={} "
                        + "scheduledDebt={} maximumScheduledDebt={} pollCommands={} "
                        + "pollNotReady={} lastCompletedSequence={} lastRenderedSceneRevision={} "
                        + "submitP95Nanos={} pollP95Nanos={}",
                frame.framesScheduled(), frame.completedLeases(), frame.leasesClosed(),
                frame.scheduledDebt(), frame.maximumScheduledDebt(), frame.pollCommands(),
                frame.pollNotReady(), frame.lastCompletedSequence(), frame.lastRenderedSceneRevision(),
                frame.submitP95Nanos(), frame.pollP95Nanos());
    }

    private record TranslationRequest(
            long epoch,
            RtCaptureFrameBundle bundle,
            boolean resetOnly
    ) {
    }

    private record ProviderFrameInput(
            int width,
            int height,
            CameraState camera,
            EnvironmentState environment,
            LightmapState lightmap,
            DistanceFogState fog,
            DepthProjectionState depthProjection,
            long environmentLevelEpoch,
            long environmentRevision
    ) {
    }

    /**
     * Tests whether two publications describe the same API-owned resource generations. Camera and
     * frame-sequence changes are deliberately excluded: they belong to the later frame-request
     * adapter and must not manufacture empty SceneTransactions.
     */
    static boolean sameTranslatableContent(
            RtPersistentSceneSnapshot previousPersistent,
            RtDynamicSceneSnapshot previousDynamic,
            RtResolvedTexture previousTexture,
            RtPersistentSceneSnapshot candidatePersistent,
            RtDynamicSceneSnapshot candidateDynamic,
            RtResolvedTexture candidateTexture
    ) {
        return sameTranslatableContent(
                previousPersistent, previousDynamic, previousTexture,
                null, candidatePersistent, candidateDynamic, candidateTexture, null);
    }

    static boolean sameTranslatableContent(
            RtPersistentSceneSnapshot previousPersistent,
            RtDynamicSceneSnapshot previousDynamic,
            RtResolvedTexture previousTexture,
            RtPreparedSceneSnapshot previousPrepared,
            RtPersistentSceneSnapshot candidatePersistent,
            RtDynamicSceneSnapshot candidateDynamic,
            RtResolvedTexture candidateTexture,
            RtPreparedSceneSnapshot candidatePrepared
    ) {
        return previousPersistent != null && previousDynamic != null && previousTexture != null
                && candidatePersistent != null && candidateDynamic != null && candidateTexture != null
                && previousTexture == candidateTexture
                && previousPersistent.meshes() == candidatePersistent.meshes()
                && previousPersistent.instances() == candidatePersistent.instances()
                && previousPersistent.materials() == candidatePersistent.materials()
                && previousPersistent.textures() == candidatePersistent.textures()
                && previousDynamic.instances() == candidateDynamic.instances()
                && previousDynamic.materials() == candidateDynamic.materials()
                && previousDynamic.textures() == candidateDynamic.textures()
                && previousPrepared == candidatePrepared;
    }

    private static long increment(long value) {
        return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1L;
    }

    private enum State {
        WAITING,
        QUEUED,
        READY,
        BLOCKED
    }

    /** Keeps the G4 worker and its thread absent from every earlier capture-first profile. */
    private static final class WorkerHolder {
        private static final ScheduledExecutorService EXECUTOR =
                Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "mcvulkanrt-capture-api-translation");
            thread.setDaemon(true);
            return thread;
        });

        private WorkerHolder() {
        }
    }
}
