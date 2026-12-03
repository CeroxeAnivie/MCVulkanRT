package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import static org.junit.jupiter.api.Assertions.*;

public class SealedSectionCellsTest {
    // Outer faces point into the outside air. Across one block of wall the room faces point inwards.
    private static List<float[]> room() {
        var result = new ArrayList<float[]>();
        shell(result, 3, 13, false);
        shell(result, 4, 12, true);
        return result;
    }

    private static void shell(List<float[]> out, int start, int end, boolean inward) {
        for (int axis = 0; axis < 3; axis++) for (int side = 0; side < 2; side++) {
            for (int a = start; a < end; a++) for (int b = start; b < end; b++) {
                float[] quad = new float[12];
                for (int i = 0; i < 4; i++) {
                    int k = ((side == 1) != inward) ? i : (4 - i) % 4;
                    quad[3*k + axis] = side == 0 ? start : end;
                    quad[3*k + (axis+1)%3] = a + (i == 1 || i == 2 ? 1 : 0);
                    quad[3*k + (axis+2)%3] = b + (i >= 2 ? 1 : 0);
                }
                out.add(quad);
            }
        }
    }

    private static TerrainMesh compile(List<float[]> faces, ChunkSectionLayer layer) {
        int vertices = faces.size() * 4;
        try (var buffer = new ByteBufferBuilder(vertices * 28)) {
            long p = buffer.reserve(vertices * 28);
            MemoryUtil.memSet(p, 0, vertices * 28L);
            for (float[] face : faces) for (int i = 0; i < 12; i += 3, p += 28) {
                for (int axis = 0; axis < 3; axis++) MemoryUtil.memPutFloat(p + axis * 4L, face[i + axis]);
            }
            try (var mesh = new MeshData(buffer.build(), new MeshData.DrawState(DefaultVertexFormat.BLOCK,
                    vertices, vertices / 4 * 6, PrimitiveTopology.QUADS, IndexType.SHORT))) {
                return TerrainMesh.copy(mesh, layer);
            }
        }
    }

    /** Drive the feature transaction test through the same native slot and publication used in game. */
    public static void roomPublications(java.util.function.BiConsumer<TerrainFrame, Boolean> checkHidden) throws Exception {
        var storage = ViewAreaNativeSlotTest.oneSlot();
        var slot = storage.iterator().next();
        var faces = room();
        var room = compile(faces, ChunkSectionLayer.SOLID);
        var solid = new ViewAreaNativeSlotTest.Content(room, List.of());
        slot.sectionMesh.set(solid);
        OffscreenTerrain.own(storage, null);
        try {
            checkHidden.accept(OffscreenTerrain.residentFrame(1, true, List.of(room.section(0,0,0,.5f))), false);
            var sealed = OffscreenTerrain.residentFrame(2, true, List.of());
            checkHidden.accept(sealed, true);
            faces.remove(55);
            slot.sectionMesh.set(new ViewAreaNativeSlotTest.Content(compile(faces, ChunkSectionLayer.SOLID), List.of()));
            checkHidden.accept(sealed, false); // Native mesh already changed, publication has not drained yet.
            OffscreenTerrain.changed(slot);
            checkHidden.accept(OffscreenTerrain.residentFrame(3, true, List.of()), false);
            slot.sectionMesh.set(solid);
            OffscreenTerrain.changed(slot);
            checkHidden.accept(OffscreenTerrain.residentFrame(4, true, List.of()), true);
            checkHidden.accept(OffscreenTerrain.residentFrame(5, false, List.of()), false);
        } finally { OffscreenTerrain.release(storage); }
    }

    @Test void onlyTheInsideOfAClosedRoomIsCertified() {
        var proof = compile(room(), ChunkSectionLayer.SOLID).sealedCells();
        assertNotNull(proof);
        for (int z = 0; z < 16; z++) for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
            boolean inside = x >= 4 && x < 12 && y >= 4 && y < 12 && z >= 4 && z < 12;
            assertEquals(inside, proof.covers(x, y, z, x, y, z));
        }
        assertEquals(512, proof.bytes());
    }

    @Test void openingEvenOneSideOfTheWallInvalidatesTheInterior() {
        for (int axis = 0; axis < 3; axis++) for (int side = 0; side < 2; side++) {
            var faces = room();
            faces.remove((axis * 2 + side) * 100 + 55);
            assertNull(compile(faces, ChunkSectionLayer.SOLID).sealedCells());
        }
    }

    @Test void windowWithTransparentOrPartialGeometryCannotCloseAnOpening() {
        var faces = room();
        int window = 55;
        for (int i = 0; i < 4; i++) if (faces.get(window)[3*i+1] == 9) faces.get(window)[3*i+1] -= .125f;
        assertNull(compile(faces, ChunkSectionLayer.SOLID).sealedCells());
        assertNull(compile(room(), ChunkSectionLayer.CUTOUT).sealedCells());
        assertNull(compile(room(), ChunkSectionLayer.TRANSLUCENT).sealedCells());
        faces = room();
        System.arraycopy(faces.get(window), 0, faces.get(window), 3, 3);
        assertNull(compile(faces, ChunkSectionLayer.SOLID).sealedCells());
    }

    @Test void sameSectionNearPlaneStraddlingAndInvalidBoundsRemainVisible() {
        var proof = compile(room(), ChunkSectionLayer.SOLID).sealedCells();
        double[] inside = {-25, 68, 23, -23, 72, 25};
        // The padded bottom initially overlaps the uncertified wall.
        assertFalse(proof.hides(-32, 64, 16, inside, 0, 70, 24));
        inside[1] = 69;
        assertTrue(proof.hides(-32, 64, 16, inside, 0, 70, 24));
        assertFalse(proof.hides(-32, 64, 16, inside, -24, 70, 24));
        assertFalse(proof.hides(-32, 64, 16, inside, -32.5, 70, 24));
        inside[3] = 1;
        assertFalse(proof.hides(-32, 64, 16, inside, 0, 70, 24));
        inside[3] = Double.NaN;
        assertFalse(proof.hides(-32, 64, 16, inside, 0, 70, 24));
    }
}
