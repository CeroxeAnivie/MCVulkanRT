package top.ceroxe.mcvulkanrt.integration.frame;

import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTakeoverState;
import top.ceroxe.mcvulkanrt.integration.scene.RtTakeoverHud;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime;
import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.EnvironmentState;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Process publication point from the vanilla extraction boundary to the G9 owner. */
public final class RtFrameRuntime {
    private static final AtomicReference<RtFrameCoordinator> ACTIVE = new AtomicReference<>();

    private RtFrameRuntime() {
    }

    public static void install(RtFrameGateway gateway) {
        install(gateway, RtFrameLeaseSink.unavailable());
    }

    public static void install(RtFrameGateway gateway, RtFrameLeaseSink leaseSink) {
        RtFrameCoordinator coordinator = new RtFrameCoordinator(gateway, leaseSink);
        if (!ACTIVE.compareAndSet(null, coordinator)) {
            coordinator.close();
            throw new IllegalStateException("G9 frame runtime was installed twice");
        }
        try {
            RtTakeoverHud.activateFrameOwner();
        } catch (Throwable failure) {
            ACTIVE.compareAndSet(coordinator, null);
            coordinator.close();
            throw failure;
        }
        RtFrameReporter.reportInstalled(coordinator.snapshot());
    }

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
        RtFrameCoordinator coordinator = ACTIVE.getAcquire();
        if (coordinator == null) return;
        try {
            long acceptedSceneRevision = McAuthorityObservers.acceptedSceneRevision();
            boolean upstreamFailed = McAuthorityObservers.frameGateFailed();
            boolean semanticBlocked = McAuthorityObservers.frameSemanticBlocked();
            RtPresentationRuntime.semanticBlocked(semanticBlocked);
            if (acceptedSceneRevision < 0L) {
                if (upstreamFailed) {
                    coordinator.recordExternalFailure(
                            new IllegalStateException("upstream scene gate failed before frame admission")
                    );
                    RtFrameReporter.reportAfterCapture(coordinator);
                }
                return;
            }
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
            coordinator.capture(
                    width, height, camera, environment, fog,
                    acceptedSceneRevision,
                    McAuthorityObservers.acceptedSceneResetCount(),
                    semanticBlocked,
                    upstreamFailed
            );
            RtFrameReporter.reportAfterCapture(coordinator);
        } catch (Throwable failure) {
            coordinator.recordExternalFailure(failure);
            RtFrameReporter.reportAfterCapture(coordinator);
        }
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
        RtFrameCoordinator coordinator = ACTIVE.getAndSet(null);
        if (coordinator == null) return;
        try {
            coordinator.close();
            RtFrameReporter.reportFinal(coordinator.snapshot());
            RtTakeoverHud.publishFrame(coordinator.hasFailed()
                    ? RtSceneTakeoverState.FAILED : RtSceneTakeoverState.HOST_ONLY);
        } finally {
            RtTakeoverHud.deactivateFrameOwner();
        }
    }
}
