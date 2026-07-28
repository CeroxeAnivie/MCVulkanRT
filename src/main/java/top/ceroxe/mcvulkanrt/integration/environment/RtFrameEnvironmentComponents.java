package top.ceroxe.mcvulkanrt.integration.environment;

/** Preallocated primitive slots. These objects are never exposed outside the owner. */
final class RtFrameEnvironmentSlot {
    volatile long stamp;
    long transitionToken;
    long levelEpoch;
    int componentMask;
    final RtFrameEnvironmentCameraSlot camera = new RtFrameEnvironmentCameraSlot();
    final RtFrameEnvironmentFogSlot fog = new RtFrameEnvironmentFogSlot();
    final RtFrameEnvironmentLightmapSlot lightmap = new RtFrameEnvironmentLightmapSlot();
    final RtFrameEnvironmentSkySlot sky = new RtFrameEnvironmentSkySlot();
    final RtFrameEnvironmentWeatherSlot weather = new RtFrameEnvironmentWeatherSlot();
}

final class RtFrameEnvironmentCameraSlot {
    int viewportWidth;
    int viewportHeight;
    long gameTime;
    float partialTick;
    double positionX;
    double positionY;
    double positionZ;
    float forwardX;
    float forwardY;
    float forwardZ;
    float rightX;
    float rightY;
    float rightZ;
    float upX;
    float upY;
    float upZ;
    float verticalFovDegrees;
    int mediumOrdinal;
    float xRotationDegrees;
    float yRotationDegrees;
    boolean initialized;
    boolean panoramic;
}

final class RtFrameEnvironmentFogSlot {
    int fogTypeOrdinal;
    float colorRed;
    float colorGreen;
    float colorBlue;
    float colorAlpha;
    float environmentalStart;
    float environmentalEnd;
    float renderDistanceStart;
    float renderDistanceEnd;
    float skyEnd;
    float cloudEnd;
    float hudFov;
    float depthFar;
}

final class RtFrameEnvironmentLightmapSlot {
    boolean needsUpdate;
    float blockFactor;
    float blockLightTintRed;
    float blockLightTintGreen;
    float blockLightTintBlue;
    float skyFactor;
    float skyLightColorRed;
    float skyLightColorGreen;
    float skyLightColorBlue;
    float ambientColorRed;
    float ambientColorGreen;
    float ambientColorBlue;
    float brightness;
    float darknessEffectScale;
    float nightVisionEffectIntensity;
    float nightVisionColorRed;
    float nightVisionColorGreen;
    float nightVisionColorBlue;
    float bossOverlayWorldDarkening;
}

final class RtFrameEnvironmentSkySlot {
    int skyboxOrdinal;
    boolean renderDarkDisc;
    float sunAngle;
    float moonAngle;
    float starAngle;
    float rainBrightness;
    float starBrightness;
    int sunriseAndSunsetColor;
    int moonPhaseOrdinal;
    int skyColor;
    float endFlashIntensity;
    float endFlashXAngle;
    float endFlashYAngle;
    int cloudColor;
    float cloudHeight;
}

final class RtFrameEnvironmentWeatherSlot {
    float intensity;
    int radius;
    int rainColumnCount;
    int snowColumnCount;
}
