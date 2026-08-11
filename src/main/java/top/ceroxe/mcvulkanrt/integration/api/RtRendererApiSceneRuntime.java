package top.ceroxe.mcvulkanrt.integration.api;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.integration.capture.RtResolvedTexture;
import top.ceroxe.mcvulkanrt.integration.capture.RtVanillaBlockAtlasPayloadCapture;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameCoordinator;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameGateway;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameBlockReason;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneRuntime;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneRuntime;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.LightmapState;

/** Optional G4 host adapter; it translates a complete scene but never starts a provider or GPU. */
public final class RtRendererApiSceneRuntime {
    public static final String ENABLE_PROPERTY = "mcvulkanrt.captureFirst.apiTranslation";
    public static final String PROVIDER_ENABLE_PROPERTY = "mcvulkanrt.captureFirst.provider";
    private static final long REPORT_INTERVAL_NANOS = 5_000_000_000L;
    private static final long PROVIDER_FRAME_REPORT_INTERVAL_NANOS = 5_000_000_000L;
    private static final long PROVIDER_RETRY_DELAY_MILLIS = 2L;
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");
    private static final boolean ENABLED = Boolean.getBoolean(ENABLE_PROPERTY);
    private static final boolean PROVIDER_ENABLED = Boolean.getBoolean(PROVIDER_ENABLE_PROPERTY);
    private static final RtRendererApiSceneTranslator TRANSLATOR =
            new RtRendererApiSceneTranslator();
    private static RtPersistentSceneSnapshot lastAttemptedPersistent;
    private static RtDynamicSceneSnapshot lastAttemptedDynamic;
    private static RtResolvedTexture lastAttemptedTexture;
    private static TranslationRequest pendingRequest;
    private static boolean workerScheduled;
    private static long worldEpoch;
    /** Accessed only by the single translation worker. */
    private static long workerEpoch = -1L;
    private static long lastReportNanos;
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

    private RtRendererApiSceneRuntime() {
    }

    public static boolean enabled() {
        return ENABLED;
    }

    public static boolean providerEnabled() {
        return ENABLED && PROVIDER_ENABLED;
    }

    /** Installs the G5 Provider handoff; all calls after installation stay on the translator worker. */
    public static synchronized void installProvider(
            RtSceneApplyGateway gateway,
            RtFrameGateway frameGateway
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
                frameGateway, RtFrameCoordinator.DEFAULT_LEDGER_CAPACITY);
        pendingProviderFrame = null;
        acceptedProviderSceneRevision = -1L;
        providerSceneResetCount = 0L;
        providerFrameCoalesced = 0L;
        providerFrameInputRejected = 0L;
        lastProviderFrameInputRejection = "none";
        lastProviderFrameReportNanos = 0L;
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
        if (!providerEnabled() || providerFrameCoordinator == null) return;
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("G5 Provider frame dimensions must be positive");
        }
        pendingProviderFrame = new ProviderFrameInput(width, height,
                java.util.Objects.requireNonNull(camera, "camera"));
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
        // Reset runs on the same single consumer as translation. This releases the prior world's
        // direct API buffers even when the player returns to the title screen and never submits a
        // new scene, without racing an in-flight translator mutation.
        pendingRequest = new TranslationRequest(worldEpoch, null, null, null, true);
        lastAttemptedPersistent = null;
        lastAttemptedDynamic = null;
        lastAttemptedTexture = null;
        providerSceneResetCount = increment(providerSceneResetCount);
        acceptedProviderSceneRevision = -1L;
        pendingProviderFrame = null;
        lastReportNanos = 0L;
        lastState = null;
        lastFailureCode = null;
        lastFailureDetail = null;
        queuedRequests = 0L;
        coalescedRequests = 0L;
        contentReuseSkips = 0L;
        scheduleWorker();
    }

    /** Attempts one atomic translation only when one of the three source publications changed. */
    public static synchronized void submit() {
        if (!ENABLED) return;
        RtPersistentSceneSnapshot persistent = RtPersistentSceneRuntime.snapshot();
        RtDynamicSceneSnapshot dynamic = RtDynamicSceneRuntime.snapshot();
        RtResolvedTexture texture = RtVanillaBlockAtlasPayloadCapture.latest();
        long now = System.nanoTime();
        if (persistent == null || dynamic == null || texture == null) {
            if (lastState != State.WAITING
                    || lastReportNanos == 0L || now - lastReportNanos >= REPORT_INTERVAL_NANOS) {
                LOGGER.info("MCVulkanRT capture-first API translation: state=WAITING reason={} "+
                                "persistent={} dynamic={} texture={}",
                        persistent == null ? "persistent_snapshot" : dynamic == null
                                ? "dynamic_snapshot" : "block_atlas_payload",
                        persistent != null, dynamic != null, texture != null);
                lastReportNanos = now;
                lastState = State.WAITING;
            }
            return;
        }
        if (sameTranslatableContent(
                lastAttemptedPersistent, lastAttemptedDynamic, lastAttemptedTexture,
                persistent, dynamic, texture)) {
            contentReuseSkips = increment(contentReuseSkips);
            return;
        }
        lastAttemptedPersistent = persistent;
        lastAttemptedDynamic = dynamic;
        lastAttemptedTexture = texture;
        if (pendingRequest != null && !pendingRequest.resetOnly()) {
            coalescedRequests = increment(coalescedRequests);
        }
        pendingRequest = new TranslationRequest(
                worldEpoch, persistent, dynamic, texture, false);
        queuedRequests = increment(queuedRequests);
        if (lastState != State.QUEUED) {
            LOGGER.info("MCVulkanRT capture-first API translation: state=QUEUED sourceFrame={} "
                            + "persistentRevision={} dynamicRevision={} epoch={} queued={} "
                            + "coalesced={} contentReuseSkips={} pendingCapacity=1",
                    persistent.frameSequence(), persistent.sceneRevision(),
                    dynamic.dynamicSceneRevision(), worldEpoch, queuedRequests,
                    coalescedRequests, contentReuseSkips);
            lastState = State.QUEUED;
            lastReportNanos = now;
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
                request = pendingRequest;
                if (request != null && providerHandoff != null && providerHandoff.blocksTranslation()) {
                    scheduleProviderPumpLocked();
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
            result = TRANSLATOR.translate(
                    request.persistent(), request.dynamic(), request.texture());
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
            if (request.epoch() != worldEpoch) return;
            RtRendererApiSceneJfrEvent.emit(
                    request.persistent(), request.dynamic(), result, elapsed);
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
            LOGGER.info("MCVulkanRT capture-first API translation: state=READY sourceFrame={} "+
                            "apiRevision={} textureUpserts={} materialUpserts={} meshUpserts={} " +
                            "instanceUpserts={} decodedVertexBytes={} translateNanos={} queued={} " +
                            "coalesced={} contentReuseSkips={} pendingCapacity=1",
                    request.persistent().frameSequence(), result.transaction().revision(), result.textureUpserts(),
                    result.materialUpserts(), result.meshUpserts(), result.instanceUpserts(),
                    result.decodedVertexBytes(), elapsed, queuedRequests, coalescedRequests,
                    contentReuseSkips);
            if (handoffResult != null) {
                RtRendererApiProviderHandoff.Snapshot provider = providerHandoff.snapshot();
                LOGGER.info("MCVulkanRT capture-first Provider handoff: state={} revision={} detail={} "
                                + "admitted={} completed={} retries={} notReady={} queueFull={}",
                        handoffResult.state(), handoffResult.revision(), handoffResult.detail(),
                        provider.admittedTransactions(), provider.completedTransactions(),
                        provider.retriedTransactions(), provider.rejectedNotReady(),
                        provider.rejectedQueueFull());
            }
            lastState = State.READY;
            lastFailureCode = null;
            lastFailureDetail = null;
            lastReportNanos = now;
        } else if (lastState != State.BLOCKED
                || result.failureCode() != lastFailureCode
                || !result.detail().equals(lastFailureDetail)
                || lastReportNanos == 0L || now - lastReportNanos >= REPORT_INTERVAL_NANOS) {
            LOGGER.error("MCVulkanRT capture-first API translation: state=BLOCKED sourceFrame={} "+
                            "code={} detail={} translateNanos={}",
                    request.persistent().frameSequence(), result.failureCode(), result.detail(), elapsed);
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
            if (providerHandoff.blocksTranslation()
                    || pendingProviderFrame != null
                    || providerFrameCoordinator != null && providerFrameCoordinator.hasPendingWork()) {
                scheduleProviderPumpLocked();
            } else if (pendingRequest != null) {
                scheduleWorker();
            }
            if (result.state() == RtRendererApiProviderHandoff.State.BLOCKED) {
                LOGGER.error("MCVulkanRT capture-first Provider handoff: state=BLOCKED code={} detail={}",
                        result.failureCode(), result.detail());
            } else if (result.state() == RtRendererApiProviderHandoff.State.READY) {
                RtRendererApiProviderHandoff.Snapshot provider = providerHandoff.snapshot();
                LOGGER.info("MCVulkanRT capture-first Provider handoff: state=READY revision={} "
                                + "detail={} admitted={} completed={} retries={} notReady={} queueFull={}",
                        result.revision(), result.detail(), provider.admittedTransactions(),
                        provider.completedTransactions(), provider.retriedTransactions(),
                        provider.rejectedNotReady(), provider.rejectedQueueFull());
            }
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
                var closedFrameOwner = providerFrameCoordinator.snapshot();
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
        try {
            providerHandoff.close();
        } catch (Throwable failure) {
            recordProviderCloseFailureLocked("Provider handoff close threw", failure);
        }
        providerHandoff = null;
        providerCloseRequested = false;
        pendingRequest = null;
        pendingProviderFrame = null;
        RtRendererApiSceneRuntime.class.notifyAll();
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
            if (completed >= 0L) acceptedProviderSceneRevision = completed;
        }
    }

    private static void driveProviderFramesLocked() {
        if (providerFrameCoordinator == null || providerHandoff == null
                || providerHandoff.blocksTranslation()) return;
        providerFrameCoordinator.maintenance();
        reportProviderFrameLocked();
        if (pendingProviderFrame == null || acceptedProviderSceneRevision < 0L
                || providerFrameCoordinator.hasFailed()) return;
        ProviderFrameInput input = pendingProviderFrame;
        boolean owned = providerFrameCoordinator.capture(
                input.width(), input.height(), input.camera(),
                EnvironmentState.neutral(), LightmapState.fullIntensity(),
                DistanceFogState.disabled(), acceptedProviderSceneRevision,
                providerSceneResetCount, RtFrameBlockReason.NONE, false
        );
        if (owned) pendingProviderFrame = null;
        providerFrameCoordinator.maintenance();
        reportProviderFrameLocked();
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
            RtPersistentSceneSnapshot persistent,
            RtDynamicSceneSnapshot dynamic,
            RtResolvedTexture texture,
            boolean resetOnly
    ) {
    }

    private record ProviderFrameInput(int width, int height, CameraState camera) {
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
        return previousPersistent != null && previousDynamic != null && previousTexture != null
                && candidatePersistent != null && candidateDynamic != null && candidateTexture != null
                && previousTexture == candidateTexture
                && previousPersistent.meshes() == candidatePersistent.meshes()
                && previousPersistent.instances() == candidatePersistent.instances()
                && previousPersistent.materials() == candidatePersistent.materials()
                && previousPersistent.textures() == candidatePersistent.textures()
                && previousDynamic.instances() == candidateDynamic.instances()
                && previousDynamic.materials() == candidateDynamic.materials()
                && previousDynamic.textures() == candidateDynamic.textures();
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
