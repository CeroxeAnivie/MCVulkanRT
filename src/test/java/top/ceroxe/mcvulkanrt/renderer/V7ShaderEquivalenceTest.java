package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Numerical regression against the accepted V7 source, on real Vulkan hardware. */
@Tag("native")
class V7ShaderEquivalenceTest {
    @Test void scatteringAndMediumShadowsMatchWithOpaqueBlockersAndLightsOnBothSides() throws Exception {
        var reference=SceneShaderProgram.builder()
                .shader(ShaderStage.RAY_GENERATION, source("terrain_shadow.rgen"))
                .shader(ShaderStage.RAY_MISS, source("terrain_shadow.rmiss"))
                .shader(ShaderStage.RAY_CLOSEST_HIT, source("terrain_shadow.rchit"))
                .shader(ShaderStage.RAY_ANY_HIT, source("terrain_shadow.rahit"))
                .dataBindingCount(4).build();
        try(var old=Renderer.open(TerrainRenderer.configuration().copyBuilder().sceneShaders(reference).build());
            var candidate=Renderer.open(TerrainRenderer.configuration())) {
            Renderer[] renderers={old,candidate};
            var water=EnvironmentState.Medium.builder().absorption(.04f,.015f,.008f)
                    .scattering(.012f,.018f,.02f).density(1).indexOfRefraction(1.333f).phaseAnisotropy(.2f).build();
            var block=new BlockLightIndex();block.set(-1,1,0,15,0xff8800);block.set(1,5,0,15,0x4488ff);
            var dynamic=new DynamicLightBuffer();dynamic.begin();
            dynamic.add(1,1,1,15,0xffc080,.05f);dynamic.add(-1,5,-1,15,0x00bbff,.05f);
            var data=List.of(new ResourceData(ByteBuffer.wrap(block.pack().bytes())),SurfaceVisibility.defaults(),
                    dynamic.finish(null),LightingOptions.production(LightingQuality.BALANCED));
            for(int phase=0;phase<3;phase++) {
                var tx=SceneTransaction.builder(phase+1);
                if(phase==0) tx.upsert(MaterialAsset.builder(1).baseColorRgba8(0xff8080ff).doubleSided(true).build())
                        .upsert(MaterialAsset.builder(2).doubleSided(true).transmission(.995f).roughness(.035f).indexOfRefraction(1.333f).build())
                        .upsert(MeshAsset.builder(1,new float[]{-20,0,-20,20,0,-20,20,0,20,-20,0,20},new int[]{0,1,2,2,3,0},new long[]{1,1})
                                .lightmapCoordinates(new float[]{0,1,0,1,0,1,0,1}).build())
                        .upsert(MediumScene.prism(2,2,1,1,1,1))
                        .upsert(MeshAsset.triangles(3,new float[]{-3,2,-3,0,2,-3,0,2,3,-3,2,3},new int[]{0,1,2,2,3,0},1))
                        .upsert(SceneInstance.builder(1,1).visibilityMask(5).build())
                        .upsert(SceneInstance.builder(2,2).visibilityMask(8)
                                .transform(new AffineTransform(new float[]{6,0,0,-3,0,4,0,0,0,0,6,-3}))
                                .mediumBoundary(MediumBoundaryState.builder(water).priority(1).build()).build())
                        .upsert(SceneInstance.builder(3,3).visibilityMask(4).build());
                if(phase==1) tx.removeInstance(3);
                var transaction=tx.build();
                var camera=CameraFrame.create(phase+1,24,16,new Matrix4f().setPerspective((float)Math.toRadians(65),1.5f,1000,.05f,true),
                        new Matrix4f().rotationX(.5f),0,phase==2?2:6,phase==2?2:6);
                var projection=ExactProjectionState.builder(96,16).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                        .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                        .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                        .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
                var environment=EnvironmentState.builder().sunDirection(0,-1,0).sunIntensity(.7f).build();
                byte[][] images=new byte[2][];
                for(int i=0;i<2;i++) {
                    long revision=renderers[i].apply(transaction).acceptedSceneRevision();
                    var frame=FrameDelivery.render(renderers[i],RenderFrameRequest.builder(phase+1,96,16,CameraState.exactProjection(projection))
                            .minimumSceneRevision(revision).environment(environment).shaderData(data).build(),Duration.ofSeconds(30));
                    images[i]=new byte[frame.pixels().remaining()];frame.pixels().get(images[i]);
                }
                assertArrayEquals(images[0],images[1],"Scattering, both light hemispheres and opaque medium shadows at phase "+phase);
                System.out.println("V8_V7_SCATTERING_SHADOW_EQUIVALENCE_OK phase="+phase);
            }
        }
    }
    @Test void fullPanelsMatchAcrossAirWaterGlassInteriorRainAndRetirement() throws Exception {
        var reference=SceneShaderProgram.builder()
                .shader(ShaderStage.RAY_GENERATION, source("terrain_shadow.rgen"))
                .shader(ShaderStage.RAY_MISS, source("terrain_shadow.rmiss"))
                .shader(ShaderStage.RAY_CLOSEST_HIT, source("terrain_shadow.rchit"))
                .shader(ShaderStage.RAY_ANY_HIT, source("terrain_shadow.rahit"))
                .dataBindingCount(4).build();
        try(var old=Renderer.open(TerrainRenderer.configuration().copyBuilder().sceneShaders(reference).build());
            var candidate=Renderer.open(TerrainRenderer.configuration())) {
            Renderer[] renderers={old,candidate};
            var water=EnvironmentState.Medium.builder().absorption(.04f,.015f,.008f)
                    .scattering(.012f,.018f,.02f).density(1).indexOfRefraction(1.333f).phaseAnisotropy(.2f).build();
            var glass=EnvironmentState.Medium.builder().absorption(.002f,.005f,.01f).density(1).indexOfRefraction(1.52f).build();
            var staticLights=new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()));
            var dynamic=new DynamicLightBuffer();dynamic.begin();dynamic.add(-1,0,1,15,0xffc080,.05f);
            var options=LightingOptions.production(LightingQuality.BALANCED);
            var data=List.of(staticLights,SurfaceVisibility.defaults(),dynamic.finish(null),options);
            for(int phase=0;phase<7;phase++) {
                var tx=SceneTransaction.builder(phase+1);
                if(phase==0) tx.upsert(MaterialAsset.builder(1).baseColorRgba8(0xff8080ff).doubleSided(true).build())
                        .upsert(MaterialAsset.builder(2).doubleSided(true).transmission(.995f).roughness(.035f).indexOfRefraction(1.333f).build())
                        .upsert(MaterialAsset.builder(3).doubleSided(true).transmission(.98f).roughness(.045f).indexOfRefraction(1.52f).build())
                        .upsert(MeshAsset.triangles(1,new float[]{-20,-20,0,20,-20,0,20,20,0,-20,20,0},new int[]{0,1,2,2,3,0},1))
                        .upsert(MediumScene.prism(2,2,1,1,1,1)).upsert(MediumScene.prism(3,3,1,1,1,1))
                        .upsert(SceneInstance.builder(1,1).visibilityMask(3).build());
                if(phase==1 || phase==2) tx.upsert(SceneInstance.builder(2,2).visibilityMask(8)
                        .transform(new AffineTransform(new float[]{6,0,0,phase==1?20:-3,0,6,0,-3,0,0,2,1}))
                        .mediumBoundary(MediumBoundaryState.builder(water).priority(1).build()).build());
                if(phase==3) tx.upsert(SceneInstance.builder(3,3).visibilityMask(8)
                        .transform(new AffineTransform(new float[]{2,0,0,-1,0,2,0,-1,0,0,.5f,1.5f}))
                        .mediumBoundary(MediumBoundaryState.builder(glass).priority(2).build()).build());
                if(phase==6) tx.removeInstance(2).removeInstance(3);
                var transaction=tx.build();
                double z=phase==4?2:4;
                var camera=CameraFrame.create(phase+1,24,16,new Matrix4f().setPerspective((float)Math.toRadians(65),1.5f,1000,.05f,true),new Matrix4f(),0,0,z);
                var projection=ExactProjectionState.builder(96,16).matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                        .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                        .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                        .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
                var environment=EnvironmentState.builder().sunDirection(0,-1,0).sunIntensity(.7f)
                        .cameraMedium(phase==5?EnvironmentState.Medium.builder().extinction(.003f,.003f,.003f)
                                .scattering(.0027f,.0027f,.0027f).density(.5f).phaseAnisotropy(.55f).build():EnvironmentState.Medium.vacuum()).build();
                byte[][] images=new byte[2][];
                for(int i=0;i<2;i++) {
                    long revision=renderers[i].apply(transaction).acceptedSceneRevision();
                    var frame=FrameDelivery.render(renderers[i],RenderFrameRequest.builder(phase+1,96,16,CameraState.exactProjection(projection))
                            .minimumSceneRevision(revision).environment(environment).shaderData(data).build(),Duration.ofSeconds(30));
                    images[i]=new byte[frame.pixels().remaining()];frame.pixels().get(images[i]);
                }
                assertArrayEquals(images[0],images[1],"All four lighting panels must match V7 at phase "+phase);
                System.out.println("V8_V7_SHADER_EQUIVALENCE_OK phase="+phase);
            }
        }
    }
    private static String source(String name) throws IOException {
        var loader=V7ShaderEquivalenceTest.class.getClassLoader();
        var resource=loader.getResourceAsStream("shader-reference-v7/"+name);
        if(resource==null) resource=loader.getResourceAsStream("assets/mcvulkanrt/rt/"+name);
        if(resource==null) throw new IOException("Missing shader "+name);
        String text;
        try(var stream=resource) {text=new String(stream.readAllBytes(),StandardCharsets.UTF_8);}
        for(String include:new String[]{"terrain_payload.glsl","terrain_surfaces.glsl","terrain_options.glsl","terrain_transport.glsl"})
            if(text.contains("#include \""+include+"\"")) text=text.replace("#include \""+include+"\"",source(include));
        return text;
    }
}
