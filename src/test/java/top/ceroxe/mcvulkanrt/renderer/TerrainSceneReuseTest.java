package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.bridge.AtlasTestAccess;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;
import top.ceroxe.mcvulkanrt.bridge.TorchFlameEmission;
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
    private static TerrainMesh capturedSolid(byte[] vertices) {
        try(var buffer=new ByteBufferBuilder(vertices.length)){
            MemoryUtil.memCopy(vertices,buffer.reserve(vertices.length),0,vertices.length);
            try(var nativeMesh=new MeshData(buffer.build(),new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK,4,6,PrimitiveTopology.QUADS,IndexType.SHORT))){
                return TerrainMesh.copy(nativeMesh,ChunkSectionLayer.SOLID);
            }
        }
    }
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
    @Test void solidExportTracksCornerUvAndTintEvenWhenTheSpriteCenterDoesNotMove() throws Exception {
        try(var atlas=new AtlasReader()){
            var pixels=AtlasTestAccess.pattern(4,3);
            var staged=AtlasTestAccess.stage(atlas,20,4,pixels,pixels);
            var bytes=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);
            for(int offset=16;offset<bytes.capacity();offset+=28)bytes.putFloat(offset,bytes.getFloat(offset)*.5f);
            var original=capturedSolid(bytes.array());
            var asset=MeshConverter.convert(original,atlas);
            assertEquals(staged.left().opaqueMaterialId(),asset.triangleMaterialIds().get());
            assertEquals(java.nio.FloatBuffer.wrap(new float[]{0,0,1,0,1,1,0,1}),asset.textureCoordinates());
            assertFalse(asset.vertexColorsRgba8().hasRemaining());
            assertTrue(MeshConverter.sameShadowAssetInputs(asset,capturedSolid(bytes.array()),atlas));

            bytes.putFloat(16,.125f).putFloat(44,.375f);
            var remapped=capturedSolid(bytes.array());
            assertEquals(original.atlasCenterU(0),remapped.atlasCenterU(0));
            assertFalse(MeshConverter.sameShadowInputs(original,remapped));
            assertFalse(MeshConverter.sameShadowAssetInputs(asset,remapped,atlas));

            var remappedAsset=MeshConverter.convert(remapped,atlas);
            bytes.putInt(12,0x80706050);
            var tinted=capturedSolid(bytes.array());
            assertFalse(MeshConverter.sameShadowInputs(remapped,tinted));
            assertFalse(MeshConverter.sameShadowAssetInputs(remappedAsset,tinted,atlas));
            assertEquals(0xff706050,MeshConverter.convert(tinted,atlas).vertexColorsRgba8().get());
        }
    }
    @Test void opaqueTorchFacesPublishTheSameFlameMaskAsTheMaskedVariant() throws Exception {
        try(var atlas=new AtlasReader()){
            byte[] pixels=AtlasTestAccess.pattern(16,3);
            var sprite=net.minecraft.resources.Identifier.withDefaultNamespace("block/torch");
            var staged=AtlasTestAccess.stage(atlas,20,16,pixels,pixels,sprite,null);
            var bytes=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);
            for(int offset=16;offset<bytes.capacity();offset+=28)bytes.putFloat(offset,bytes.getFloat(offset)*.5f);
            var solid=capturedSolid(bytes.array());
            AtlasTestAccess.selectTerrain(atlas,new TerrainFrame(1,true,List.of(solid.section(0,0,0,1))));
            AtlasTestAccess.select(atlas,staged.left(),false,false);
            var transaction=SceneTransaction.builder(1);
            assertTrue(atlas.publish(transaction));
            var upserts=transaction.build().upserts();
            assertEquals(2,upserts.materials().size());
            var opaque=upserts.materials().stream().filter(material->material.id()==staged.left().opaqueMaterialId()).findFirst().orElseThrow();
            var cutout=upserts.materials().stream().filter(material->material.id()==staged.left().materialId(false)).findFirst().orElseThrow();
            assertEquals(TorchFlameEmission.DEFAULT_RADIANCE,opaque.emissiveRadiance());
            assertEquals(opaque.emissiveTextureId(),cutout.emissiveTextureId());
            assertEquals(1,upserts.textures().stream().filter(texture->texture.id()==opaque.emissiveTextureId()).count());
            atlas.accepted();
            assertFalse(atlas.publish(SceneTransaction.builder(2)));
        }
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
        var tile=top.ceroxe.mcvulkanrt.bridge.AtlasTestAccess.tile(7,16,new byte[16*16*4]);
        var source=mesh(vertices(),true);mapping.put(source,new AtlasReader.Tile[]{tile});
        var asset=MeshConverter.convert(source,atlas,91);
        var same=mesh(vertices(),true);mapping.put(same,new AtlasReader.Tile[]{tile});
        assertTrue(MeshConverter.sameShadowAssetInputs(asset,same,atlas));
        var changed=ByteBuffer.wrap(vertices()).order(ByteOrder.LITTLE_ENDIAN);changed.putFloat(16,Math.nextUp(0f));
        var changedMesh=mesh(changed.array(),true);mapping.put(changedMesh,new AtlasReader.Tile[]{tile});
        assertFalse(MeshConverter.sameShadowAssetInputs(asset,changedMesh,atlas));
        mapping.put(same,new AtlasReader.Tile[]{top.ceroxe.mcvulkanrt.bridge.AtlasTestAccess.tile(8,16,new byte[16*16*4])});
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
        var constructor=TerrainMesh.class.getDeclaredConstructor(float[].class,int.class,int[].class,int[].class,int.class,TerrainVertexFrames.Capture.class);
        constructor.setAccessible(true);
        var next=constructor.newInstance(positions,light[0],null,null,4,null);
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
