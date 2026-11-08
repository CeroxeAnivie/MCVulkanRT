package top.ceroxe.mcvulkanrt.bridge;

import java.util.*;
import top.ceroxe.rt.renderer.api.*;

/** One exact native feature export. Split a shared vertex only when its sprite changes. */
public final class AtlasFeature {
    private record VertexKey(AtlasReader.Tile tile,int nativeVertex){}
    private final FeatureVertices vertices;
    private final long[] materials;
    private final AtlasReader.Tile[] tiles;
    @FunctionalInterface interface TileLookup{AtlasReader.Tile find(float u,float v);}
    AtlasFeature(FeatureVertices source,FeatureGeometry.Material material,AtlasReader atlas){this(source,material,(u,v)->atlas.tile(material.texture(),u,v));}
    AtlasFeature(FeatureVertices source,FeatureGeometry.Material material,TileLookup lookup){
        int[] nativeIndices=source.indices();int max=nativeIndices.length;
        int[] indices=new int[max],sourceVertices=new int[max];AtlasReader.Tile[] vertexTiles=new AtlasReader.Tile[max];
        materials=new long[max/3];var remap=new HashMap<VertexKey,Integer>();var used=new LinkedHashSet<AtlasReader.Tile>();
        int count=0;
        for(int triangle=0;triangle<materials.length;triangle++){
            int i=triangle*3,a=nativeIndices[i],b=nativeIndices[i+1],c=nativeIndices[i+2];
            var tile=lookup.find((source.uv()[a*2]+source.uv()[b*2]+source.uv()[c*2])/3,
                    (source.uv()[a*2+1]+source.uv()[b*2+1]+source.uv()[c*2+1])/3);
            materials[triangle]=tile.materialId(material.doubleSided());used.add(tile);
            for(int k=0;k<3;k++){
                int nativeVertex=nativeIndices[i+k];var key=new VertexKey(tile,nativeVertex);
                Integer mapped=remap.get(key);
                if(mapped==null){mapped=count++;remap.put(key,mapped);sourceVertices[mapped]=nativeVertex;vertexTiles[mapped]=tile;}
                indices[i+k]=mapped;
            }
        }
        float[] p=new float[count*3],uv=new float[count*2],light=new float[count*2],normals=new float[source.normals().length==0?0:count*3];
        int[] colors=new int[count];
        for(int vertex=0;vertex<count;vertex++){
            int from=sourceVertices[vertex];var tile=vertexTiles[vertex];
            System.arraycopy(source.positions(),from*3,p,vertex*3,3);
            System.arraycopy(source.light(),from*2,light,vertex*2,2);
            if(normals.length!=0)System.arraycopy(source.normals(),from*3,normals,vertex*3,3);
            colors[vertex]=source.colors()[from];
            uv[vertex*2]=(source.uv()[from*2]-tile.u0)/(tile.u1-tile.u0);
            uv[vertex*2+1]=(source.uv()[from*2+1]-tile.v0)/(tile.v1-tile.v0);
        }
        vertices=new FeatureVertices(p,uv,light,normals,colors,indices);tiles=used.toArray(AtlasReader.Tile[]::new);
    }
    public AtlasReader.Tile[] tiles(){return tiles;}
    public MeshAsset asset(long id){return MeshAsset.builder(id,vertices.positions(),vertices.indices(),materials)
            .textureCoordinates(vertices.uv()).lightmapCoordinates(vertices.light()).vertexColorsRgba8(vertices.colors()).normals(vertices.normals()).build();}
}
