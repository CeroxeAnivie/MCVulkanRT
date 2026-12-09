package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FrozenSurfaceTest {
    @Test void solidSubstratesHaveDistinctRoughnessAndDoNotCaptureTransparentIce() {
        float clear=roughness("ice"),blue=roughness("blue_ice"),packed=roughness("packed_ice");
        assertTrue(clear<blue && blue<packed && packed<roughness("snow") && roughness("snow")<roughness("powder_snow"));
        assertEquals(.18f,clear);
        for(String name:new String[]{"ice","frosted_ice_2","water_still","glass","snowy_stone"})
            assertEquals(FrozenSurface.NONE,FrozenSurface.forName(name));
        assertEquals(SurfaceRoughness.UNSPECIFIED,SurfaceRoughness.fallback(Identifier.fromNamespaceAndPath("example","textures/block/blue_ice.png")));
    }

    private static float roughness(String name) {
        return SurfaceRoughness.fallback(Identifier.withDefaultNamespace("textures/block/"+name+".png"));
    }
}
