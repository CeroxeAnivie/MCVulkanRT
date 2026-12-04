package top.ceroxe.mcvulkanrt.terrain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.renderer.TranslucentQuadSorting;
import top.ceroxe.mcvulkanrt.terrain.TerrainTranslucency.Camera;

class TerrainTranslucencyTest {
    @Test void sortsByTheFaceEdgeEvenWhenTheCenterIsFartherAway() {
        var geometry = captureGeometry();
        var view = new Camera(0, 1, 0, true);
        var centers = new CompactVectorArray(2);
        centers.set(0, 5, 1, 2);
        centers.set(1, 1, 1, 3);

        assertArrayEquals(new int[]{0, 1}, view.sort(centers));
        assertArrayEquals(new int[]{1, 0}, geometry.order(view));
        assertArrayEquals(new int[]{0, 1}, geometry.order(new Camera(1, 1, 8, true)));
    }

    @Test void detectsSwitchesAtTheSameCameraPosition() {
        var geometry = captureGeometry();
        geometry.uploaded(new Camera(0, 1, 0, false));
        assertFalse(geometry.needsUpload(new Camera(0, 1, 2, false)));
        var enabled = new Camera(0, 1, 0, true);
        assertTrue(geometry.needsUpload(enabled));
        geometry.uploaded(enabled);
        assertFalse(geometry.needsUpload(new Camera(0, 1, 0.5f, true)));
        assertTrue(geometry.needsUpload(new Camera(0, 1, 1, true)));
        assertTrue(geometry.needsUpload(new Camera(0, 1, 0, false)));
    }

    @Test void separatesOverlappingSlopedFacesEvenWhenTheirNearestPointsGiveTheWrongOrder() {
        float[] positions = {2, 0, 4, 2, 2, 4, 4, 2, 6, 4, 0, 6,
                -2, 0, 1, -2, 2, 1, 8, 2, 11, 8, 0, 11};
        var distance = new TranslucentQuadSorting();
        assertTrue(distance.distanceSquared(positions, 0, 0, 1, 0) > distance.distanceSquared(positions, 12, 0, 1, 0));
        var geometry = captureGeometry(positions);
        assertArrayEquals(new int[]{1, 0}, geometry.order(new Camera(0, 1, 0, true)));
        assertArrayEquals(new int[]{0, 1}, geometry.order(new Camera(4, 1, 12, true)));
    }

    @Test void schedulesResortWhenCrossingAPlaneWithinTheSameBlock() {
        float[] positions = {0, 0, 2.25f, 0, 2, 2.25f, 2, 2, 2.25f, 2, 0, 2.25f,
                0, 0, 2.75f, 0, 2, 2.75f, 2, 2, 2.75f, 2, 0, 2.75f};
        var geometry = captureGeometry(positions);
        var between = new Camera(1, 1, 2.5f, true);
        var past = new Camera(1, 1, 2.1f, true);
        assertArrayEquals(new int[]{0, 1}, geometry.order(between));
        assertArrayEquals(new int[]{1, 0}, geometry.order(past));
        geometry.uploaded(between);
        assertFalse(geometry.needsUpload(new Camera(1, 1, 2.6f, true)));
        assertTrue(geometry.needsUpload(past));
    }

    @Test void sortsIntersectingFacesByDistanceWhenNeitherPlaneCanSeparateThem() {
        float[] positions = {0, 0, 2, 0, 2, 2, 4, 2, 2, 4, 0, 2,
                2, 0, 0, 2, 2, 0, 2, 2, 4, 2, 0, 4};
        var geometry = captureGeometry(positions);
        assertArrayEquals(new int[]{0, 1}, geometry.order(new Camera(0, 1, 0, true)));
        assertArrayEquals(new int[]{1, 0}, geometry.order(new Camera(0, 1, 1, true)));
    }

    private static TerrainTranslucency captureGeometry() {
        return captureGeometry(new float[]{0, 0, 2, 0, 2, 2, 10, 2, 2, 10, 0, 2, 0, 0, 3, 0, 2, 3, 2, 2, 3, 2, 0, 3});
    }

    private static TerrainTranslucency captureGeometry(float[] positions) {
        var format = DefaultVertexFormat.POSITION;
        try (var buffer = new ByteBufferBuilder(positions.length * Float.BYTES)) {
            long address = buffer.reserve(positions.length * Float.BYTES);
            for (int i = 0; i < positions.length; i++) MemoryUtil.memPutFloat(address + i * Float.BYTES, positions[i]);
            try (var mesh = new MeshData(buffer.build(), new MeshData.DrawState(format, 8, 12, PrimitiveTopology.QUADS, IndexType.SHORT))) {
                return TerrainTranslucency.capture(mesh);
            }
        }
    }
}
