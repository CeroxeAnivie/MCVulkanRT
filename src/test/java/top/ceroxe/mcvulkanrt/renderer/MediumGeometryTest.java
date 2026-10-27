package top.ceroxe.mcvulkanrt.renderer;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MediumGeometryTest {
    @Test void flowingAndFlatFluidVolumesAreClosedManifolds() {
        for(float[] heights:new float[][]{{1,1,1,1},{.8888889f,.8888889f,.8888889f,.8888889f},{.12f,.55f,.88f,.34f}})
            assertTrue(MediumScene.prism(1,1,heights[0],heights[1],heights[2],heights[3]).isClosedManifold());
    }
}
