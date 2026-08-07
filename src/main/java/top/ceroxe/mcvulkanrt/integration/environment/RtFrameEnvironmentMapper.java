package top.ceroxe.mcvulkanrt.integration.environment;

import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.DepthProjectionState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.LightmapState;

/** Converts one complete G11 snapshot into the public frame contract without reading Minecraft again. */
public final class RtFrameEnvironmentMapper {
    private RtFrameEnvironmentMapper() {
    }

    public static Mapped map(
            RtFrameEnvironmentSnapshot snapshot,
            RtFrameLightmapCompiler lightmaps
    ) {
        RtFrameEnvironmentSnapshot.Camera camera = snapshot.camera();
        float tanHalfFovY = (float) Math.tan(Math.toRadians(camera.verticalFovDegrees()) * 0.5D);
        CameraState cameraState = CameraState.explicitBasis(
                        camera.positionX(), camera.positionY(), camera.positionZ())
                .forward(camera.forwardX(), camera.forwardY(), camera.forwardZ())
                .right(camera.rightX(), camera.rightY(), camera.rightZ())
                .up(camera.upX(), camera.upY(), camera.upZ())
                .projectionTangents(tanHalfFovY
                        * ((float) camera.viewportWidth() / camera.viewportHeight()), tanHalfFovY)
                .build();
        RtFrameEnvironmentSnapshot.Fog sourceFog = snapshot.fog();
        DepthProjectionState depthProjection = DepthProjectionState.vulkanPerspective(
                0.05F, sourceFog.depthFar()
        );
        DistanceFogState fog = DistanceFogState.builder()
                .color(clamp01(sourceFog.colorRed()), clamp01(sourceFog.colorGreen()),
                        clamp01(sourceFog.colorBlue()))
                .opacity(clamp01(sourceFog.colorAlpha()))
                .sphericalRange(sourceFog.environmentalStart(), sourceFog.environmentalEnd())
                .cylindricalRange(sourceFog.renderDistanceStart(), sourceFog.renderDistanceEnd())
                .build();
        RtFrameEnvironmentSnapshot.Sky sky = snapshot.sky();
        float sunX = (float) Math.sin(sky.sunAngle());
        float sunY = (float) Math.cos(sky.sunAngle());
        float skyRed = srgbToLinear(sky.skyColor() >>> 16 & 0xff);
        float skyGreen = srgbToLinear(sky.skyColor() >>> 8 & 0xff);
        float skyBlue = srgbToLinear(sky.skyColor() & 0xff);
        EnvironmentState environment = EnvironmentState.builder()
                .skyRadiance(skyRed, skyGreen, skyBlue)
                .ambientIntensity(1.0F)
                .sunDirection(sunX, sunY, 0.0F)
                .sunRadiance(1.0F, 1.0F, 1.0F)
                .sunIntensity(Math.max(0.0F, sunY) * Math.max(0.0F, sky.rainBrightness()))
                .cameraMedium(cameraMedium(camera.mediumOrdinal()))
                .build();
        LightmapState lightmap = lightmaps.compile(snapshot.revision(), snapshot.lightmap());
        return new Mapped(
                snapshot.levelEpoch(), snapshot.revision(),
                camera.viewportWidth(), camera.viewportHeight(),
                cameraState, environment, lightmap, fog, depthProjection
        );
    }

    private static EnvironmentState.Medium cameraMedium(int fogTypeOrdinal) {
        // FogType order is LAVA, WATER, POWDER_SNOW, ATMOSPHERIC, NONE. Distance fog owns
        // attenuation; Medium owns the categorical refractive boundary without double-fogging.
        if (fogTypeOrdinal == 1) {
            return EnvironmentState.Medium.builder().density(1.0F)
                    .indexOfRefraction(1.333F).build();
        }
        if (fogTypeOrdinal == 0 || fogTypeOrdinal == 2) {
            return EnvironmentState.Medium.builder().density(1.0F).build();
        }
        return EnvironmentState.Medium.vacuum();
    }

    private static float srgbToLinear(int channel) {
        float srgb = channel / 255.0F;
        return srgb <= 0.04045F ? srgb / 12.92F
                : (float) Math.pow((srgb + 0.055F) / 1.055F, 2.4D);
    }

    private static float clamp01(float value) { return Math.max(0.0F, Math.min(1.0F, value)); }

    public record Mapped(
            long levelEpoch,
            long revision,
            int width,
            int height,
            CameraState camera,
            EnvironmentState environment,
            LightmapState lightmap,
            DistanceFogState fog,
            DepthProjectionState depthProjection
    ) {
    }
}
