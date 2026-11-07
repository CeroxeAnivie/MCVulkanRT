package top.ceroxe.mcvulkanrt.lighting;

import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.SparseLightSource;
import static org.junit.jupiter.api.Assertions.*;

class SourceBrightnessParityTest {
    @Test void placedHandsAndDroppedItemsUseIdenticalEmissionAndAttenuationSupport() {
        var blocks=new BlockLightIndex();blocks.set(0,0,0,14,0xffcc88);
        var placed=blocks.sparseSources(null,0,(x,y,z)->new net.minecraft.world.phys.AABB(0,0,0,1,1,1)).getFirst();
        assertEquals(.5f,placed.halfX());assertEquals(.5f,placed.halfY());assertEquals(.5f,placed.halfZ());
        var buffer=new DynamicLightBuffer();
        // Main hand, off hand and dropped item all enter the same source contract.
        for(int mode=0;mode<3;mode++) buffer.add(.5,.5,.5,14,0xffcc88,.08f);
        var movingSources=buffer.sparseSources(null);assertEquals(3,movingSources.size());
        for(var moving:movingSources) {
            assertEquals(placed.shape(),moving.shape());
            assertEquals(placed.x(),moving.x());assertEquals(placed.y(),moving.y());assertEquals(placed.z(),moving.z());
            assertEquals(placed.halfX(),moving.halfX());assertEquals(placed.halfY(),moving.halfY());assertEquals(placed.halfZ(),moving.halfZ());
            assertEquals(placed.red(),moving.red());assertEquals(placed.green(),moving.green());assertEquals(placed.blue(),moving.blue());
            assertEquals(placed.intensity(),moving.intensity());assertEquals(placed.range(),moving.range());
            assertEquals(placed.attenuation(),moving.attenuation());assertEquals(placed.composition(),moving.composition());
            assertEquals(SparseLightSource.Layer.DYNAMIC,moving.layer());
            assertEquals(.08f,moving.visibilityRadius());
            assertEquals(moving,moving.withVisibility(SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1,.08f));
            assertNotEquals(moving,moving.withVisibility(SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1,.5f),
                    "Shadow support stays item-sized independently of the native light cell");
        }
    }
}
