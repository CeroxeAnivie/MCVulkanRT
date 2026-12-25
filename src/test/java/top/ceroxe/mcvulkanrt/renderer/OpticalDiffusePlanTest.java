package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.OpticalMediumMesh;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.Medium;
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
    @Test void optionalBounceUsesOneGuidedUnitAlbedoPacketWithOrWithoutMedia() {
        for(boolean medium:new boolean[]{false,true}){
            var plan=TerrainRenderer.directPlan(33,25,131,97,EnvironmentState.neutral(),null,0,medium,medium,HDR_FLOAT16,2);
            assertEquals(2,plan.giSamples());assertTrue(plan.giStrength()>0);
            assertEquals(NativeLightingPlan.DiffuseOutput.MATERIAL_INDEPENDENT,plan.diffuseOutput());
            assertTrue(plan.signals().containsAll(List.of(DIRECT_GAIN,INDIRECT_DIFFUSE,NORMAL_DISTANCE)));
            assertFalse(plan.signals().contains(NativeLightingPlan.Signal.DIRECT_GAIN_REFINEMENT));
        }
        assertThrows(IllegalArgumentException.class,()->TerrainRenderer.directPlan(33,25,131,97,
                EnvironmentState.neutral(),null,0,false,false,COMPACT_RESPONSE_UNORM8,2));
    }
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

    @Test void dryReceiversNeedGeometryButNotIndirectLight() {
        for(int width:new int[]{30,37,90}){
            var dry=TerrainRenderer.directPlan(width,60,90,60,EnvironmentState.neutral(),null,0,false,false,HDR_FLOAT16);
            assertTrue(dry.signals().contains(NORMAL_DISTANCE));
            assertFalse(dry.signals().contains(INDIRECT_DIFFUSE));
            assertEquals(0,dry.giSamples());
        }
        var compact=plan(true,true,COMPACT_RESPONSE_UNORM8);
        assertFalse(compact.signals().contains(INDIRECT_DIFFUSE));
        assertTrue(compact.signals().contains(NORMAL_DISTANCE));
        assertTrue(compact.signals().contains(NativeLightingPlan.Signal.RECEIVER_IDENTITY));
    }

    @Test void visibleOpticsRequestRefinementWithTheCoarseSignalAndKeepSamplerSlotsStable() {
        var plan = plan(true, false, HDR_FLOAT16);
        assertTrue(plan.signals().contains(DIELECTRIC_RADIANCE));
        assertTrue(plan.signals().contains(DIELECTRIC_REFINEMENT));
        assertEquals(10, DisplayShaderLayout.samplerSlot("DielectricRefinementSampler"));
        assertEquals(12, DisplayShaderLayout.SAMPLERS.size());
    }

    @Test void pixelAlignedLightingReservesThePlanesNativeActuallyPublishes() {
        var plan=TerrainRenderer.directPlan(2560,1494,2560,1494,EnvironmentState.neutral(),null,0,true,true,HDR_FLOAT16);
        assertTrue(plan.signals().contains(DIELECTRIC_RADIANCE));
        assertFalse(plan.signals().contains(DIELECTRIC_REFINEMENT));
        assertTrue(plan.signals().contains(INDIRECT_DIFFUSE));
        assertTrue(plan.signals().contains(NORMAL_DISTANCE));
    }

    @Test void refinementRequiresAJobThatFitsTheAtlasAndViewportBudgets() {
        assertTrue(ShadowSampling.canRefineDielectric(854,498,2560,1494));
        assertTrue(ShadowSampling.canRefineDielectric(640,374,2560,1494));
        assertTrue(ShadowSampling.canRefineDielectric(2560,747,2560,1494));
        assertFalse(ShadowSampling.canRefineDielectric(639,374,2560,1494));
        assertFalse(ShadowSampling.canRefineDielectric(600,747,599,1494));
        assertFalse(ShadowSampling.canRefineDielectric(1,1,2,2));
        assertFalse(ShadowSampling.canRefineDielectric(4,4,8,8));
        assertTrue(ShadowSampling.canRefineDielectric(8,8,16,16));
    }

    @Test void offscreenMediaDoNotRequestCameraDielectricRefinement() {
        var plan = plan(false, true, HDR_FLOAT16);

        assertFalse(plan.signals().contains(DIELECTRIC_RADIANCE));
        assertFalse(plan.signals().contains(DIELECTRIC_REFINEMENT));
    }

    @Test void explicitTransmissionQualityIsIndependentOfMediumNameAndShadowDivisor() {
        String previous=System.getProperty("mcvulkanrt.pixelAlignedTransmission");
        try {
            System.clearProperty("mcvulkanrt.pixelAlignedTransmission");
            for (String profile : List.of("glass", "stained_glass:cyan"))
                assertFalse(ShadowSampling.pixelAlignedTransmission(optics(profile),true));
            System.setProperty("mcvulkanrt.pixelAlignedTransmission","true");
            assertFalse(ShadowSampling.pixelAlignedTransmission(optics(null),true));
            for (String profile : List.of("glass", "stained_glass:cyan", "water", "pack:custom")) {
                var optics=optics(profile);
                assertTrue(ShadowSampling.pixelAlignedTransmission(optics,true));
                assertFalse(ShadowSampling.pixelAlignedTransmission(optics,false));
                for(int divisor=1;divisor<=5;divisor++) {
                    assertEquals(961,ShadowSampling.extent(961,divisor,true));
                    assertEquals(541,ShadowSampling.extent(541,divisor,true));
                }
            }
        } finally {
            if(previous==null)System.clearProperty("mcvulkanrt.pixelAlignedTransmission");
            else System.setProperty("mcvulkanrt.pixelAlignedTransmission",previous);
        }
    }

    @Test void dryAndWaterOnlyScenesRetainConfiguredShadowGrid() {
        assertFalse(ShadowSampling.pixelAlignedTransmission(optics(null),true));
        assertFalse(ShadowSampling.pixelAlignedTransmission(optics("water"),true));
        assertEquals(321,ShadowSampling.extent(961,3,false));
        assertEquals(181,ShadowSampling.extent(541,3,false));
    }

    @Test void quarterGridRoundsEachAxisUpWithoutLosingOpticalDiffuse() {
        int width=ShadowSampling.extent(2560,4,false),height=ShadowSampling.extent(1494,4,false);
        assertEquals(640,width);
        assertEquals(374,height);
        var plan=TerrainRenderer.directPlan(width,height,2560,1494,EnvironmentState.neutral(),null,0,true,true,HDR_FLOAT16);
        assertTrue(plan.signals().contains(INDIRECT_DIFFUSE));
        assertTrue(plan.signals().contains(NORMAL_DISTANCE));
    }

    private static TerrainFrame.OpticalSections optics(String profile) {
        var sections=profile==null ? List.<TerrainFrame.OpticalSection>of() : List.of(
                new TerrainFrame.OpticalSection(64,0,0,List.of(new OpticalMediumMesh(profile,Medium.vacuum(),
                        new float[]{0,0,0,1,0,0,0,1,0},new int[]{0,1,2}))));
        return new TerrainFrame.OpticalSections(new Object(),1,0,sections,sections,List.of());
    }

    private static NativeLightingPlan plan(boolean inView, boolean present, NativeLightingPlan.Encoding encoding) {
        return TerrainRenderer.directPlan(30, 20, 90, 60, EnvironmentState.neutral(), null, 0, inView, present, encoding);
    }
}
