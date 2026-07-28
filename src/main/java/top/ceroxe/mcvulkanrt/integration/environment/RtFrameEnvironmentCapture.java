package top.ceroxe.mcvulkanrt.integration.environment;

/** Stable, allocation-free writer facade for one frame's complete environment transaction. */
public final class RtFrameEnvironmentCapture {
    static final int CAMERA_COMPONENT = 1;
    static final int FOG_COMPONENT = 1 << 1;
    static final int LIGHTMAP_COMPONENT = 1 << 2;
    static final int SKY_COMPONENT = 1 << 3;
    static final int WEATHER_COMPONENT = 1 << 4;
    public static final int COMPLETE_COMPONENT_MASK = CAMERA_COMPONENT | FOG_COMPONENT
            | LIGHTMAP_COMPONENT | SKY_COMPONENT | WEATHER_COMPONENT;

    private final RtFrameEnvironmentOwner owner;
    private RtFrameEnvironmentSlot target;
    private long revision;
    private long transitionToken;
    private long levelEpoch;
    private int componentMask;
    private boolean invalid;
    private boolean open;

    RtFrameEnvironmentCapture(RtFrameEnvironmentOwner owner) {
        this.owner = owner;
    }

    void open(RtFrameEnvironmentSlot target, long revision, long transitionToken, long levelEpoch) {
        this.target = target;
        this.revision = revision;
        this.transitionToken = transitionToken;
        this.levelEpoch = levelEpoch;
        componentMask = 0;
        invalid = false;
        open = true;
    }

    public void camera(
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
        if (!beginComponent(CAMERA_COMPONENT)) return;
        if (viewportWidth <= 0 || viewportHeight <= 0 || !initialized
                || !finite(partialTick) || partialTick < 0.0f || partialTick > 1.0f
                || !Double.isFinite(positionX) || !Double.isFinite(positionY)
                || !Double.isFinite(positionZ)
                || !validBasis(
                        forwardX, forwardY, forwardZ,
                        rightX, rightY, rightZ,
                        upX, upY, upZ
                )
                || !finite(verticalFovDegrees) || verticalFovDegrees <= 0.0f
                || verticalFovDegrees >= 180.0f || mediumOrdinal < 0
                || !finite(xRotationDegrees) || !finite(yRotationDegrees)) {
            invalid = true;
            return;
        }
        RtFrameEnvironmentCameraSlot camera = target.camera;
        camera.viewportWidth = viewportWidth;
        camera.viewportHeight = viewportHeight;
        camera.gameTime = gameTime;
        camera.partialTick = partialTick;
        camera.positionX = positionX;
        camera.positionY = positionY;
        camera.positionZ = positionZ;
        camera.forwardX = forwardX;
        camera.forwardY = forwardY;
        camera.forwardZ = forwardZ;
        camera.rightX = rightX;
        camera.rightY = rightY;
        camera.rightZ = rightZ;
        camera.upX = upX;
        camera.upY = upY;
        camera.upZ = upZ;
        camera.verticalFovDegrees = verticalFovDegrees;
        camera.mediumOrdinal = mediumOrdinal;
        camera.xRotationDegrees = xRotationDegrees;
        camera.yRotationDegrees = yRotationDegrees;
        camera.initialized = initialized;
        camera.panoramic = panoramic;
    }

    public void fog(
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
        if (!beginComponent(FOG_COMPONENT)) return;
        if (fogTypeOrdinal < 0
                || !finite(colorRed) || !finite(colorGreen) || !finite(colorBlue)
                || !finite(colorAlpha) || !finite(environmentalStart)
                || !finite(environmentalEnd) || !finite(renderDistanceStart)
                || !finite(renderDistanceEnd) || !finite(skyEnd) || !finite(cloudEnd)
                || !finite(hudFov) || !finite(depthFar) || depthFar <= 0.0f) {
            invalid = true;
            return;
        }
        RtFrameEnvironmentFogSlot fog = target.fog;
        fog.fogTypeOrdinal = fogTypeOrdinal;
        fog.colorRed = colorRed;
        fog.colorGreen = colorGreen;
        fog.colorBlue = colorBlue;
        fog.colorAlpha = colorAlpha;
        fog.environmentalStart = environmentalStart;
        fog.environmentalEnd = environmentalEnd;
        fog.renderDistanceStart = renderDistanceStart;
        fog.renderDistanceEnd = renderDistanceEnd;
        fog.skyEnd = skyEnd;
        fog.cloudEnd = cloudEnd;
        fog.hudFov = hudFov;
        fog.depthFar = depthFar;
    }

    public void lightmap(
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
        if (!beginComponent(LIGHTMAP_COMPONENT)) return;
        if (!finite(blockFactor)
                || !finite(blockLightTintRed) || !finite(blockLightTintGreen)
                || !finite(blockLightTintBlue) || !finite(skyFactor)
                || !finite(skyLightColorRed) || !finite(skyLightColorGreen)
                || !finite(skyLightColorBlue) || !finite(ambientColorRed)
                || !finite(ambientColorGreen) || !finite(ambientColorBlue)
                || !finite(brightness) || !finite(darknessEffectScale)
                || !finite(nightVisionEffectIntensity) || !finite(nightVisionColorRed)
                || !finite(nightVisionColorGreen) || !finite(nightVisionColorBlue)
                || !finite(bossOverlayWorldDarkening)) {
            invalid = true;
            return;
        }
        RtFrameEnvironmentLightmapSlot lightmap = target.lightmap;
        lightmap.needsUpdate = needsUpdate;
        lightmap.blockFactor = blockFactor;
        lightmap.blockLightTintRed = blockLightTintRed;
        lightmap.blockLightTintGreen = blockLightTintGreen;
        lightmap.blockLightTintBlue = blockLightTintBlue;
        lightmap.skyFactor = skyFactor;
        lightmap.skyLightColorRed = skyLightColorRed;
        lightmap.skyLightColorGreen = skyLightColorGreen;
        lightmap.skyLightColorBlue = skyLightColorBlue;
        lightmap.ambientColorRed = ambientColorRed;
        lightmap.ambientColorGreen = ambientColorGreen;
        lightmap.ambientColorBlue = ambientColorBlue;
        lightmap.brightness = brightness;
        lightmap.darknessEffectScale = darknessEffectScale;
        lightmap.nightVisionEffectIntensity = nightVisionEffectIntensity;
        lightmap.nightVisionColorRed = nightVisionColorRed;
        lightmap.nightVisionColorGreen = nightVisionColorGreen;
        lightmap.nightVisionColorBlue = nightVisionColorBlue;
        lightmap.bossOverlayWorldDarkening = bossOverlayWorldDarkening;
    }

    public void sky(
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
        if (!beginComponent(SKY_COMPONENT)) return;
        if (skyboxOrdinal < 0 || moonPhaseOrdinal < 0
                || !finite(sunAngle) || !finite(moonAngle) || !finite(starAngle)
                || !finite(rainBrightness) || !finite(starBrightness)
                || !finite(endFlashIntensity) || !finite(endFlashXAngle)
                || !finite(endFlashYAngle) || !finite(cloudHeight)) {
            invalid = true;
            return;
        }
        RtFrameEnvironmentSkySlot sky = target.sky;
        sky.skyboxOrdinal = skyboxOrdinal;
        sky.renderDarkDisc = renderDarkDisc;
        sky.sunAngle = sunAngle;
        sky.moonAngle = moonAngle;
        sky.starAngle = starAngle;
        sky.rainBrightness = rainBrightness;
        sky.starBrightness = starBrightness;
        sky.sunriseAndSunsetColor = sunriseAndSunsetColor;
        sky.moonPhaseOrdinal = moonPhaseOrdinal;
        sky.skyColor = skyColor;
        sky.endFlashIntensity = endFlashIntensity;
        sky.endFlashXAngle = endFlashXAngle;
        sky.endFlashYAngle = endFlashYAngle;
        sky.cloudColor = cloudColor;
        sky.cloudHeight = cloudHeight;
    }

    /** Weather columns remain transient-owned; only the bounded frame aggregate is captured here. */
    public void weather(float intensity, int radius, int rainColumnCount, int snowColumnCount) {
        if (!beginComponent(WEATHER_COMPONENT)) return;
        if (!finite(intensity) || radius < 0 || rainColumnCount < 0 || snowColumnCount < 0) {
            invalid = true;
            return;
        }
        RtFrameEnvironmentWeatherSlot weather = target.weather;
        weather.intensity = intensity;
        weather.radius = radius;
        weather.rainColumnCount = rainColumnCount;
        weather.snowColumnCount = snowColumnCount;
    }

    public boolean commit() {
        return owner.commit(this);
    }

    public void abortIfOpen() {
        owner.abort(this);
    }

    boolean isOpen() {
        return open;
    }

    boolean invalid() {
        return invalid;
    }

    int componentMask() {
        return componentMask;
    }

    RtFrameEnvironmentSlot target() {
        return target;
    }

    long revision() {
        return revision;
    }

    long transitionToken() {
        return transitionToken;
    }

    long levelEpoch() {
        return levelEpoch;
    }

    void closeCapture() {
        open = false;
        target = null;
    }

    private boolean beginComponent(int component) {
        if (!open) {
            owner.recordClosedOwnerAccess();
            return false;
        }
        if ((componentMask & component) != 0) {
            invalid = true;
            owner.recordDuplicateComponent();
            return false;
        }
        componentMask |= component;
        return true;
    }

    private static boolean validBasis(
            float forwardX,
            float forwardY,
            float forwardZ,
            float rightX,
            float rightY,
            float rightZ,
            float upX,
            float upY,
            float upZ
    ) {
        if (!finite(forwardX) || !finite(forwardY) || !finite(forwardZ)
                || !finite(rightX) || !finite(rightY) || !finite(rightZ)
                || !finite(upX) || !finite(upY) || !finite(upZ)) return false;
        float forwardLength = forwardX * forwardX + forwardY * forwardY + forwardZ * forwardZ;
        float rightLength = rightX * rightX + rightY * rightY + rightZ * rightZ;
        float upLength = upX * upX + upY * upY + upZ * upZ;
        if (forwardLength < 0.98f || forwardLength > 1.02f
                || rightLength < 0.98f || rightLength > 1.02f
                || upLength < 0.98f || upLength > 1.02f) return false;
        float forwardRight = forwardX * rightX + forwardY * rightY + forwardZ * rightZ;
        float forwardUp = forwardX * upX + forwardY * upY + forwardZ * upZ;
        float rightUp = rightX * upX + rightY * upY + rightZ * upZ;
        return Math.abs(forwardRight) <= 0.02f
                && Math.abs(forwardUp) <= 0.02f
                && Math.abs(rightUp) <= 0.02f;
    }

    private static boolean finite(float value) {
        return Float.isFinite(value);
    }
}
