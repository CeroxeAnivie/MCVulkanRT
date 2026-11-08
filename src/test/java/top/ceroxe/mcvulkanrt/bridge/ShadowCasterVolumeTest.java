package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import top.ceroxe.mcvulkanrt.bridge.ShadowCasterVolume.Box;
import top.ceroxe.mcvulkanrt.bridge.ShadowCasterVolume.Direction;

class ShadowCasterVolumeTest {
    private static final Direction DARK=new Direction(0,0,0,false);
    private static Box box(double x,double y,double z,double size){return new Box(x,y,z,x+size,y+size,z+size);}

    @Test void sunKeepsUnseenUpstreamWallButRejectsUnreachableBehindAndSideGeometry() {
        var receiver=box(0,0,0,16);
        var volume=new ShadowCasterVolume(List.of(receiver),new Direction(1,1,0,true),DARK);
        assertTrue(volume.mayCast(box(128,128,0,16)),"A distant offscreen wall crosses real sun rays");
        assertFalse(volume.mayCast(box(-128,-128,0,16)),"The sun cannot cast backward");
        assertFalse(volume.mayCast(box(128,128,64,16)),"No sun or finite-reach local ray reaches this Z slab");
    }
    @Test void directionIsScaleIndependentAndDoesNotApplyAnInventedDistanceCutoff() {
        var receiver=box(0,0,0,16);var caster=box(10000,20000,30000,16);
        assertTrue(ShadowCasterVolume.swept(receiver,caster,new Direction(1,2,3,true)));
        assertTrue(ShadowCasterVolume.swept(receiver,caster,new Direction(.01,.02,.03,true)));
    }
    @Test void localBoundsIncludeAllAdmittedLevelFifteenRadiusHalfBlockLights() {
        var volume=new ShadowCasterVolume(List.of(box(0,0,0,16)),DARK,DARK);
        assertTrue(volume.mayCast(box(31.999,0,0,.01)));
        assertFalse(volume.mayCast(box(32.01,0,0,.01)));
        assertTrue(volume.mayCast(box(-16,0,0,.01)));
    }
    @Test void moonKeepsTheOppositeDirectionalShadowVolume() {
        var receiver=box(0,0,0,16);var caster=box(-128,128,0,16);
        assertFalse(new ShadowCasterVolume(List.of(receiver),new Direction(1,1,0,true),DARK).mayCast(caster));
        assertTrue(new ShadowCasterVolume(List.of(receiver),DARK,new Direction(-1,1,0,true)).mayCast(caster));
    }
    @Test void touchingBoundariesAndNormalBiasRemainConservative() {
        var receiver=box(0,0,0,16);var direction=new Direction(1,0,0,true);
        assertTrue(ShadowCasterVolume.swept(receiver,box(64,16,0,16),direction));
        assertTrue(ShadowCasterVolume.swept(receiver,box(64,16.003,0,16),direction));
        assertFalse(ShadowCasterVolume.swept(receiver,box(64,16.01,0,16),direction));
    }
    @Test void unknownDirectionsAndCustomNonFiniteBoundsAreNeverCulled() {
        var receiver=box(0,0,0,16);var far=box(-10000,10000,10000,16);
        assertTrue(new ShadowCasterVolume(List.of(receiver),new Direction(0,0,0,true),DARK).mayCast(far));
        assertTrue(new ShadowCasterVolume(List.of(receiver),DARK,DARK).mayCast(new Box(Double.NaN,0,0,1,1,1)));
        assertTrue(new ShadowCasterVolume(List.of(new Box(0,0,0,Double.POSITIVE_INFINITY,1,1)),DARK,DARK).mayCast(far));
    }
    @Test void hierarchyMatchesExhaustiveReceiverChecks() {
        var random=new Random(0x4f46465343524545L);var receivers=new ArrayList<Box>();
        for(int i=0;i<257;i++)receivers.add(box(random.nextDouble()*512-256,random.nextDouble()*256-128,random.nextDouble()*512-256,1+random.nextDouble()*32));
        var sun=new Direction(.7,.3,-.2,true);var moon=new Direction(-.2,.8,.5,true);
        var volume=new ShadowCasterVolume(receivers,sun,moon);
        for(int i=0;i<2000;i++) {
            var candidate=box(random.nextDouble()*1024-512,random.nextDouble()*512-256,random.nextDouble()*1024-512,1+random.nextDouble()*32);
            boolean expected=receivers.stream().anyMatch(receiver->ShadowCasterVolume.nearby(receiver,candidate,16)
                    ||ShadowCasterVolume.swept(receiver,candidate,sun)||ShadowCasterVolume.swept(receiver,candidate,moon));
            assertEquals(expected,volume.mayCast(candidate),"Hierarchy must neither lose nor invent receiver reachability");
        }
    }
    @Test void everyKnownPointAlongAnActualLightRayIsPreserved() {
        var random=new Random(0x534841444f57L);var receiver=box(12,-43,200,16);
        for(int i=0;i<1000;i++) {
            var direction=new Direction(random.nextDouble()*2-1,random.nextDouble()*2-1,random.nextDouble()*2-1,true);
            double t=random.nextDouble()*1000;
            double x=12+random.nextDouble()*16+t*direction.x(),y=-43+random.nextDouble()*16+t*direction.y(),z=200+random.nextDouble()*16+t*direction.z();
            var actualBlocker=box(x-.1,y-.1,z-.1,.2);
            assertTrue(new ShadowCasterVolume(List.of(receiver),direction,DARK).mayCast(actualBlocker));
        }
    }
}
