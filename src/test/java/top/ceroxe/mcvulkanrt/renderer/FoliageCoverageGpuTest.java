package top.ceroxe.mcvulkanrt.renderer;

import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.ShadowOpacityMips;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class FoliageCoverageGpuTest {
    private static byte[] pattern(int size,int phase,boolean inverse) {
        byte[] rgba=new byte[size*size*4];Arrays.fill(rgba,(byte)255);
        for(int y=0;y<size;y++)for(int x=0;x<size;x++)rgba[(y*size+x)*4+3]=(byte)(((((x+y+phase)&1)==0)^inverse)?255:0);
        return rgba;
    }
    @Test void extremeSingleSheetCutoutsStayStableAcrossSubTexelMotion()throws Exception {
        try(var fixture=new AtlasShadowGpuFixture()) {
            int comparisons=0;
            for(int kind=0;kind<3;kind++) {
                byte[] rgba=new byte[512*512*4];Arrays.fill(rgba,(byte)255);
                for(int y=0;y<512;y++)for(int x=0;x<512;x++) {
                    boolean opaque=switch(kind) {
                        case 0->((x+y)&1)==0;
                        case 1->(x&3)==0;
                        default->(x&3)!=0 || (y&3)!=0;
                    };
                    rgba[(y*512+x)*4+3]=(byte)(opaque?255:0);
                }
                byte[] first=null;
                for(int phase=0;phase<16;phase++) {
                    float u=.0137f+phase/(16f*512),v=.0231f+phase/(23f*512);
                    float[] uv={u,v,1+u,v,1+u,1+v,u,1+v};
                    var mesh=MeshAsset.builder(2,AtlasShadowGpuFixture.BLOCKER,AtlasShadowGpuFixture.INDICES,new long[]{2,2})
                            .textureCoordinates(uv).build();
                    var frame=fixture.render(fixture.transaction().upsert(texture(2,rgba,true))
                            .upsert(AtlasShadowGpuFixture.masked(2,2,true)).upsert(mesh),AtlasShadowGpuFixture.caster(2));
                    if(first!=null){closeRgb(first,frame,2);comparisons+=36;}first=frame;
                }
            }
            System.out.println("FOLIAGE_MOTION_GPU_OK patterns=3 phases=16 comparedReceiverPixels="+comparisons);
        }
    }
    private static TextureAsset texture(long id,byte[] rgba,boolean hierarchy) {
        var builder=TextureAsset.builder(id,512,512).colorSpace(TextureAsset.ColorSpace.LINEAR)
                .filter(TextureAsset.Filter.NEAREST).addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE);
        if(hierarchy){var chain=ShadowOpacityMips.build(512,512,rgba);builder.mipChainRgba8(chain.levels(),chain.rgba());}
        else builder.pixelsRgba8(rgba);
        return builder.build();
    }
    private static void closeRgb(byte[] expected,byte[] actual,int tolerance) {
        for(int y=21;y<=26;y++)for(int x=21;x<=26;x++)for(int c=0;c<3;c++) {
            int p=(y*AtlasShadowGpuFixture.SIZE+x)*4+c;
            assertEquals(Byte.toUnsignedInt(expected[p]),Byte.toUnsignedInt(actual[p]),tolerance,"Center receiver RGB x="+x+" y="+y);
        }
    }
    @Test void minifiedCheckerboardIsStableAndOverlappingHolesKeepTheirCorrelation()throws Exception {
        try(var fixture=new AtlasShadowGpuFixture()) {
            float[] uv={.0137f,.0231f,1.0137f,.0231f,1.0137f,1.0231f,.0137f,1.0231f};
            var mesh=MeshAsset.builder(2,AtlasShadowGpuFixture.BLOCKER,AtlasShadowGpuFixture.INDICES,new long[]{2,2})
                    .textureCoordinates(uv).build();byte[] first=null;
            for(int phase=0;phase<2;phase++) {
                byte[] rgba=pattern(512,phase,false);
                var frame=fixture.render(fixture.transaction().upsert(texture(2,rgba,true))
                        .upsert(AtlasShadowGpuFixture.masked(2,2,true)).upsert(mesh),AtlasShadowGpuFixture.caster(2));
                if(first!=null)closeRgb(first,frame,1);first=frame;
            }
            byte[] rgba=pattern(512,0,false);
            var singlePoint=fixture.render(fixture.transaction().upsert(texture(2,rgba,false)),AtlasShadowGpuFixture.caster(2));
            float[] second=AtlasShadowGpuFixture.BLOCKER.clone();
            for(int vertex=0;vertex<4;vertex++) {
                second[vertex*3]=second[vertex*3]*.95f-.15f;
                second[vertex*3+1]=second[vertex*3+1]*.95f+.025f;second[vertex*3+2]=1.05f;
            }
            var mesh2=MeshAsset.builder(3,second,AtlasShadowGpuFixture.INDICES,new long[]{3,3})
                    .textureCoordinates(uv).build();
            var both=FramePrimitiveBatch.builder().add(PrimitiveInstance.builder(2).visibilityMask(2).build())
                    .add(PrimitiveInstance.builder(3).visibilityMask(2).build()).build();
            var secondPoint=fixture.render(fixture.transaction().upsert(texture(3,rgba,false))
                    .upsert(AtlasShadowGpuFixture.masked(3,3,true)).upsert(mesh2),AtlasShadowGpuFixture.caster(3));
            closeRgb(singlePoint,secondPoint,1);
            var duplicate=fixture.render(fixture.transaction().upsert(texture(2,rgba,true)).upsert(texture(3,rgba,true))
                    .upsert(AtlasShadowGpuFixture.masked(3,3,true)).upsert(mesh2),both);
            AtlasShadowGpuFixture.evidence("coverage-single",singlePoint);AtlasShadowGpuFixture.evidence("coverage-duplicate",duplicate);
            closeRgb(singlePoint,duplicate,1);
            var complementary=fixture.render(fixture.transaction().upsert(texture(3,pattern(512,0,true),true)),both);
            byte[] opaque=rgba.clone();for(int i=3;i<opaque.length;i+=4)opaque[i]=(byte)255;
            var full=fixture.render(fixture.transaction().upsert(texture(2,opaque,true)),AtlasShadowGpuFixture.caster(2));
            AtlasShadowGpuFixture.evidence("coverage-full",full);AtlasShadowGpuFixture.evidence("coverage-complementary",complementary);
            closeRgb(full,complementary,1);
            System.out.println("FOLIAGE_COVERAGE_GPU_OK checker=512x512 phases=2 duplicateSheets=correlated complementarySheets=opaque");
        }
    }
}
