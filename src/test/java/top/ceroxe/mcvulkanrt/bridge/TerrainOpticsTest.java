package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class TerrainOpticsTest {
    @Test void vanillaGlassAndIceUseDifferentRefractiveIndices() {
        assertEquals(1.5f,TerrainOptics.indexOfRefraction(Identifier.fromNamespaceAndPath("minecraft","block/glass")));
        assertEquals(1.31f,TerrainOptics.indexOfRefraction(Identifier.fromNamespaceAndPath("minecraft","block/ice")));
    }

    @Test void lavaSpritesBlockLight() {
        assertEquals(true,TerrainOptics.isOpaqueFluidSprite(Identifier.fromNamespaceAndPath("minecraft","block/lava_still")));
    }

    @Test void clearGlassTransmissionIgnoresVanillaGreyRgbButKeepsAlpha() {
        byte[] source={(byte)128,(byte)128,(byte)128,0, 64,96,(byte)128,(byte)255};
        byte[] transmitted=TerrainOptics.clearGlassTransmissionPixels(source);
        assertArrayEquals(new byte[]{(byte)252,(byte)252,(byte)252,0,(byte)252,(byte)252,(byte)252,(byte)255},transmitted);
        assertArrayEquals(new byte[]{(byte)128,(byte)128,(byte)128,0,64,96,(byte)128,(byte)255},source);
    }
}
