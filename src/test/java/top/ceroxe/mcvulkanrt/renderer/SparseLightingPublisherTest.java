package top.ceroxe.mcvulkanrt.renderer;

import java.nio.LongBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

final class SparseLightingPublisherTest {
    private static SparseLightSource source(long id) {
        return new SparseLightSource(id,SparseLightSource.Shape.BOX,id,0,0,.5f,.5f,.5f,0,-1,0,
                1,1,1,1,4,1,1,-1,SparseLightSource.Composition.VISIBLE_GROUP_CHANNEL_MAX,0,true,
                SparseLightSource.Layer.STATIC,SparseLightSource.Attenuation.MANHATTAN_LINEAR);
    }
    private static final class Control implements SparseLightingControl {
        List<SparseLightSource> added;long[] removed;boolean reject;int calls;
        public Capacity sparseLightingCapacity(){return new Capacity(100,100,0);}
        public UpdateStatus sparseLightingStatus(){return new UpdateStatus(0,0,0,0,0,0,0,0,0);}
        public Renderer.SceneUpdateResult apply(SceneTransaction tx,List<SparseLightSource> adds,LongBuffer removes) {
            calls++;added=List.copyOf(adds);removed=new long[removes.remaining()];removes.get(removed);
            if(reject)throw new IllegalArgumentException("Rejected candidate");
            return new Renderer.SceneUpdateResult(tx.revision());
        }
    }
    @Test void rejectedDeltaCanBeRetriedAndDoesNotReplaceAcceptedLightState() {
        var publisher=new SparseLightingPublisher();var control=new Control();
        publisher.apply(control,null,0,List.of(source(1),source(2)),List.of());
        var next=List.of(source(1),source(3));control.reject=true;
        assertThrows(IllegalArgumentException.class,()->publisher.apply(control,null,1,next,List.of()));
        control.reject=false;
        assertEquals(2,publisher.apply(control,null,1,next,List.of()).revision());
        assertEquals(List.of(source(3)),control.added);assertArrayEquals(new long[]{2},control.removed);
        int calls=control.calls;assertNull(publisher.apply(control,null,2,next,List.of()));assertEquals(calls,control.calls);
    }
    @Test void alternatingStaticDynamicAndResetKeepEveryRequiredDelta() {
        var publisher=new SparseLightingPublisher();var control=new Control();
        var blocks=List.of(source(1));var dynamic=List.of(source(10));
        publisher.apply(control,null,0,blocks,dynamic);
        publisher.apply(control,null,1,blocks,List.of(source(11)));
        assertEquals(List.of(source(11)),control.added);assertArrayEquals(new long[]{10},control.removed);
        publisher.apply(control,SceneTransaction.builder(3).resetScene().build(),2,blocks,dynamic);
        assertEquals(List.of(source(1),source(10)),control.added);assertArrayEquals(new long[0],control.removed);
        publisher.reset();publisher.apply(control,null,0,blocks,dynamic);
        assertEquals(List.of(source(1),source(10)),control.added);
    }
}
