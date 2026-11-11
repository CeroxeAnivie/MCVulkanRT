package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.MinecraftLighting;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class PrimaryRayCullingGpuTest {
    private static String source(String name)throws Exception{
        String text;try(var stream=PrimaryRayCullingGpuTest.class.getClassLoader().getResourceAsStream("assets/mcvulkanrt/rt/"+name)){
            if(stream==null)throw new IllegalStateException(name);text=new String(stream.readAllBytes(),StandardCharsets.UTF_8);
        }
        for(var include:List.of("terrain_payload.glsl","terrain_surfaces.glsl","terrain_lightmap.glsl","terrain_coverage.glsl")){
            var directive="#include "+(char)34+include+(char)34;
            if(text.contains(directive))text=text.replace(directive,source(include));
        }return text;
    }
    private static SceneShaderProgram program(boolean hardware)throws Exception{
        var ray=source("terrain_shadow.rgen");
        ray=ray.replace("gl_RayFlagsCullBackFacingTrianglesEXT, 0x1","gl_RayFlagsNoOpaqueEXT, 0x1");
        if(hardware)ray=ray.replace("gl_RayFlagsNoOpaqueEXT, 0x1","gl_RayFlagsCullBackFacingTrianglesEXT, 0x1");
        return SceneShaderProgram.builder().shader(ShaderStage.RAY_GENERATION,ray)
                .shader(ShaderStage.RAY_MISS,source("terrain_shadow.rmiss"))
                .shader(ShaderStage.RAY_CLOSEST_HIT,source("terrain_shadow.rchit"))
                .shader(ShaderStage.RAY_ANY_HIT,source("terrain_shadow.rahit")).dataBindingCount(4).build();
    }
    @Test void hardwareCullingMatchesAnyHitBackfaceRejectionForEveryPixel()throws Exception{
        var expected=new ArrayList<byte[]>();int changed=0;
        for(boolean original:new boolean[]{true,false}){
            var config=TerrainRenderer.configuration().copyBuilder().sceneShaders(program(!original)).build();
            try(var renderer=Renderer.open(config)){
                var receiver=MeshAsset.builder(1,new float[]{-5,-5,0,5,-5,0,5,5,0,-5,5,0},new int[]{0,1,2,2,3,0},new long[]{1,1})
                        .lightmapCoordinates(new float[]{1,0,1,0,1,0,1,0}).build();
                var blocker=MeshAsset.triangles(2,new float[]{-1.8f,-2,1,-.4f,-2,1,-.4f,2,1,-1.8f,2,1},new int[]{0,1,2,2,3,0},1);
                var back=MeshAsset.triangles(3,new float[]{-5,-5,3,5,-5,3,5,5,3,-5,5,3},new int[]{2,1,0,0,3,2},1);
                var cutout=MeshAsset.builder(4,new float[]{-3,-3,2,3,-3,2,3,3,2,-3,3,2},new int[]{0,1,2,2,3,0},new long[]{2,2})
                        .textureCoordinates(new float[]{0,0,1,0,1,1,0,1}).lightmapCoordinates(new float[]{1,0,1,0,1,0,1,0}).build();
                var texture=TextureAsset.builder(2,2,2).pixelsRgba8(new byte[]{-1,-1,-1,0,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,0})
                        .filter(TextureAsset.Filter.NEAREST).colorSpace(TextureAsset.ColorSpace.LINEAR).build();
                long revision=renderer.apply(SceneTransaction.builder(1).upsert(MaterialAsset.builder(1).doubleSided(false).build())
                        .upsert(texture).upsert(MaterialAsset.builder(2).doubleSided(false).blendMode(MaterialAsset.BlendMode.MASKED).alphaCutoff(.5f).baseColorTextureId(2).build())
                        .upsert(receiver).upsert(blocker).upsert(back).upsert(cutout).build()).acceptedSceneRevision();
                var lights=new BlockLightIndex();lights.set(-3,0,2,15);
                var block=new ResourceData(ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
                for(int sample=0;sample<12;sample++){
                    var surfaces=new SurfaceVisibility();int key=surfaces.allocate();surfaces.begin();
                    surfaces.select(key,sample%3==0?0:sample%3==1?.5f:1);
                    var batch=FramePrimitiveBatch.builder().add(PrimitiveInstance.builder(1).visibilityMask(sample==11?2:1)
                            .renderState(InstanceRenderState.builder().objectMask(key).build()).build());
                    if(sample%2==0)batch.add(PrimitiveInstance.builder(2).visibilityMask(2).build());
                    batch.add(PrimitiveInstance.builder(3).visibilityMask(1).build());
                    if(sample>=3)batch.add(PrimitiveInstance.builder(4).visibilityMask(1).build());
                    var dynamic=new DynamicLightBuffer();dynamic.begin();
                    if(sample>=6)dynamic.add(-3,.5,2,15,0xff4060,.1f);
                    var request=RenderFrameRequest.builder(sample+1,32,32,CameraState.lookAt(0,0,4,0,0,0).build())
                            .minimumSceneRevision(revision).primitiveBatch(batch.build())
                            .shaderData(List.of(block,surfaces.finish(),dynamic.finish(null),MinecraftLighting.response())).build();
                    var frame=FrameDelivery.render(renderer,request,Duration.ofSeconds(30));
                    byte[] pixels=new byte[frame.pixels().remaining()];frame.pixels().duplicate().get(pixels);
                    if(original){expected.add(pixels);for(int i=0;i<pixels.length;i+=4)if(Byte.toUnsignedInt(pixels[i])!=128)changed++;}
                    else assertArrayEquals(expected.get(sample),pixels,"Hardware receiver culling changed pixels, sample="+sample);
                }
            }
        }
        assertTrue(changed>100,"Oracle must exercise real shadows and masked geometry");
        System.out.println("PRIMARY_HARDWARE_CULL_EXACT_PIXELS_OK cases=12 pixels=12288 nonNeutral="+changed);
    }
}
