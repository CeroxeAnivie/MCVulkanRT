package top.ceroxe.mcvulkanrt.integration.environment;

/** Immutable cold-path copy of one component-complete environment publication. */
public record RtFrameEnvironmentSnapshot(
        long revision,
        long transitionToken,
        long levelEpoch,
        int componentMask,
        Camera camera,
        Fog fog,
        Lightmap lightmap,
        Sky sky,
        Weather weather
) {
    static RtFrameEnvironmentSnapshot copyOf(RtFrameEnvironmentSlot slot, long revision) {
        RtFrameEnvironmentCameraSlot camera = slot.camera;
        RtFrameEnvironmentFogSlot fog = slot.fog;
        RtFrameEnvironmentLightmapSlot lightmap = slot.lightmap;
        RtFrameEnvironmentSkySlot sky = slot.sky;
        RtFrameEnvironmentWeatherSlot weather = slot.weather;
        return new RtFrameEnvironmentSnapshot(
                revision, slot.transitionToken, slot.levelEpoch, slot.componentMask,
                new Camera(
                        camera.viewportWidth, camera.viewportHeight, camera.gameTime, camera.partialTick,
                        camera.positionX, camera.positionY, camera.positionZ,
                        camera.forwardX, camera.forwardY, camera.forwardZ,
                        camera.rightX, camera.rightY, camera.rightZ,
                        camera.upX, camera.upY, camera.upZ,
                        camera.verticalFovDegrees, camera.mediumOrdinal,
                        camera.xRotationDegrees, camera.yRotationDegrees,
                        camera.initialized, camera.panoramic
                ),
                new Fog(
                        fog.fogTypeOrdinal, fog.colorRed, fog.colorGreen, fog.colorBlue, fog.colorAlpha,
                        fog.environmentalStart, fog.environmentalEnd,
                        fog.renderDistanceStart, fog.renderDistanceEnd,
                        fog.skyEnd, fog.cloudEnd, fog.hudFov, fog.depthFar
                ),
                new Lightmap(
                        lightmap.needsUpdate, lightmap.blockFactor,
                        lightmap.blockLightTintRed, lightmap.blockLightTintGreen,
                        lightmap.blockLightTintBlue, lightmap.skyFactor,
                        lightmap.skyLightColorRed, lightmap.skyLightColorGreen,
                        lightmap.skyLightColorBlue, lightmap.ambientColorRed,
                        lightmap.ambientColorGreen, lightmap.ambientColorBlue,
                        lightmap.brightness, lightmap.darknessEffectScale,
                        lightmap.nightVisionEffectIntensity, lightmap.nightVisionColorRed,
                        lightmap.nightVisionColorGreen, lightmap.nightVisionColorBlue,
                        lightmap.bossOverlayWorldDarkening
                ),
                new Sky(
                        sky.skyboxOrdinal, sky.renderDarkDisc, sky.sunAngle, sky.moonAngle,
                        sky.starAngle, sky.rainBrightness, sky.starBrightness,
                        sky.sunriseAndSunsetColor, sky.moonPhaseOrdinal, sky.skyColor,
                        sky.endFlashIntensity, sky.endFlashXAngle, sky.endFlashYAngle,
                        sky.cloudColor, sky.cloudHeight
                ),
                new Weather(
                        weather.intensity, weather.radius,
                        weather.rainColumnCount, weather.snowColumnCount
                )
        );
    }

    public record Camera(
            int viewportWidth,
            int viewportHeight,
            long gameTime,
            float partialTick,
            double positionX,
            double positionY,
            double positionZ,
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
            int mediumOrdinal,
            float xRotationDegrees,
            float yRotationDegrees,
            boolean initialized,
            boolean panoramic
    ) {
    }

    public record Fog(
            int fogTypeOrdinal,
            float colorRed,
            float colorGreen,
            float colorBlue,
            float colorAlpha,
            float environmentalStart,
            float environmentalEnd,
            float renderDistanceStart,
            float renderDistanceEnd,
            float skyEnd,
            float cloudEnd,
            float hudFov,
            float depthFar
    ) {
    }

    public record Lightmap(
            boolean needsUpdate,
            float blockFactor,
            float blockLightTintRed,
            float blockLightTintGreen,
            float blockLightTintBlue,
            float skyFactor,
            float skyLightColorRed,
            float skyLightColorGreen,
            float skyLightColorBlue,
            float ambientColorRed,
            float ambientColorGreen,
            float ambientColorBlue,
            float brightness,
            float darknessEffectScale,
            float nightVisionEffectIntensity,
            float nightVisionColorRed,
            float nightVisionColorGreen,
            float nightVisionColorBlue,
            float bossOverlayWorldDarkening
    ) {
    }

    public record Sky(
            int skyboxOrdinal,
            boolean renderDarkDisc,
            float sunAngle,
            float moonAngle,
            float starAngle,
            float rainBrightness,
            float starBrightness,
            int sunriseAndSunsetColor,
            int moonPhaseOrdinal,
            int skyColor,
            float endFlashIntensity,
            float endFlashXAngle,
            float endFlashYAngle,
            int cloudColor,
            float cloudHeight
    ) {
    }

    public record Weather(
            float intensity,
            int radius,
            int rainColumnCount,
            int snowColumnCount
    ) {
    }
}
