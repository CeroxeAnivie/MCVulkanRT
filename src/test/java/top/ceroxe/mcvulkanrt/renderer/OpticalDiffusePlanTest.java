package top.ceroxe.mcvulkanrt.renderer;

import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.NativeLightingPlan;
import top.ceroxe.mcvulkanrt.shaders.DisplayShaderLayout;

import static org.junit.jupiter.api.Assertions.*;
import static top.ceroxe.rt.renderer.api.NativeLightingPlan.Encoding.COMPACT_RESPONSE_UNORM8;
import static top.ceroxe.rt.renderer.api.NativeLightingPlan.Encoding.HDR_FLOAT16;
import static top.ceroxe.rt.renderer.api.NativeLightingPlan.Signal.DIELECTRIC_RADIANCE;
import static top.ceroxe.rt.renderer.api.NativeLightingPlan.Signal.DIELECTRIC_REFINEMENT;
import static top.ceroxe.rt.renderer.api.NativeLightingPlan.Signal.DIRECT_GAIN;
import static top.ceroxe.rt.renderer.api.NativeLightingPlan.Signal.INDIRECT_DIFFUSE;
import static top.ceroxe.rt.renderer.api.NativeLightingPlan.Signal.NORMAL_DISTANCE;

class OpticalDiffusePlanTest {
    @Test void offscreenMediaCanContributeWithoutEnablingCameraRefractionOrBounceGi() {
        var plan = plan(false, true, HDR_FLOAT16);
        assertAll(() -> assertTrue(plan.signals().contains(DIRECT_GAIN)),
                () -> assertTrue(plan.signals().contains(INDIRECT_DIFFUSE)),
                () -> assertTrue(plan.signals().contains(NORMAL_DISTANCE)),
                () -> assertEquals(NativeLightingPlan.DiffuseOutput.MATERIAL_INDEPENDENT, plan.diffuseOutput()),
                () -> assertFalse(plan.signals().contains(DIELECTRIC_RADIANCE)),
                () -> assertEquals(0, plan.giSamples()),
                () -> assertEquals(0f, plan.giStrength()));
    }

    @Test void dryAndCompactFramesDoNotRequestTheOpticalDiffusePair() {
        for (var plan : new NativeLightingPlan[]{plan(false, false, HDR_FLOAT16), plan(true, true, COMPACT_RESPONSE_UNORM8)}) {
            assertFalse(plan.signals().contains(INDIRECT_DIFFUSE));
            assertFalse(plan.signals().contains(NORMAL_DISTANCE));
        }
    }

    @Test void visibleOpticsRequestRefinementWithTheCoarseSignalAndKeepSamplerSlotsStable() {
        var plan = plan(true, false, HDR_FLOAT16);
        assertTrue(plan.signals().contains(DIELECTRIC_RADIANCE));
        assertTrue(plan.signals().contains(DIELECTRIC_REFINEMENT));
        assertEquals(10, DisplayShaderLayout.samplerSlot("DielectricRefinementSampler"));
        assertEquals(12, DisplayShaderLayout.SAMPLERS.size());
    }

    @Test void offscreenMediaDoNotRequestCameraDielectricRefinement() {
        var plan = plan(false, true, HDR_FLOAT16);

        assertFalse(plan.signals().contains(DIELECTRIC_RADIANCE));
        assertFalse(plan.signals().contains(DIELECTRIC_REFINEMENT));
    }

    private static NativeLightingPlan plan(boolean inView, boolean present, NativeLightingPlan.Encoding encoding) {
        return TerrainRenderer.directPlan(30, 20, EnvironmentState.builder().build(), null, 0, inView, present, encoding);
    }
}
