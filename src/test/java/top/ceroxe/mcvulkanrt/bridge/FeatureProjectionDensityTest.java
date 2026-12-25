package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.MaterialAsset;

import static org.junit.jupiter.api.Assertions.*;

class FeatureProjectionDensityTest {
    private static final int DIRECTORY = 256 * 256;
    private static final int PAYLOAD = (4 + DIRECTORY) * Integer.BYTES;
    private static final FeatureGeometry.Material GLASS = new FeatureGeometry.Material(null, true, true);
    private static final FeatureGeometry.Material OPAQUE = new FeatureGeometry.Material(null, true,
            new PipelineSurface(MaterialAsset.BlendMode.OPAQUE, 0));

    @Test
    void allWidthsPreserveWorldTileAddressingAndCompactWireLayout() {
        var field = new FeatureProjection();
        for (int width = 1; width <= 16; width++) {
            field.begin(0, 0, 0, 0, 1, 0, width); // u=x; v=-z; depth=y
            // Separate tiles with distinct opacity; width=odd exercises two tiles sharing a uint.
            addQuad(field, -1, 0, -1, 0, 0x40ffffff);
            addQuad(field, 0, 1, 0, 1, 0xa0ffffff);
            assertTrue(field.covers(-.001, -.001, .5));
            assertTrue(field.covers(0, 0, .5));
            assertTrue(field.covers(.999, .999, .5));
            assertFalse(field.covers(1, 1, .5));
            assertFalse(field.covers(-1.001, -.001, .5));
            assertFalse(field.covers(-.001, 0, .5));
            assertFalse(field.covers(0, 0, 2));

            var bytes = field.data();
            int area = width * width;
            int packedBytes = (2 * area + 3) & ~3;
            assertEquals(width, bytes.getInt(0));
            assertEquals(2, bytes.getInt(4));
            assertEquals(0, bytes.getInt(8));
            assertEquals(2 * area, bytes.getInt(12));
            assertEquals(PAYLOAD + 2 * area * 4 + packedBytes, bytes.remaining());
            int negative = tile(bytes, -1, -1), zero = tile(bytes, 0, 0);
            assertNotEquals(negative, zero);
            for (int site = 0; site < area; site++) {
                assertSite(bytes, negative * area + site, 0x40);
                assertSite(bytes, zero * area + site, 0xa0);
            }
            int opacityStart = PAYLOAD + bytes.getInt(12) * 4;
            for (int i = 2 * area; i < packedBytes; i++) assertEquals(0, bytes.get(opacityStart + i));
        }
    }

    @Test
    void hullsKeepTheirWorldSpacePacketAndDoNotDisplaceOpacityIncorrectly() {
        var field = new FeatureProjection();
        int[] reference = null;
        for (int width : new int[]{16, 3, 1}) {
            field.begin(0, 0, 0, 0, 1, 0, width);
            addQuad(field, -1, 0, -1, 0, 0x40ffffff);
            float[] p = {-1,0,-1, 1,0,-1, -1,2,-1, 1,2,-1, -1,0,1, 1,0,1, -1,2,1, 1,2,1};
            int[] i = {0,2,6,6,4,0, 1,5,7,7,3,1, 0,4,5,5,1,0,
                       2,3,7,7,6,2, 0,1,3,3,2,0, 4,6,7,7,5,4};
            field.add(mesh(p, new int[8], i), AffineTransform.identity(), OPAQUE, null, null, 0, 0);
            var bytes = field.data();
            assertEquals(1, bytes.getInt(4));
            assertEquals(1, bytes.getInt(8));
            assertEquals(width * width + 16, bytes.getInt(12));
            int offset = PAYLOAD + width * width * 4;
            var hull = new int[16];
            for (int k = 0; k < 16; k++) hull[k] = bytes.getInt(offset + k * 4);
            assertEquals(2f, bytes.getFloat(offset + 12));
            if (reference == null) reference = hull;
            else for (int k = 0; k < 16; k++) {
                assertEquals(Float.intBitsToFloat(reference[k]), Float.intBitsToFloat(hull[k]), 1e-7f, "hull word " + k);
            }
            assertSite(bytes, 0, 0x40);
        }
    }

    @Test
    void legacyBeginAndInvalidProjectionClearThePreviousTileState() {
        var field = new FeatureProjection();
        assertThrows(IllegalArgumentException.class, () -> field.begin(0, 0, 0, 0, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> field.begin(0, 0, 0, 0, 1, 0, 17));
        field.begin(0, 0, 0, 0, 1, 0);
        addQuad(field, 0, 1, 0, 1, 0xa0ffffff);
        assertEquals(16, field.data().getInt(0));
        field.begin(0, 0, 0, 0, 1, 0, 5);
        assertFalse(field.covers(0, 0, .5));
        assertEquals(5, field.data().getInt(0));
        assertEquals(0, field.data().getInt(4));
        field.begin(0, 0, 0, 0, 0, 0, 3);
        assertFalse(field.covers(0, 0, .5));
        var invalid = field.data();
        assertEquals(16, invalid.remaining());
        for (int i = 0; i < 16; i += 4) assertEquals(0, invalid.getInt(i));
    }

    private static void assertSite(ByteBuffer bytes, int site, int alpha) {
        int encoded = bytes.getInt(PAYLOAD + site * 4);
        assertEquals(Float.floatToRawIntBits(1f) | 1, encoded);
        int address = PAYLOAD + (bytes.getInt(12) + (site >>> 2)) * 4;
        assertEquals(alpha, (bytes.getInt(address) >>> ((site & 3) * 8)) & 255);
    }

    private static int tile(ByteBuffer bytes, int x, int y) {
        int key = ((y & 1023) << 22) | ((x & 1023) << 12);
        int cell = (y & 255) * 256 + (x & 255);
        for (int count = 0; count < DIRECTORY; count++, cell = (cell + 1) & 65535) {
            int entry = bytes.getInt((4 + cell) * 4);
            assertNotEquals(0, entry, "missing world tile");
            if ((entry & ~4095) == key) return (entry & 4095) - 1;
        }
        throw new AssertionError("Missing world tile");
    }

    private static void addQuad(FeatureProjection field, float l, float r, float b, float t, int tint) {
        field.add(mesh(new float[]{l,1,-b, r,1,-b, r,1,-t, l,1,-t}, new int[]{tint,tint,tint,tint},
                new int[]{0,1,2,2,3,0}), AffineTransform.identity(), GLASS, null, null, 0, 0);
    }

    private static FeatureVertices mesh(float[] p, int[] color, int[] i) {
        return new FeatureVertices(p, new float[0], new float[0], new float[0], color, i);
    }
}
