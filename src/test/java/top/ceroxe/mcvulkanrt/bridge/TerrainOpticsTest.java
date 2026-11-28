package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class TerrainOpticsTest {
    @Test void vanillaGlassIceAndWaterUseDifferentRefractiveIndices() {
        assertEquals(1.5f,TerrainOptics.indexOfRefraction(Identifier.fromNamespaceAndPath("minecraft","block/glass")));
        assertEquals(1.31f,TerrainOptics.indexOfRefraction(Identifier.fromNamespaceAndPath("minecraft","block/ice")));
        assertEquals(1.333f,TerrainOptics.indexOfRefraction(Identifier.fromNamespaceAndPath("minecraft","block/water_still")));
        assertEquals(1.333f,TerrainOptics.indexOfRefraction(Identifier.fromNamespaceAndPath("minecraft","block/water_overlay")));
    }

    @Test void flowingWaterRemainsTransmissiveWhileLavaDoesNot() {
        assertEquals(false,TerrainOptics.isOpaqueFluidSprite(Identifier.fromNamespaceAndPath("minecraft","block/water_flow")));
        assertEquals(true,TerrainOptics.isOpaqueFluidSprite(Identifier.fromNamespaceAndPath("minecraft","block/lava_still")));
    }
}
