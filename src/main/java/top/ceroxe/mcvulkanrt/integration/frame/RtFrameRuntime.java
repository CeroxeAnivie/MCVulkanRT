package top.ceroxe.mcvulkanrt.integration.frame;

import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTakeoverState;
import top.ceroxe.mcvulkanrt.integration.scene.RtTakeoverHud;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime;
import top.ceroxe.mcvulkanrt.integration.release.RtReplacementReadinessSnapshot;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtFramePrimitivePublication;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentMapper;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentSnapshot;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameLightmapCompiler;
import top.ceroxe.mcvulkanrt.integration.environment.RtFinalProjectionTranslator;
import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.DepthProjectionState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.LightmapState;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.joml.Matrix4fc;

/** Process publication point from the vanilla extraction boundary to the G9 owner. */
public final class RtFrameRuntime {
    private static final Object LIFECYCLE_LOCK = new Object();
    private static final AtomicReference<RtFrameCoordinator> ACTIVE = new AtomicReference<>();
    private static final AtomicReference<RtFrameHandoffFrame> STAGED = new AtomicReference<>();
    private static final RtFrameHandoffBuffer HANDOFF = new RtFrameHandoffBuffer();
    private static final RtFrameLightmapCompiler LIGHTMAPS = new RtFrameLightmapCompiler();

    private RtFrameRuntime() {
    }

    public static void install(RtFrameGateway gateway) {
        install(gateway, RtFrameLeaseSink.unavailable());
    }

    public static void install(RtFrameGateway gateway, RtFrameLeaseSink leaseSink) {
        RtFrameCoordinator coordinator = new RtFrameCoordinator(
                gateway, leaseSink,
                new RtFramePrimitiveCommitSink() {
                    @Override public void submitted(long publicationId) {
                        McAuthorityObservers.framePrimitiveSubmitted(publicationId);
                    }

                    @Override public void discarded(long publicationId) {
                        McAuthorityObservers.framePrimitiveDiscarded(publicationId);
                    }
                },
                RtFrameCoordinator.DEFAULT_LEDGER_CAPACITY
        );
        synchronized (LIFECYCLE_LOCK) {
            if (ACTIVE.getAcquire() != null || STAGED.getAcquire() != null
                    || HANDOFF.snapshot().size() != 0) {
                coordinator.close();
                throw new IllegalStateException("G9 frame runtime was installed twice or retained a half-frame");
            }
            ACTIVE.setRelease(coordinator);
        }
        try {
            RtTakeoverHud.activateFrameOwner();
        } catch (Throwable failure) {
            synchronized (LIFECYCLE_LOCK) {
                ACTIVE.compareAndSet(coordinator, null);
            }
            coordinator.close();
            throw failure;
        }
        RtFrameReporter.reportInstalled(coordinator.snapshot());
    }

    /**
     * Freezes the camera/environment half of one Minecraft render frame.
     *
     * <p>Minecraft extracts camera state before {@code LevelRenderer.submitFeatures} emits the
     * final entity, block-entity and transient semantics. Submitting here would permanently make
     * G9 observe a different logical frame from G11. The matching render-thread commit therefore
     * happens only after world feature submission has returned.</p>
     */
    public static void stage(
            long environmentRevision,
            int width,
            int height,
            double x,
            double y,
            double z,
            float forwardX,
            float forwardY,
            float forwardZ,
            float rightX,
            float rightY,
            float rightZ,
            float upX,
            float upY,
            float upZ,
            float verticalFovDegrees,
            float fogRed,
            float fogGreen,
            float fogBlue,
            float fogOpacity,
            float sphericalFogStart,
            float sphericalFogEnd,
            float cylindricalFogStart,
            float cylindricalFogEnd,
            int skyColorArgb,
            float sunAngleRadians,
            float rainBrightness
    ) {
        RtFrameCoordinator coordinator = ACTIVE.getAcquire();
        if (coordinator == null) return;
        try {
            float tanHalfFovY = (float) Math.tan(Math.toRadians(verticalFovDegrees) * 0.5D);
            CameraState camera = CameraState.explicitBasis(x, y, z)
                    .forward(forwardX, forwardY, forwardZ)
                    .right(rightX, rightY, rightZ)
                    .up(upX, upY, upZ)
                    .projectionTangents(tanHalfFovY * ((float) width / height), tanHalfFovY)
                    .build();
            DistanceFogState fog = DistanceFogState.builder()
                    .color(fogRed, fogGreen, fogBlue)
                    .opacity(fogOpacity)
                    .sphericalRange(sphericalFogStart, sphericalFogEnd)
                    .cylindricalRange(cylindricalFogStart, cylindricalFogEnd)
                    .build();
            float skyRed = srgbToLinear((skyColorArgb >>> 16) & 0xff);
            float skyGreen = srgbToLinear((skyColorArgb >>> 8) & 0xff);
            float skyBlue = srgbToLinear(skyColorArgb & 0xff);
            float sunX = (float) Math.sin(sunAngleRadians);
            float sunY = (float) Math.cos(sunAngleRadians);
            EnvironmentState environment = EnvironmentState.builder()
                    .skyRadiance(skyRed, skyGreen, skyBlue)
                    .ambientIntensity(1.0F)
                    .sunDirection(sunX, sunY, 0.0F)
                    .sunRadiance(1.0F, 1.0F, 1.0F)
                    .sunIntensity(Math.max(0.0F, sunY) * rainBrightness)
                    .build();
            RtFrameHandoffFrame staged = new RtFrameHandoffFrame(
                    Thread.currentThread().threadId(), 1L, environmentRevision,
                    width, height, camera, environment, LightmapState.fullIntensity(), fog,
                    DepthProjectionState.unknown()
            );
            synchronized (LIFECYCLE_LOCK) {
                if (ACTIVE.getAcquire() != coordinator) return;
                if (!STAGED.compareAndSet(null, staged)) {
                    coordinator.recordExternalFailure(
                            new IllegalStateException("a Minecraft frame was staged before its predecessor closed")
                    );
                    RtFrameReporter.reportAfterCapture(coordinator);
                    return;
                }
                coordinator.recordCaptureStaged();
            }
        } catch (Throwable failure) {
            coordinator.recordExternalFailure(failure);
            RtFrameReporter.reportAfterCapture(coordinator);
        }
    }

    public static void stage(RtFrameEnvironmentSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        RtFrameEnvironmentMapper.Mapped mapped = RtFrameEnvironmentMapper.map(snapshot, LIGHTMAPS);
        stageMapped(mapped);
    }

    /**
     * Replaces the extracted camera with the final vanilla level projection when it is losslessly
     * representable by the public camera contract.  A non-rigid projection is rejected before G9
     * sees the frame; silently using the pre-bob camera would produce a visually false takeover.
     */
    public static void refineStagedCamera(
            Matrix4fc baseProjection,
            Matrix4fc finalProjection,
            Matrix4fc baseViewRotation
    ) {
        final RtFrameCoordinator coordinator = ACTIVE.getAcquire();
        if (coordinator == null) return;
        RtFrameHandoffFrame staged;
        synchronized (LIFECYCLE_LOCK) {
            if (ACTIVE.getAcquire() != coordinator) return;
            staged = STAGED.getAcquire();
            if (staged == null) return;
            if (staged.ownerThreadId() != Thread.currentThread().threadId()) {
                STAGED.compareAndSet(staged, null);
                coordinator.recordCaptureAborted();
                coordinator.recordExternalFailure(new IllegalStateException(
                        "final projection refinement crossed render-thread ownership"));
                RtFrameReporter.reportAfterCapture(coordinator);
                return;
            }
            RtFinalProjectionTranslator.Result result = RtFinalProjectionTranslator.translate(
                    staged.camera(), baseProjection, finalProjection, baseViewRotation
            );
            if (!result.accepted()) {
                STAGED.compareAndSet(staged, null);
                coordinator.recordCaptureAborted();
                coordinator.recordProjectionBlocked(result.blocker());
                RtFrameReporter.reportAfterCapture(coordinator);
                return;
            }
            STAGED.compareAndSet(staged, new RtFrameHandoffFrame(
                    staged.ownerThreadId(), staged.environmentLevelEpoch(), staged.environmentRevision(),
                    staged.width(), staged.height(), result.camera(), staged.environment(),
                    staged.lightmap(), staged.fog(), staged.depthProjection()
            ));
        }
    }

    private static void stageMapped(RtFrameEnvironmentMapper.Mapped mapped) {
        RtFrameCoordinator coordinator = ACTIVE.getAcquire();
        if (coordinator == null) return;
        try {
            RtFrameHandoffFrame staged = new RtFrameHandoffFrame(
                    Thread.currentThread().threadId(), mapped.levelEpoch(), mapped.revision(),
                    mapped.width(), mapped.height(), mapped.camera(), mapped.environment(),
                    mapped.lightmap(), mapped.fog(), mapped.depthProjection()
            );
            synchronized (LIFECYCLE_LOCK) {
                if (ACTIVE.getAcquire() != coordinator) return;
                if (!STAGED.compareAndSet(null, staged)) {
                    coordinator.recordExternalFailure(new IllegalStateException(
                            "a Minecraft frame was staged before its predecessor closed"));
                    RtFrameReporter.reportAfterCapture(coordinator);
                    return;
                }
                coordinator.recordCaptureStaged();
            }
        } catch (Throwable failure) {
            coordinator.recordExternalFailure(failure);
            RtFrameReporter.reportAfterCapture(coordinator);
        }
    }

    /** Commits exactly the camera/environment state paired with this frame's world submissions. */
    public static void commitStaged() {
        final RtFrameCoordinator coordinator;
        final RtFrameHandoffFrame staged;
        synchronized (LIFECYCLE_LOCK) {
            coordinator = ACTIVE.getAcquire();
            staged = STAGED.getAndSet(null);
        }
        if (coordinator == null || staged == null) return;
        try {
            if (staged.ownerThreadId() != Thread.currentThread().threadId()) {
                coordinator.recordCaptureAborted();
                throw new IllegalStateException("staged Minecraft frame crossed render-thread ownership");
            }
            coordinator.recordCaptureCommitted();
            long acceptedSceneRevision = McAuthorityObservers.acceptedSceneRevision();
            long acceptedEnvironmentLevelEpoch =
                    McAuthorityObservers.acceptedDynamicEnvironmentLevelEpoch();
            long acceptedEnvironmentRevision =
                    McAuthorityObservers.acceptedDynamicEnvironmentRevision();
            boolean upstreamFailed = McAuthorityObservers.frameGateFailed();
            boolean semanticBlocked = McAuthorityObservers.frameSemanticBlocked();
            RtReplacementReadinessSnapshot readiness =
                    McAuthorityObservers.replacementReadinessSnapshot();
            boolean replacementReady = readiness != null && readiness.ready()
                    && acceptedSceneRevision >= 0L;
            RtFrameBlockReason blockReason = semanticBlocked
                    ? RtFrameBlockReason.SEMANTIC
                    : replacementReady ? RtFrameBlockReason.NONE
                    : RtFrameBlockReason.REPLACEMENT_WARMUP;
            RtPresentationRuntime.readinessBlocked(blockReason != RtFrameBlockReason.NONE);
            final RtFrameHandoffFrame handoff;
            final RtFrameHandoffBuffer.Snapshot handoffSnapshot;
            synchronized (LIFECYCLE_LOCK) {
                if (ACTIVE.getAcquire() != coordinator) return;
                HANDOFF.offer(staged);
                handoff = acceptedEnvironmentRevision <= 0L ? null
                        : HANDOFF.exact(
                                acceptedEnvironmentLevelEpoch, acceptedEnvironmentRevision
                        );
                if (handoff != null) {
                    HANDOFF.discardBefore(
                            acceptedEnvironmentLevelEpoch, acceptedEnvironmentRevision
                    );
                }
                handoffSnapshot = HANDOFF.snapshot();
            }
            coordinator.observeDynamicHandoff(
                    staged.environmentLevelEpoch(), staged.environmentRevision(),
                    acceptedEnvironmentLevelEpoch, acceptedEnvironmentRevision,
                    handoffSnapshot
            );
            if (acceptedSceneRevision < 0L) {
                if (upstreamFailed) {
                    throw new IllegalStateException("upstream scene gate failed before frame admission");
                }
                return;
            }
            if (blockReason != RtFrameBlockReason.NONE) {
                RtFrameHandoffFrame blockedFrame = handoff == null ? staged : handoff;
                coordinator.capture(
                        blockedFrame.width(), blockedFrame.height(), blockedFrame.camera(),
                        blockedFrame.environment(), blockedFrame.lightmap(), blockedFrame.fog(),
                        acceptedSceneRevision,
                        McAuthorityObservers.acceptedSceneResetCount(),
                        blockReason, upstreamFailed,
                        acceptedEnvironmentLevelEpoch, acceptedEnvironmentRevision
                );
                return;
            }
            if (handoff == null) {
                RtPresentationRuntime.semanticBlocked(true);
                coordinator.capture(
                        staged.width(), staged.height(), staged.camera(), staged.environment(),
                        staged.lightmap(), staged.fog(),
                        acceptedSceneRevision,
                        McAuthorityObservers.acceptedSceneResetCount(),
                        RtFrameBlockReason.DYNAMIC_HANDOFF,
                        upstreamFailed,
                        acceptedEnvironmentLevelEpoch, acceptedEnvironmentRevision
                );
                return;
            }
            if (coordinator.ownsDynamicEnvironment(
                    acceptedEnvironmentLevelEpoch, acceptedEnvironmentRevision
            )) {
                coordinator.capture(
                        handoff.width(), handoff.height(), handoff.camera(), handoff.environment(),
                        handoff.lightmap(), handoff.fog(), acceptedSceneRevision,
                        McAuthorityObservers.acceptedSceneResetCount(), RtFrameBlockReason.NONE,
                        upstreamFailed,
                        acceptedEnvironmentLevelEpoch, acceptedEnvironmentRevision
                );
                return;
            }
            RtFramePrimitivePublication primitivePublication =
                    McAuthorityObservers.framePrimitivePublication(acceptedEnvironmentRevision);
            if (primitivePublication == null) {
                RtPresentationRuntime.semanticBlocked(true);
                coordinator.capture(
                        handoff.width(), handoff.height(), handoff.camera(), handoff.environment(),
                        handoff.lightmap(), handoff.fog(),
                        acceptedSceneRevision,
                        McAuthorityObservers.acceptedSceneResetCount(),
                        RtFrameBlockReason.DYNAMIC_HANDOFF,
                        upstreamFailed,
                        acceptedEnvironmentLevelEpoch, acceptedEnvironmentRevision
                );
                return;
            }
            boolean transferred = coordinator.capture(
                    handoff.width(), handoff.height(), handoff.camera(), handoff.environment(),
                    handoff.lightmap(), handoff.fog(),
                    acceptedSceneRevision,
                    McAuthorityObservers.acceptedSceneResetCount(),
                    blockReason,
                    upstreamFailed,
                    primitivePublication.batch(),
                    primitivePublication.publicationId(),
                    acceptedEnvironmentLevelEpoch, acceptedEnvironmentRevision,
                    handoff.depthProjection()
            );
            if (!transferred) {
                McAuthorityObservers.framePrimitiveDiscarded(
                        primitivePublication.publicationId()
                );
            }
        } catch (Throwable failure) {
            coordinator.recordExternalFailure(failure);
        } finally {
            RtFrameReporter.reportAfterCapture(coordinator);
        }
    }

    /** Discards a camera half-frame when Minecraft never reaches world feature submission. */
    public static void abortStaged() {
        final RtFrameCoordinator coordinator;
        final RtFrameHandoffFrame staged;
        synchronized (LIFECYCLE_LOCK) {
            coordinator = ACTIVE.getAcquire();
            staged = STAGED.getAndSet(null);
        }
        if (coordinator == null || staged == null) return;
        coordinator.recordCaptureAborted();
        RtFrameReporter.reportAfterCapture(coordinator);
    }

    /** Compatibility entry used by direct G9 tests that do not model Minecraft submit phases. */
    public static void capture(
            int width,
            int height,
            double x,
            double y,
            double z,
            float forwardX,
            float forwardY,
            float forwardZ,
            float rightX,
            float rightY,
            float rightZ,
            float upX,
            float upY,
            float upZ,
            float verticalFovDegrees,
            float fogRed,
            float fogGreen,
            float fogBlue,
            float fogOpacity,
            float sphericalFogStart,
            float sphericalFogEnd,
            float cylindricalFogStart,
            float cylindricalFogEnd,
            int skyColorArgb,
            float sunAngleRadians,
            float rainBrightness
    ) {
        stage(1L, width, height, x, y, z, forwardX, forwardY, forwardZ,
                rightX, rightY, rightZ, upX, upY, upZ, verticalFovDegrees,
                fogRed, fogGreen, fogBlue, fogOpacity, sphericalFogStart,
                sphericalFogEnd, cylindricalFogStart, cylindricalFogEnd,
                skyColorArgb, sunAngleRadians, rainBrightness);
        commitStaged();
    }

    private static float srgbToLinear(int channel) {
        float srgb = channel / 255.0F;
        return srgb <= 0.04045F ? srgb / 12.92F
                : (float) Math.pow((srgb + 0.055F) / 1.055F, 2.4D);
    }

    public static RtFrameGateSnapshot snapshot() {
        RtFrameCoordinator coordinator = ACTIVE.getAcquire();
        return coordinator == null ? null : coordinator.snapshot();
    }

    public static void close() {
        final RtFrameCoordinator coordinator;
        final RtFrameHandoffFrame staged;
        synchronized (LIFECYCLE_LOCK) {
            coordinator = ACTIVE.getAndSet(null);
            staged = STAGED.getAndSet(null);
            HANDOFF.clear();
        }
        LIGHTMAPS.reset();
        if (coordinator == null) return;
        try {
            if (staged != null) coordinator.recordCaptureAborted();
            coordinator.close();
            RtFrameReporter.reportFinal(coordinator.snapshot());
            RtTakeoverHud.publishFrame(coordinator.hasFailed()
                    ? RtSceneTakeoverState.FAILED : RtSceneTakeoverState.HOST_ONLY);
        } finally {
            RtTakeoverHud.deactivateFrameOwner();
        }
    }

}
