package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DiffuseTransportTest {
    private static DiffuseTransport.Brick[] scene(){return new DiffuseTransport.Brick[DiffuseTransport.CELLS/64];}
    @Test void incidentLightCrossesSectionSeamsAndDecaysWithoutChangingHue(){
        var sections=scene();var left=new DiffuseTransport.Brick();sections[0]=left;
        sections[1]=DiffuseTransport.AIR;int purple=0xa018e0;left.seed[3]=purple;
        DiffuseTransport.open(left,3,3,1,1);
        int[] rgba=DiffuseTransport.solve(sections);
        assertTrue((rgba[4]&255)>0);assertTrue((rgba[4]&255)<(rgba[3]&255));assertTrue((rgba[5]&255)<(rgba[4]&255));
        assertTrue(((rgba[4]>>16)&255)>(rgba[4]&255));assertTrue((rgba[4]&255)>((rgba[4]>>8)&255));
    }
    @Test void sealedAndMisalignedAperturesRejectLightEvenAcrossASectionBoundary(){
        var sections=scene();var left=new DiffuseTransport.Brick();var right=new DiffuseTransport.Brick();sections[0]=left;sections[1]=right;
        left.seed[3]=0xffffff;DiffuseTransport.open(left,3,3,0,1);DiffuseTransport.open(right,0,0,2,1);
        assertEquals(0,DiffuseTransport.solve(sections)[4]);DiffuseTransport.open(right,0,0,0,1);
        assertNotEquals(0,DiffuseTransport.solve(sections)[4]);left.seed[3]=0;assertEquals(0,DiffuseTransport.solve(sections)[4]);
    }
}
