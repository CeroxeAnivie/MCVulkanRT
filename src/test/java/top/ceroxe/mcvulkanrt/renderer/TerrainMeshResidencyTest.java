package top.ceroxe.mcvulkanrt.renderer;

import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

class TerrainMeshResidencyTest {
    private record Channels(float[] positions,float[] normals,float[] tangents,float[] uv,float[] light,int[] colors,int[] indices,long[] materials){
        MeshAsset asset(long id){return MeshAsset.builder(id,positions,indices,materials).normals(normals).tangents(tangents)
                .textureCoordinates(uv).lightmapCoordinates(light).vertexColorsRgba8(colors).build();}
        Channels copy(){return new Channels(positions.clone(),normals.clone(),tangents.clone(),uv.clone(),light.clone(),colors.clone(),indices.clone(),materials.clone());}
    }
    private static Channels channels(){return new Channels(new float[]{1,1,0,2,1,0,1,2,0},
            new float[]{.2f,.3f,.9f,.2f,.3f,.9f,.2f,.3f,.9f},
            new float[]{1,0,0,1,1,0,0,1,1,0,0,1},new float[]{0,0,1,0,0,1},
            new float[]{.5f,1,.5f,1,.5f,1},new int[]{-1,-1,-1},new int[]{0,1,2},new long[]{1});}
    private static SceneTransaction flush(MeshConverter.Residency pool,long revision){var b=SceneTransaction.builder(revision);pool.flush(b);return b.build();}
    @Test void exactContentSharesAnAssetAcrossDistinctLocationOwners(){
        var pool=new MeshConverter.Residency();var content=channels();
        var a=pool.replace(null,content.asset(11));var b=pool.replace(null,content.asset(12));
        assertSame(a,b);assertEquals(2,a.users());assertEquals(11,b.asset().id());
        var first=flush(pool,1);assertEquals(1,first.upserts().meshes().size());
        pool.release(a);assertFalse(flush(pool,2).hasChanges());assertEquals(1,b.users());
        pool.release(b);var removed=flush(pool,3);assertEquals(1,removed.removals().meshIds().remaining());
        assertEquals(11,removed.removals().meshIds().get(0));
    }
    @Test void sharedDeformationSplitsWhileExclusiveDeformationRetainsItsIdentity(){
        var pool=new MeshConverter.Residency();var base=channels();
        var a=pool.replace(null,base.asset(11));var b=pool.replace(null,base.asset(12));flush(pool,1);
        var moved=base.copy();moved.positions[0]=Math.nextUp(moved.positions[0]);
        var sharedChange=moved;
        assertThrows(IllegalStateException.class,()->pool.replace(a,sharedChange.asset(11)));
        var changed=pool.replace(a,moved.asset(13));
        assertNotSame(b,changed);assertEquals(1,b.users());assertEquals(11,b.asset().id());
        var split=flush(pool,2);assertEquals(1,split.upserts().meshes().size());assertFalse(split.removals().hasChanges());
        moved=moved.copy();moved.normals[0]=Math.nextUp(moved.normals[0]);
        var retained=pool.replace(changed,moved.asset(13));
        assertEquals(13,retained.asset().id());var exact=flush(pool,3);
        assertEquals(1,exact.upserts().meshes().size());assertFalse(exact.removals().hasChanges());
    }
    @Test void releasingAndReacquiringWithinOneMutationDoesNotRetireAndReupload(){
        var pool=new MeshConverter.Residency();var content=channels();
        var first=pool.replace(null,content.asset(11));flush(pool,1);pool.release(first);
        var reused=pool.replace(null,content.asset(12));assertSame(first,reused);assertFalse(flush(pool,2).hasChanges());
        var different=content.copy();different.materials[0]=2;
        var unobserved=pool.replace(null,different.asset(13));pool.release(unobserved);
        assertFalse(flush(pool,3).hasChanges());
    }
    @Test void aLaterOwnerOfTheOldContentDoesNotAliasAnExclusiveDeformation(){
        var pool=new MeshConverter.Residency();var base=channels();
        var original=pool.replace(null,base.asset(11));flush(pool,1);
        var changed=base.copy();changed.positions[0]=Math.nextUp(changed.positions[0]);
        var deformed=pool.replace(original,changed.asset(11));
        var later=pool.replace(null,base.asset(12));
        assertNotSame(deformed,later);assertEquals(11,deformed.asset().id());assertEquals(12,later.asset().id());
        assertEquals(base.positions[0],later.asset().positions().get(0));
        var mutation=flush(pool,2);assertEquals(2,mutation.upserts().meshes().size());assertFalse(mutation.removals().hasChanges());
    }
    @Test void everyExportedChannelUsesExactEqualityIncludingOneUlpFloats(){
        for(int channel=0;channel<8;channel++){
            var pool=new MeshConverter.Residency();var original=channels();var a=pool.replace(null,original.asset(11));
            var changed=original.copy();
            switch(channel){
                case 0->changed.positions[0]=Math.nextUp(changed.positions[0]);
                case 1->changed.normals[0]=Math.nextUp(changed.normals[0]);
                case 2->changed.tangents[0]=Math.nextUp(changed.tangents[0]);
                case 3->changed.uv[0]=Math.nextUp(changed.uv[0]);
                case 4->changed.light[0]=Math.nextUp(changed.light[0]);
                case 5->changed.colors[0]=0x7fffffff;
                case 6->{changed.indices[0]=1;changed.indices[1]=0;}
                case 7->changed.materials[0]=2;
            }
            var b=pool.replace(null,changed.asset(12));assertNotSame(a,b,"channel "+channel);
            assertEquals(2,flush(pool,1).upserts().meshes().size());
        }
    }
    @Test void aDeliberateContentHashCollisionStillRequiresFullEquality() throws Exception {
        var first=channels();var collision=first.copy();
        collision.positions[0]=Float.intBitsToFloat(Float.floatToRawIntBits(collision.positions[0])+1);
        collision.positions[1]=Float.intBitsToFloat(Float.floatToRawIntBits(collision.positions[1])-31);
        var type=Class.forName("top.ceroxe.mcvulkanrt.renderer.MeshConverter$MeshKey");
        var constructor=type.getDeclaredConstructor(MeshAsset.class);constructor.setAccessible(true);
        assertEquals(constructor.newInstance(first.asset(11)).hashCode(),constructor.newInstance(collision.asset(12)).hashCode());
        var pool=new MeshConverter.Residency();var a=pool.replace(null,first.asset(11));var b=pool.replace(null,collision.asset(12));
        assertNotSame(a,b);assertEquals(2,flush(pool,1).upserts().meshes().size());
    }
    @Test void atlasResetInvalidatesOldLeasesAndDoesNotEmitStaleRemovals(){
        var pool=new MeshConverter.Residency();var old=pool.replace(null,channels().asset(11));flush(pool,1);pool.reset();
        assertThrows(IllegalStateException.class,()->pool.release(old));
        var next=pool.replace(null,channels().asset(11));assertNotSame(old,next);
        var fresh=flush(pool,2);assertEquals(1,fresh.upserts().meshes().size());assertFalse(fresh.removals().hasChanges());
    }
    @Test void onlyAnExactPublishedDefinitionCanReturnWithoutUpload(){
        var pool=new MeshConverter.Residency();var shape=channels();
        var first=pool.replace(null,shape.asset(11));flush(pool,1);
        pool.releaseDeparted(first);assertFalse(flush(pool,2).hasChanges());
        var edited=shape.copy();edited.positions[0]=Math.nextUp(edited.positions[0]);
        var different=pool.replace(null,edited.asset(12));assertNotSame(first,different);
        assertEquals(1,flush(pool,3).upserts().meshes().size());
        assertSame(first,pool.replace(null,shape.asset(13)));assertFalse(flush(pool,4).hasChanges());
        pool.release(first);assertEquals(11,flush(pool,5).removals().meshIds().get(0));
    }
    @Test void departedDefinitionsRespectCountAndByteBudgets(){
        // Each fixture consists of 188 bytes of authored channels and indices.
        for(var pool:new MeshConverter.Residency[]{new MeshConverter.Residency(1,4096),new MeshConverter.Residency(8,220)}){
            var first=pool.replace(null,channels().asset(11));var edited=channels();edited.colors[0]=0;
            var second=pool.replace(null,edited.asset(12));flush(pool,1);
            pool.releaseDeparted(first);pool.releaseDeparted(second);
            var retired=flush(pool,2).removals().meshIds();assertEquals(1,retired.remaining());assertEquals(11,retired.get(0));
            assertSame(second,pool.replace(null,edited.asset(13)));assertFalse(flush(pool,3).hasChanges());
        }
        var small=new MeshConverter.Residency(8,1);var tooLarge=small.replace(null,channels().asset(14));flush(small,1);
        small.releaseDeparted(tooLarge);assertEquals(14,flush(small,2).removals().meshIds().get(0));
    }
}
