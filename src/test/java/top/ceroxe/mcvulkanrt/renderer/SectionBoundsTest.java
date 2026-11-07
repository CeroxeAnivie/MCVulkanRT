package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.Random;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.SectionRange;
import static org.junit.jupiter.api.Assertions.*;

class SectionBoundsTest {
    @Test void incrementalExtentsMatchFullRebuildAfterMixedAddRemoveAndDuplicateSupport() {
        var bounds=new SectionBounds();var live=new ArrayList<SectionRange>();var random=new Random(1701);
        for(int step=0;step<2000;step++) {
            if(!live.isEmpty()&&random.nextBoolean()) bounds.remove(live.remove(random.nextInt(live.size())));
            else {
                int x=random.nextInt(201)-100,y=random.nextInt(31)-15,z=random.nextInt(201)-100;
                var range=new SectionRange(x,y,z,x+random.nextInt(5),y+random.nextInt(5),z+random.nextInt(5));
                live.add(range);bounds.add(range);
            }
            assertEquals(rebuild(live),bounds.range(),"step="+step);
        }
        for(var range:live)bounds.remove(range);
        assertEquals(rebuild(java.util.List.of()),bounds.range());
        var same=new SectionRange(-1,-1,-1,-1,-1,-1);
        bounds.add(same);bounds.add(same);bounds.remove(same);assertEquals(same,bounds.range());
        bounds.clear();assertEquals(rebuild(java.util.List.of()),bounds.range());
    }
    private static SectionRange rebuild(java.util.List<SectionRange> ranges) {
        int x0=Integer.MAX_VALUE,y0=x0,z0=x0,x1=Integer.MIN_VALUE,y1=x1,z1=x1;
        for(var r:ranges) {
            x0=Math.min(x0,r.minX());y0=Math.min(y0,r.minY());z0=Math.min(z0,r.minZ());
            x1=Math.max(x1,r.maxX());y1=Math.max(y1,r.maxY());z1=Math.max(z1,r.maxZ());
        }
        return new SectionRange(x0,y0,z0,x1,y1,z1);
    }
}
