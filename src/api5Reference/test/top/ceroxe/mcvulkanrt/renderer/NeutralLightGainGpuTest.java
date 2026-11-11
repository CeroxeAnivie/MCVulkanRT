package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Isolate the neutral-response optimization while both GPU programs use current visibility. */
@Tag("native")
class NeutralLightGainGpuTest {
    @Test void neutralFastPathMatchesUnconditionalLightingForEveryPixel() throws Exception {
        String current=source("assets/mcvulkanrt/rt/terrain_shadow.rgen");
        String reference=current.replace("if (any(notEqual(directLocal,vec3(blockLight))) || any(notEqual(blockedSky,vec3(0.0)))) {", "{");
        assertNotEquals(reference,current,"The test must compare distinct GPU programs");
        var original=SceneShaderProgram.builder().shader(ShaderStage.RAY_GENERATION,reference)
                .shader(ShaderStage.RAY_MISS,source("assets/mcvulkanrt/rt/terrain_shadow.rmiss"))
                .shader(ShaderStage.RAY_CLOSEST_HIT,source("assets/mcvulkanrt/rt/terrain_shadow.rchit"))
                .shader(ShaderStage.RAY_ANY_HIT,source("assets/mcvulkanrt/rt/terrain_shadow.rahit"))
                .dataBindingCount(4).build();
        try(var before=Renderer.open(TerrainRenderer.configuration().copyBuilder().sceneShaders(original).build());
            var after=Renderer.open(TerrainRenderer.configuration())) {
            long revisionBefore=0,revisionAfter=0,sequence=0,nonNeutral=0;
            var camera=CameraState.lookAt(0,0,4,0,0,0).build();
            for(int state=0;state<64;state++) {
                float block=(state%8)/7f,sky=((state/8)%4)/3f;
                var receiver=MeshAsset.builder(1,new float[]{-5,-5,0,5,-5,0,5,5,0,-5,5,0},
                        new int[]{0,1,2,2,3,0},new long[]{1,1})
                        .lightmapCoordinates(new float[]{block,sky,1-block,sky,block,1-sky,1-block,1-sky}).build();
                var blocker=MeshAsset.triangles(2,new float[]{-1.8f,-2,1,-.4f,-2,1,-.4f,2,1,-1.8f,2,1},
                        new int[]{0,1,2,2,3,0},1);
                var mutation=SceneTransaction.builder(state+1).upsert(MaterialAsset.builder(1).doubleSided(false).build())
                        .upsert(receiver).upsert(blocker)
                        .upsert(SceneInstance.builder(1,1).visibilityMask(1).build())
                        .upsert(SceneInstance.builder(2,2).visibilityMask(2).build()).build();
                revisionBefore=before.apply(mutation).acceptedSceneRevision();
                revisionAfter=after.apply(mutation).acceptedSceneRevision();
                var lights=new BlockLightIndex();if((state&1)!=0)lights.set(-3,0,2,15);
                var dynamic=new DynamicLightBuffer();dynamic.begin();
                if((state&2)!=0)dynamic.add(3,.5,2,15,0xff4060,.1f);
                if((state&4)!=0)dynamic.moon(-.70710677f,0,.70710677f,1);
                var environment=EnvironmentState.builder().sunDirection(.70710677f,0,-.70710677f)
                        .sunIntensity((state&8)!=0?1:0).build();
                for(boolean packed:new boolean[]{false,true}) {
                    var data=List.of(new ResourceData(ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)),
                            SurfaceVisibility.defaults(),dynamic.finish(null),response(state,packed));
                    var requestBefore=RenderFrameRequest.builder(++sequence,32,32,camera).minimumSceneRevision(revisionBefore)
                            .environment(environment).shaderData(data).build();
                    var requestAfter=RenderFrameRequest.builder(sequence,32,32,camera).minimumSceneRevision(revisionAfter)
                            .environment(environment).shaderData(data).build();
                    byte[] expected=pixels(FrameDelivery.render(before,requestBefore,Duration.ofSeconds(30)));
                    byte[] actual=pixels(FrameDelivery.render(after,requestAfter,Duration.ofSeconds(30)));
                    assertArrayEquals(expected,actual,"Unchanged light fast path changed pixels: state="+state+",packed="+packed);
                    for(int p=0;p<expected.length;p+=4)if(Byte.toUnsignedInt(expected[p])!=128
                            ||Byte.toUnsignedInt(expected[p+1])!=128||Byte.toUnsignedInt(expected[p+2])!=128)nonNeutral++;
                }
            }
            assertTrue(nonNeutral>0,"The reference must exercise actual light correction and occlusion");
            System.out.println("NEUTRAL_LIGHT_GAIN_EXACT_GPU_PIXELS_OK states=64 layouts=2 comparedPixels=131072 nonNeutral="+nonNeutral);
        }
    }
    private static ResourceData response(int state,boolean packed) {
        var random=new SplittableRandom(0x51a700L+state);
        var bytes=ByteBuffer.allocate(16+256*(packed?4:12)).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0x4d434c4d).putInt(16).putInt(16).putInt(packed?1:0);
        for(int i=0;i<256;i++) {
            if(packed)bytes.putInt(state%16==0?0:random.nextInt()|0xff000000);
            else for(int channel=0;channel<3;channel++)bytes.putFloat(state%16==0?0:(float)random.nextDouble());
        }
        bytes.flip();return new ResourceData(bytes);
    }
    private static byte[] pixels(FrameSnapshot frame) {
        var buffer=frame.pixels().duplicate();byte[] bytes=new byte[buffer.remaining()];buffer.get(bytes);return bytes;
    }
    private static String source(String path) throws IOException {
        String text;
        try(var input=NeutralLightGainGpuTest.class.getClassLoader().getResourceAsStream(path)) {
            if(input==null)throw new IOException("Missing shader fixture: "+path);
            text=new String(input.readAllBytes(),StandardCharsets.UTF_8);
        }
        for(String include:new String[]{"terrain_payload.glsl","terrain_surfaces.glsl","terrain_lightmap.glsl","terrain_coverage.glsl"}) {
            String directive="#include "+(char)34+include+(char)34;
            if(text.contains(directive))text=text.replace(directive,source("assets/mcvulkanrt/rt/"+include));
        }
        return text;
    }
}
