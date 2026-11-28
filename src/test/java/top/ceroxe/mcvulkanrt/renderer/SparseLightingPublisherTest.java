package top.ceroxe.mcvulkanrt.renderer;

import java.nio.LongBuffer;
import java.util.*;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.SectionRange;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** CPU admission checks: receiver selection must not become world-source lifetime. */
class SparseLightingPublisherTest {
    private static SparseLightSource source(long id,int section) {
        return NativeLightSources.source(id,section*16+.5,.5,.5,.5f,15,1,1,1,false);
    }
    private static SectionRange range(int min,int max) {return new SectionRange(min,0,0,max,0,0);}
    private static final class Control implements SparseLightingControl {
        final int capacity;
        final Map<Long,SparseLightSource> accepted=new HashMap<>();
        List<SparseLightSource> upserts=List.of();List<Long> removals=List.of();
        int calls;boolean reject;
        Control(int capacity){this.capacity=capacity;}
        @Override public Capacity sparseLightingCapacity(){return new Capacity(capacity,1,128);}
        @Override public UpdateStatus sparseLightingStatus(){throw new AssertionError("No diagnostic polling");}
        @Override public Renderer.SceneUpdateResult apply(SceneTransaction transaction,List<SparseLightSource> sources,LongBuffer ids) {
            calls++;upserts=List.copyOf(sources);var removed=new ArrayList<Long>();
            while(ids.hasRemaining())removed.add(ids.get());removals=List.copyOf(removed);
            if(reject)throw new IllegalArgumentException("admission rejected");
            if(transaction.reset())accepted.clear();
            removals.forEach(accepted::remove);sources.forEach(source->accepted.put(source.id(),source));
            assertTrue(accepted.size()<=capacity,"Never exceed the advertised capacity");
            return new Renderer.SceneUpdateResult(transaction.revision());
        }
    }
    @Test void turningAcrossReceiverRangesKeepsAllLoadedSourcesWithoutStaticTransactions() {
        var publisher=new SparseLightingPublisher();var control=new Control(4);
        var world=List.of(source(1,-2),source(2,0),source(3,2));var dynamic=List.<SparseLightSource>of();
        publisher.apply(control,null,0,world,dynamic,range(-2,-2));
        for(int i=0;i<50;i++)assertNull(publisher.apply(control,null,1,world,dynamic,range(i%2==0?2:-2,i%2==0?2:-2)));
        assertEquals(1,control.calls);assertEquals(Set.of(1L,2L,3L),control.accepted.keySet());
    }
    @Test void capacityPressureEvictsOnlyOptionalSourcesAndKeepsResidentsAfterTurningBack() {
        var publisher=new SparseLightingPublisher();var control=new Control(3);
        var world=List.of(source(1,-2),source(2,0),source(3,1),source(4,2));var dynamic=List.<SparseLightSource>of();
        publisher.apply(control,null,0,world,dynamic,range(-2,-2));
        assertEquals(Set.of(1L,2L,3L),control.accepted.keySet());
        publisher.apply(control,null,1,world,dynamic,range(2,2));
        assertEquals(List.of(3L),control.removals);assertEquals(List.of(world.get(3)),control.upserts);
        assertEquals(Set.of(1L,2L,4L),control.accepted.keySet());
        assertNull(publisher.apply(control,null,2,world,dynamic,range(-2,-2)));
        assertEquals(2,control.calls);assertEquals(Set.of(1L,2L,4L),control.accepted.keySet());
    }
    @Test void dynamicSourcesShareThePublicCapacityWithoutDroppingRequiredStaticLights() {
        var publisher=new SparseLightingPublisher();var control=new Control(3);
        var world=List.of(source(1,-2),source(2,0),source(3,1),source(4,2));
        publisher.apply(control,null,0,world,List.of(),range(-2,-2));
        var dynamic=List.of(NativeLightSources.source(1L<<62,1,1,1,0,15,1,1,1,true));
        publisher.apply(control,null,1,world,dynamic,range(2,2));
        assertEquals(Set.of(1L,4L,1L<<62),control.accepted.keySet());
        publisher.apply(control,null,2,world,List.of(),range(2,2));
        assertEquals(Set.of(1L,2L,4L),control.accepted.keySet());
    }
    @Test void movingBetweenBucketsPublishesOnlyTheChangedLightEvenWhenCaptureOrderChanges() {
        var buffer=new DynamicLightBuffer();var sources=new NativeLightSources();
        var publisher=new SparseLightingPublisher();var control=new Control(4);
        var moving=new Object();var stationary=new Object();
        buffer.addKeyedObservation(moving,0,1.,2,3,15,0xff0000,.1f);
        buffer.addKeyedObservation(stationary,0,1.,2,3,15,0x00ff00,.1f);
        buffer.addKeyedObservation(stationary,1,1.,2,3,15,0x0000ff,.1f);
        var initial=sources.dynamic(buffer.finish(null));
        publisher.apply(control,null,0,List.of(),initial);
        long movingId=initial.getFirst().id(), removedId=initial.getLast().id();

        buffer.begin();
        buffer.addKeyedObservation(stationary,1,1.,2,3,15,0x0000ff,.1f);
        buffer.addKeyedObservation(stationary,0,1.,2,3,15,0x00ff00,.1f);
        buffer.addKeyedObservation(moving,0,33.,2,3,15,0xff0000,.1f);
        publisher.apply(control,null,1,List.of(),sources.dynamic(buffer.finish(null)));
        assertEquals(List.of(movingId),control.upserts.stream().map(SparseLightSource::id).toList());
        assertEquals(List.of(),control.removals);

        buffer.begin();
        buffer.addKeyedObservation(moving,0,33.,2,3,15,0xff0000,.1f);
        buffer.addKeyedObservation(stationary,0,1.,2,3,15,0x00ff00,.1f);
        publisher.apply(control,null,2,List.of(),sources.dynamic(buffer.finish(null)));
        assertEquals(List.of(removedId),control.removals);
        assertEquals(List.of(),control.upserts);
    }
    @Test void requiredOverflowFailsBeforeApiAdmissionAndDoesNotCommitSelection() {
        var publisher=new SparseLightingPublisher();var control=new Control(2);
        var world=List.of(source(1,0),source(2,0),source(3,2));
        var dynamic=List.of(NativeLightSources.source(1L<<62,1,1,1,0,15,1,1,1,true));
        var failure=assertThrows(IllegalArgumentException.class,()->publisher.apply(control,null,0,world,dynamic,range(0,0)));
        assertTrue(failure.getMessage().contains("required static=2, dynamic=1, maximumSources=2"));assertEquals(0,control.calls);
        publisher.apply(control,null,0,world,List.of(),range(0,0));
        assertEquals(Set.of(1L,2L),control.accepted.keySet());
        assertThrows(IllegalArgumentException.class,()->publisher.apply(control,null,1,world,List.of()));
        assertEquals(1,control.calls,"A missing receiver range requires all sources, with no silent truncation");
    }
    @Test void dynamicOnlyOverflowFailsBeforeAdmissionAndAnEmptyBudgetRetiresOptionalSources() {
        var publisher=new SparseLightingPublisher();var control=new Control(1);
        var world=List.of(source(1,0));
        publisher.apply(control,null,0,world,List.of(),range(0,0));
        var a=NativeLightSources.source(1L<<62,1,1,1,0,15,1,1,1,true);
        var b=NativeLightSources.source((1L<<62)+1,2,1,1,0,15,1,1,1,true);
        assertThrows(IllegalArgumentException.class,()->publisher.apply(control,null,1,world,List.of(a,b),range(2,2)));
        assertEquals(1,control.calls);assertEquals(Set.of(1L),control.accepted.keySet());
        publisher.apply(control,null,1,world,List.of(a),range(2,2));
        assertEquals(Set.of(1L<<62),control.accepted.keySet());assertEquals(List.of(1L),control.removals);
    }
    @Test void rejectedAdmissionRetainsTheOldResidentsAndTheRetryPublishesTheSameChanges() {
        var publisher=new SparseLightingPublisher();var control=new Control(3);
        var world=List.of(source(1,0),source(2,1),source(3,2),source(4,3));var dynamic=List.<SparseLightSource>of();
        publisher.apply(control,null,0,world,dynamic,range(0,0));control.reject=true;
        assertThrows(IllegalArgumentException.class,()->publisher.apply(control,null,1,world,dynamic,range(3,3)));
        assertEquals(Set.of(1L,2L,3L),control.accepted.keySet());control.reject=false;
        assertNull(publisher.apply(control,null,1,world,dynamic,range(0,0)));
        assertEquals(2,control.calls,"Failed selection must not change the accepted cache");
        publisher.apply(control,null,1,world,dynamic,range(3,3));
        assertEquals(List.of(3L),control.removals);assertEquals(List.of(world.get(3)),control.upserts);
        assertEquals(Set.of(1L,2L,4L),control.accepted.keySet());
    }
    @Test void worldRemovalAndResetRetireAndRepublishTheActualSourceSet() {
        var publisher=new SparseLightingPublisher();var control=new Control(4);
        var first=source(1,0);var second=source(2,1);var dynamic=List.<SparseLightSource>of();
        publisher.apply(control,null,0,List.of(first,second),dynamic,range(0,0));
        publisher.apply(control,null,1,List.of(second),dynamic,range(1,1));
        assertEquals(List.of(1L),control.removals);assertEquals(Set.of(2L),control.accepted.keySet());
        publisher.apply(control,SceneTransaction.builder(3).resetScene().build(),2,List.of(second),dynamic,range(1,1));
        assertEquals(List.of(second),control.upserts);assertTrue(control.removals.isEmpty());
        publisher.reset();publisher.apply(control,null,3,List.of(second),dynamic,range(1,1));
        assertEquals(List.of(second),control.upserts);
    }
}
