package top.ceroxe.mcvulkanrt.integration.environment;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** Maps Minecraft's completed extraction into one host-owned G11 environment transaction. */
public final class MinecraftFrameEnvironmentAdapter {
    private MinecraftFrameEnvironmentAdapter() {
    }

    public static RtFrameEnvironmentSnapshot capture(
            GameRenderState game,
            DeltaTracker deltaTracker,
            Camera camera,
            int viewportWidth,
            int viewportHeight
    ) {
        LevelRenderState level = game.levelRenderState;
        CameraRenderState cameraState = level.cameraRenderState;
        if (!cameraState.initialized) return null;
        float verticalFovDegrees = camera.getFov();
        // Camera initialization precedes the first valid projection by one transition frame.
        if (!Float.isFinite(verticalFovDegrees)
                || verticalFovDegrees <= 0.0f || verticalFovDegrees >= 180.0f) return null;

        RtFrameEnvironmentCapture capture = McAuthorityObservers.beginFrameEnvironmentCapture();
        if (capture == null) {
            McAuthorityObservers.reportFrameEnvironmentAfterCapture();
            return null;
        }
        try {
            writeCamera(
                    capture, level, deltaTracker, camera, cameraState,
                    viewportWidth, viewportHeight, verticalFovDegrees
            );
            writeFog(capture, cameraState);
            writeLightmap(capture, game.lightmapRenderState);
            writeSky(capture, level);
            writeWeather(capture, level.weatherRenderState);
            long revision = capture.revision();
            long levelEpoch = capture.levelEpoch();
            Vec3 position = camera.position();
            if (!capture.commit()) return null;
            McAuthorityObservers.bindDynamicFrameEnvironment(
                    revision, levelEpoch, position.x(), position.y(), position.z()
            );
            McAuthorityObservers.reportFrameEnvironmentAfterCapture();
            RtFrameEnvironmentSnapshot snapshot = McAuthorityObservers.latestFrameEnvironmentSnapshot();
            return snapshot != null && snapshot.revision() == revision ? snapshot : null;
        } catch (Throwable failure) {
            // Diagnostics must fail closed without taking Minecraft's vanilla extraction down.
            McAuthorityObservers.markFrameEnvironmentFailure(failure);
            return null;
        } finally {
            capture.abortIfOpen();
        }
    }

    private static void writeCamera(
            RtFrameEnvironmentCapture capture,
            LevelRenderState level,
            DeltaTracker deltaTracker,
            Camera camera,
            CameraRenderState cameraState,
            int viewportWidth,
            int viewportHeight,
            float verticalFovDegrees
    ) {
        Vec3 position = camera.position();
        Vector3fc forward = camera.forwardVector();
        Vector3fc left = camera.leftVector();
        Vector3fc up = camera.upVector();
        capture.camera(
                viewportWidth, viewportHeight, level.gameTime,
                deltaTracker.getGameTimeDeltaPartialTick(false),
                position.x(), position.y(), position.z(),
                forward.x(), forward.y(), forward.z(),
                -left.x(), -left.y(), -left.z(),
                up.x(), up.y(), up.z(),
                verticalFovDegrees, camera.getFluidInCamera().ordinal(),
                cameraState.xRot, cameraState.yRot,
                cameraState.initialized, cameraState.isPanoramicMode
        );
    }

    private static void writeFog(RtFrameEnvironmentCapture capture, CameraRenderState camera) {
        FogData fog = camera.fogData;
        capture.fog(
                camera.fogType.ordinal(),
                fog.color.x(), fog.color.y(), fog.color.z(), fog.color.w(),
                fog.environmentalStart, fog.environmentalEnd,
                fog.renderDistanceStart, fog.renderDistanceEnd,
                fog.skyEnd, fog.cloudEnd, camera.hudFov, camera.depthFar
        );
    }

    private static void writeLightmap(
            RtFrameEnvironmentCapture capture,
            LightmapRenderState lightmap
    ) {
        Vector3fc blockTint = lightmap.blockLightTint;
        Vector3fc skyColor = lightmap.skyLightColor;
        Vector3fc ambient = lightmap.ambientColor;
        Vector3fc nightVision = lightmap.nightVisionColor;
        capture.lightmap(
                lightmap.needsUpdate, lightmap.blockFactor,
                blockTint.x(), blockTint.y(), blockTint.z(),
                lightmap.skyFactor, skyColor.x(), skyColor.y(), skyColor.z(),
                ambient.x(), ambient.y(), ambient.z(),
                lightmap.brightness, lightmap.darknessEffectScale,
                lightmap.nightVisionEffectIntensity,
                nightVision.x(), nightVision.y(), nightVision.z(),
                lightmap.bossOverlayWorldDarkening
        );
    }

    private static void writeSky(RtFrameEnvironmentCapture capture, LevelRenderState level) {
        SkyRenderState sky = level.skyRenderState;
        capture.sky(
                sky.skybox.ordinal(), sky.shouldRenderDarkDisc,
                sky.sunAngle, sky.moonAngle, sky.starAngle,
                sky.rainBrightness, sky.starBrightness,
                sky.sunriseAndSunsetColor, sky.moonPhase.ordinal(), sky.skyColor,
                sky.endFlashIntensity, sky.endFlashXAngle, sky.endFlashYAngle,
                level.cloudColor, level.cloudHeight
        );
    }

    private static void writeWeather(
            RtFrameEnvironmentCapture capture,
            WeatherRenderState weather
    ) {
        capture.weather(
                weather.intensity, weather.radius,
                weather.rainColumns.size(), weather.snowColumns.size()
        );
    }
}
