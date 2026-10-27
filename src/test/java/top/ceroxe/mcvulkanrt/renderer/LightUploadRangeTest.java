package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.SectionRange;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LightUploadRangeTest {
    @Test void stableEnvelopeRetainsEveryNeededSectionAndExpandsImmediately() {
        var a=new SectionRange(-3,-7,-9,12,8,14);
        var envelope=LightUploadRange.retain(a,null);
        assertEquals(new SectionRange(-4,-8,-10,13,9,15),envelope);
        assertSame(envelope,LightUploadRange.retain(new SectionRange(-2,-6,-8,13,8,14),envelope));
        var moved=LightUploadRange.retain(new SectionRange(-5,-7,-9,12,8,14),envelope);
        assertEquals(-6,moved.minX());
        var extremes=new SectionRange(Integer.MIN_VALUE,Integer.MIN_VALUE,Integer.MIN_VALUE,Integer.MAX_VALUE,Integer.MAX_VALUE,Integer.MAX_VALUE);
        assertEquals(extremes,LightUploadRange.retain(extremes,null));
        assertNotSame(extremes,LightUploadRange.retain(a,extremes));
    }
}
