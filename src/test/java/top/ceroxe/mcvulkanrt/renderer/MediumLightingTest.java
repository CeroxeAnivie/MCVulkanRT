package top.ceroxe.mcvulkanrt.renderer;

import java.nio.*;
import java.time.Duration;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.lighting.*;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class MediumLightingTest {
    @Test void cutoutGlassDoesNotBecomeASecondOpaqueDiffuseWallInsideItsPhysicalVolume() throws Exception {
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            var transaction=SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).baseColorRgba8(0xff0000ff).doubleSided(true).build())
                    .upsert(MaterialAsset.builder(2).transmission(1).indexOfRefraction(1.52f).doubleSided(true).build())
                    .upsert(MaterialAsset.builder(3).baseColorRgba8(0xffffffff).blendMode(MaterialAsset.BlendMode.MASKED)
                            .transmission(.94f).indexOfRefraction(1.52f).doubleSided(true).build())
                    .upsert(MeshAsset.triangles(1,new float[]{-20,-20,0,20,-20,0,20,20,0,-20,20,0},new int[]{0,1,2,2,3,0},1))
                    .upsert(MediumScene.prism(2,2,1,1,1,1))
                    .upsert(MeshAsset.triangles(3,new float[]{-5,-5,2.99f,5,-5,2.99f,5,5,2.99f,-5,5,2.99f},new int[]{0,1,2,2,3,0},3))
                    .upsert(SceneInstance.builder(1,1).visibilityMask(1).build())
                    .upsert(SceneInstance.builder(2,2).visibilityMask(8)
                            .transform(new AffineTransform(new float[]{10,0,0,-5,0,10,0,-5,0,0,2,1}))
                            .mediumBoundary(MediumBoundaryState.builder(EnvironmentState.Medium.builder().density(1).indexOfRefraction(1.52f).build()).build()).build())
                    .upsert(SceneInstance.builder(3,3).visibilityMask(1).renderState(InstanceRenderState.builder().objectMask(1).build()).build());
            long revision=renderer.apply(transaction.build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,32,32,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
            var projection=ExactProjectionState.builder(128,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                    .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
            var dynamic=new DynamicLightBuffer();dynamic.begin();
            var data=List.of(new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes())),SurfaceVisibility.defaults(),dynamic.finish(null),LightingOptions.production(LightingQuality.BALANCED));
            var pixels=FrameDelivery.render(renderer,RenderFrameRequest.builder(1,128,32,CameraState.exactProjection(projection))
                    .minimumSceneRevision(revision).mediumTransport(MediumTransportOptions.balanced().withMaximumDistance(.25f))
                    .shaderData(data).build(),Duration.ofSeconds(30)).pixels();
            // The native opaque paint overlay is deliberately not selected as a primary
            // receiver here; inspect an adjacent pixel's optical lane through the volume.
            int center=(16*128+112)*4;
            assertTrue(Byte.toUnsignedInt(pixels.get(center))>100,"The red background must remain visible beyond the medium integration horizon");
            assertEquals(0,Byte.toUnsignedInt(pixels.get(center+1)),"Cutout glass must not replace the red receiver with a white diffuse wall");
            assertEquals(0,Byte.toUnsignedInt(pixels.get(center+2)));
            System.out.println("MC_MASKED_GLASS_PHYSICAL_SURFACE_SEPARATION_OK");
        }
    }
    @Test void mediumIntegrationDistanceDoesNotClipRealOccludersBeforeTheLight() throws Exception {
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            var receiver=MeshAsset.triangles(1,new float[]{-5,-5,0,5,-5,0,5,5,0,-5,5,0},new int[]{0,1,2,2,3,0},1);
            var blocker=MeshAsset.triangles(2,new float[]{-1.8f,-2,1,-.4f,-2,1,-.4f,2,1,-1.8f,2,1},new int[]{0,1,2,2,3,0},1);
            long revision=renderer.apply(SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).doubleSided(true).build()).upsert(receiver).upsert(blocker)
                    .upsert(SceneInstance.builder(1,1).visibilityMask(3).build())
                    .upsert(SceneInstance.builder(2,2).visibilityMask(3).build()).build()).acceptedSceneRevision();
            var camera=CameraFrame.create(1,32,32,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,4);
            var projection=ExactProjectionState.builder(32,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                    .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
            var staticLights=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()));
            var dynamic=new DynamicLightBuffer();dynamic.begin();dynamic.add(-3,.5,2,15,0xffffff,.1f);
            var data=List.of(staticLights,SurfaceVisibility.defaults(),dynamic.finish(null),LightingOptions.directOnly());
            // Nonzero global density selects physical medium visibility; its integration
            // horizon is deliberately nearer than the blocker, while the real light is farther.
            var environment=EnvironmentState.builder().cameraMedium(EnvironmentState.Medium.builder()
                    .absorption(.01f,.01f,.01f).density(1).build()).build();
            for(int phase=0;phase<2;phase++) {
                if(phase==1) revision=renderer.apply(SceneTransaction.builder(2).removeInstance(2).build()).acceptedSceneRevision();
                var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(phase+1,32,32,CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).environment(environment)
                        .mediumTransport(MediumTransportOptions.balanced().withMaximumDistance(.25f)).shaderData(data).build(),Duration.ofSeconds(30));
                int code=Byte.toUnsignedInt(frame.pixels().get((16*32+16)*4));
                double gain=code<=128?code/128.0:Math.pow(2,(code-128)/32.0);
                if(phase==0) assertEquals(1,gain,.02,"Medium quality distance must not discard a real opaque blocker");
                else assertTrue(gain>5,"Removing the same blocker must restore the real dynamic light");
            }
            System.out.println("MC_MEDIUM_DISTANCE_PRESERVES_REAL_SHADOW_OK");
        }
    }
    @Test void localShaderIntegratesDeclaredVolumesInsideOutsideAndRetiresWithoutHistory() throws Exception {
        try(var renderer=Renderer.open(TerrainRenderer.configuration())) {
            var medium=EnvironmentState.Medium.builder().absorption(.5f,.1f,.1f).emission(.05f,0,0).density(1).build();
            var transaction=SceneTransaction.builder(1)
                    .upsert(MaterialAsset.builder(1).baseColorRgba8(0xff000000).doubleSided(true).build())
                    .upsert(MaterialAsset.builder(2).transmission(1).indexOfRefraction(1).doubleSided(true).build())
                    .upsert(MeshAsset.triangles(1,new float[]{-20,-20,0,20,-20,0,20,20,0,-20,20,0},new int[]{0,1,2,2,3,0},1))
                    .upsert(MediumScene.prism(2,2,1,1,1,1))
                    .upsert(SceneInstance.builder(1,1).visibilityMask(1).build())
                    .upsert(SceneInstance.builder(2,2).visibilityMask(8)
                            .transform(new AffineTransform(new float[]{10,0,0,-5,0,10,0,-5,0,0,2,1}))
                            .mediumBoundary(MediumBoundaryState.builder(medium).build()).build());
            long revision=renderer.apply(transaction.build()).acceptedSceneRevision();
            var staticLights=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()));
            var dynamic=new DynamicLightBuffer();dynamic.begin();
            var data=List.of(staticLights,SurfaceVisibility.defaults(),dynamic.finish(null),LightingOptions.production(LightingQuality.BALANCED));
            for(int phase=0;phase<3;phase++) {
                if(phase==2) revision=renderer.apply(SceneTransaction.builder(2).removeInstance(2).build()).acceptedSceneRevision();
                var camera=CameraFrame.create(phase+1,32,32,new Matrix4f().setPerspective((float)Math.toRadians(65),1,1000,.05f,true),new Matrix4f(),0,0,phase==1?2:4);
                var projection=ExactProjectionState.builder(128,32).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                        .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                        .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                        .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
                var frame=FrameDelivery.render(renderer,RenderFrameRequest.builder(phase+1,128,32,CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).shaderData(data).build(),Duration.ofSeconds(30));
                var pixels=frame.pixels();int center=(16*128+112)*4;
                int red=Byte.toUnsignedInt(pixels.get(center)),alpha=Byte.toUnsignedInt(pixels.get(center+3));
                if(phase<2) {
                    double length=phase==0?2:1;
                    double linear=.05/.5*(1-Math.exp(-.5*length));
                    double expected=255*(1.055*Math.pow(linear,1/2.4)-.055);
                    assertEquals(expected,red,3,"Analytic RGB emission/absorption for camera phase "+phase);
                    assertEquals(0,Byte.toUnsignedInt(pixels.get(center+1)));assertEquals(0,Byte.toUnsignedInt(pixels.get(center+2)));
                    assertEquals(255,alpha);
                } else assertEquals(0,alpha,"Retired medium must restore native composition");
            }
            System.out.println("MC_SHADER_MEDIUM_ANALYTIC_INSIDE_OUTSIDE_RETIRE_OK");
        }
    }
}
