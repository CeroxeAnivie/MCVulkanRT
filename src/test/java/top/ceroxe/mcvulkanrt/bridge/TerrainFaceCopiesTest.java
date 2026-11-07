package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainFaceCopiesTest {
    private static final int[] QUAD={0,1,2,2,3,0};
    private static ByteBuffer faces() {
        var bytes=ByteBuffer.allocate(12*28);
        for(int vertex=0;vertex<4;vertex++)for(int b=0;b<28;b++) {
            byte value=(byte)(vertex*28+b);
            bytes.put(vertex*28+b,value);
            bytes.put((4+((4-vertex)&3))*28+b,value);
            bytes.put((8+vertex)*28+b,value);
        }
        return bytes;
    }
    @Test void onlyProducerMarkedReverseCopyIsRemovedAndAnIdenticalUnmarkedSurfaceStays() {
        var vertices=faces();var original=vertices.array().clone();
        var indices=TerrainFaceCopies.indices(vertices,12,18,i->i/6*4+QUAD[i%6],new int[]{4});
        assertArrayEquals(new int[]{0,1,2,2,3,0,8,9,10,10,11,8},indices);
        assertArrayEquals(original,vertices.array(),"MC raster geometry and attributes remain unchanged");
    }
    @Test void nativeTransparencySortingDoesNotConfuseExplicitCopyIdentity() {
        int[] sorted={8,9,10,10,11,8,4,5,6,6,7,4,0,1,2,2,3,0};
        assertArrayEquals(new int[]{8,9,10,10,11,8,0,1,2,2,3,0},
                TerrainFaceCopies.indices(faces(),12,18,i->sorted[i],new int[]{4}));
    }
    @Test void aChangedAlphaUvOrLightmapCannotBeDroppedAsAFluidBackFaceCopy() {
        for(int byteOffset:new int[]{0,12,15,16,24,26,27}) {
            var bytes=faces();bytes.put(4*28+byteOffset,(byte)(bytes.get(4*28+byteOffset)+1));
            assertThrows(IllegalArgumentException.class,
                    ()->TerrainFaceCopies.indices(bytes,12,18,i->i/6*4+QUAD[i%6],new int[]{4}),
                    "Changed source byte "+byteOffset+" must fail capture rather than lose a real surface");
        }
        assertThrows(IllegalArgumentException.class,
                ()->TerrainFaceCopies.indices(faces(),12,18,i->i/6*4+QUAD[i%6],new int[]{4,4}));
    }
}
