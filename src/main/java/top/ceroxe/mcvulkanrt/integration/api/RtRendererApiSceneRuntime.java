package top.ceroxe.mcvulkanrt.integration.api;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.integration.capture.RtResolvedTexture;
import top.ceroxe.mcvulkanrt.integration.capture.RtVanillaBlockAtlasPayloadCapture;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneRuntime;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneRuntime;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneSnapshot;

/** Optional G4 host adapter; it translates a complete scene but never starts a provider or GPU. */
public final class RtRendererApiSceneRuntime {
    public static final String ENABLE_PROPERTY = "mcvulkanrt.captureFirst.apiTranslation";
    private static final long REPORT_INTERVAL_NANOS = 5_000_000_000L;
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");
    private static final boolean ENABLED = Boolean.getBoolean(ENABLE_PROPERTY);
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

    private RtRendererApiSceneRuntime() {
    }

    public static boolean enabled() {
        return ENABLED;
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
                request = pendingRequest;
                pendingRequest = null;
                if (request == null) {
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
            report(request, result, elapsed, System.nanoTime());
        }
    }

    private static void report(
            TranslationRequest request,
            RtApiSceneTranslation result,
            long elapsed,
            long now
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

    private record TranslationRequest(
            long epoch,
            RtPersistentSceneSnapshot persistent,
            RtDynamicSceneSnapshot dynamic,
            RtResolvedTexture texture,
            boolean resetOnly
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
        private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "mcvulkanrt-capture-api-translation");
            thread.setDaemon(true);
            return thread;
        });

        private WorkerHolder() {
        }
    }
}
