package top.ceroxe.mcvulkanrt.bridge;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;

final class ShadowCasterVolumeDynamicTest {
    private static final ShadowCasterVolume.Direction UP=new ShadowCasterVolume.Direction(0,1,0,true);
    private static final ShadowCasterVolume.Direction DARK=new ShadowCasterVolume.Direction(0,0,0,false);
    private static ShadowCasterVolume.Box box(double x,double y,double z) {
        return new ShadowCasterVolume.Box(x,y,z,x+8,y+12,z+16);
    }
    @Test void insertRemoveMoveAndLightChangesMatchFreshReceiverVolume() {
        var random=new Random(14051);var receivers=new HashMap<Long,ShadowCasterVolume.Box>();
        var dynamic=new ShadowCasterVolume(UP,DARK);
        for(long i=0;i<180;i++){var box=box(random.nextInt(500)-250,random.nextInt(200)-100,random.nextInt(500)-250);receivers.put(i,box);dynamic.setReceiver(i,box);}
        for(int round=0;round<100;round++) {
            long key=random.nextInt(230);
            if(round%3==0){receivers.remove(key);dynamic.removeReceiver(key);}
            else {var bounds=box(random.nextInt(1000)-500,random.nextInt(400)-200,random.nextInt(1000)-500);receivers.put(key,bounds);dynamic.setReceiver(key,bounds);}
            var sun=new ShadowCasterVolume.Direction(round%2==0?1:-1,.35,round%5==0?.2:0,true);
            var moon=new ShadowCasterVolume.Direction(-.7,.2,.1,round%3==0);dynamic.directions(sun,moon);
            var expected=new ShadowCasterVolume(new ArrayList<>(receivers.values()),sun,moon);
            for(int i=0;i<100;i++) {
                var candidate=box(random.nextInt(1600)-800,random.nextInt(800)-400,random.nextInt(1600)-800);
                assertEquals(expected.mayCast(candidate),dynamic.mayCast(candidate),"mutation/light round "+round);
            }
        }
    }
    @Test void unknownReceiverAndUnknownLightRemainConservativeUntilRemoved() {
        var dynamic=new ShadowCasterVolume(UP,DARK);dynamic.setReceiver(1,box(0,0,0));
        var unreachable=box(10000,0,10000);assertFalse(dynamic.mayCast(unreachable));
        dynamic.setReceiver(2,new ShadowCasterVolume.Box(Double.NaN,0,0,1,1,1));assertTrue(dynamic.mayCast(unreachable));
        dynamic.removeReceiver(2);assertFalse(dynamic.mayCast(unreachable));
        dynamic.directions(new ShadowCasterVolume.Direction(0,0,0,true),DARK);assertTrue(dynamic.mayCast(unreachable));
        dynamic.directions(UP,DARK);assertFalse(dynamic.mayCast(unreachable));
        dynamic.setReceiver(1,new ShadowCasterVolume.Box(2,0,0,1,1,1));assertTrue(dynamic.mayCast(unreachable));
        dynamic.setReceiver(1,box(0,0,0));assertFalse(dynamic.mayCast(unreachable));
    }
    @Test void exactKeyReplacementMovesTheReceiverWithoutStaleLeaves() {
        var dynamic=new ShadowCasterVolume(UP,DARK);var candidate=box(0,1000000,0);
        dynamic.setReceiver(9,box(0,0,0));assertTrue(dynamic.mayCast(candidate));
        dynamic.setReceiver(9,box(10000,0,10000));assertFalse(dynamic.mayCast(candidate));
        dynamic.setReceiver(10,box(0,0,0));assertTrue(dynamic.mayCast(candidate));
        dynamic.removeReceiver(10);assertFalse(dynamic.mayCast(candidate));
        dynamic.removeReceiver(9);assertFalse(dynamic.mayCast(candidate));
    }
    @Test void coincidentBoxesHaveIndependentNativeMeshIdentities() {
        var dynamic=new ShadowCasterVolume(UP,DARK);var receiver=box(0,0,0);var candidate=box(0,200,0);
        dynamic.setReceiver(1,receiver);dynamic.setReceiver(2,receiver);dynamic.removeReceiver(1);
        assertTrue(dynamic.mayCast(candidate));dynamic.removeReceiver(2);assertFalse(dynamic.mayCast(candidate));
        assertTrue(dynamic.mayCast(new ShadowCasterVolume.Box(Double.NaN,0,0,1,1,1)));
    }
    @Test void adversarialInsertionDeletionAndHugeFiniteBoundsKeepBalancedExactUnions() throws Exception {
        var dynamic=new ShadowCasterVolume(UP,DARK);
        for(long i=0;i<2048;i++)dynamic.setReceiver(i,box(i*16,i%7*16,0));
        assertTree(dynamic,2048);
        for(long i=0;i<2048;i+=3)dynamic.removeReceiver(i);
        assertTree(dynamic,2048-683);
        for(long i=0;i<64;i++) {
            double x=i%2==0?-1e308:1e308;
            dynamic.setReceiver(3000+i,new ShadowCasterVolume.Box(x,-1,0,x,1,0));
        }
        assertTree(dynamic,2048-683+64);
        for(long i=1;i<2048;i+=3)dynamic.setReceiver(i,box(-i*100,200,i*10));
        assertTree(dynamic,2048-683+64);
    }
    @Test void changingDirectionsDoesNotRebuildReceiverGeometry() throws Exception {
        var dynamic=new ShadowCasterVolume(UP,DARK);for(long i=0;i<30;i++)dynamic.setReceiver(i,box(i*16,0,0));
        Field root=ShadowCasterVolume.class.getDeclaredField("dynamicRoot");root.setAccessible(true);Object before=root.get(dynamic);
        for(int i=0;i<100;i++)dynamic.directions(new ShadowCasterVolume.Direction(Math.sin(i*.01),Math.cos(i*.01),0,true),DARK);
        assertSame(before,root.get(dynamic));assertTree(dynamic,30);
    }
    private static void assertTree(ShadowCasterVolume dynamic,int expected) throws Exception {
        Field root=ShadowCasterVolume.class.getDeclaredField("dynamicRoot");root.setAccessible(true);Object node=root.get(dynamic);
        var seen=new IdentityHashMap<Object,Boolean>();int[] result=walk(node,null,seen);
        assertEquals(expected,result[0]);assertTrue(result[1]<=2*Math.ceil(Math.log(expected)/Math.log(2))+2,"unbalanced receiver tree");
    }
    private static int[] walk(Object node,Object parent,IdentityHashMap<Object,Boolean> seen) throws Exception {
        assertNull(seen.put(node,Boolean.TRUE),"cycle/duplicate node");Class<?> type=node.getClass();
        Field pf=type.getDeclaredField("parent"),lf=type.getDeclaredField("left"),rf=type.getDeclaredField("right"),hf=type.getDeclaredField("height"),bf=type.getDeclaredField("bounds");
        for(var field:List.of(pf,lf,rf,hf,bf))field.setAccessible(true);assertSame(parent,pf.get(node));
        Object left=lf.get(node),right=rf.get(node);if(left==null){assertNull(right);assertEquals(0,hf.getInt(node));return new int[]{1,0};}
        int[] a=walk(left,node,seen),b=walk(right,node,seen);int height=1+Math.max(a[1],b[1]);
        assertEquals(height,hf.getInt(node));assertTrue(Math.abs(a[1]-b[1])<=1,"local height imbalance");
        assertEquals(bounds(left).union(bounds(right)),bounds(node));
        assertNull(bf.get(node),"Internal nodes must refit their own coordinates without allocating a Box");
        return new int[]{a[0]+b[0],height};
    }
    private static ShadowCasterVolume.Box bounds(Object node) throws Exception {
        double[] values=new double[6];int i=0;
        for(String name:List.of("minX","minY","minZ","maxX","maxY","maxZ")) {
            Field field=node.getClass().getDeclaredField(name);field.setAccessible(true);values[i++]=field.getDouble(node);
        }
        return new ShadowCasterVolume.Box(values[0],values[1],values[2],values[3],values[4],values[5]);
    }

}
