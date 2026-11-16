package top.ceroxe.mcvulkanrt.renderer;

import java.nio.*;
import java.lang.reflect.*;
import java.util.*;
import net.minecraft.client.renderer.texture.TextureAtlas;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Invoked by enabled @Test methods in VisualCorrectnessSmokeTest. */
final class AtlasOpacityGpuChecks {
    static void animatedMaskedAlpha()throws Exception{
        try(var clock=new NativeSpriteClockFixture(true);var nativeMix=new NativeSpriteMixGpuOracle();var fixture=new AtlasShadowGpuFixture()){
            var mesh=AtlasShadowGpuFixture.blocker(2,2,new int[0]);var silhouettes=new HashSet<Integer>();int compared=0;
            for(int tick=0;tick<=15;tick++){
                byte[] expectedTexture=nativeMix.render(clock.sourceFrame(false),clock.sourceFrame(true),NativeSpriteClockFixture.SIZE,clock.nativeProgressCode());
                byte[] actualTexture=clock.productionAlpha();
                assertArrayEquals(expectedTexture,actualTexture,"Production pixel writer differs from GPU rgba8 mix, native tick="+tick+" revision="+clock.animation.revision());
                byte[] reference=fixture.shadow(mesh,expectedTexture,NativeSpriteClockFixture.SIZE);
                byte[] actual=fixture.shadow(mesh,actualTexture,NativeSpriteClockFixture.SIZE);
                assertArrayEquals(reference,actual,"Animated masked alpha changed actual shadow pixels, tick="+tick);
                silhouettes.add(Arrays.hashCode(actual));compared+=AtlasShadowGpuFixture.SIZE*AtlasShadowGpuFixture.SIZE;
                clock.tick();
            }
            assertTrue(silhouettes.size()>=3,"Native animation must produce distinct real shadow silhouettes");
            byte[] empty=new byte[4*4*4];for(int p=0;p<empty.length;p+=4)empty[p]=empty[p+1]=empty[p+2]=(byte)255;
            assertArrayEquals(fixture.clear(),fixture.shadow(mesh,empty,4),"All alpha-zero pixels must uncover every receiver pixel");
            byte[] opaque=AtlasTestAccess.pattern(4,3);assertTrue(AtlasShadowGpuFixture.differentPixels(fixture.clear(),fixture.shadow(mesh,opaque,4))>20,"Opaque endpoints must really shadow");
            System.out.println("ATLAS_NATIVE_CLOCK_GPU_ALPHA_PIXELS_OK nativeTicks=16 sourceTexels=256 shadowPixels="+compared+" distinct="+silhouettes.size());
        }
    }
    static void capturedVertexAlpha()throws Exception{
        try(var fixture=new AtlasShadowGpuFixture()){
            int[][] states={{255,255,255,255},{0,0,0,0},{0,255,255,0},{255,0,0,255},{25,25,25,25},{26,26,26,26},{64,192,128,255}};
            int[] wind=AtlasShadowGpuFixture.INDICES;int compared=0;var distinct=new HashSet<Integer>();
            for(int sample=0;sample<states.length;sample++){
                ByteBuffer nativeVertices=ByteBuffer.allocate(4*28).order(ByteOrder.LITTLE_ENDIAN);int[] referenceColors=new int[4];float[] uv={0,0,1,0,1,1,0,1};
                for(int v=0;v<4;v++){
                    nativeVertices.putFloat(AtlasShadowGpuFixture.BLOCKER[v*3]).putFloat(AtlasShadowGpuFixture.BLOCKER[v*3+1]).putFloat(1)
                            .putInt(states[sample][v]<<24|0x123456).putFloat(uv[v*2]).putFloat(uv[v*2+1]).putShort((short)0).putShort((short)0);
                    referenceColors[v]=states[sample][v]<<24|0xffffff;
                }
                var tile=AtlasTestAccess.tile(2,4,AtlasTestAccess.pattern(4,3));
                var exported=MeshConverter.decode(2,nativeVertices,4,6,i->wind[i],2,new AtlasReader.Tile[]{tile},false);
                var reference=AtlasShadowGpuFixture.blocker(2,2,referenceColors);byte[] texture=AtlasTestAccess.pattern(4,3);
                byte[] expected=fixture.shadow(reference,texture,4),actual=fixture.shadow(exported,texture,4);
                assertArrayEquals(expected,actual,"Native vertex alpha differs at every-pixel comparison sample="+sample);
                if(sample==1||sample==4)assertArrayEquals(fixture.clear(),actual,"Zero/below-cutoff native alpha must pass rays");
                if(sample==0||sample==5)assertTrue(AtlasShadowGpuFixture.differentPixels(fixture.clear(),actual)>20,"Opaque/above-cutoff native alpha must cast");
                distinct.add(Arrays.hashCode(actual));compared+=AtlasShadowGpuFixture.SIZE*AtlasShadowGpuFixture.SIZE;
            }
            assertTrue(distinct.size()>=3,"Vertex fixture must exercise gradients as well as opaque/pass endpoints");
            System.out.println("ATLAS_NATIVE_VERTEX_ALPHA_GPU_PIXELS_OK states="+states.length+" shadowPixels="+compared);
        }
    }
    @SuppressWarnings("unchecked") private static void selected(FeatureScene scene,FeatureGeometry.Part part,AtlasReader atlas)throws Exception{
        Field a=FeatureScene.class.getDeclaredField("atlas");a.setAccessible(true);a.set(scene,atlas);
        Class<?> type=Class.forName("top.ceroxe.mcvulkanrt.renderer.FeatureScene$Selected");var constructor=type.getDeclaredConstructor(FeatureGeometry.Part.class,AffineTransform.class);constructor.setAccessible(true);
        Field selection=FeatureScene.class.getDeclaredField("selected");selection.setAccessible(true);((List<Object>)selection.get(scene)).add(constructor.newInstance(part,part.transform()));
        Field atlasParts=FeatureScene.class.getDeclaredField("atlasParts");atlasParts.setAccessible(true);((List<FeatureGeometry.Part>)atlasParts.get(scene)).add(part);
    }
    static void reloadedAssetsFirstFrame()throws Exception{
        try(var fixture=new AtlasShadowGpuFixture();var atlas=new AtlasReader()){
            var scene=new FeatureScene();var material=new FeatureGeometry.Material(TextureAtlas.LOCATION_BLOCKS,true,false);
            var part=new FeatureGeometry.Part(material,AtlasTestAccess.source(),2,AffineTransform.identity(),"native_atlas_reload_caster");
            selected(scene,part,atlas);byte[] previous=null;int compared=0;
            for(int epoch=0;epoch<3;epoch++){
                if(epoch!=0)atlas.close();byte[] left=AtlasTestAccess.pattern(4,epoch%3),right=AtlasTestAccess.pattern(4,(epoch+1)%3);
                var staged=AtlasTestAccess.stage(atlas,20+epoch*8,4,left,right);
                AtlasTestAccess.select(atlas,staged.left(),true,true);AtlasTestAccess.select(atlas,staged.right(),true,true);
                // Exactly production's poll -> scene-reset -> synchronize order: no second selection or warm-up frame.
                scene.resetAssets();var tx=fixture.beginSceneReset();assertTrue(atlas.publish(tx));assertTrue(scene.synchronize(tx));
                assertEquals(1,scene.primitives().size(),"resetAssets lost this frame's already selected caster");
                byte[] actual=fixture.render(tx,scene.primitives());atlas.accepted();scene.submitted(scene.primitives());
                long leftMaterial=staged.left().materialId(true),rightMaterial=staged.right().materialId(true);
                var reference=AtlasTestAccess.independentReference(2,leftMaterial,rightMaterial);
                byte[] expected=fixture.render(fixture.transaction().upsert(reference),AtlasShadowGpuFixture.caster(2));
                AtlasShadowGpuFixture.evidence("reload-"+epoch+"-actual",actual);AtlasShadowGpuFixture.evidence("reload-"+epoch+"-expected",expected);
                assertArrayEquals(expected,actual,"First post-reload GPU frame used stale/missing atlas assets, epoch="+epoch);
                assertTrue(AtlasShadowGpuFixture.differentPixels(fixture.clear(),actual)>20,"Reload fixture must really contain an entity shadow");
                if(previous!=null)assertTrue(AtlasShadowGpuFixture.differentPixels(previous,actual)>10,"New epoch must change rendered alpha pixels");
                previous=actual;compared+=AtlasShadowGpuFixture.SIZE*AtlasShadowGpuFixture.SIZE;
            }
            System.out.println("ATLAS_RELOAD_FIRST_GPU_FRAME_OK generations=3 extraWarmupFrames=0 shadowPixels="+compared);
        }
    }
}
