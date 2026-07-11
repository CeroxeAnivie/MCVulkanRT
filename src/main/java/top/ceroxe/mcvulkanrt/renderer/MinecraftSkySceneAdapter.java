package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.List;

/**
 * Converts vanilla sky render-state facts into the renderer-owned dynamic scene.
 *
 * <p>Minecraft 26.2 computes sky facts in {@code SkyRenderer.extractRenderState}
 * and later consumes them in {@code LevelRenderer.addSkyPass}. RT must preserve
 * that separation instead of inventing a fixed miss color in the shader. This
 * adapter deliberately accepts only primitive values so the hook layer never
 * passes {@code SkyRenderState}, {@code MoonPhase}, or dimension objects across
 * the renderer boundary.</p>
 */
public final class MinecraftSkySceneAdapter {
    private static final float SKY_CELESTIAL_HEIGHT = 100.0F;
    private static final float SUN_ANGULAR_RADIUS = angularRadiusAtVanillaSkyHeight(30.0F);
    private static final float MOON_ANGULAR_RADIUS = angularRadiusAtVanillaSkyHeight(20.0F);
    private static final float END_SKY_ANGULAR_RADIUS = 1.0F;
    private static final int SUN_RGBA8 = rgba8(255, 242, 204, 255);
    private static final int MOON_RGBA8 = rgba8(205, 214, 255, 255);
    private static final int STAR_RGBA8 = rgba8(210, 225, 255, 255);
    private static final long SKY_LIGHT_ID = 0x4D43565254534B59L;
    private static final long END_SKY_LIGHT_ID = 0x4D43565254454E44L;

    private MinecraftSkySceneAdapter() {
    }

    public static DynamicFacts fromOverworldSky(
            float sunAngleRadians,
            float moonAngleRadians,
            float starAngleRadians,
            int moonPhaseIndex,
            float rainBrightness,
            float starBrightness,
            int skyColorRgb
    ) {
        float cleanRainBrightness = clampFinite(rainBrightness, 0.0F, 1.0F);
        float cleanStarBrightness = clampFinite(starBrightness, 0.0F, 1.0F);
        float[] sunDirection = celestialDirection(sunAngleRadians);
        float[] moonDirection = celestialDirection(moonAngleRadians);
        float[] starDirection = celestialDirection(starAngleRadians);

        List<DynamicRenderScene.CelestialBody> bodies = new ArrayList<>(3);
        bodies.add(new DynamicRenderScene.CelestialBody(
                DynamicRenderScene.CelestialKind.SUN,
                sunDirection[0],
                sunDirection[1],
                sunDirection[2],
                SUN_ANGULAR_RADIUS,
                withAlpha(SUN_RGBA8, Math.round(cleanRainBrightness * 255.0F)),
                0,
                Math.max(0.05F, cleanRainBrightness)
        ));
        bodies.add(new DynamicRenderScene.CelestialBody(
                DynamicRenderScene.CelestialKind.MOON,
                moonDirection[0],
                moonDirection[1],
                moonDirection[2],
                MOON_ANGULAR_RADIUS,
                withAlpha(MOON_RGBA8, Math.round(cleanRainBrightness * 230.0F)),
                clampMoonPhaseIndex(moonPhaseIndex),
                Math.max(0.02F, cleanRainBrightness * 0.65F)
        ));
        if (cleanStarBrightness > 0.0F) {
            bodies.add(new DynamicRenderScene.CelestialBody(
                    DynamicRenderScene.CelestialKind.STARS,
                    starDirection[0],
                    starDirection[1],
                    starDirection[2],
                    1.0F,
                    withAlpha(STAR_RGBA8, Math.round(cleanStarBrightness * 255.0F)),
                    0,
                    cleanStarBrightness
            ));
        }

        DynamicRenderScene.SceneLight skyLight = new DynamicRenderScene.SceneLight(
                SKY_LIGHT_ID,
                DynamicRenderScene.LightKind.SKY,
                0.0D,
                0.0D,
                0.0D,
                sunDirection[0],
                sunDirection[1],
                sunDirection[2],
                1.0F,
                Math.max(0.05F, cleanRainBrightness),
                skyColorRgb & 0x00FF_FFFF,
                false
        );
        return new DynamicFacts(List.copyOf(bodies), List.of(skyLight));
    }

    public static DynamicFacts fromEndSky(float flashIntensity, float flashXAngleDegrees, float flashYAngleDegrees) {
        float cleanFlashIntensity = clampFinite(flashIntensity, 0.0F, 1.0F);
        float[] flashDirection = endFlashDirection(flashXAngleDegrees, flashYAngleDegrees);
        int alpha = Math.round((0.55F + cleanFlashIntensity * 0.45F) * 255.0F);
        int rgb = lerpRgb(0x281F48, 0xB7A6FF, cleanFlashIntensity);
        int rgba = withAlpha(lerpRgba8(40, 31, 72, 183, 166, 255, cleanFlashIntensity), alpha);

        DynamicRenderScene.CelestialBody endSky = new DynamicRenderScene.CelestialBody(
                DynamicRenderScene.CelestialKind.SKY_DISC,
                flashDirection[0],
                flashDirection[1],
                flashDirection[2],
                END_SKY_ANGULAR_RADIUS,
                rgba,
                0,
                0.35F + cleanFlashIntensity * 0.65F
        );
        DynamicRenderScene.SceneLight skyLight = new DynamicRenderScene.SceneLight(
                END_SKY_LIGHT_ID,
                DynamicRenderScene.LightKind.SKY,
                0.0D,
                0.0D,
                0.0D,
                flashDirection[0],
                flashDirection[1],
                flashDirection[2],
                1.0F,
                0.18F + cleanFlashIntensity * 0.82F,
                rgb,
                false
        );
        return new DynamicFacts(List.of(endSky), List.of(skyLight));
    }

    public static DynamicFacts empty() {
        return new DynamicFacts(List.of(), List.of());
    }

    private static float[] celestialDirection(float angleRadians) {
        float angle = finiteOrZero(angleRadians);
        // Vanilla sky poses apply Y(-90deg) before the per-body X rotation.
        // Preserving that base transform keeps sun/moon directions in the same
        // world-space plane as SkyRenderer.renderSunMoonAndStars.
        float x = -(float) Math.sin(angle);
        float y = (float) Math.cos(angle);
        float z = 0.0F;
        return normalize(x, y, z);
    }

    private static float[] endFlashDirection(float xAngleDegrees, float yAngleDegrees) {
        float xAngle = (float) Math.toRadians(-90.0F - finiteOrZero(xAngleDegrees));
        float yAngle = (float) Math.toRadians(180.0F - finiteOrZero(yAngleDegrees));
        float sinX = (float) Math.sin(xAngle);
        float cosX = (float) Math.cos(xAngle);
        float sinY = (float) Math.sin(yAngle);
        float cosY = (float) Math.cos(yAngle);
        float x = sinY * sinX;
        float y = cosX;
        float z = cosY * sinX;
        return normalize(x, y, z);
    }

    private static float[] normalize(float x, float y, float z) {
        float lengthSquared = x * x + y * y + z * z;
        if (!Float.isFinite(lengthSquared) || lengthSquared <= 1.0e-12F) {
            return new float[]{0.0F, 1.0F, 0.0F};
        }
        float inverseLength = (float) (1.0D / Math.sqrt(lengthSquared));
        return new float[]{x * inverseLength, y * inverseLength, z * inverseLength};
    }

    private static int clampMoonPhaseIndex(int moonPhaseIndex) {
        return Math.max(0, Math.min(7, moonPhaseIndex));
    }

    private static float angularRadiusAtVanillaSkyHeight(float vanillaQuadHalfSize) {
        return (float) Math.atan(vanillaQuadHalfSize / SKY_CELESTIAL_HEIGHT);
    }

    private static float clampFinite(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static float finiteOrZero(float value) {
        return Float.isFinite(value) ? value : 0.0F;
    }

    private static int withAlpha(int rgba8, int alpha) {
        return (rgba8 & 0x00FF_FFFF) | ((Math.max(0, Math.min(255, alpha)) & 0xFF) << 24);
    }

    private static int lerpRgb(int startRgb, int endRgb, float t) {
        float cleanT = clampFinite(t, 0.0F, 1.0F);
        int red = Math.round(((startRgb >>> 16) & 0xFF) * (1.0F - cleanT) + ((endRgb >>> 16) & 0xFF) * cleanT);
        int green = Math.round(((startRgb >>> 8) & 0xFF) * (1.0F - cleanT) + ((endRgb >>> 8) & 0xFF) * cleanT);
        int blue = Math.round((startRgb & 0xFF) * (1.0F - cleanT) + (endRgb & 0xFF) * cleanT);
        return (red << 16) | (green << 8) | blue;
    }

    private static int lerpRgba8(
            int startRed,
            int startGreen,
            int startBlue,
            int endRed,
            int endGreen,
            int endBlue,
            float t
    ) {
        float cleanT = clampFinite(t, 0.0F, 1.0F);
        int red = Math.round(startRed * (1.0F - cleanT) + endRed * cleanT);
        int green = Math.round(startGreen * (1.0F - cleanT) + endGreen * cleanT);
        int blue = Math.round(startBlue * (1.0F - cleanT) + endBlue * cleanT);
        return rgba8(red, green, blue, 255);
    }

    private static int rgba8(int red, int green, int blue, int alpha) {
        return (red & 0xFF)
                | ((green & 0xFF) << 8)
                | ((blue & 0xFF) << 16)
                | ((alpha & 0xFF) << 24);
    }

    public record DynamicFacts(
            List<DynamicRenderScene.CelestialBody> celestialBodies,
            List<DynamicRenderScene.SceneLight> lights
    ) {
        public DynamicFacts {
            celestialBodies = List.copyOf(celestialBodies == null ? List.of() : celestialBodies);
            lights = List.copyOf(lights == null ? List.of() : lights);
        }

        public boolean hasFacts() {
            return !celestialBodies.isEmpty() || !lights.isEmpty();
        }
    }
}
