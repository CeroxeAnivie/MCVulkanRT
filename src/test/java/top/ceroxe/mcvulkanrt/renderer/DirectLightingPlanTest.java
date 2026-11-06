package top.ceroxe.mcvulkanrt.renderer;

import java.util.Set;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.NativeLightingPlan;
import top.ceroxe.rt.renderer.api.NativeLightingStyle;
import static org.junit.jupiter.api.Assertions.*;

class DirectLightingPlanTest {
    @Test void directPlanCannotAllocateOrRequestAnIndirectSignal() {
        var plan=TerrainRenderer.directPlan(1280,800,null);
        assertEquals(Set.of(NativeLightingPlan.Signal.DIRECT_GAIN),plan.signals());
        assertEquals(NativeLightingPlan.Encoding.COMPACT_UNORM8,plan.encoding());
        assertEquals(0,plan.giSamples());
        assertEquals(0,plan.giStrength());
    }
    @Test void onlyAdditionalDynamicLightUsesTheLegacyBoost() {
        var style=TerrainRenderer.directPlan(1280,800,null).style();
        assertEquals(NativeLightingStyle.AdditionMode.DYNAMIC_ONLY_V1,style.additionMode());
        assertEquals(1,style.directGain(0,0,0,1,0,.25f,0,0,1,0,1));
        assertEquals(4,style.directGain(0,0,0,1,0,.25f,.25f,0,1,0,1));
        assertEquals(1,style.directGain(0,.5f,0,1,0,.9f,.25f,0,1,0,1));
        assertEquals(.25f,style.directGain(1,1,0,1,0,0,0,0,1,0,1),.001f);
        assertEquals(128,style.encodeGain8(1));
        assertEquals(1,style.decodeGain8(128));
    }
}
