package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PhotoOpticsLensTest {
    @Test void onlyAirInAnOverworldSkyboxIsEligible() {
        for (var sky : DimensionType.Skybox.values()) {
            for (var fog : FogType.values()) {
                boolean air = fog == FogType.NONE || fog == FogType.ATMOSPHERIC;
                assertEquals(sky == DimensionType.Skybox.OVERWORLD && air, PhotoOpticsCamera.airView(sky, fog));
            }
        }
    }

    @Test void onlyWideAndFisheyeExpandTheWorldFrustumAndTheyKeepZoomRelative() {
        for (var lens : PhotoOpticsLens.values()) {
            boolean expands = lens == PhotoOpticsLens.WIDE || lens == PhotoOpticsLens.FISHEYE;
            if (!expands) {
                assertEquals(70f, lens.worldFov(70));
                continue;
            }
            assertTrue(lens.worldFov(70) > 90); // A ray 45 degrees above the axis is now inside the vertical frustum.
            assertTrue(lens.worldFov(20) < lens.worldFov(70));
            assertEquals(150f, lens.worldFov(149));
        }
        assertTrue(PhotoOpticsLens.FISHEYE.worldFov(70) > PhotoOpticsLens.WIDE.worldFov(70));
    }

    @Test void frameEncodesAutoManualInfinityAndReverseDepthWithoutChangingUnits() {
        var frame = ByteBuffer.allocate(PhotoOpticsLens.FRAME_BYTES).order(ByteOrder.nativeOrder());
        float[] focus = {-1, 1/.75f, 1/1.5f, 1/3f, 1/6f, 1/12f, 1/32f, 0};
        for (int i = 0; i < focus.length; i++) {
            PhotoOpticsLens.SWIRL.writeFrame(frame, 1.3f, .73f, .05f, 640f, i, 2.8f, true, false);
            assertEquals(PhotoOpticsLens.FRAME_BYTES, frame.remaining());
            assertEquals(1/.05f, frame.getFloat(8) + frame.getFloat(12), 1e-5f);
            assertEquals(1/640f, frame.getFloat(12));
            assertEquals(focus[i], frame.getFloat(16));
            assertEquals(2.8f, frame.getFloat(20));
            assertEquals(1f, frame.getFloat(24));
        }
    }
}
