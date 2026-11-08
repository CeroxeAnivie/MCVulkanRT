package top.ceroxe.mcvulkanrt.bridge;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ShadowCasterVolumeCertificateTest {
    private static final ShadowCasterVolume.Direction UP=new ShadowCasterVolume.Direction(0,1,0,true);
    private static final ShadowCasterVolume.Direction DARK=new ShadowCasterVolume.Direction(0,0,0,false);
    private static ShadowCasterVolume.Box box(double x,double y,double z){return new ShadowCasterVolume.Box(x,y,z,x+8,y+12,z+16);}
    private static boolean query(ShadowCasterVolume volume,ShadowCasterVolume.Box bounds,ShadowCasterVolume.Certificate proof) {
        volume.beginQueries();try{return volume.mayCast(bounds,proof);}finally{volume.endQueries();}
    }
    @Test void unchangedPositiveWitnessAndNegativeProofAvoidFullQueries() {
        var volume=new ShadowCasterVolume(UP,DARK);volume.setReceiver(1,box(0,0,0));
        var yes=new ShadowCasterVolume.Certificate();var no=new ShadowCasterVolume.Certificate();
        var hit=box(0,1000000,0);var miss=box(1000,0,1000);
        volume.beginQueries();assertTrue(volume.mayCast(hit,yes));assertFalse(volume.mayCast(miss,no));volume.endQueries();
        var before=volume.proofStatistics();volume.beginQueries();
        assertTrue(volume.mayCast(box(0,1000000,0),yes));assertFalse(volume.mayCast(box(1000,0,1000),no));volume.endQueries();
        var after=volume.proofStatistics();assertEquals(before.fullQueries(),after.fullQueries());
        assertEquals(1,after.fastAccepted()-before.fastAccepted());assertEquals(1,after.fastRejected()-before.fastRejected());
    }
    @Test void rejectedProofTestsAddedReceiverDeltaAndRemovedWitnessFallsBack() {
        var volume=new ShadowCasterVolume(UP,DARK);volume.setReceiver(1,box(1000,0,1000));
        var proof=new ShadowCasterVolume.Certificate();var candidate=box(0,5000,0);assertFalse(query(volume,candidate,proof));
        volume.setReceiver(2,box(0,0,0));var before=volume.proofStatistics();assertTrue(query(volume,candidate,proof));
        var after=volume.proofStatistics();assertEquals(before.fullQueries(),after.fullQueries());assertEquals(1,after.deltaQueries()-before.deltaQueries());
        volume.removeReceiver(2);before=volume.proofStatistics();assertFalse(query(volume,candidate,proof));
        assertEquals(1,volume.proofStatistics().fullQueries()-before.fullQueries());
    }
    @Test void witnessSurvivesRotationsButSameKeyBoundsReplacementInvalidatesIt() {
        var volume=new ShadowCasterVolume(UP,DARK);volume.setReceiver(1,box(0,0,0));
        var proof=new ShadowCasterVolume.Certificate();var candidate=box(0,10000,0);assertTrue(query(volume,candidate,proof));
        for(long i=2;i<200;i++)volume.setReceiver(i,box(i*16,0,1000));
        var before=volume.proofStatistics();assertTrue(query(volume,candidate,proof));assertEquals(before.fullQueries(),volume.proofStatistics().fullQueries());
        volume.setReceiver(1,box(1000,0,1000));before=volume.proofStatistics();assertFalse(query(volume,candidate,proof));
        assertEquals(1,volume.proofStatistics().fullQueries()-before.fullQueries());
        volume.removeReceiver(1);volume.setReceiver(1,box(0,0,0));assertTrue(query(volume,candidate,proof));
    }
    @Test void skippedBatchesCannotLoseAnEarlierAddedReceiver() {
        var volume=new ShadowCasterVolume(UP,DARK);volume.setReceiver(1,box(1000,0,1000));
        var proof=new ShadowCasterVolume.Certificate();var candidate=box(0,5000,0);assertFalse(query(volume,candidate,proof));
        volume.setReceiver(2,box(0,0,0));volume.beginQueries();volume.endQueries();
        var before=volume.proofStatistics();assertTrue(query(volume,candidate,proof));
        assertEquals(1,volume.proofStatistics().fullQueries()-before.fullQueries());
    }
    @Test void directionUnknownCandidateAndOwnerTransitionsNeverReuseAnInvalidProof() {
        var volume=new ShadowCasterVolume(UP,DARK);volume.setReceiver(1,box(0,0,0));
        var proof=new ShadowCasterVolume.Certificate();var candidate=box(1000,0,0);assertFalse(query(volume,candidate,proof));
        volume.directions(new ShadowCasterVolume.Direction(1,0,0,true),DARK);assertTrue(query(volume,candidate,proof));
        volume.directions(UP,DARK);assertFalse(query(volume,candidate,proof));
        volume.setReceiver(2,new ShadowCasterVolume.Box(Double.NaN,0,0,1,1,1));assertTrue(query(volume,candidate,proof));
        volume.removeReceiver(2);assertFalse(query(volume,candidate,proof));
        volume.directions(new ShadowCasterVolume.Direction(0,0,0,true),DARK);assertTrue(query(volume,candidate,proof));
        volume.directions(UP,DARK);assertFalse(query(volume,candidate,proof));
        candidate=box(0,10000,0);assertTrue(query(volume,candidate,proof));
        var other=new ShadowCasterVolume(UP,DARK);other.setReceiver(9,box(1000,0,1000));assertFalse(query(other,candidate,proof));
        assertTrue(query(other,new ShadowCasterVolume.Box(Double.NaN,0,0,1,1,1),proof));
    }
    @Test void snapshotGuardsPreventMutationAndDroppingUncommittedReceiverDelta() {
        var volume=new ShadowCasterVolume(UP,DARK);var proof=new ShadowCasterVolume.Certificate();
        assertThrows(IllegalStateException.class,volume::endQueries);
        assertThrows(IllegalStateException.class,()->volume.mayCast(box(0,0,0),proof));
        volume.beginQueries();assertThrows(IllegalStateException.class,volume::beginQueries);
        assertThrows(IllegalStateException.class,()->volume.setReceiver(1,box(0,0,0)));
        assertThrows(IllegalStateException.class,()->volume.removeReceiver(1));
        assertThrows(IllegalStateException.class,()->volume.directions(UP,DARK));volume.endQueries();
        volume.setReceiver(1,box(0,0,0));assertTrue(query(volume,box(0,10000,0),proof));
    }
    @Test void randomProofBatchesMatchFreshExactVolumesWithSkipsMovesAndUnknowns() {
        var random=new Random(14061);var receivers=new HashMap<Long,ShadowCasterVolume.Box>();var volume=new ShadowCasterVolume(UP,DARK);
        for(long i=0;i<80;i++){var b=box(random.nextInt(400)-200,random.nextInt(200)-100,random.nextInt(400)-200);receivers.put(i,b);volume.setReceiver(i,b);}
        var candidates=new ShadowCasterVolume.Box[100];var proofs=new ShadowCasterVolume.Certificate[100];
        for(int i=0;i<100;i++){candidates[i]=box(random.nextInt(800)-400,random.nextInt(600)-300,random.nextInt(800)-400);proofs[i]=new ShadowCasterVolume.Certificate();}
        for(int round=0;round<120;round++) {
            for(int change=0;change<6;change++){long key=random.nextInt(100);if(random.nextInt(4)==0){receivers.remove(key);volume.removeReceiver(key);}else{var b=box(random.nextInt(800)-400,random.nextInt(400)-200,random.nextInt(800)-400);receivers.put(key,b);volume.setReceiver(key,b);}}
            if(round%17==0){var b=new ShadowCasterVolume.Box(Double.NaN,0,0,1,1,1);receivers.put(999L,b);volume.setReceiver(999,b);}
            else if(round%17==1){receivers.remove(999L);volume.removeReceiver(999);}
            var sun=new ShadowCasterVolume.Direction(round/11%2==0?1:-1,.4,round/13%2==0?0:.2,true);
            var moon=new ShadowCasterVolume.Direction(-.7,.3,.1,round/19%2==0);volume.directions(sun,moon);
            var expected=new ShadowCasterVolume(new ArrayList<>(receivers.values()),sun,moon);volume.beginQueries();
            try {for(int i=0;i<100;i++){if(random.nextInt(12)==0)candidates[i]=box(random.nextInt(800)-400,random.nextInt(600)-300,random.nextInt(800)-400);if(random.nextInt(5)==0)continue;assertEquals(expected.mayCast(candidates[i]),volume.mayCast(candidates[i],proofs[i]),"batch "+round+" candidate "+i);}}
            finally{volume.endQueries();}
        }
    }
}
