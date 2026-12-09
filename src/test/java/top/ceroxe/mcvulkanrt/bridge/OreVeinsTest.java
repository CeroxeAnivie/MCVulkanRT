package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OreVeinsTest {
    @Test void luminousCutoutsKeepTheirSilhouetteAndGlassIsNotAnEmitter() {
        for(String name:new String[]{"glow_lichen","amethyst_cluster","large_amethyst_bud","budding_amethyst"}) {
            var material=OreVeins.forSprite(Identifier.withDefaultNamespace("block/"+name));
            assertEquals(OreVeins.LUMINOUS_SPRITE,material);
            assertTrue(material.mineral(0xff607158));assertFalse(material.mineral(0x00607158));
        }
        assertEquals(OreVeins.NONE,OreVeins.forSprite(Identifier.withDefaultNamespace("block/purple_stained_glass")));
    }
    @Test void classifiesMineralAndNotItsParentRock() {
        String[][] samples={{"diamond","1ed0d6","8f8f8f"},{"deepslate_lapis","446fdc","3d3d43"},
                {"coal","393c36","686868"},{"deepslate_coal","1f1f1f","2f2f37"},
                {"nether_quartz","d4caba","854242"},{"nether_gold","f8af2b","854242"}};
        for(var s:samples){var ore=OreVeins.forSprite(Identifier.withDefaultNamespace("block/"+s[0]+"_ore"));
            assertTrue(ore.mineral(0xff000000|Integer.parseInt(s[1],16)),s[0]);
            assertFalse(ore.mineral(0xff000000|Integer.parseInt(s[2],16)),s[0]);
            assertFalse(ore.mineral(Integer.parseInt(s[1],16)),s[0]);}
        assertEquals(OreVeins.NONE,OreVeins.forSprite(Identifier.withDefaultNamespace("block/diamond_block")));
    }
}
