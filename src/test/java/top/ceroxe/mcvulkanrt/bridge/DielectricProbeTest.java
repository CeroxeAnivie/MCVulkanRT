package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DielectricProbeTest {
    @Test void compactPaletteMatchesBothSelectorWordsAndRetainsCoarseGuide() {
        // Packed RGB8 endpoints: (0,64,128) and (224,128,0), with the low-word sentinel bias.
        float[] block={0x804001,0x0080e0,7<<21,3 | (7<<21)};
        for(int lane=0;lane<16;lane++) {
            double f=lane==7 || lane==15 ? 1 : lane==8 ? 3./7 : 0;
            assertArrayEquals(new float[]{linear(224*f),linear(64+64*f),linear(128*(1-f)),-2.5f},
                    DielectricProbe.compactSample(block,lane,-2.5f),2e-6f);
        }
    }
    private static float linear(double encoded) {
        double q=encoded/255.;
        return (float)(q*q/Math.max(.00001,1-q*q));
    }
    @Test void rejectedTileIsDistinctFromAValidBlackTransport() {
        assertNull(DielectricProbe.compactSample(new float[4],0,2));
        assertArrayEquals(new float[]{0,0,0,2},DielectricProbe.compactSample(new float[]{1,0,0,0},0,2));
        assertThrows(IllegalArgumentException.class,()->DielectricProbe.compactSample(new float[4],16,2));
    }
}
