package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.CloudStatus;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.world.level.dimension.DimensionType;
import org.joml.Vector4fc;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.MinecraftEnvironmentSceneAdapter;
import top.ceroxe.mcvulkanrt.renderer.MinecraftSkySceneAdapter;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameEnvironment;
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapLut;
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapState;
import top.ceroxe.mcvulkanrt.renderer.api.LightmapState;
import top.ceroxe.mcvulkanrt.renderer.api.DistanceFogState;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Owns conversion of vanilla lightmap, sky, fog and weather state into renderer facts. */
final class RenderFrameEnvironmentOwner {
    private final RenderObservationDispatch dispatch;
    private final RenderDynamicObservationOwner dynamic;
    private final AtomicLong lightmapRevisions = new AtomicLong();
    private final AtomicReference<LightmapState> latestLightmap = new AtomicReference<>();
    private final AtomicReference<DistanceFogState> latestFog = new AtomicReference<>();

    RenderFrameEnvironmentOwner(RenderObservationDispatch dispatch, RenderDynamicObservationOwner dynamic) {
        this.dispatch = Objects.requireNonNull(dispatch, "dispatch");
        this.dynamic = Objects.requireNonNull(dynamic, "dynamic");
    }

    void lightmap(LightmapRenderState state) {
        if (state == null
                || state.blockLightTint == null
                || state.skyLightColor == null
                || state.ambientColor == null
                || state.nightVisionColor == null) {
            return;
        }
        VanillaLightmapState snapshot = new VanillaLightmapState(
                lightmapRevisions.incrementAndGet(),
                state.skyFactor,
                state.blockFactor,
                state.nightVisionEffectIntensity,
                state.darknessEffectScale,
                state.bossOverlayWorldDarkening,
                state.brightness,
                state.blockLightTint.x(), state.blockLightTint.y(), state.blockLightTint.z(),
                state.skyLightColor.x(), state.skyLightColor.y(), state.skyLightColor.z(),
                state.ambientColor.x(), state.ambientColor.y(), state.ambientColor.z(),
                state.nightVisionColor.x(), state.nightVisionColor.y(), state.nightVisionColor.z()
        );
        VanillaLightmapLut baked = VanillaLightmapLut.bake(snapshot);
        latestLightmap.set(baked.toFrameLightmap());
        dispatch.observeFrame("lightmapRenderState", renderer -> renderer.onObservedLightmapPayload(baked.toPayload()));
    }

    LightmapState latestLightmap() {
        return latestLightmap.get();
    }

    DistanceFogState latestFog() {
        return latestFog.get();
    }

    void reset() {
        // A previous world's LUT is structurally valid but semantically stale. Withholding a frame
        // until Lightmap.render publishes the new table is safer than displaying false brightness.
        latestLightmap.set(null);
        latestFog.set(null);
    }

    void sky(SkyRenderState state) {
        if (state == null || state.skybox == null || state.skybox == DimensionType.Skybox.NONE) {
            return;
        }
        MinecraftSkySceneAdapter.DynamicFacts facts = switch (state.skybox) {
            case OVERWORLD -> MinecraftSkySceneAdapter.fromOverworldSky(
                    state.sunAngle,
                    state.moonAngle,
                    state.starAngle,
                    state.moonPhase == null ? 0 : state.moonPhase.index(),
                    state.rainBrightness,
                    state.starBrightness,
                    state.skyColor
            );
            case END -> MinecraftSkySceneAdapter.fromEndSky(
                    state.endFlashIntensity,
                    state.endFlashXAngle,
                    state.endFlashYAngle
            );
            case NONE -> MinecraftSkySceneAdapter.empty();
        };
        facts.celestialBodies().forEach(dynamic::celestial);
        facts.lights().forEach(dynamic::light);
    }

    RendererFrameEnvironment environment(
            CameraRenderState cameraState,
            WeatherRenderState weatherState,
            int cloudColor,
            float cloudHeight,
            long gameTime,
            CloudStatus cloudStatus,
            int cloudRange,
            float partialTicks,
            Vector4fc fallbackFogColor,
            boolean skyVisible
    ) {
        if (cameraState == null) {
            latestFog.set(null);
            return RendererFrameEnvironment.unknown();
        }

        FogData fogData = cameraState.fogData;
        Vector4fc fogColor = fogData != null && fogData.color != null ? fogData.color : fallbackFogColor;
        if (fogData == null || fogColor == null) {
            latestFog.set(null);
        } else {
            latestFog.set(new DistanceFogState(
                    fogColor.x(), fogColor.y(), fogColor.z(), fogColor.w(),
                    fogData.environmentalStart, fogData.environmentalEnd,
                    fogData.renderDistanceStart, fogData.renderDistanceEnd
            ));
        }
        if (fogColor != null) {
            dynamic.environment(MinecraftEnvironmentSceneAdapter.environmentState(
                    fogColor.x(), fogColor.y(), fogColor.z(), fogColor.w(),
                    fogData == null ? 0.0F : fogData.environmentalStart,
                    fogData == null ? 0.0F : fogData.environmentalEnd,
                    fogData == null ? 0.0F : fogData.renderDistanceStart,
                    fogData == null ? 0.0F : fogData.renderDistanceEnd,
                    fogData == null ? 0.0F : fogData.skyEnd,
                    fogData == null ? 0.0F : fogData.cloudEnd,
                    cloudColor,
                    cloudHeight,
                    cloudRange,
                    cloudStatus == null ? 0 : cloudStatus.ordinal(),
                    gameTime,
                    partialTicks,
                    skyVisible
            ));
        }

        RendererFrameEnvironment snapshot = new RendererFrameEnvironment(
                gameTime,
                partialTicks,
                fogColor == null ? 0.0F : fogColor.w()
        );
        if (weatherState == null || weatherState.intensity <= 0.0F || weatherState.radius <= 0
                || cameraState.pos == null) {
            return snapshot;
        }
        submitWeather(
                DynamicRenderScene.WeatherKind.RAIN,
                weatherState.rainColumns,
                weatherState.intensity,
                weatherState.radius,
                cameraState.pos.x,
                cameraState.pos.z
        );
        submitWeather(
                DynamicRenderScene.WeatherKind.SNOW,
                weatherState.snowColumns,
                weatherState.intensity,
                weatherState.radius,
                cameraState.pos.x,
                cameraState.pos.z
        );
        return snapshot;
    }

    private void submitWeather(
            DynamicRenderScene.WeatherKind kind,
            List<WeatherEffectRenderer.ColumnInstance> columns,
            float intensity,
            int radius,
            double cameraX,
            double cameraZ
    ) {
        if (columns == null || columns.isEmpty()) {
            return;
        }
        for (WeatherEffectRenderer.ColumnInstance column : columns) {
            if (column == null) {
                continue;
            }
            DynamicRenderScene.WeatherColumn fact = MinecraftEnvironmentSceneAdapter.weatherColumn(
                    kind,
                    column.x(), column.z(), column.bottomY(), column.topY(),
                    column.uOffset(), column.vOffset(), column.lightCoords(),
                    intensity, radius, cameraX, cameraZ
            );
            if (fact.alpha() > 1.0F / 255.0F) {
                dynamic.weather(fact);
            }
        }
    }
}
