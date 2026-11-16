package top.ceroxe.mcvulkanrt.bridge;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ShadowCasterReverseIndexTest {
    private static final ShadowCasterVolume.Direction UP=new ShadowCasterVolume.Direction(0,1,0,true);
    private static final ShadowCasterVolume.Direction DARK=new ShadowCasterVolume.Direction(0,0,0,false);
    private static ShadowCasterVolume.Box box(double x,double y,double z){return new ShadowCasterVolume.Box(x,y,z,x+8,y+12,z+16);}
    private static void reject(ShadowCasterVolume volume,ShadowCasterVolume.Box bounds,ShadowCasterVolume.Certificate proof) {
        volume.beginQueries();assertFalse(volume.mayCast(bounds,proof));volume.endQueries();
    }
    @Test void transposeMarksExactActualBoundsAndSkipsUnaffectedRejectedQueries() {
        var volume=new ShadowCasterVolume(UP,DARK);var index=new ShadowCasterVolume.CasterIndex();
        var columns=List.of(box(0,10000,0),box(1000,10000,0),box(-1000,10000,0),
                new ShadowCasterVolume.Box(-2000,10000,-8,8,10012,16));
        var scopes=new ShadowCasterVolume.ChangeScope[columns.size()];var proofs=new ShadowCasterVolume.Certificate[columns.size()];
        volume.beginQueries();
        for(int i=0;i<columns.size();i++){scopes[i]=index.put(i,columns.get(i));proofs[i]=new ShadowCasterVolume.Certificate();assertFalse(volume.mayCast(columns.get(i),proofs[i]));}
        volume.endQueries();var receiver=box(0,0,0);volume.setReceiver(1,receiver);
        var expected=new ShadowCasterVolume(List.of(receiver),UP,DARK);var before=volume.proofStatistics();
        volume.beginQueries();index.prepare(volume);int affected=0;
        for(int i=0;i<columns.size();i++){boolean hit=expected.mayCast(columns.get(i));if(hit)affected++;assertEquals(hit,volume.mayCast(columns.get(i),proofs[i],scopes[i]));}
        assertEquals(affected,index.affectedColumns());assertEquals(2,affected);volume.endQueries();
        var after=volume.proofStatistics();assertEquals(2,after.scopedRejected()-before.scopedRejected());
        assertEquals(2,after.deltaQueries()-before.deltaQueries());assertEquals(before.fullQueries(),after.fullQueries());
    }
    @Test void scopeMustContainEveryCandidateAxisBeforeSkippingDelta() {
        var volume=new ShadowCasterVolume(UP,DARK);var index=new ShadowCasterVolume.CasterIndex();
        var candidate=box(0,10000,0);var proof=new ShadowCasterVolume.Certificate();
        var scope=index.put(1,box(1000,10000,0));reject(volume,candidate,proof);volume.setReceiver(1,box(0,0,0));
        volume.beginQueries();index.prepare(volume);assertEquals(0,index.affectedColumns());
        assertTrue(volume.mayCast(candidate,proof,scope));assertEquals(0,volume.proofStatistics().scopedRejected());volume.endQueries();
    }
    @Test void removedScopeAndStaleEpochCannotHideNewReceiver() {
        var volume=new ShadowCasterVolume(UP,DARK);var index=new ShadowCasterVolume.CasterIndex();
        var candidate=box(0,10000,0);var proof=new ShadowCasterVolume.Certificate();var scope=index.put(1,candidate);
        reject(volume,candidate,proof);volume.beginQueries();index.prepare(volume);assertFalse(volume.mayCast(candidate,proof,scope));volume.endQueries();
        volume.setReceiver(1,box(0,0,0));volume.beginQueries();assertTrue(volume.mayCast(candidate,proof,scope));volume.endQueries();
        volume.removeReceiver(1);reject(volume,candidate,proof);index.remove(1);index.put(1,box(1000,10000,0));
        volume.setReceiver(2,box(0,0,0));volume.beginQueries();index.prepare(volume);assertEquals(0,index.affectedColumns());
        assertTrue(volume.mayCast(candidate,proof,scope));volume.endQueries();
    }
    @Test void anotherOwnerAndSkippedBatchesUseFullValidProofPath() {
        var owner=new ShadowCasterVolume(UP,DARK);var other=new ShadowCasterVolume(UP,DARK);
        var index=new ShadowCasterVolume.CasterIndex();var candidate=box(0,10000,0);var scope=index.put(1,candidate);
        var proof=new ShadowCasterVolume.Certificate();reject(other,candidate,proof);
        owner.beginQueries();index.prepare(owner);other.setReceiver(1,box(0,0,0));other.beginQueries();
        assertTrue(other.mayCast(candidate,proof,scope));other.endQueries();owner.endQueries();
        other.removeReceiver(1);reject(other,candidate,proof);other.setReceiver(2,box(0,0,0));
        other.beginQueries();index.prepare(other);other.endQueries();
        other.beginQueries();index.prepare(other);var before=other.proofStatistics();assertTrue(other.mayCast(candidate,proof,scope));
        assertEquals(1,other.proofStatistics().fullQueries()-before.fullQueries());other.endQueries();
    }
    @Test void directionAndUnknownInputsRemainConservative() {
        var volume=new ShadowCasterVolume(UP,DARK);var index=new ShadowCasterVolume.CasterIndex();
        var candidate=box(10000,0,0);var scope=index.put(1,candidate);var proof=new ShadowCasterVolume.Certificate();
        volume.setReceiver(1,box(0,0,0));reject(volume,candidate,proof);
        volume.directions(new ShadowCasterVolume.Direction(1,0,0,true),DARK);volume.beginQueries();index.prepare(volume);
        assertTrue(volume.mayCast(candidate,proof,scope));volume.endQueries();
        volume.directions(UP,DARK);reject(volume,candidate,proof);
        volume.setReceiver(2,new ShadowCasterVolume.Box(Double.NaN,0,0,1,1,1));volume.beginQueries();index.prepare(volume);
        assertTrue(volume.mayCast(candidate,proof,scope));volume.endQueries();volume.removeReceiver(2);
        var invalid=new ShadowCasterVolume.Box(Double.NaN,0,0,1,1,1);var invalidScope=index.put(2,invalid);
        volume.beginQueries();index.prepare(volume);assertTrue(volume.mayCast(invalid,new ShadowCasterVolume.Certificate(),invalidScope));volume.endQueries();
        volume.directions(new ShadowCasterVolume.Direction(0,0,0,true),DARK);volume.beginQueries();index.prepare(volume);
        assertTrue(volume.mayCast(candidate,proof,scope));volume.endQueries();
    }
    @Test void preparedSnapshotRejectsCasterMutationUntilBatchEnds() {
        var volume=new ShadowCasterVolume(UP,DARK);var index=new ShadowCasterVolume.CasterIndex();
        assertThrows(IllegalStateException.class,()->index.prepare(volume));index.put(1,box(0,0,0));
        volume.beginQueries();index.prepare(volume);
        assertThrows(IllegalStateException.class,()->index.put(2,box(1,1,1)));
        assertThrows(IllegalStateException.class,()->index.remove(1));assertThrows(IllegalStateException.class,()->index.prepare(volume));
        volume.endQueries();index.remove(1);index.put(2,box(1,1,1));volume.beginQueries();index.prepare(volume);volume.endQueries();
    }
    @Test void nonFiniteColumnNeverProvidesAnInvalidExclusion() {
        var volume=new ShadowCasterVolume(UP,DARK);var index=new ShadowCasterVolume.CasterIndex();
        var candidate=box(0,10000,0);var invalid=new ShadowCasterVolume.Box(Double.NEGATIVE_INFINITY,0,0,1,1,1);
        var scope=index.put(1,invalid);var proof=new ShadowCasterVolume.Certificate();reject(volume,candidate,proof);
        volume.setReceiver(1,box(0,0,0));volume.beginQueries();index.prepare(volume);
        assertEquals(1,index.affectedColumns());assertTrue(volume.mayCast(candidate,proof,scope));volume.endQueries();
    }
    @Test void randomReverseBatchesMatchFreshExactVolumesWithMovesAndSkips() {
        var random=new Random(812735);var volume=new ShadowCasterVolume(UP,DARK);var index=new ShadowCasterVolume.CasterIndex();
        var receivers=new HashMap<Long,ShadowCasterVolume.Box>();var columns=new ShadowCasterVolume.Box[100];
        var scopes=new ShadowCasterVolume.ChangeScope[100];var proofs=new ShadowCasterVolume.Certificate[100];
        for(int i=0;i<100;i++){columns[i]=box(random.nextInt(1600)-800,random.nextInt(500),random.nextInt(1600)-800);scopes[i]=index.put(i,columns[i]);proofs[i]=new ShadowCasterVolume.Certificate();}
        for(int round=0;round<120;round++) {
            for(int change=0;change<5;change++){long key=random.nextInt(100);if(random.nextInt(4)==0){receivers.remove(key);volume.removeReceiver(key);}else{var b=box(random.nextInt(1600)-800,random.nextInt(400)-200,random.nextInt(1600)-800);receivers.put(key,b);volume.setReceiver(key,b);}}
            for(int change=0;change<3;change++){int key=random.nextInt(100);if(random.nextBoolean())index.remove(key);columns[key]=box(random.nextInt(1600)-800,random.nextInt(500),random.nextInt(1600)-800);scopes[key]=index.put(key,columns[key]);}
            if(round%17==0){var b=new ShadowCasterVolume.Box(Double.NaN,0,0,1,1,1);receivers.put(999L,b);volume.setReceiver(999,b);}
            else if(round%17==1){receivers.remove(999L);volume.removeReceiver(999);}
            var sun=new ShadowCasterVolume.Direction(round/23%2==0?1:-1,.5,round/31%2==0?0:.3,true);
            var moon=new ShadowCasterVolume.Direction(-.4,.8,.1,round/29%2==0);volume.directions(sun,moon);
            var expected=new ShadowCasterVolume(new ArrayList<>(receivers.values()),sun,moon);volume.beginQueries();index.prepare(volume);
            try {for(int i=0;i<100;i++){if(random.nextInt(7)==0)continue;assertEquals(expected.mayCast(columns[i]),volume.mayCast(columns[i],proofs[i],scopes[i]),"round "+round+" column "+i);}}
            finally{volume.endQueries();}
        }
    }
    @Test void denseMixedDeltaMatchesEveryPairAndAvoidsRepeatedSaturatedSubtrees() {
        var volume=new ShadowCasterVolume(UP,DARK);var index=new ShadowCasterVolume.CasterIndex();
        var bounds=new ArrayList<ShadowCasterVolume.Box>();var scopes=new ArrayList<ShadowCasterVolume.ChangeScope>();
        for(int i=0;i<128;i++){
            var candidate=box((i%16)*32,1000,(i/16)*32);bounds.add(candidate);scopes.add(index.put(i,candidate));
        }
        volume.beginQueries();index.prepare(volume);long previous=volume.queryEpoch();volume.endQueries();
        var added=new ArrayList<ShadowCasterVolume.Box>();
        for(int i=0;i<1024;i++){
            var receiver=box((i%16)*32,0,((i/16)%8)*32);added.add(receiver);volume.setReceiver(i,receiver);
        }
        long before=index.nodeVisits();
        volume.beginQueries();index.prepare(volume);
        var expected=new ShadowCasterVolume(added,UP,DARK);
        int hits=0;
        for(int i=0;i<bounds.size();i++){
            boolean hit=expected.mayCast(bounds.get(i));if(hit)hits++;
            assertEquals(!hit,scopes.get(i).unchangedSince(volume,previous));
        }
        assertEquals(hits,index.affectedColumns());assertEquals(hits,index.changedColumns());
        assertTrue(index.nodeVisits()-before<1024L*128,"Do not revisit the same accepted caster for every receiver");
        previous=volume.queryEpoch();volume.endQueries();
        for(int i=0;i<512;i++)volume.removeReceiver(i);
        for(int i=512;i<1024;i++)volume.setReceiver(i,box(5000+(i%16)*32,0,((i/16)%8)*32));
        volume.beginQueries();index.prepare(volume);
        assertEquals(0,index.affectedColumns());assertEquals(bounds.size(),index.changedColumns());
        for(var scope:scopes)assertFalse(scope.unchangedSince(volume,previous));
        volume.endQueries();
    }
}
