package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;
import top.ceroxe.mcvulkanrt.bridge.AtlasReader;
import static org.junit.jupiter.api.Assertions.*;

class TerrainSceneReuseTest {
    private static byte[] vertices() {
        var bytes=ByteBuffer.allocate(4*28).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<4;i++)bytes.putFloat(i==1||i==2?1:0).putFloat(i>=2?1:0).putFloat(0)
                .putInt(-1).putFloat(i==1||i==2?1:0).putFloat(i>=2?1:0).putShort((short)128).putShort((short)240);
        return bytes.array();
    }
    private static TerrainMesh mesh(byte[] vertices,boolean cutout,int[] indices,float[] normals) throws Exception {
        var constructor=TerrainMesh.class.getDeclaredConstructor(byte[].class,int[].class,int.class,ChunkSectionLayer.class,float[].class);
        constructor.setAccessible(true);
        return constructor.newInstance(vertices,indices,4,cutout?ChunkSectionLayer.CUTOUT:ChunkSectionLayer.SOLID,normals);
    }
    private static TerrainMesh mesh(byte[] vertices,boolean cutout) throws Exception {return mesh(vertices,cutout,null,null);}
    @Test void exactRecompileAndEquivalentExplicitIndicesRetainInputs() throws Exception {
        var a=mesh(vertices(),false);var b=mesh(vertices(),false,new int[]{0,1,2,2,3,0},null);
        assertTrue(MeshConverter.sameShadowInputs(a,b));
        assertFalse(MeshConverter.sameShadowInputs(null,b));
    }
    @Test void omittedNativeColorAndOpaqueUvsDoNotInvalidateShadowGeometry() throws Exception {
        var a=mesh(vertices(),false);var bytes=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(12,0x10203040).putFloat(16,.25f).putFloat(20,.75f);
        assertTrue(MeshConverter.sameShadowInputs(a,mesh(bytes.array(),false)));
        assertFalse(MeshConverter.sameShadowInputs(mesh(vertices(),true),mesh(bytes.array(),true)));
    }
    @Test void positionLightmapTopologyAndLayerChangesRemainRealUpdates() throws Exception {
        var a=mesh(vertices(),false);var bytes=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putFloat(0,Math.nextUp(0f));assertFalse(MeshConverter.sameShadowInputs(a,mesh(bytes.array(),false)));
        bytes=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);bytes.putShort(24,(short)127);
        assertFalse(MeshConverter.sameShadowInputs(a,mesh(bytes.array(),false)));
        assertFalse(MeshConverter.sameShadowInputs(a,mesh(vertices(),false,new int[]{0,2,1,2,3,0},null)));
        assertFalse(MeshConverter.sameShadowInputs(a,mesh(vertices(),true)));
    }
    @Test void authoredNormalsRemainExactAndAreNeverRoundedAway() throws Exception {
        float[] normals={.2f,.3f,.9f,.2f,.3f,.9f,.2f,.3f,.9f,.2f,.3f,.9f};
        var a=mesh(vertices(),false,null,normals);
        assertTrue(MeshConverter.sameShadowInputs(a,mesh(vertices(),false,null,normals.clone())));
        var changed=normals.clone();changed[0]=Math.nextUp(changed[0]);
        assertFalse(MeshConverter.sameShadowInputs(a,mesh(vertices(),false,null,changed)));
        assertFalse(MeshConverter.sameShadowInputs(a,mesh(vertices(),false)));
    }
    @Test void ownedExportRemainsExactWhenTheWeakNativeSourceIsGone() throws Exception {
        var source=mesh(vertices(),false);var reference=new java.lang.ref.WeakReference<>(source);
        var asset=MeshConverter.convert(source,null,91);reference.clear();assertNull(reference.get());
        assertTrue(MeshConverter.sameShadowAssetInputs(asset,mesh(vertices(),false),null));
        var changed=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);
        changed.putInt(12,0x12345678).putFloat(16,.25f).putFloat(20,.75f);
        assertTrue(MeshConverter.sameShadowAssetInputs(asset,mesh(changed.array(),false),null));
        changed.putFloat(0,Math.nextUp(0f));
        assertFalse(MeshConverter.sameShadowAssetInputs(asset,mesh(changed.array(),false),null));
        changed=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);changed.putShort(24,(short)127);
        assertFalse(MeshConverter.sameShadowAssetInputs(asset,mesh(changed.array(),false),null));
        assertFalse(MeshConverter.sameShadowAssetInputs(asset,mesh(vertices(),false,new int[]{0,2,1,2,3,0},null),null));
    }
    @Test void ownedAuthoredNormalExportStillDetectsOneUlpDifferences() throws Exception {
        float[] normals={.2f,.3f,.9f,.2f,.3f,.9f,.2f,.3f,.9f,.2f,.3f,.9f};
        var asset=MeshConverter.convert(mesh(vertices(),false,null,normals),null,91);
        assertTrue(MeshConverter.sameShadowAssetInputs(asset,mesh(vertices(),false,null,normals.clone()),null));
        normals=normals.clone();normals[0]=Math.nextUp(normals[0]);
        assertFalse(MeshConverter.sameShadowAssetInputs(asset,mesh(vertices(),false,null,normals),null));
        assertFalse(MeshConverter.sameShadowAssetInputs(asset,mesh(vertices(),false),null));
    }
    @SuppressWarnings("unchecked")
    @Test void cutoutUvMappingAndAtlasMaterialIdentitiesRemainExact() throws Exception {
        var atlas=new AtlasReader();var field=AtlasReader.class.getDeclaredField("meshTiles");field.setAccessible(true);
        var mapping=(java.util.Map<TerrainMesh,AtlasReader.Tile[]>)field.get(atlas);
        var constructor=AtlasReader.Tile.class.getDeclaredConstructor(long.class,float.class,float.class,float.class,float.class,
                int.class,int.class,top.ceroxe.mcvulkanrt.bridge.SpritePixels.class);constructor.setAccessible(true);
        var tile=constructor.newInstance(7L,0f,0f,1f,1f,16,16,null);
        var source=mesh(vertices(),true);mapping.put(source,new AtlasReader.Tile[]{tile});
        var asset=MeshConverter.convert(source,atlas,91);
        var same=mesh(vertices(),true);mapping.put(same,new AtlasReader.Tile[]{tile});
        assertTrue(MeshConverter.sameShadowAssetInputs(asset,same,atlas));
        var changed=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);changed.putFloat(16,Math.nextUp(0f));
        var changedMesh=mesh(changed.array(),true);mapping.put(changedMesh,new AtlasReader.Tile[]{tile});
        assertFalse(MeshConverter.sameShadowAssetInputs(asset,changedMesh,atlas));
        mapping.put(same,new AtlasReader.Tile[]{constructor.newInstance(8L,0f,0f,1f,1f,16,16,null)});
        assertFalse(MeshConverter.sameShadowAssetInputs(asset,same,atlas));
    }
}
