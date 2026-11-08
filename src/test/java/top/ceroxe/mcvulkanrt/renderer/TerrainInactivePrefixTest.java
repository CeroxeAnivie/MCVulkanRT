package top.ceroxe.mcvulkanrt.renderer;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainInactivePrefixTest {
    @Test void selectingAndReplacingSourcesLeavesAllInactiveResidentsInOnePrefix() {
        var random = new Random(20261108);
        var resident = new Long2ObjectLinkedOpenHashMap<Object>();
        for (int frame=0; frame<2000; frame++) {
            var wanted = new LongOpenHashSet();
            for (int n=0, count=random.nextInt(200); n<count; n++) {
                long id=random.nextInt(500);
                if (!wanted.add(id)) continue;
                if (random.nextInt(8)==0) resident.remove(id);
                var value=resident.getAndMoveToLast(id);
                if (value==null) resident.put(id,new Object());
            }
            boolean reachedSelected=false;int inactive=0,prefix=0;
            for (var entry:resident.long2ObjectEntrySet()) {
                if (wanted.contains(entry.getLongKey())) reachedSelected=true;
                else {
                    assertFalse(reachedSelected,"Inactive source after selected tail, frame="+frame);
                    inactive++;
                }
            }
            for (var entry:resident.long2ObjectEntrySet()) {
                if (wanted.contains(entry.getLongKey())) break;
                prefix++;
            }
            assertEquals(inactive,prefix);
        }
    }
}
