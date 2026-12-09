package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PracticalLightsTest {
    @Test void torchSupportCarriesAllThreeColourChannelsWithoutChangingTheLightCentre(){
        var section=new PracticalLights();var near=new PracticalLights.Nearby();
        section.offer(3,4,5,14,PracticalLights.TORCH_PAYLOAD|0xf39b65,false);
        near.include(section,16,0,0,16,4,5);
        assertEquals(19.5f,near.component(0,0));
        int word=Float.floatToRawIntBits(near.component(0,3));
        assertEquals(0xf39b65,word&0xffffff);assertEquals(14,(word>>>24)&15);
        assertNotEquals(0,word&PracticalLights.TORCH_PAYLOAD);
    }
    @Test void separateSourcesSurviveSectionClusteringAndDarkRebuildsRemoveThem(){
        var section=new PracticalLights();var near=new PracticalLights.Nearby();
        section.offer(3,4,5,15,0xe8a850,false);section.offer(13,4,5,15,0xc89040,false);
        section.offer(3,4,5,11,0xb018de,true);near.include(section,16,0,0,16,4,5);
        assertEquals(3,near.count);assertEquals(19.5f,near.component(0,0));assertEquals(0xe8a850,Float.floatToRawIntBits(near.component(0,3))&0xffffff);
        assertTrue(near.component(1,3)<0 || near.component(2,3)<0);
        section.clear();near.clear();near.include(section,16,0,0,16,4,5);assertEquals(0,near.count);
    }
    @Test void cappedListKeepsCloseSourcesAndDoesNotAcceptDistantCandidates(){
        var section=new PracticalLights();var near=new PracticalLights.Nearby();section.offer(1,1,1,15,0xffffff,false);
        near.include(section,100,0,0,0,0,0);assertEquals(0,near.count);
        for(int i=0;i<50;i++)near.include(section,30-i,0,0,0,0,0);
        assertEquals(PracticalLights.LIMIT,near.count);assertTrue(Math.abs(near.component(0,0))<1);
        for(int i=1;i<near.count;i++)assertTrue(Math.abs(near.component(i-1,0))<=Math.abs(near.component(i,0)));
    }
}
