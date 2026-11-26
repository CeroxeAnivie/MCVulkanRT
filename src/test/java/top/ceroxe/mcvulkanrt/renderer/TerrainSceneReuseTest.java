package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;
import top.ceroxe.mcvulkanrt.bridge.AtlasReader;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import static org.junit.jupiter.api.Assertions.*;

class TerrainSceneReuseTest {
    private static byte[] vertices() {
        var bytes=ByteBuffer.allocate(4*28).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<4;i++)bytes.putFloat(i==1||i==2?1:0).putFloat(i>=2?1:0).putFloat(0)
                .putInt(-1).putFloat(i==1||i==2?1:0).putFloat(i>=2?1:0).putShort((short)128).putShort((short)240);
        return bytes.array();
    }
    private static TerrainMesh mesh(byte[] vertices,boolean cutout,int[] indices,float[] normals) throws Exception {
        var constructor=TerrainMesh.class.getDeclaredConstructor(byte[].class,int[].class,int.class,ChunkSectionLayer.class,TerrainVertexFrames.Capture.class,int.class);
        constructor.setAccessible(true);
        TerrainVertexFrames.Capture capture=null;
        if(normals!=null){capture=new TerrainVertexFrames.Capture();for(int i=0;i<4;i++)capture.vertex(i,normals[i*3],normals[i*3+1],normals[i*3+2]);}
        return constructor.newInstance(vertices,indices,4,cutout?ChunkSectionLayer.CUTOUT:ChunkSectionLayer.SOLID,capture,28);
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
    @Test void retiredNativeSourceCanBeReleasedWithoutLosingTheRendererIdentity() throws Exception {
        var source=mesh(vertices(),false);var next=mesh(vertices(),false);
        var scene=new RetainedTerrainScene();var first=top.ceroxe.rt.renderer.api.SceneTransaction.builder(1);
        assertTrue(scene.synchronize(new top.ceroxe.mcvulkanrt.bridge.TerrainFrame(1,true,java.util.List.of(source.section(16,32,48,1))),null,first));
        var nodesField=RetainedTerrainScene.class.getDeclaredField("nodes");nodesField.setAccessible(true);
        var node=((java.util.Map<?,?>)nodesField.get(scene)).values().iterator().next();
        var sourceField=node.getClass().getDeclaredField("source");sourceField.setAccessible(true);
        var weak=(java.lang.ref.Reference<?>)sourceField.get(node);weak.clear();assertNull(weak.get());
        var initial=first.build();assertEquals(1,initial.upserts().instances().size());
        var second=top.ceroxe.rt.renderer.api.SceneTransaction.builder(2);
        assertFalse(scene.synchronize(new top.ceroxe.mcvulkanrt.bridge.TerrainFrame(2,true,java.util.List.of(next.section(16,32,48,1))),null,second));
        assertFalse(second.build().hasChanges());assertSame(next,((java.lang.ref.Reference<?>)sourceField.get(node)).get());
    }
    @Test void vacatedSolidSlotPublishesNewGeometryAndPoseWithoutRemovingInstance() throws Exception {
        var owner=new Object();var scene=new RetainedTerrainScene();
        var old=mesh(vertices(),false).section(16,32,48,1);
        var first=SceneTransaction.builder(1);
        assertTrue(scene.synchronize(new TerrainFrame(1,true,List.of(old),
            new TerrainFrame.SceneDelta(owner,1,0,List.of(old),List.of())),null,first));
        var initial=first.build().upserts().instances().getFirst();

        var bytes=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putFloat(0,-1f);
        var next=mesh(bytes.array(),false).section(-64,48,80,.5f);
        var second=SceneTransaction.builder(2);
        assertTrue(scene.synchronize(new TerrainFrame(2,true,List.of(next),
            new TerrainFrame.SceneDelta(owner,2,1,List.of(next),List.of(old.location()))),null,second));
        var moved=second.build();var instance=moved.upserts().instances().getFirst();
        assertEquals(initial.id(),instance.id());
        assertEquals(initial.meshAssetId(),instance.meshAssetId());
        assertEquals(-64f,instance.transform().elements().get(3));
        assertEquals(48f,instance.transform().elements().get(7));
        assertEquals(80f,instance.transform().elements().get(11));
        assertEquals(-1f,moved.upserts().meshes().getFirst().positions().get(0));
        assertFalse(moved.removals().instanceIds().hasRemaining());
        assertEquals(1,scene.attributes().size());
        assertEquals(1,scene.size());

        var last=SceneTransaction.builder(3);
        assertTrue(scene.synchronize(new TerrainFrame(3,true,List.of(),
            new TerrainFrame.SceneDelta(owner,3,2,List.of(),List.of(next.location()))),null,last));
        assertEquals(initial.id(),last.build().removals().instanceIds().get());
        assertEquals(0,scene.size());
    }
    @Test void fingerprintRejectsChangesButClampedLightAndOmittedColorStayEquivalent() throws Exception {
        var first=mesh(vertices(),false);var bytes=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(12,0x01020304);bytes.putFloat(16,.731f);
        var ignored=mesh(bytes.array(),false);assertEquals(first.shadowFingerprint,ignored.shadowFingerprint);
        bytes.putFloat(0,Math.nextUp(0f));var moved=mesh(bytes.array(),false);
        assertNotEquals(first.shadowFingerprint,moved.shadowFingerprint);
        bytes=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);bytes.putShort(26,(short)32767);
        var clamped=mesh(bytes.array(),false);assertEquals(first.shadowFingerprint,clamped.shadowFingerprint);
        assertTrue(MeshConverter.sameShadowAssetInputs(MeshConverter.convert(first,null),clamped,null));
    }
    @Test void sharedOpaqueLegacyMeshWithoutAtlasCentersReusesExportedMaterialOne() throws Exception {
        var positions=new float[]{0,0,0,1,0,0,1,1,0,0,1,0};
        var light=new int[]{128|(240<<16),128|(240<<16),128|(240<<16),128|(240<<16)};
        var constructor=TerrainMesh.class.getDeclaredConstructor(float[].class,int[].class,int[].class,int.class,TerrainVertexFrames.Capture.class);
        constructor.setAccessible(true);
        var next=constructor.newInstance(positions,light,null,4,null);
        assertFalse(next.hasAtlasCenters());
        var asset=MeshAsset.adoptImmutableArrays(7,positions,new float[0],new float[0],
                new float[]{128/240f,1,128/240f,1,128/240f,1,128/240f,1},new int[0],
                new int[]{0,1,2,2,3,0},new long[]{1,1});
        assertTrue(MeshConverter.sameShadowAssetInputs(asset,next,null));
    }
    @Test void canonicalArraySharingPreservesIndependentMeshesAndCustomIndices() throws Exception {
        var first=mesh(vertices(),false);var changed=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);changed.putFloat(0,-9);
        var second=mesh(changed.array(),false);
        var a=MeshConverter.convert(first,null);var b=MeshConverter.convert(second,null);
        assertEquals(a.triangleIndices(),b.triangleIndices());assertEquals(a.triangleMaterialIds(),b.triangleMaterialIds());
        assertNotEquals(a.positions(),b.positions());
        var explicit=mesh(vertices(),false,new int[]{0,2,1,2,3,0},null);
        assertFalse(explicit.sequentialQuads());assertTrue(first.sequentialQuads());
        assertNotEquals(a.triangleIndices(),MeshConverter.convert(explicit,null).triangleIndices());
        var next=MeshConverter.convert(mesh(vertices(),false),null);
        assertEquals(a.triangleIndices(),next.triangleIndices());assertEquals(a.triangleMaterialIds(),next.triangleMaterialIds());
    }

}
