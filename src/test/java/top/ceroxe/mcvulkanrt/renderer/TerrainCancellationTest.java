package top.ceroxe.mcvulkanrt.renderer;

import java.lang.reflect.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Cancelling presentation must retain facts already accepted by the native submission. */
class TerrainCancellationTest {
    private static Field field(Class<?> type,String name)throws Exception{var field=type.getDeclaredField(name);field.setAccessible(true);return field;}
    private static FeatureGeometry.Part part(Object identity,float x) {
        var vertices=new FeatureVertices(new float[]{0,0,0,1,0,0,0,1,0},new float[0],new float[0],new float[0],new int[]{-1,-1,-1},new int[]{0,1,2});
        return new FeatureGeometry.Part(new FeatureGeometry.Material(null,true,false),vertices,2,
            new AffineTransform(new float[]{1,0,0,x,0,1,0,0,0,0,1,0}),identity);
    }
    @Test void sourceOnlyAcceptedRevisionAndFeaturePoseSurviveCancelledPresentation() throws Exception {
        var terrain=new TerrainRenderer();var driver=new NativeLightingDriver();
        field(TerrainRenderer.class,"driver").set(terrain,driver);field(TerrainRenderer.class,"revision").setLong(terrain,10);
        var features=(FeatureScene)field(TerrainRenderer.class,"features").get(terrain);Object identity=new Object();
        assertTrue(features.poll(new FeatureGeometry.Frame(0,0,0,List.of(part(identity,7)),true)));
        features.synchronize(SceneTransaction.builder(10));
        var request=RenderFrameRequest.builder(1,32,32,CameraState.lookAt(0,0,4,0,0,0).build())
            .minimumSceneRevision(11).primitiveBatch(features.primitives()).build();
        int[] closed={0};Thread consumer=Thread.currentThread();
        var lease=new LightingFrameLease() {
            public void transferTo(Thread owner){throw new AssertionError("Packet already belongs to the consumer");}
            public Frame frame(){throw new AssertionError("Cancelling an unimported packet needs no GPU resource access");}
            public void markImported(){throw new AssertionError("A cancelled presentation must stay unimported");}
            public void completionSignalEnqueued(){throw new AssertionError("No GL completion is fabricated");}
            public void close(){assertSame(consumer,Thread.currentThread());closed[0]++;}
        };
        field(NativeLightingDriver.class,"current").set(driver,CompletableFuture.completedFuture(new NativeLightingDriver.Packet(request,lease)));
        try {
            var retire=TerrainRenderer.class.getDeclaredMethod("retirePending");retire.setAccessible(true);retire.invoke(terrain);
            assertEquals(11,field(TerrainRenderer.class,"revision").getLong(terrain),"Source-only accepted revision must advance the next geometry transaction");
            assertEquals(1,closed[0]);
            assertTrue(features.poll(new FeatureGeometry.Frame(0,0,0,List.of(part(identity,9)),true)));
            features.synchronize(SceneTransaction.builder(12));
            var primitive=features.primitives().primitives().getFirst();
            assertEquals(9,primitive.transform().element(3));
            assertEquals(7,primitive.previousTransform().element(3),"Previous pose belongs to the submitted cancelled frame");
        } finally {terrain.close();}
    }
}
