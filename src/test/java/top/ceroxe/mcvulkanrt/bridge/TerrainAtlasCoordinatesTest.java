package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainAtlasCoordinatesTest {
    @Test void bothEncodingsPreserveAllCornerBitsAndDoNotBorrowWorkerScratch() {
        int faces=512;
        for(int distinct:new int[]{1, 256, 257}) {
            var source=ByteBuffer.allocate(7+faces*4*28).order(ByteOrder.LITTLE_ENDIAN).position(7);
            for(int q=0;q<faces;q++) for(int i=0;i<8;i++)
                source.putInt(7+(q*4+i/2)*28+16+(i%2)*4, i==0?0x80000000:0x3f000000+(q%distinct)*8+i);
            var first=TerrainAtlasCoordinates.capture(source,faces*4);
            assertEquals(distinct==257?faces*32:distinct*32+faces,first.bytes());
            assertTrue(TerrainAtlasCoordinates.same(first,TerrainAtlasCoordinates.capture(source,faces*4)));
            for(int i=0;i<faces*8;i++)assertEquals(source.getInt(7+i/2*28+16+i%2*4),Float.floatToRawIntBits(first.get(i)));
            source.putInt(23,0);
            assertFalse(TerrainAtlasCoordinates.same(first,TerrainAtlasCoordinates.capture(source,faces*4)));
            assertEquals(0x80000000,Float.floatToRawIntBits(first.get(0)));
        }
    }
}
