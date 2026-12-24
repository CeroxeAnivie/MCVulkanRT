package top.ceroxe.mcvulkanrt.renderer;

import java.lang.reflect.*;
import java.util.List;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.RenderSettings;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Cancelling presentation must retain facts already accepted by the native submission. */
class TerrainCancellationTest {
    @Test void firstPresentationCanReuseOnlyIdenticalResidentRasterInputs() {
        var projection = new org.joml.Matrix4f().setPerspective(1.0f, 1.0f, 300, 0.05f, true);
        var rotation = new org.joml.Matrix4f();
        var first = CameraFrame.create(1, 64, 64, projection, rotation, 4, 5, 6);
        var sameView = CameraFrame.create(2, 64, 64, projection, rotation, 4, 5, 6);
        var moved = CameraFrame.create(2, 64, 64, projection, rotation, 4.01, 5, 6);
        var original = new TerrainFrame(1, true, List.of());
        var sameTerrain = new TerrainFrame(2, true, List.of());
        var updated = new TerrainFrame(2, true, List.of(),
                new TerrainFrame.SceneDelta(new Object(), 2, 1, List.of(), List.of()));
        assertTrue(TerrainRenderer.sameStartupRaster(original, first, sameTerrain, sameView));
        assertFalse(TerrainRenderer.sameStartupRaster(original, first, sameTerrain, moved));
        assertFalse(TerrainRenderer.sameStartupRaster(original, first, updated, sameView));
    }
    @Test void relightSourceComparisonIgnoresOrderAndDistantChangesButTracksNearChanges() {
        var camera=CameraFrame.create(1,64,64,
                new org.joml.Matrix4f().setPerspective(1.0f,1.0f,300,.05f,true),new org.joml.Matrix4f(),0,0,0);
        var nearA=new DynamicLightBuffer.Source(1,0,0,12,0xffaa33);
        var nearB=new DynamicLightBuffer.Source(2,0,0,8,0x33aaff);
        var farA=new DynamicLightBuffer.Source(20,0,0,15,0xffffff);
        var farB=new DynamicLightBuffer.Source(-30,0,0,1,0x123456);
        assertTrue(TerrainRenderer.nearSources(List.of(nearA,nearB,farA),List.of(farA,nearB,nearA),camera));
        assertTrue(TerrainRenderer.nearSources(List.of(nearA,farA),List.of(nearA,farB),camera));
        assertFalse(TerrainRenderer.nearSources(List.of(nearA),List.of(new DynamicLightBuffer.Source(1.1,0,0,12,0xffaa33)),camera));
        assertFalse(TerrainRenderer.nearSources(List.of(nearA),List.of(new DynamicLightBuffer.Source(1,0,0,12,0x11aa33)),camera));
    }
    private static Field field(Class<?> type,String name)throws Exception{var field=type.getDeclaredField(name);field.setAccessible(true);return field;}
    private static Class<?> pendingType(){return java.util.Arrays.stream(TerrainRenderer.class.getDeclaredClasses())
        .filter(nested->nested.getSimpleName().equals("Pending")).findFirst().orElseThrow();}
    private static FeatureGeometry.Part part(Object identity,float x) {
        var vertices=new FeatureVertices(new float[]{0,0,0,1,0,0,0,1,0},new float[0],new float[0],new float[0],new int[]{-1,-1,-1},new int[]{0,1,2});
        return new FeatureGeometry.Part(new FeatureGeometry.Material(null,true,false),vertices,2,
            new AffineTransform(new float[]{1,0,0,x,0,1,0,0,0,0,1,0}),identity);
    }
    @Test void sourceOnlyAcceptedRevisionAndFeaturePoseSurviveCancelledPresentation() throws Exception {
        var terrain=new TerrainRenderer(Path.of("build/test-runtime"));var driver=new NativeLightingDriver(Path.of("build/test-runtime"));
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
    @Test void completedNativeFrameIsKeptForPresentationInsteadOfBeingReplaced() throws Exception {
        var terrain=new TerrainRenderer(Path.of("build/test-runtime"));
        var driver=new NativeLightingDriver(Path.of("build/test-runtime"));
        var future=CompletableFuture.completedFuture((NativeLightingDriver.Packet)null);
        var pendingType=pendingType();
        var constructor=pendingType.getDeclaredConstructors()[0];constructor.setAccessible(true);
        var pending=constructor.newInstance(null,null,future,0,null,null,false,0,0,0,null,null,0f,
                RenderSettings.revision(),null,new top.ceroxe.mcvulkanrt.bridge.FeatureShadowMask());
        field(TerrainRenderer.class,"driver").set(terrain,driver);
        field(TerrainRenderer.class,"pending").set(terrain,pending);
        try {
            terrain.prepare(null,null);
            assertSame(pending,field(TerrainRenderer.class,"pending").get(terrain));
        } finally {terrain.close();}
    }
}
