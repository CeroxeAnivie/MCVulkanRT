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
        assertEquals(NativeLightingPlan.Encoding.COMPACT_RESPONSE_UNORM8,plan.encoding());
        assertEquals(0,plan.giSamples());
        assertEquals(0,plan.giStrength());
    }
    @Test void allSourceLayersUseNativeResponseWithoutLegacyBoost() {
        var style=TerrainRenderer.directPlan(1280,800,null).style();
        assertEquals(NativeLightingStyle.AdditionMode.HOST_RESPONSE_RATIO_V1,style.additionMode());
        assertEquals(0,style.localBoost());
        assertEquals(0,style.localDimming());
        assertEquals(255,style.maximumGain());
        var encoding=NativeLightingPlan.Encoding.COMPACT_RESPONSE_UNORM8;
        assertEquals(128,style.encodeGain8(1,encoding));
        assertEquals(1,style.decodeGain8(128,encoding));
        assertEquals(255,style.encodeGain8(255,encoding));
        assertEquals(255,style.decodeGain8(255,encoding),.001f);
    }
}
