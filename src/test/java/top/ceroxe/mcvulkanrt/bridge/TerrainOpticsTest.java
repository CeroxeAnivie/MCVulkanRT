package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class TerrainOpticsTest {
    @Test void vanillaGlassAndIceUseDifferentRefractiveIndices() {
        assertEquals(1.5f,TerrainOptics.indexOfRefraction(Identifier.fromNamespaceAndPath("minecraft","block/glass")));
        assertEquals(1.31f,TerrainOptics.indexOfRefraction(Identifier.fromNamespaceAndPath("minecraft","block/ice")));
    }

    @Test void lavaSpritesBlockLight() {
        assertEquals(true,TerrainOptics.isOpaqueFluidSprite(Identifier.fromNamespaceAndPath("minecraft","block/lava_still")));
    }
}
