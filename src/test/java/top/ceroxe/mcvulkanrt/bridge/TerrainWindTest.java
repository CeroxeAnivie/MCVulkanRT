package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainWindTest {
    @Test void nearestWindCoverageUsesTheActuallyPublishedRgbaBytes(){
        byte[] page={0,0,(byte)254,(byte)255,0,0,(byte)255,(byte)128,
                0,0,(byte)255,0,0,0,(byte)255,(byte)255};
        var weights=TerrainWind.Weights.fromAtlas(2,2,page);
        assertEquals(0,weights.at(.49f,.49f));
        assertEquals(128/255f,weights.at(.5f,.49f));
        assertEquals(0,weights.at(.49f,.5f));
        assertEquals(1,weights.at(1,1));
        assertNull(TerrainWind.Weights.fromAtlas(1,1,new byte[4]));
    }

    @Test void negativeAndFarOriginsUseTheSameVanillaCameraSplit(){
        assertEquals(-.125f,TerrainWind.Frame.relative(-32,-31.125,.75f));
        assertEquals(-.125f,TerrainWind.Frame.relative(29_999_968,29_999_968.875,.75f));
        var w=TerrainWind.Weights.fromAtlas(1,1,new byte[]{0,0,(byte)255,(byte)255});
        var a=new TerrainWind.Frame(w,-31.125,0,-127.5,1,.5f);
        var b=new TerrainWind.Frame(w,-31.125-64,0,-127.5-64,1,.5f);
        assertEquals(a.wave(-32,0,-128,.75f,1,.25f,1),b.wave(-96,0,-192,.75f,1,.25f,1));
        assertEquals(a.wave(-32,0,-128,.75f,1,.25f,1)*.25f,a.wave(-32,0,-128,.75f,1,.25f,.5f));
        assertEquals(0,a.wave(-32,0,-128,.75f,28,.25f,1));
        assertEquals(0,TerrainWind.Frame.STILL.wave(-32,0,-128,.75f,1,.25f,1));
        assertNotEquals(a,new TerrainWind.Frame(w,a.eyeX(),a.eyeY(),a.eyeZ(),Math.nextUp(a.phaseA()),a.phaseB()));
    }

    @Test void copiedMaskSurvivesAtlasRetirementAndDifferentAtlasObjectsDoNotMatch(){
        byte[] pixels={0,0,(byte)255,(byte)217};
        var first=TerrainWind.Weights.fromAtlas(1,1,pixels);
        var next=TerrainWind.Weights.fromAtlas(1,1,pixels);
        pixels[3]=0;
        var at=new TerrainWind.Frame(first,0,0,0,1,1);
        assertNotEquals(at,new TerrainWind.Frame(next,0,0,0,1,1));
        assertEquals(217/255f,first.at(0,0));
        assertTrue(at.mayDeform(15,0,-16,31,16,0));
        assertFalse(at.mayDeform(32,0,-16,48,16,0));
    }
}
