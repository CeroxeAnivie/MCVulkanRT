package top.ceroxe.mcvulkanrt.bridge;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ShadowCasterColumnResultScopeTest {
    private static final ShadowCasterVolume.Direction UP=new ShadowCasterVolume.Direction(0,1,0,true);
    private static final ShadowCasterVolume.Direction DARK=new ShadowCasterVolume.Direction(0,0,0,false);
    private static ShadowCasterVolume.Box box(double x,double y){return new ShadowCasterVolume.Box(x,y,0,x+8,y+8,8);}
    private static long commit(ShadowCasterVolume volume,ShadowCasterVolume.CasterIndex index){volume.beginQueries();index.prepare(volume);long epoch=volume.queryEpoch();volume.endQueries();return epoch;}
    @Test void remoteAddedAndRemovedReceiversDoNotInvalidateUnreachableColumn() {
        var v=new ShadowCasterVolume(UP,DARK);var i=new ShadowCasterVolume.CasterIndex();var s=i.put(1,box(0,1000));v.setReceiver(1,box(0,0));long prior=commit(v,i);
        v.setReceiver(2,box(1000,0));v.beginQueries();i.prepare(v);assertTrue(s.unchangedSince(v,prior));prior=v.queryEpoch();v.endQueries();
        v.removeReceiver(2);v.beginQueries();i.prepare(v);assertTrue(s.unchangedSince(v,prior));v.endQueries();
    }
    @Test void removedReceiverInvalidatesCachedPositiveButNotNegativeDeltaScope() {
        var v=new ShadowCasterVolume(UP,DARK);var i=new ShadowCasterVolume.CasterIndex();var s=i.put(1,box(0,1000));v.setReceiver(1,box(0,0));long prior=commit(v,i);
        v.removeReceiver(1);v.beginQueries();i.prepare(v);assertFalse(s.unchangedSince(v,prior));assertEquals(1,i.changedColumns());assertEquals(0,i.affectedColumns());v.endQueries();
    }
    @Test void movedReceiverInvalidatesBothItsOldAndNewCasterColumns() {
        var v=new ShadowCasterVolume(UP,DARK);var i=new ShadowCasterVolume.CasterIndex();var old=i.put(1,box(0,1000));var moved=i.put(2,box(1000,1000));var remote=i.put(3,box(2000,1000));
        v.setReceiver(1,box(0,0));long prior=commit(v,i);v.setReceiver(1,box(1000,0));v.beginQueries();i.prepare(v);
        assertFalse(old.unchangedSince(v,prior));assertFalse(moved.unchangedSince(v,prior));assertTrue(remote.unchangedSince(v,prior));assertEquals(2,i.changedColumns());assertEquals(1,i.affectedColumns());v.endQueries();
    }
    @Test void skippedEpochAndAnotherOwnerCannotReuseResults() {
        var v=new ShadowCasterVolume(UP,DARK);var i=new ShadowCasterVolume.CasterIndex();var s=i.put(1,box(0,1000));long prior=commit(v,i);commit(v,i);
        v.beginQueries();i.prepare(v);assertFalse(s.unchangedSince(v,prior));long current=v.queryEpoch();v.endQueries();
        var other=new ShadowCasterVolume(UP,DARK);other.beginQueries();i.prepare(other);assertFalse(s.unchangedSince(v,current));assertFalse(s.unchangedSince(other,current));other.endQueries();
    }
    @Test void unknownTransitionsAndTransientNonfiniteReceiverNeverReuseResults() {
        var v=new ShadowCasterVolume(UP,DARK);var i=new ShadowCasterVolume.CasterIndex();var s=i.put(1,box(0,1000));long prior=commit(v,i);
        v.setReceiver(99,new ShadowCasterVolume.Box(Double.NaN,0,0,1,1,1));v.beginQueries();i.prepare(v);assertFalse(s.unchangedSince(v,prior));prior=v.queryEpoch();v.endQueries();
        v.removeReceiver(99);v.beginQueries();i.prepare(v);assertFalse(s.unchangedSince(v,prior));prior=v.queryEpoch();v.endQueries();
        v.setReceiver(99,new ShadowCasterVolume.Box(Double.NaN,0,0,1,1,1));v.removeReceiver(99);v.beginQueries();i.prepare(v);assertFalse(s.unchangedSince(v,prior));v.endQueries();
    }
    @Test void lightDirectionChangeInvalidatesAllResultScopes() {
        var v=new ShadowCasterVolume(UP,DARK);var i=new ShadowCasterVolume.CasterIndex();var s=i.put(1,box(0,1000));long prior=commit(v,i);
        v.directions(new ShadowCasterVolume.Direction(1,.5,0,true),DARK);v.beginQueries();i.prepare(v);assertFalse(s.unchangedSince(v,prior));v.endQueries();
    }
    @Test void inactiveNonfiniteAndUnpreparedScopesNeverReuseResults() {
        var v=new ShadowCasterVolume(UP,DARK);var i=new ShadowCasterVolume.CasterIndex();var s=i.put(1,box(0,1000));var bad=i.put(2,new ShadowCasterVolume.Box(Double.NaN,0,0,1,1,1));long prior=commit(v,i);
        assertFalse(s.unchangedSince(v,prior));i.remove(1);i.put(1,box(1000,1000));v.beginQueries();i.prepare(v);
        assertFalse(s.unchangedSince(v,prior));assertFalse(bad.unchangedSince(v,prior));v.endQueries();
    }
    @Test void finalNoopUpdatesDoNotAccumulateRetiredBoundsAcrossBatches() {
        var v=new ShadowCasterVolume(UP,DARK);var i=new ShadowCasterVolume.CasterIndex();var s=i.put(1,box(0,1000));v.setReceiver(1,box(0,0));long prior=commit(v,i);
        v.setReceiver(1,box(0,0));v.beginQueries();i.prepare(v);assertTrue(s.unchangedSince(v,prior));prior=v.queryEpoch();v.endQueries();
        v.removeReceiver(1);prior=commit(v,i);v.beginQueries();i.prepare(v);assertTrue(s.unchangedSince(v,prior));v.endQueries();
    }
}
