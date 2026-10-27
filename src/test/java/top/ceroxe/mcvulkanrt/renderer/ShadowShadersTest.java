package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class ShadowShadersTest {
    private static int decoded(FrameSnapshot frame) {
        int code=Byte.toUnsignedInt(frame.pixels().get((16*32+16)*4));
        return (int)Math.round(255*(code<=128 ? code/128.0 : Math.pow(2,(code-128)/32.0)));
    }
    private static double gain(FrameSnapshot frame,int channel) {
        int code=Byte.toUnsignedInt(frame.pixels().get((16*32+16)*4+channel));
        return code<=128 ? code/128.0 : Math.pow(2,(code-128)/32.0);
    }
    @Test void coloredDynamicLightIlluminatesDarkTerrainAndRespectsTheActualBlocker() throws Exception {
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            var receiver=MeshAsset.triangles(1,new float[]{-5,-5,0,5,-5,0,5,5,0,-5,5,0},new int[]{0,1,2,2,3,0},1);
            var blocker=MeshAsset.triangles(2,new float[]{-1.8f,-2,1,-.4f,-2,1,-.4f,2,1,-1.8f,2,1},new int[]{0,1,2,2,3,0},1);
            long revision=renderer.apply(SceneTransaction.builder(1).upsert(MaterialAsset.builder(1).doubleSided(true).build())
                    .upsert(receiver).upsert(blocker).upsert(SceneInstance.builder(1,1).visibilityMask(3).build())
                    .upsert(SceneInstance.builder(2,2).visibilityMask(3).build()).build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,32,32,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
            var projection=ExactProjectionState.builder(32,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE).cameraToWorld(camera.cameraToWorld())
                    .clipFromView(camera.projection()).build();
            var staticData=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
            var dynamic=new top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer();
            byte[] stable = null;
            for(int phase=0;phase<8;phase++) {
                if(phase==1) revision=renderer.apply(SceneTransaction.builder(2).removeInstance(2).build()).acceptedSceneRevision();
                dynamic.begin();
                if(phase==5) assertFalse(dynamic.addObserved(this,0,0,0,Float.NaN,0xffffff,0));
                if(phase!=4) dynamic.add(-3,.5,2,15,phase==2?0x0000ff:0xff0000,.1f);
                // Phase 3 moves the light away without a scene revision; 4 retires it.
                if(phase==3) { dynamic.begin(); dynamic.add(-300,.5,2,15,0xff0000,.1f); }
                var request=RenderFrameRequest.builder(phase+1,32,32,CameraState.exactProjection(projection)).minimumSceneRevision(revision)
                        .shaderData(List.of(staticData,SurfaceVisibility.defaults(),dynamic.finish(null),LightingOptions.directOnly())).build();
                var frame=FrameDelivery.render(renderer,request,Duration.ofSeconds(30));
                double red=gain(frame,0),green=gain(frame,1),blue=gain(frame,2);
                if(phase==1 || phase>=5) { assertTrue(red>5,"New light must illuminate a receiver with zero native block light"); assertEquals(1,blue,.01); }
                else if(phase==2) { assertTrue(blue>5); assertEquals(1,red,.01); }
                else { assertEquals(1,red,.01,"Blocked, distant and removed lights must not illuminate the receiver"); assertEquals(1,blue,.01); }
                assertEquals(1,green,.01);
                if(phase>=5) {
                    var pixels=new byte[frame.pixels().remaining()];frame.pixels().duplicate().get(pixels);
                    if(stable!=null) assertArrayEquals(stable,pixels,"Unchanged valid lights must not alternate after a rejected observation");
                    stable=pixels;
                }
            }
            var skyReceiver=MeshAsset.builder(1,new float[]{-5,-5,0,5,-5,0,5,5,0,-5,5,0},new int[]{0,1,2,2,3,0},new long[]{1,1})
                    .lightmapCoordinates(new float[]{0,1,0,1,0,1,0,1}).build();
            revision=renderer.apply(SceneTransaction.builder(3).upsert(skyReceiver)
                    .upsert(SceneInstance.builder(2,2).visibilityMask(3).build()).build()).acceptedSceneRevision();
            dynamic.begin();dynamic.moon(-.83205f,0,.5547f,1);
            var moonFrame=FrameDelivery.render(renderer,RenderFrameRequest.builder(9,32,32,CameraState.exactProjection(projection))
                    .minimumSceneRevision(revision).shaderData(List.of(staticData,SurfaceVisibility.defaults(),dynamic.finish(null),LightingOptions.directOnly())).build(),Duration.ofSeconds(30));
            assertTrue(gain(moonFrame,2)<.9,"Lunar direct light must trace the actual blocker");
            assertTrue(gain(moonFrame,0)>gain(moonFrame,2),"Lunar obstruction must retain its blue spectral weighting");
            System.out.println("GPU_COLOR_DYNAMIC_OCCLUSION_MOVE_RETIRE_OK");
        }
    }
    @Test void publishedProgramTracesLocalOcclusionAndReceivesUpdatedData() throws Exception {
        try (var renderer = Renderer.open(TerrainRenderer.configuration())) {
            // Camera sees a receiver at z=0. A side blocker crosses the ray to the emitter,
            // while leaving the center camera ray clear.
            var material = MaterialAsset.builder(1).doubleSided(true).build();
            var surface = MeshAsset.builder(1, new float[]{-5,-5,0, 5,-5,0, 5,5,0, -5,5,0},
                    new int[]{0,1,2, 2,3,0}, new long[]{1,1})
                    .lightmapCoordinates(new float[]{1,0, 1,0, 1,0, 1,0}).build();
            var blocker = MeshAsset.triangles(2, new float[]{-1.8f,-2,1, -.4f,-2,1, -.4f,2,1, -1.8f,2,1},
                    new int[]{0,1,2, 2,3,0}, 1);
            var backFace = MeshAsset.triangles(3, new float[]{-5,-5,3, 5,-5,3, 5,5,3, -5,5,3},
                    new int[]{2,1,0, 0,3,2}, 1);
            long revision = renderer.apply(SceneTransaction.builder(1).upsert(material).upsert(surface).upsert(blocker).upsert(backFace)
                    .upsert(SceneInstance.builder(1, 1).visibilityMask(3)
                            .renderState(InstanceRenderState.builder().objectMask(1).build()).build())
                    .upsert(SceneInstance.builder(2, 2).visibilityMask(3).build())
                    .upsert(SceneInstance.builder(3, 3).visibilityMask(1)
                            .renderState(InstanceRenderState.builder().objectMask(1).build()).build()).build()).acceptedSceneRevision();
            var camera = CameraFrame.create(1, 32, 32,
                    new Matrix4f().setPerspective((float)Math.toRadians(65), 1, 1000, .05f, true),
                    new Matrix4f(), 0, 0, 4);
            var projection = ExactProjectionState.builder(32,32)
                    .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                    .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
            var lights = new BlockLightIndex();
            var surfaces = new SurfaceVisibility();
            int receiverKey = surfaces.allocate();
            surfaces.begin(); surfaces.select(receiverKey, 1);
            var surfaceData = surfaces.finish();
            int[] center = new int[3];
            for (int i = 0; i < 3; i++) {
                if (i == 1) lights.set(-3, 0, 2, 15);
                if (i == 2) lights.clear();
                var data = new ResourceData(ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
                var request = RenderFrameRequest.builder(i + 1, 32, 32, CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).shaderData(List.of(data, surfaceData, top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer.empty(),LightingOptions.directOnly())).build();
                var frame = FrameDelivery.render(renderer, request, Duration.ofSeconds(30));
                assertEquals(revision, frame.renderedSceneRevision());
                center[i] = decoded(frame);
            }
            assertEquals(255, center[0], "No emitters must preserve native lighting");
            assertTrue(center[1] < 100, "An actual blocker must darken the receiver: " + center[1]);
            assertEquals(255, center[2], "Removed source must not leave stale application data");
            lights.set(-3, 0, 2, 15);
            for (int i = 0; i < 2; i++) {
                surfaces.begin();
                if (i == 0) surfaces.select(receiverKey, .5f);
                var selection = RenderFrameRequest.builder(4 + i, 32, 32, CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).shaderData(List.of(new ResourceData(
                                ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)), surfaces.finish(), top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer.empty(),LightingOptions.directOnly())).build();
                var frame = FrameDelivery.render(renderer, selection, Duration.ofSeconds(30));
                int value = decoded(frame);
                assertEquals(revision, frame.renderedSceneRevision(), "Selection/fade must not revise scene geometry");
                if (i == 0) assertTrue(value > 140 && value < 180, "Half fade must preserve shadow strength: " + value);
                else assertEquals(255, value, "Hidden receiver must be ignored by the actual primary RT ray");
            }
            // Replacing geometry under a stable section identity must update the actual BLAS,
            // without rewriting the unchanged instance. Then restore it before retirement.
            var movedBlocker = MeshAsset.triangles(2, new float[]{10,-2,1, 12,-2,1, 12,2,1, 10,2,1},
                    new int[]{0,1,2, 2,3,0}, 1);
            for (int i = 0; i < 2; i++) {
                revision = renderer.apply(SceneTransaction.builder(2 + i).upsert(i == 0 ? movedBlocker : blocker)
                        .build()).acceptedSceneRevision();
                var replacement = RenderFrameRequest.builder(6 + i, 32, 32, CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).shaderData(List.of(new ResourceData(
                                ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)), surfaceData, top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer.empty(),LightingOptions.directOnly())).build();
                var updated = FrameDelivery.render(renderer, replacement, Duration.ofSeconds(30));
                int value = decoded(updated);
                assertEquals(revision, updated.renderedSceneRevision());
                if (i == 0) assertTrue(value > 150, "Stable-ID geometry move must uncover receiver: " + value);
                else assertTrue(value < 100, "Stable-ID geometry restore must block receiver: " + value);
            }
            revision = renderer.apply(SceneTransaction.builder(4).removeInstance(2).removeMesh(2).build()).acceptedSceneRevision();
            var request = RenderFrameRequest.builder(8, 32, 32, CameraState.exactProjection(projection))
                    .minimumSceneRevision(revision).shaderData(List.of(new ResourceData(
                            ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)), surfaceData, top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer.empty(),LightingOptions.directOnly())).build();
            var unblocked = FrameDelivery.render(renderer, request, Duration.ofSeconds(30));
            assertTrue(decoded(unblocked) > 150,
                    "Removing the actual blocker must restore direct local illumination");
            System.out.println("PUBLIC_SCENE_LOCAL_OCCLUSION_OK: " + java.util.Arrays.toString(center));
        }
    }

    @Test void translucentMaterialsTransmitDirectLightWhileOpaqueMaterialsBlockIt() throws Exception {
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            var receiver=MeshAsset.triangles(1,new float[]{-5,-5,0,5,-5,0,5,5,0,-5,5,0},
                    new int[]{0,1,2,2,3,0},1);
            var pane=MeshAsset.triangles(2,new float[]{-1.8f,-2,1,-.4f,-2,1,-.4f,2,1,-1.8f,2,1},
                    new int[]{0,1,2,2,3,0},2);
            var transparent=MaterialAsset.builder(2).doubleSided(true)
                    .blendMode(MaterialAsset.BlendMode.TRANSLUCENT).transmission(.7f).build();
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build()).upsert(transparent).upsert(receiver)
                    .upsert(SceneInstance.builder(1,1).visibilityMask(3).build()).build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,32,32,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
            var projection=ExactProjectionState.builder(32,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE).cameraToWorld(camera.cameraToWorld())
                    .clipFromView(camera.projection()).build();
            var dynamic=new top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer();
            dynamic.begin();dynamic.add(-3,.5,2,15,0xffffff,.1f);
            var shaderData=List.of(new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)),
                    SurfaceVisibility.defaults(),dynamic.finish(null),LightingOptions.directOnly());
            var request=RenderFrameRequest.builder(1,32,32,CameraState.exactProjection(projection)).minimumSceneRevision(revision)
                    .shaderData(shaderData).build();
            double unblocked=gain(FrameDelivery.render(renderer,request,Duration.ofSeconds(30)),0);

            revision=renderer.apply(SceneTransaction.builder(2).upsert(pane)
                    .upsert(SceneInstance.builder(2,2).visibilityMask(3).build()).build()).acceptedSceneRevision();
            var throughPane=FrameDelivery.render(renderer,RenderFrameRequest.builder(2,32,32,CameraState.exactProjection(projection))
                    .minimumSceneRevision(revision).shaderData(shaderData).build(),Duration.ofSeconds(30));
            double transmitted=gain(throughPane,0);

            revision=renderer.apply(SceneTransaction.builder(3)
                    .upsert(MaterialAsset.builder(2).doubleSided(true).build()).build()).acceptedSceneRevision();
            var blocked=FrameDelivery.render(renderer,RenderFrameRequest.builder(3,32,32,CameraState.exactProjection(projection))
                    .minimumSceneRevision(revision).shaderData(shaderData).build(),Duration.ofSeconds(30));
            double opaque=gain(blocked,0);

            assertTrue(unblocked>transmitted,"Translucent material must attenuate direct light");
            assertTrue(transmitted>opaque+0.1,"Translucent material must transmit more than an opaque blocker");
            assertEquals(1,opaque,.02,"Opaque material must continue to block direct light");
            System.out.printf(java.util.Locale.ROOT,"MATERIAL_TRANSMISSION_GPU_OK: clear=%.3f, glass=%.3f, opaque=%.3f%n",
                    unblocked,transmitted,opaque);
        }
    }
}
