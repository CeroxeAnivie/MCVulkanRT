package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import static org.junit.jupiter.api.Assertions.*;

final class AtlasMaterialProfileTest {
    @Test void waterAndGlassRemainTransmissiveWithDistinctOpticsInThePublishedShadowMaterial() {
        var water=AtlasReader.profile("block/water_flow");
        var glass=AtlasReader.profile("block/red_stained_glass");
        var waterMaterial=AtlasReader.material(1,2,water,MaterialAsset.BlendMode.TRANSLUCENT);
        var glassMaterial=AtlasReader.material(3,4,glass,MaterialAsset.BlendMode.TRANSLUCENT);
        assertEquals(MaterialAsset.BlendMode.TRANSLUCENT,waterMaterial.blendMode());
        assertEquals(MaterialAsset.BlendMode.TRANSLUCENT,glassMaterial.blendMode());
        assertEquals(.96f,waterMaterial.transmission());assertEquals(1.333f,waterMaterial.indexOfRefraction());
        assertEquals(.94f,glassMaterial.transmission());assertEquals(1.52f,glassMaterial.indexOfRefraction());
        assertEquals(2,waterMaterial.baseColorTextureId());assertEquals(4,glassMaterial.baseColorTextureId());
        assertTrue(waterMaterial.doubleSided());assertTrue(glassMaterial.doubleSided());
    }
    @Test void knownMaterialsGetDistinctOpticalProfilesAndUnknownsStayConservative() {
        var glass=AtlasReader.profile("block/white_stained_glass");
        var water=AtlasReader.profile("block/water_still");
        var ice=AtlasReader.profile("block/ice");
        var metal=AtlasReader.profile("block/iron_block");
        var foliage=AtlasReader.profile("block/oak_leaves");
        var unknown=AtlasReader.profile("modded/mystery_surface");

        assertTrue(glass.transmission()>.9f);
        assertTrue(water.transmission()>.9f);
        assertNotEquals(glass.indexOfRefraction(),water.indexOfRefraction());
        assertTrue(ice.transmission()>.7f && ice.transmission()<glass.transmission());
        assertTrue(metal.metallic()>.7f && metal.transmission()==0);
        assertTrue(foliage.roughness()>.9f && foliage.transmission()==0);
        assertEquals(0,unknown.metallic());
        assertEquals(0,unknown.transmission());
    }
    @Test void everyPublishedBlendVariantRemainsValidAndMaskedGlassRetainsItsOptics() {
        var glass=AtlasReader.profile("block/white_stained_glass");
        for(var mode:MaterialAsset.BlendMode.values()) {
            var material=AtlasReader.material(1,2,glass,mode);
            assertEquals(mode,material.blendMode());
            assertEquals(mode==MaterialAsset.BlendMode.OPAQUE?0:glass.transmission(),material.transmission());
            assertEquals(glass.indexOfRefraction(),material.indexOfRefraction());
        }
    }
    @Test void opaqueIceAndUnrelatedSpriteNamesDoNotCreateInvisibleDielectrics() {
        for(String path:new String[]{"block/packed_ice","block/blue_ice","block/spice","block/watermelon","item/glass_bottle"})
            assertEquals(0,AtlasReader.profile(path).transmission(),path);
        assertTrue(AtlasReader.profile("block/light_blue_stained_glass_pane_top").transmission()>.9f);
        assertTrue(AtlasReader.profile("block/frosted_ice_3").transmission()>.7f);
    }
}
