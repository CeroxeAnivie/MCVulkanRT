package top.ceroxe.mcvulkanrt.renderer;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CertifiedAssetMapTest {
    @Test void unchangedOwnerAndItsImmutableSnapshotKeepTheExactGeneration(){
        var asset=new Object();var map=new CertifiedAssetMap<Integer,Object>(Map.of(7,asset));
        var frozen=map.snapshot();assertSame(frozen,map.snapshot());
        map.replaceFrom(map);assertSame(frozen,map.snapshot());assertSame(asset,map.get(7));
        map.replaceFrom(frozen);assertSame(frozen,map.snapshot());
        assertThrows(UnsupportedOperationException.class,()->frozen.clear());
    }
    @Test void replacedDeletedAndResetAssetsCannotLeakIntoPendingSnapshots(){
        var old=new Object();var replacement=new Object();
        var map=new CertifiedAssetMap<Integer,Object>(Map.of(1,old,2,old));
        var pending=map.snapshot();map.replaceFrom(Map.of(1,replacement));
        assertSame(old,pending.get(1));assertSame(old,pending.get(2));
        assertSame(replacement,map.get(1));assertFalse(map.containsKey(2));
        assertNotSame(pending,map.snapshot());
        var next=map.snapshot();map.replaceFrom(Map.of());
        assertTrue(map.isEmpty());assertSame(replacement,next.get(1));
        map.putAll(Map.of(3,old));assertEquals(Map.of(3,old),map.snapshot());
        map.clear();assertTrue(map.snapshot().isEmpty());
    }
}
