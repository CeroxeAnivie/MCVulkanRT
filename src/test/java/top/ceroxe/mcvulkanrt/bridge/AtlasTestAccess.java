package top.ceroxe.mcvulkanrt.bridge;

import java.lang.reflect.*;
import java.util.*;
import net.minecraft.resources.Identifier;

/** Test-only staging of native atlas metadata; invokes production select/publish/feature logic. */
public final class AtlasTestAccess {
    private AtlasTestAccess(){}
    public record Staged(AtlasReader reader,AtlasReader.Tile left,AtlasReader.Tile right,int size){}
    private static void field(Object owner,String name,Object value)throws Exception{Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);f.set(owner,value);}
    public static AtlasReader.Tile tile(long id,int size,byte[] rgba)throws Exception{
        var tile=new AtlasReader.Tile(id,0,0,1,1,size,size,null,null);stagePixels(tile,rgba);return tile;
    }
    public static Staged stage(AtlasReader atlas,long firstId,int size,byte[] left,byte[] right)throws Exception{
        return stage(atlas,firstId,size,left,right,null,null);
    }
    public static Staged stage(AtlasReader atlas,long firstId,int size,byte[] left,byte[] right,Identifier leftName,Identifier rightName)throws Exception{
        var a=new AtlasReader.Tile(firstId,0,0,.5f,1,size,size,null,leftName);var b=new AtlasReader.Tile(firstId+7,.5f,0,1,1,size,size,null,rightName);
        stagePixels(a,left);stagePixels(b,right);
        int width=size*2,height=size,gridWidth=(width+15)/16;var grid=new AtlasReader.Tile[gridWidth*((height+15)/16)];Arrays.fill(grid,a);
        field(atlas,"width",width);field(atlas,"height",height);field(atlas,"gridWidth",gridWidth);field(atlas,"grid",grid);field(atlas,"tiles",List.of(a,b));
        field(atlas,"torchTile",TorchFlameEmission.matches(leftName)?a:TorchFlameEmission.matches(rightName)?b:null);
        return new Staged(atlas,a,b,size);
    }
    public static void stagePixels(AtlasReader.Tile tile,byte[] rgba)throws Exception{
        field(tile,"rgba",rgba==null?null:rgba.clone());field(tile,"rgbCaptured",rgba!=null);
        tile.invalidateTorchPatches();
    }
    public static void selectTerrain(AtlasReader atlas,TerrainFrame terrain){atlas.selectTerrain(terrain);}
    @SuppressWarnings("unchecked") public static void select(AtlasReader reader,AtlasReader.Tile tile,boolean doubleSided,boolean pixelsDirty)throws Exception{
        var select=AtlasReader.class.getDeclaredMethod("select",AtlasReader.Tile.class,boolean.class);select.setAccessible(true);select.invoke(reader,tile,doubleSided);
        if(pixelsDirty){Field f=AtlasReader.class.getDeclaredField("dirty");f.setAccessible(true);((Set<AtlasReader.Tile>)f.get(reader)).add(tile);}
    }
    public static byte[] pattern(int size,int phase){byte[] pixels=new byte[size*size*4];Arrays.fill(pixels,(byte)255);
        for(int y=0;y<size;y++)for(int x=0;x<size;x++){boolean solid=switch(phase%4){case 0->((x+y)&1)==0;case 1->x<size/2;case 2->y<size/2;default->true;};pixels[(y*size+x)*4+3]=(byte)(solid?255:0);}return pixels;}
    public static FeatureVertices source(){
        float[] p={-1.8f,-2,1,-1.1f,-2,1,-1.1f,2,1,-1.8f,2,1, -1.1f,-2,1,-.4f,-2,1,-.4f,2,1,-1.1f,2,1};
        float[] uv={0,0,.5f,0,.5f,1,0,1, .5f,0,1,0,1,1,.5f,1};
        int[] colors={-1,0x60abcdef,-1,0xc0123456,-1,-1,0x80402010,-1};
        return new FeatureVertices(p,uv,new float[16],new float[0],colors,new int[]{0,1,2,2,3,0,4,5,6,6,7,4});
    }
    public static top.ceroxe.rt.renderer.api.MeshAsset independentReference(long id,long leftMaterial,long rightMaterial){
        var source=source();return top.ceroxe.rt.renderer.api.MeshAsset.builder(id,source.positions(),source.indices(),new long[]{leftMaterial,leftMaterial,rightMaterial,rightMaterial})
                .textureCoordinates(new float[]{0,0,1,0,1,1,0,1,0,0,1,0,1,1,0,1}).lightmapCoordinates(source.light()).vertexColorsRgba8(source.colors()).build();
    }
}
