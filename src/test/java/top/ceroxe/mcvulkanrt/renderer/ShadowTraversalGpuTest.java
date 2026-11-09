package top.ceroxe.mcvulkanrt.renderer;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.ShadowOpacityMips;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Preserve exact lighting and the cutout line veto while refining reconstruction metadata. */
@Tag("native")
class ShadowTraversalGpuTest {
    private static String reference(String name)throws Exception {
        String path="assets/mcvulkanrt/reference/shadow-r4/"+name;
        var loader=ShadowTraversalGpuTest.class.getClassLoader();
        var input=loader.getResourceAsStream(path);
        if(input==null)input=loader.getResourceAsStream("assets/mcvulkanrt/rt/"+name);
        assertNotNull(input,name);
        String text;try(var stream=input){text=new String(stream.readAllBytes(),StandardCharsets.UTF_8);}
        for(String include:new String[]{"terrain_payload.glsl","terrain_coverage.glsl","terrain_lightmap.glsl","terrain_surfaces.glsl"}) {
            String directive="#include \""+include+"\"";
            if(text.contains(directive))text=text.replace(directive,reference(include));
        }
        return text;
    }
    @Test void integratedCoverageMetadataKeepsEveryR4LightingPixelAndCutoutVeto()throws Exception {
        var shaders=SceneShaderProgram.builder()
                .shader(ShaderStage.RAY_GENERATION,reference("terrain_shadow.rgen"))
                .shader(ShaderStage.RAY_ANY_HIT,reference("terrain_shadow.rahit"))
                .shader(ShaderStage.RAY_CLOSEST_HIT,reference("terrain_shadow.rchit"))
                .shader(ShaderStage.RAY_MISS,reference("terrain_shadow.rmiss")).dataBindingCount(4).build();
        try(var before=new AtlasShadowGpuFixture(TerrainRenderer.configuration().copyBuilder().sceneShaders(shaders).build());
            var after=new AtlasShadowGpuFixture()) {
            long pixels=0,integratedPixels=0,movingPixels=0;
            for(int state=0;state<36;state++) {
                int size=new int[]{16,64,512}[state%3];
                byte[] rgba=new byte[size*size*4];Arrays.fill(rgba,(byte)255);
                for(int y=0;y<size;y++)for(int x=0;x<size;x++) {
                    boolean solid=switch((state/3)%4) {
                        case 0->((x+y)&1)==0;case 1->(x&3)==0;
                        case 2->(x&3)!=0 || (y&3)!=0;default->x>size/3;
                    };
                    rgba[(y*size+x)*4+3]=(byte)(solid?(state>=24?96:255):0);
                }
                var chain=ShadowOpacityMips.build(size,size,rgba);
                var texture=TextureAsset.builder(2,size,size).mipChainRgba8(chain.levels(),chain.rgba())
                        .filter(TextureAsset.Filter.NEAREST).addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE)
                        .colorSpace(TextureAsset.ColorSpace.LINEAR).build();
                var material=AtlasShadowGpuFixture.masked(2,2,true);
                float[] uv={.0137f,.0231f,1.0137f,.0231f,1.0137f,1.0231f,.0137f,1.0231f};
                int[] colors=state>=12&&state<24?new int[]{0xffffffff,0x0fffffff,0xffffffff,0x0fffffff}:new int[]{-1,-1,-1,-1};
                var first=MeshAsset.builder(2,AtlasShadowGpuFixture.BLOCKER,AtlasShadowGpuFixture.INDICES,new long[]{2,2})
                        .textureCoordinates(uv).vertexColorsRgba8(colors).build();
                float[] positions=AtlasShadowGpuFixture.BLOCKER.clone();
                for(int vertex=0;vertex<4;vertex++)positions[vertex*3+2]+=.05f;
                var second=MeshAsset.builder(3,positions,AtlasShadowGpuFixture.INDICES,new long[]{2,2})
                        .textureCoordinates(uv).vertexColorsRgba8(colors).build();
                var batch=FramePrimitiveBatch.builder().add(PrimitiveInstance.builder(2).visibilityMask(2).build());
                if((state&1)!=0)batch.add(PrimitiveInstance.builder(3).visibilityMask(2).build());
                var casters=batch.build();
                byte[] expected=before.render(before.beginSceneReset().upsert(texture).upsert(material).upsert(first).upsert(second),casters);
                byte[] actual=after.render(after.beginSceneReset().upsert(texture).upsert(material).upsert(first).upsert(second),casters);
                for(int offset=0;offset<expected.length;offset+=4) {
                    for(int channel=0;channel<3;channel++)
                        assertEquals(expected[offset+channel],actual[offset+channel],"R4 lighting changed at state="+state+" byte="+(offset+channel));
                    int marker=Byte.toUnsignedInt(actual[offset+3]);
                    assertTrue(marker==0 || marker==64 || marker==128 || marker==255,"Invalid reconstruction marker="+marker+" state="+state+" pixel="+(offset/4));
                    assertEquals(Byte.toUnsignedInt(expected[offset+3])==255,marker>=128,"Cutout line veto must remain identical");
                    if(marker==64)integratedPixels++;
                    if(marker==128)movingPixels++;
                }
                pixels+=(long)AtlasShadowGpuFixture.SIZE*AtlasShadowGpuFixture.SIZE;
            }
            assertTrue(integratedPixels>0,"Actual production rays must identify integrated coverage");
            assertTrue(movingPixels>0,"Frame-primitive shadow hits must forbid geometric history");
            System.out.println("SHADOW_TRAVERSAL_R4_EXACT_GPU_RGB_OK states=36 comparedPixels="+pixels+" integratedPixels="+integratedPixels+" movingPixels="+movingPixels);
        }
    }
}
