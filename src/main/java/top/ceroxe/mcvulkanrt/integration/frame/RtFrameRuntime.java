package top.ceroxe.mcvulkanrt.integration.frame;

import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTakeoverState;
import top.ceroxe.mcvulkanrt.integration.scene.RtTakeoverHud;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentMapper;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentSnapshot;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameLightmapCompiler;
import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.LightmapState;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Process publication point from the vanilla extraction boundary to the G9 owner. */
public final class RtFrameRuntime {
    private static final Object LIFECYCLE_LOCK = new Object();
    private static final AtomicReference<RtFrameCoordinator> ACTIVE = new AtomicReference<>();
    private static final AtomicReference<StagedFrame> STAGED = new AtomicReference<>();
    private static final RtFrameLightmapCompiler LIGHTMAPS = new RtFrameLightmapCompiler();

    private RtFrameRuntime() {
    }

    public static void install(RtFrameGateway gateway) {
        install(gateway, RtFrameLeaseSink.unavailable());
    }

    public static void install(RtFrameGateway gateway, RtFrameLeaseSink leaseSink) {
        RtFrameCoordinator coordinator = new RtFrameCoordinator(gateway, leaseSink);
        synchronized (LIFECYCLE_LOCK) {
            if (ACTIVE.getAcquire() != null || STAGED.getAcquire() != null) {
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
            StagedFrame staged = new StagedFrame(
                    Thread.currentThread().threadId(), environmentRevision,
                    width, height, camera, environment, LightmapState.fullIntensity(), fog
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

    private static void stageMapped(RtFrameEnvironmentMapper.Mapped mapped) {
        RtFrameCoordinator coordinator = ACTIVE.getAcquire();
        if (coordinator == null) return;
        try {
            StagedFrame staged = new StagedFrame(
                    Thread.currentThread().threadId(), mapped.revision(),
                    mapped.width(), mapped.height(), mapped.camera(), mapped.environment(),
                    mapped.lightmap(), mapped.fog()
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
        final StagedFrame staged;
        synchronized (LIFECYCLE_LOCK) {
            coordinator = ACTIVE.getAcquire();
            staged = STAGED.getAndSet(null);
        }
        if (coordinator == null || staged == null) return;
        try {
            if (staged.ownerThreadId != Thread.currentThread().threadId()) {
                coordinator.recordCaptureAborted();
                throw new IllegalStateException("staged Minecraft frame crossed render-thread ownership");
            }
            coordinator.recordCaptureCommitted();
            long acceptedSceneRevision = McAuthorityObservers.acceptedSceneRevision();
            long acceptedEnvironmentRevision =
                    McAuthorityObservers.acceptedDynamicEnvironmentRevision();
            boolean upstreamFailed = McAuthorityObservers.frameGateFailed();
            boolean semanticBlocked = McAuthorityObservers.frameSemanticBlocked();
            RtPresentationRuntime.semanticBlocked(semanticBlocked);
            if (acceptedSceneRevision < 0L) {
                if (upstreamFailed) {
                    throw new IllegalStateException("upstream scene gate failed before frame admission");
                }
                return;
            }
            if (acceptedEnvironmentRevision != staged.environmentRevision) {
                RtPresentationRuntime.semanticBlocked(true);
                coordinator.capture(
                        staged.width, staged.height, staged.camera, staged.environment,
                        staged.lightmap, staged.fog,
                        acceptedSceneRevision,
                        McAuthorityObservers.acceptedSceneResetCount(),
                        true,
                        upstreamFailed
                );
                return;
            }
            coordinator.capture(
                    staged.width, staged.height, staged.camera, staged.environment,
                    staged.lightmap, staged.fog,
                    acceptedSceneRevision,
                    McAuthorityObservers.acceptedSceneResetCount(),
                    semanticBlocked,
                    upstreamFailed
            );
        } catch (Throwable failure) {
            coordinator.recordExternalFailure(failure);
        } finally {
            RtFrameReporter.reportAfterCapture(coordinator);
        }
    }

    /** Discards a camera half-frame when Minecraft never reaches world feature submission. */
    public static void abortStaged() {
        final RtFrameCoordinator coordinator;
        final StagedFrame staged;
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
        final StagedFrame staged;
        synchronized (LIFECYCLE_LOCK) {
            coordinator = ACTIVE.getAndSet(null);
            staged = STAGED.getAndSet(null);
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

    private record StagedFrame(
            long ownerThreadId,
            long environmentRevision,
            int width,
            int height,
            CameraState camera,
            EnvironmentState environment,
            LightmapState lightmap,
            DistanceFogState fog
    ) {
        private StagedFrame {
            if (ownerThreadId <= 0L || environmentRevision <= 0L
                    || width <= 0 || height <= 0) {
                throw new IllegalArgumentException("staged frame identity and extent must be positive");
            }
            Objects.requireNonNull(camera, "camera");
            Objects.requireNonNull(environment, "environment");
            Objects.requireNonNull(lightmap, "lightmap");
            Objects.requireNonNull(fog, "fog");
        }
    }
}
