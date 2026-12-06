package top.ceroxe.mcvulkanrt.bridge;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PhotographicLutTest {
    private static final int HEADER_BYTES = 24;
    private static final int BYTE_LIMIT = 2 * 1024 * 1024;

    private static ByteArrayInputStream strip(int width, int height, int bytes) {
        byte[] encoded = new byte[bytes];
        ByteBuffer.wrap(encoded).putLong(0x89504e470d0a1a0aL).putInt(13).putInt(0x49484452)
                .putInt(width).putInt(height);
        return new ByteArrayInputStream(encoded);
    }

    @Test void rejectsBadShapeWithoutReadingPastDimensions() {
        int length = HEADER_BYTES + 128;
        for (int[] size : new int[][]{{1, 1}, {8, 3}, {4225, 65}, {Integer.MAX_VALUE, Integer.MAX_VALUE}}) {
            var input = strip(size[0], size[1], length);
            var error = assertThrows(IOException.class, () -> PhotographicLut.readStrip(input));
            assertTrue(error.getMessage().contains("N²"));
            assertEquals(length - HEADER_BYTES, input.available());
        }
    }

    @Test void validEdgeSizesStillEnforceTheEncodedFileLimit() {
        int length = BYTE_LIMIT + 128;
        for (int edge : new int[]{2, 64}) {
            var input = strip(edge * edge, edge, length);
            var error = assertThrows(IOException.class, () -> PhotographicLut.readStrip(input));
            assertEquals("PNG exceeds 2 MiB", error.getMessage());
            assertEquals(length - BYTE_LIMIT - 1, input.available());
        }
    }
}
