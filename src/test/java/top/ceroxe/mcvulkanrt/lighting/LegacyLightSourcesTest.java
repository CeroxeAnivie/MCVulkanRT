package top.ceroxe.mcvulkanrt.lighting;

import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.SparseLightSource;
import static org.junit.jupiter.api.Assertions.*;

class LegacyLightSourcesTest {
    @Test void blockPublicationUsesCenterBoxVisibilityWithTheOriginalLevelSupport() {
        var index=new BlockLightIndex();
        index.set(2,64,-3,14,0xff8000);
        var sources=index.sparseSources(null,0,(x,y,z)->new net.minecraft.world.phys.AABB(0,0,0,1,1,1));
        var source=sources.getFirst();
        assertEquals(SparseLightSource.Visibility.CENTER_BOX_SUPPORT_V1,source.visibility());
        assertEquals(SparseLightSource.Attenuation.MANHATTAN_LINEAR,source.attenuation());
        assertEquals(2.5,source.x());assertEquals(64.5,source.y());assertEquals(-2.5,source.z());
        assertEquals(.5f,source.halfX());assertEquals(.5f,source.halfY());assertEquals(.5f,source.halfZ());
        assertEquals(14,source.range());assertEquals(14/15f,source.intensity());
        assertEquals(SparseLightSource.Layer.STATIC,source.layer());
    }
    @Test void dynamicPublicationUsesTheOriginalSphereEndpointRatherThanTheBoxFace() {
        var buffer=new DynamicLightBuffer();
        buffer.begin();buffer.add(2.25,64.75,-3.25,10,0x0080ff,.08f);
        var source=buffer.sparseSources(null).getFirst();
        assertEquals(SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1,source.visibility());
        assertEquals(SparseLightSource.Attenuation.MANHATTAN_LINEAR,source.attenuation());
        assertEquals(10,source.range());assertEquals(10/15f,source.intensity());
        // Field support keeps the source voxel; only the shadow endpoint uses the physical radius.
        assertEquals(.5f,source.halfX());assertEquals(.5f,source.halfY());assertEquals(.5f,source.halfZ());
        assertEquals(.08f,source.visibilityRadius());
        assertEquals(SparseLightSource.Layer.DYNAMIC,source.layer());
        buffer.begin();assertTrue(buffer.sparseSources(null).isEmpty());
    }
}
