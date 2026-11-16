package top.ceroxe.mcvulkanrt.renderer;

import java.nio.*;
import java.time.Duration;
import java.util.*;
import top.ceroxe.mcvulkanrt.lighting.*;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Production shadow shaders, dynamic light, persistent receiver and the r5 caster frame batch. */
public final class AtlasShadowGpuFixture implements AutoCloseable {
    public static final int SIZE=48;
    public static final int[] INDICES={0,1,2,2,3,0};
    public static final float[] BLOCKER={-1.8f,-2,1,-.4f,-2,1,-.4f,2,1,-1.8f,2,1};
    private final NativeTestRenderer renderer;
    private final List<ResourceData> data;
    private long sequence,revision;
    private final byte[] clear;
    public AtlasShadowGpuFixture()throws Exception{this(TerrainRenderer.configuration());}
    public AtlasShadowGpuFixture(RendererConfig configuration)throws Exception{
        renderer=NativeTestRenderer.open(configuration);
        var p=new NativeLightmapResponse.Parameters(1,1,1,1,0,1,1,1,.04f,.04f,.04f,0,0,0,1,1,1,0);
        var response=ByteBuffer.allocate(16+NativeLightmapResponse.TEXELS*4).order(ByteOrder.LITTLE_ENDIAN);
        response.putInt(0x4d434c4d).putInt(16).putInt(16).putInt(1);for(int value:NativeLightmapResponse.packed(p))response.putInt(value);response.flip();
        var dynamic=new DynamicLightBuffer();dynamic.begin();dynamic.add(-3,.5,2,15,0xffffff,.1f);
        data=List.of(new ResourceData(ByteBuffer.wrap(new BlockLightIndex().pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)),SurfaceVisibility.defaults(),dynamic.finish(null),new ResourceData(response));
        clear=render(beginSceneReset(),FramePrimitiveBatch.empty());
        int changed=0;for(int offset=0;offset<clear.length;offset+=4)if(Byte.toUnsignedInt(clear[offset])!=128)changed++;
        assertTrue(changed>100,"GPU fixture must exercise real local lighting, not neutral fallback");
    }
    public SceneTransaction.Builder transaction(){return SceneTransaction.builder(revision+1);}
    public SceneTransaction.Builder beginSceneReset(){return transaction().resetScene()
            .upsert(MaterialAsset.builder(1).doubleSided(false).build())
            .upsert(MeshAsset.builder(1,new float[]{-5,-5,0,5,-5,0,5,5,0,-5,5,0},INDICES,new long[]{1,1})
                    .lightmapCoordinates(new float[8]).build())
            .upsert(SceneInstance.builder(1,1).visibilityMask(1).build());}
    static void evidence(String name,byte[] rgba)throws java.io.IOException{
        String directory=System.getProperty("mcvulkanrt.gpuEvidence");if(directory==null)return;
        var root=java.nio.file.Path.of(directory);java.nio.file.Files.createDirectories(root);
        java.nio.file.Files.write(root.resolve(name+".rgba"),rgba);
    }
    public byte[] clear(){return clear.clone();}
    public static TextureAsset texture(long id,int size,byte[] pixels){return TextureAsset.builder(id,size,size).pixelsRgba8(pixels)
            .colorSpace(TextureAsset.ColorSpace.LINEAR).filter(TextureAsset.Filter.NEAREST).addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).build();}
    public static MaterialAsset masked(long id,long texture,boolean sided){return MaterialAsset.builder(id).baseColorTextureId(texture).doubleSided(sided)
            .blendMode(MaterialAsset.BlendMode.MASKED).alphaCutoff(.1f).build();}
    public static MeshAsset blocker(long id,long material,int[] colors){return MeshAsset.builder(id,BLOCKER,INDICES,new long[]{material,material})
            .textureCoordinates(new float[]{0,0,1,0,1,1,0,1}).vertexColorsRgba8(colors).build();}
    public static FramePrimitiveBatch caster(long mesh){return FramePrimitiveBatch.builder().add(PrimitiveInstance.builder(mesh).visibilityMask(2).build()).build();}
    public byte[] render(SceneTransaction.Builder transaction,FramePrimitiveBatch batch)throws Exception{
        var update=transaction.build();if(update.hasChanges())revision=renderer.apply(update).acceptedSceneRevision();
        var request=NativeTestFrame.builder(++sequence,SIZE,SIZE,CameraState.lookAt(0,0,4,0,0,0).build())
                .minimumSceneRevision(revision).primitiveBatch(batch).lightingInputs(data).build();
        var frame=FrameDelivery.render(renderer,request,Duration.ofSeconds(30));
        assertEquals(revision,frame.renderedSceneRevision(),"First requested frame must use the exact new resource generation");
        byte[] pixels=new byte[frame.pixels().remaining()];frame.pixels().duplicate().get(pixels);assertEquals(SIZE*SIZE*4,pixels.length);return pixels;
    }
    public byte[] shadow(MeshAsset mesh,byte[] rgba,int textureSize)throws Exception{
        return render(transaction().upsert(texture(2,textureSize,rgba)).upsert(masked(2,2,true)).upsert(mesh),caster(mesh.id()));
    }
    public static int differentPixels(byte[] a,byte[] b){assertEquals(a.length,b.length);int count=0;
        for(int offset=0;offset<a.length;offset+=4)if(a[offset]!=b[offset]||a[offset+1]!=b[offset+1]||a[offset+2]!=b[offset+2]||a[offset+3]!=b[offset+3])count++;return count;}
    public void close(){renderer.close();}
}
