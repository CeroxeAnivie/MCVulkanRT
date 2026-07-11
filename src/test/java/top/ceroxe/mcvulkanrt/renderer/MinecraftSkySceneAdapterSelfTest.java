package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;

public final class MinecraftSkySceneAdapterSelfTest {
    private static final float EPSILON = 1.0e-4F;

    private MinecraftSkySceneAdapterSelfTest() {
    }

    public static void main(String[] args) {
        overworldSkyPreservesVanillaMoonPhaseAndRotatedDirections();
        overworldSkyOmitsZeroBrightnessStars();
        clampsInvalidOverworldFactsBeforeSceneConstruction();
        endSkyUsesSeparateSkyDiscFacts();
        System.out.println("MinecraftSkySceneAdapterSelfTest passed");
    }

    private static void overworldSkyPreservesVanillaMoonPhaseAndRotatedDirections() {
        MinecraftSkySceneAdapter.DynamicFacts facts = MinecraftSkySceneAdapter.fromOverworldSky(
                0.0F,
                (float) (Math.PI * 0.5D),
                (float) Math.PI,
                6,
                0.75F,
                0.25F,
                0x123456
        );

        require(facts.celestialBodies().size() == 3, "overworld sky should submit sun, moon, and visible stars");
        require(facts.lights().size() == 1, "overworld sky should submit one sky light");

        DynamicRenderScene.CelestialBody sun = requireBody(facts, DynamicRenderScene.CelestialKind.SUN);
        requireClose(sun.directionX(), 0.0F, "sun x should include vanilla Y(-90) base rotation");
        requireClose(sun.directionY(), 1.0F, "sun y should match zero sun angle");
        requireClose(sun.directionZ(), 0.0F, "sun z should stay on vanilla sky rotation plane");
        requireClose(sun.angularRadius(), (float) Math.atan(30.0F / 100.0F),
                "sun angular radius should match vanilla 30-at-100 sky quad scale");

        DynamicRenderScene.CelestialBody moon = requireBody(facts, DynamicRenderScene.CelestialKind.MOON);
        requireClose(moon.directionX(), -1.0F, "moon x should be rotated by vanilla Y(-90) then X angle");
        requireClose(moon.directionY(), 0.0F, "moon y should match quarter-turn angle");
        requireClose(moon.directionZ(), 0.0F, "moon z should stay on vanilla sky rotation plane");
        requireClose(moon.angularRadius(), (float) Math.atan(20.0F / 100.0F),
                "moon angular radius should match vanilla 20-at-100 sky quad scale");
        require(moon.textureKey() == 6, "moon texture key must come from MoonPhase.index(), not angle inference");

        DynamicRenderScene.CelestialBody stars = requireBody(facts, DynamicRenderScene.CelestialKind.STARS);
        requireClose(stars.directionY(), -1.0F, "star direction should use the supplied star angle");
        requireUnitDirections(facts.celestialBodies());
        require(facts.lights().get(0).rgb8() == 0x123456, "sky light RGB should preserve vanilla sky color");
    }

    private static void overworldSkyOmitsZeroBrightnessStars() {
        MinecraftSkySceneAdapter.DynamicFacts facts = MinecraftSkySceneAdapter.fromOverworldSky(
                0.0F,
                0.0F,
                0.0F,
                2,
                1.0F,
                0.0F,
                0x88AADD
        );

        require(facts.celestialBodies().size() == 2, "zero star brightness should not retain stale star body");
        requireBody(facts, DynamicRenderScene.CelestialKind.SUN);
        requireBody(facts, DynamicRenderScene.CelestialKind.MOON);
        requireMissingBody(facts, DynamicRenderScene.CelestialKind.STARS);
    }

    private static void clampsInvalidOverworldFactsBeforeSceneConstruction() {
        MinecraftSkySceneAdapter.DynamicFacts facts = MinecraftSkySceneAdapter.fromOverworldSky(
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                99,
                Float.NaN,
                -5.0F,
                0xFFCCDDEE
        );

        DynamicRenderScene.CelestialBody moon = requireBody(facts, DynamicRenderScene.CelestialKind.MOON);
        require(moon.textureKey() == 7, "moon phase should clamp to the valid vanilla atlas range");
        requireMissingBody(facts, DynamicRenderScene.CelestialKind.STARS);
        requireUnitDirections(facts.celestialBodies());
        require(facts.lights().get(0).rgb8() == 0x00CCDDEE, "sky color should drop alpha and preserve RGB");
    }

    private static void endSkyUsesSeparateSkyDiscFacts() {
        MinecraftSkySceneAdapter.DynamicFacts facts = MinecraftSkySceneAdapter.fromEndSky(
                0.5F,
                0.0F,
                0.0F
        );

        require(facts.celestialBodies().size() == 1, "END sky should not submit overworld sun/moon bodies");
        require(facts.lights().size() == 1, "END sky should submit its own sky light");
        DynamicRenderScene.CelestialBody endSky = requireBody(facts, DynamicRenderScene.CelestialKind.SKY_DISC);
        requireMissingBody(facts, DynamicRenderScene.CelestialKind.SUN);
        requireMissingBody(facts, DynamicRenderScene.CelestialKind.MOON);
        requireClose(endSky.directionX(), 0.0F, "END flash x should follow vanilla Y(180-y) * X(-90-x)");
        requireClose(endSky.directionY(), 0.0F, "END flash y should follow vanilla Y(180-y) * X(-90-x)");
        requireClose(endSky.directionZ(), 1.0F, "END flash z should follow vanilla Y(180-y) * X(-90-x)");
        requireUnit(endSky.directionX(), endSky.directionY(), endSky.directionZ(), "end sky direction");
        require(facts.lights().get(0).kind() == DynamicRenderScene.LightKind.SKY,
                "END sky light should use the sky-light channel");
        require(facts.lights().get(0).intensity() > 0.0F, "END sky light should be visible");

        MinecraftSkySceneAdapter.DynamicFacts invalidFacts =
                MinecraftSkySceneAdapter.fromEndSky(Float.POSITIVE_INFINITY, Float.NaN, Float.NEGATIVE_INFINITY);
        DynamicRenderScene.CelestialBody invalidEndSky =
                requireBody(invalidFacts, DynamicRenderScene.CelestialKind.SKY_DISC);
        requireUnit(invalidEndSky.directionX(), invalidEndSky.directionY(), invalidEndSky.directionZ(),
                "invalid end sky direction");
    }

    private static DynamicRenderScene.CelestialBody requireBody(
            MinecraftSkySceneAdapter.DynamicFacts facts,
            DynamicRenderScene.CelestialKind kind
    ) {
        for (DynamicRenderScene.CelestialBody body : facts.celestialBodies()) {
            if (body.kind() == kind) {
                return body;
            }
        }
        throw new AssertionError("missing celestial body: " + kind);
    }

    private static void requireMissingBody(
            MinecraftSkySceneAdapter.DynamicFacts facts,
            DynamicRenderScene.CelestialKind kind
    ) {
        for (DynamicRenderScene.CelestialBody body : facts.celestialBodies()) {
            if (body.kind() == kind) {
                throw new AssertionError("unexpected celestial body: " + kind);
            }
        }
    }

    private static void requireUnitDirections(List<DynamicRenderScene.CelestialBody> bodies) {
        for (DynamicRenderScene.CelestialBody body : bodies) {
            requireUnit(body.directionX(), body.directionY(), body.directionZ(), body.kind() + " direction");
        }
    }

    private static void requireUnit(float x, float y, float z, String message) {
        require(Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z), message + " must be finite");
        float lengthSquared = x * x + y * y + z * z;
        require(Math.abs(lengthSquared - 1.0F) <= 1.0e-3F, message + " must be normalized");
    }

    private static void requireClose(float actual, float expected, String message) {
        require(Math.abs(actual - expected) <= EPSILON, message + ": expected=" + expected + ", actual=" + actual);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
