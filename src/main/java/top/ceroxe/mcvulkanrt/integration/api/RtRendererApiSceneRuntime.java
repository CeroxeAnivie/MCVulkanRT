package top.ceroxe.mcvulkanrt.integration.api;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedGeometryRuntime;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameBlockReason;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameCoordinator;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameGateway;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.frame.RtFrameLeaseSink;
import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.DepthProjectionState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;
import top.ceroxe.rt.renderer.api.LightmapState;
import top.ceroxe.rt.renderer.api.SceneTransaction;

/** Direct latest-wins capture-first scene and frame publication. */
public final class RtRendererApiSceneRuntime {
    public static final String ENABLE_PROPERTY = "mcvulkanrt.captureFirst.apiTranslation";
    public static final String PROVIDER_ENABLE_PROPERTY = "mcvulkanrt.captureFirst.provider";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");
    private static final boolean ENABLED = true;
    private static final boolean PROVIDER_ENABLED =
            Boolean.getBoolean(PROVIDER_ENABLE_PROPERTY)
                    || RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION;
    private static final RtRendererApiSceneTranslator TRANSLATOR = new RtRendererApiSceneTranslator();
    private static final ScheduledExecutorService EXECUTOR = Executors.newSingleThreadScheduledExecutor(
            task -> { Thread t = new Thread(task, "mcvulkanrt-capture-first-publish"); t.setDaemon(true); return t; });
    private static RtRendererApiProviderHandoff handoff;
    private static RtFrameCoordinator frameCoordinator;
    private static ProviderFrameInput pendingFrame;
    private static FramePrimitiveBatch pendingPrimitiveBatch = FramePrimitiveBatch.empty();
    private static long pendingPrimitivePublicationId;
    private static long pendingPrimitiveSceneRevision = -1L;
    private static long nextPrimitivePublicationId;
    private static RtCaptureFrameBundle pendingBundle;
    /** Translation retained after the bounded handoff window refused ownership. */
    private static RtApiSceneTranslation pendingTranslation;
    private static RtCaptureFrameBundle lastQueuedBundle;
    private static long epoch;
    private static long acceptedRevision = -1L;
    private static long sceneResetCount;
    private static boolean initialCompositionAuthorized;
    private static boolean compositionAuthorized;
    private static boolean scheduled;
    private static boolean closing;

    private RtRendererApiSceneRuntime() { }

    public static boolean enabled() { return ENABLED; }
    public static boolean providerEnabled() { return ENABLED && PROVIDER_ENABLED; }

    /** Low-frequency immutable diagnostics for the capture-first reporter; never used for flow control. */
    public static synchronized Diagnostics diagnostics() {
        RtRendererApiProviderHandoff.Snapshot handoffSnapshot = handoff == null ? null : handoff.snapshot();
        RtRendererApiSceneTranslator.Diagnostics translation = TRANSLATOR.diagnostics();
        return new Diagnostics(
                translation.fullTranslations(), translation.preparedOnlyTranslations(),
                translation.fullTerrainMeshUpserts(), translation.fullTerrainInstanceUpserts(),
                handoffSnapshot == null ? -1L : handoffSnapshot.completionSamples(),
                handoffSnapshot == null ? -1L : handoffSnapshot.completionP50Nanos(),
                handoffSnapshot == null ? -1L : handoffSnapshot.completionP95Nanos(),
                handoffSnapshot == null ? -1L : handoffSnapshot.completionMaxNanos(),
                acceptedRevision, sceneResetCount);
    }
    public static void submitAtExtractionBoundary() {
        if (RtClientRuntimeProfile.current() != RtClientRuntimeProfile.G6_WORLD_COMPOSITION) submit();
    }
    static boolean acceptsExtractionBoundary(RtClientRuntimeProfile profile) {
        return profile != RtClientRuntimeProfile.G6_WORLD_COMPOSITION;
    }

    public static synchronized void installProvider(RtSceneApplyGateway gateway, RtFrameGateway frames) {
        installProvider(gateway, frames, RtFrameLeaseSink.unavailable());
    }

    public static synchronized void installProvider(
            RtSceneApplyGateway gateway, RtFrameGateway frames, RtFrameLeaseSink leaseSink) {
        if (!providerEnabled()) throw new IllegalStateException("capture-first Provider is disabled");
        if (handoff != null) throw new IllegalStateException("Provider installed twice");
        handoff = new RtRendererApiProviderHandoff(Objects.requireNonNull(gateway, "gateway"));
        frameCoordinator = new RtFrameCoordinator(Objects.requireNonNull(frames, "frames"),
                Objects.requireNonNull(leaseSink, "leaseSink"));
        closing = false;
        schedule();
    }

    public static synchronized void submit() {
        if (!ENABLED || closing) return;
        RtCaptureFrameBundle candidate = RtCaptureFrameBundle.capture(
                RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION);
        if (!candidate.complete()) {
            if (RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION) {
                // A transient prepared snapshot may legitimately lag one render frame. Once a
                // terrain/image generation has been admitted, that lag must not blank or freeze
                // the already valid RT world. Revoke only when the persistent terrain closure is
                // absent or has changed; the next complete prepared snapshot will be published.
                boolean terrainStillMatches = candidate.terrainComplete()
                        && lastQueuedBundle != null
                        && candidate.sameTerrainContent(lastQueuedBundle);
                if (!compositionAuthorized || !terrainStillMatches) {
                    compositionAuthorized = false;
                    top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime
                            .readinessBlocked(true);
                }
            }
            return;
        }
        if (compositionAuthorized && candidate.sameTranslatableContent(lastQueuedBundle)) return;
        if (RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION) {
            // Dynamic prepared geometry (entities, particles, block entities) is a normal
            // per-frame update. It must not revoke a completed terrain admission; doing so turns
            // every moving entity into a full-screen BLOCK state. Only a new persistent terrain
            // or texture generation requires the bounded vanilla fallback window.
            boolean persistentTerrainChanged = lastQueuedBundle == null
                    || !candidate.sameTerrainContent(lastQueuedBundle);
            if (!compositionAuthorized || persistentTerrainChanged) {
                top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime
                        .readinessBlocked(true);
                compositionAuthorized = false;
            }
        }
        lastQueuedBundle = candidate;
        pendingBundle = candidate;
        schedule();
    }

    public static synchronized void reset() {
        epoch = epoch == Long.MAX_VALUE ? 1L : epoch + 1L;
        pendingBundle = null;
        pendingTranslation = null;
        lastQueuedBundle = null;
        pendingFrame = null;
        pendingPrimitiveBatch = FramePrimitiveBatch.empty();
        pendingPrimitivePublicationId = 0L;
        pendingPrimitiveSceneRevision = -1L;
        acceptedRevision = -1L;
        initialCompositionAuthorized = false;
        compositionAuthorized = false;
        sceneResetCount++;
        TRANSLATOR.reset();
        RtPreparedGeometryRuntime.reset();
        schedule();
    }

    public static synchronized void submitFrame(int width, int height, CameraState camera) {
        submitFrame(width, height, camera, EnvironmentState.neutral(), LightmapState.fullIntensity(),
                DistanceFogState.disabled(), DepthProjectionState.unknown(), 0L, 0L);
    }

    public static synchronized void submitFrame(
            int width, int height, CameraState camera, EnvironmentState environment,
            LightmapState lightmap, DistanceFogState fog, DepthProjectionState depthProjection,
            long levelEpoch, long revision) {
        if (!providerEnabled() || frameCoordinator == null) return;
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("frame dimensions must be positive");
        pendingFrame = new ProviderFrameInput(width, height, Objects.requireNonNull(camera),
                Objects.requireNonNull(environment), Objects.requireNonNull(lightmap),
                Objects.requireNonNull(fog), Objects.requireNonNull(depthProjection), levelEpoch, revision);
        // Final world-feature geometry contains moving entities and particles. Re-arm exactly one
        // capture for the next vanilla frame; the demand owner coalesces repeated frame offers.
        RtPreparedGeometryRuntime.requestCapture();
        schedule();
    }

    public static synchronized void rejectFrameInput(String detail) {
        LOGGER.warn("MCVulkanRT capture-first frame input rejected: {}", detail == null ? "unknown" : detail);
    }

    public static synchronized void closeProvider() {
        closing = true;
        schedule();
    }

    public static boolean closeProviderAndAwait(Duration timeout) {
        if (timeout == null || timeout.isNegative()) throw new IllegalArgumentException("invalid close timeout");
        long end = System.nanoTime() + timeout.toNanos();
        synchronized (RtRendererApiSceneRuntime.class) { closing = true; schedule(); }
        while (System.nanoTime() < end) {
            synchronized (RtRendererApiSceneRuntime.class) {
                if (handoff == null) return true;
            }
            Thread.yield();
        }
        return false;
    }

    private static synchronized void schedule() {
        if (scheduled) return;
        scheduled = true;
        EXECUTOR.execute(RtRendererApiSceneRuntime::drain);
    }

    private static void drain() {
        RtCaptureFrameBundle bundle;
        RtApiSceneTranslation translation;
        synchronized (RtRendererApiSceneRuntime.class) {
            scheduled = false;
            if (handoff == null) return;
            handoff.pump();
            acceptedRevision = Math.max(acceptedRevision, handoff.lastCompletedRevision());
            if (handoff.blocksTranslation()) {
                scheduleAfterDelay();
                return;
            }
            translation = pendingTranslation;
            if (translation == null) {
                bundle = pendingBundle;
                pendingBundle = null;
            } else {
                bundle = null;
            }
        }
        if (translation == null && bundle != null) {
            translation = TRANSLATOR.translate(bundle);
        }
        if (translation != null) {
            synchronized (RtRendererApiSceneRuntime.class) {
                if (translation.passed()) {
                    boolean needsSceneAdmission = translation.transaction().hasChanges();
                    RtRendererApiProviderHandoff.HandoffResult handoffResult = needsSceneAdmission
                            ? handoff.submit(translation)
                            : RtRendererApiProviderHandoff.HandoffResult.completed(
                                    translation.transaction().revision());
                    if (handoffResult.ownedByHandoff()) {
                        pendingTranslation = null;
                        pendingPrimitiveBatch = translation.primitiveBatch();
                        pendingPrimitivePublicationId = pendingPrimitiveBatch.isEmpty()
                                ? 0L : ++nextPrimitivePublicationId;
                        pendingPrimitiveSceneRevision = translation.transaction().revision();
                    } else {
                        pendingTranslation = translation;
                    }
                    if (handoffResult.state() == RtRendererApiProviderHandoff.State.BLOCKED) {
                        LOGGER.error("MCVulkanRT Provider scene blocked: {}", handoffResult.detail());
                    }
                } else {
                    pendingTranslation = null;
                    LOGGER.error("MCVulkanRT direct translation blocked: {}", translation.detail());
                }
            }
        }
        synchronized (RtRendererApiSceneRuntime.class) {
            if (handoff != null) {
                handoff.pump();
                acceptedRevision = Math.max(acceptedRevision, handoff.lastCompletedRevision());
                if (RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION
                        && pendingTranslation == null && pendingBundle == null
                        && pendingPrimitiveSceneRevision >= 0L
                        && acceptedRevision >= pendingPrimitiveSceneRevision) {
                    // Provider completion, not queue admission, is the display authorization.
                    top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime
                            .readinessBlocked(false);
                    initialCompositionAuthorized = true;
                    compositionAuthorized = true;
                }
                driveFrameLocked();
                if (closing && handoff.isDrained()) {
                    // The scene handoff being drained does not prove that the frame coordinator
                    // has no outstanding poll ticket or completed-frame lease.  Close that owner
                    // before releasing the Provider session; otherwise the final poll can leave
                    // one GPU lease attached to the renderer even though presentation reports
                    // its own ledger as balanced.
                    if (frameCoordinator != null) {
                        frameCoordinator.close();
                        frameCoordinator = null;
                    }
                    handoff.close();
                    handoff = null;
                    RtRendererApiSceneRuntime.class.notifyAll();
                } else if (pendingTranslation != null || pendingBundle != null
                        || pendingFrame != null || !handoff.isDrained()) {
                    EXECUTOR.schedule(RtRendererApiSceneRuntime::drain, 2L, TimeUnit.MILLISECONDS);
                    scheduled = true;
                }
            }
        }
    }

    private static void scheduleAfterDelay() {
        if (scheduled) return;
        scheduled = true;
        EXECUTOR.schedule(RtRendererApiSceneRuntime::drain, 2L, TimeUnit.MILLISECONDS);
    }

    private static void driveFrameLocked() {
        if (frameCoordinator == null || pendingFrame == null || acceptedRevision < 0L) return;
        if (RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION
                && !compositionAuthorized) return;
        frameCoordinator.maintenance();
        ProviderFrameInput input = pendingFrame;
        boolean primitiveReady = acceptedRevision >= pendingPrimitiveSceneRevision;
        FramePrimitiveBatch primitives = primitiveReady ? pendingPrimitiveBatch : FramePrimitiveBatch.empty();
        long publicationId = primitiveReady ? pendingPrimitivePublicationId : 0L;
        boolean owned = frameCoordinator.capture(input.width, input.height, input.camera,
                input.environment, input.lightmap, input.fog, acceptedRevision, sceneResetCount,
                RtFrameBlockReason.NONE, false, primitives, publicationId,
                input.levelEpoch, input.revision, input.depthProjection);
        if (owned) {
            pendingFrame = null;
            if (primitiveReady) {
                pendingPrimitiveBatch = FramePrimitiveBatch.empty();
                pendingPrimitivePublicationId = 0L;
                pendingPrimitiveSceneRevision = -1L;
            }
        }
    }

    private record ProviderFrameInput(
            int width, int height, CameraState camera, EnvironmentState environment,
            LightmapState lightmap, DistanceFogState fog, DepthProjectionState depthProjection,
            long levelEpoch, long revision) { }

    public record Diagnostics(
            long fullTranslations,
            long preparedOnlyTranslations,
            long fullTerrainMeshUpserts,
            long fullTerrainInstanceUpserts,
            long providerCompletionSamples,
            long providerCompletionP50Nanos,
            long providerCompletionP95Nanos,
            long providerCompletionMaxNanos,
            long acceptedRevision,
            long sceneResetCount) { }
}
