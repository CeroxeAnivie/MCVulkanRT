package top.ceroxe.mcvulkanrt.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertSame;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

final class TerrainBridgeTest {
    @Test void fallbackSurvivesCleanupFailureAndPreservesOriginalCause() {
        var original = new IllegalStateException("submit failed");
        var cleanup = new IllegalStateException("provider already closed");
        TerrainBridge.install(new TerrainBridge.Sink() {
            @Override public void render(TerrainFrame terrain, CameraFrame camera) { }
            @Override public void renderHands(TerrainFrame terrain, CameraFrame camera, FeatureGeometry.Frame hands) { }
            @Override public void close() { throw cleanup; }
        });
        assertDoesNotThrow(() -> TerrainBridge.failed(original));
        assertSame(cleanup, original.getSuppressed()[0]);
        assertEquals(top.ceroxe.mcvulkanrt.RenderStatus.Mode.FALLBACK,
                top.ceroxe.mcvulkanrt.RenderStatus.current().mode());
        assertDoesNotThrow(TerrainBridge::close);
    }
    @Test void onlyZeroEnergySunDirectionIsCanonicalized() {
        assertEquals(environment(2,0),environment(4,0));
        assertNotEquals(environment(0,1),environment(.001f,1));
        assertNotEquals(environment(0,1),environment(0,Math.nextUp(1f)));
    }
    private static top.ceroxe.rt.renderer.api.EnvironmentState environment(float angle,float energy) {
        return MinecraftLighting.environment(1,1,1,1,0,0,0,angle,energy);
    }
    @Test void illuminationUsesNativeSkyLightAndAmbientFacts() {
        var day=environment(0,1);
        assertEquals(day.skyRed(),day.skyBlue());
        var ambient=MinecraftLighting.environment(1,1,1,0,.1f,.2f,.3f,0,0);
        assertEquals(.1f,ambient.skyRed()); assertEquals(.2f,ambient.skyGreen()); assertEquals(.3f,ambient.skyBlue());
        assertNotEquals(day,MinecraftLighting.environment(1,1,1,Math.nextDown(1f),0,0,0,0,1));
    }
    @Test
    void noonLightTravelsDownAndMidnightLightTravelsUp() {
        float noon = (float)(Math.PI * 2);
        float midnight = (float)Math.PI;

        assertEquals(0f, TerrainBridge.sunDirectionX(noon), 1e-5f);
        assertEquals(-1f, TerrainBridge.sunDirectionY(noon), 1e-5f);
        assertEquals(0f, TerrainBridge.sunDirectionX(midnight), 1e-5f);
        assertEquals(1f, TerrainBridge.sunDirectionY(midnight), 1e-5f);
    }

    @Test
    void shaderReceiverDirectionMatchesMinecraftCelestialTransform() {
        // SkyRenderer: rotate Y by -90 degrees, rotate X by the sky angle,
        // then translate the celestial quad to (0, 100, 0).
        // RtrSceneDirect: receiver direction = -normalize(light.DirectionRange.xyz).
        for (float angle : new float[]{0f, (float)(Math.PI / 2), (float)Math.PI,
                (float)(Math.PI * 1.5), (float)(Math.PI * 2), .37f, 4.21f}) {
            Vector3f towardSun = new Matrix4f().rotationY(-(float)(Math.PI / 2))
                    .rotateX(angle).transformDirection(new Vector3f(0, 1, 0));
            assertEquals(towardSun.x, -TerrainBridge.sunDirectionX(angle), 1e-5f);
            assertEquals(towardSun.y, -TerrainBridge.sunDirectionY(angle), 1e-5f);
            assertEquals(towardSun.z, 0f, 1e-5f);
        }
    }
}
