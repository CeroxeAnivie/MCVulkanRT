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
        long[] triangleMaterials=new long[max/3];var used=new LinkedHashSet<AtlasReader.Tile>();
        // Most baked faces share a sprite at each vertex. Map those directly;
        // keep the pair lookup for actual sprite seams or sparse indexed input.
        int vertexCount=source.positions().length/3;
        int[] primary=vertexCount<=max?new int[vertexCount]:null;
        HashMap<VertexKey,Integer> splits=null;
        int count=0,kept=0;
        for(int triangle=0;triangle<triangleMaterials.length;triangle++){
            int i=triangle*3,a=nativeIndices[i],b=nativeIndices[i+1],c=nativeIndices[i+2];
            // Baked zero-thickness boxes still emit their collapsed side faces, including unused UVs.
            if(!hasArea(source.positions(),a*3,b*3,c*3))continue;
            var tile=lookup.find((source.uv()[a*2]+source.uv()[b*2]+source.uv()[c*2])/3,
                    (source.uv()[a*2+1]+source.uv()[b*2+1]+source.uv()[c*2+1])/3);
            triangleMaterials[kept]=tile.surfaceMaterial(material);used.add(tile);
            for(int k=0;k<3;k++){
                int nativeVertex=nativeIndices[i+k];
                int mapped=primary==null?-1:primary[nativeVertex]-1;
                if(primary!=null&&mapped<0){
                    mapped=count++;primary[nativeVertex]=mapped+1;
                    sourceVertices[mapped]=nativeVertex;vertexTiles[mapped]=tile;
                }else if(mapped<0||vertexTiles[mapped]!=tile){
                    if(splits==null)splits=new HashMap<>();
                    var key=new VertexKey(tile,nativeVertex);var existing=splits.get(key);
                    if(existing==null){mapped=count++;splits.put(key,mapped);sourceVertices[mapped]=nativeVertex;vertexTiles[mapped]=tile;}
                    else mapped=existing;
                }
                indices[kept*3+k]=mapped;
            }
            kept++;
        }
        materials=kept==triangleMaterials.length?triangleMaterials:Arrays.copyOf(triangleMaterials,kept);
        if(kept*3!=max)indices=Arrays.copyOf(indices,kept*3);
        // Rigid model geometry can omit the lightmap channel; remapping must preserve that absence.
        float[] light=new float[source.lightLength()==0?0:count*2];
        float[] p=new float[count*3],uv=new float[count*2],normals=new float[source.normalLength()==0?0:count*3];
        int[] colors=new int[count];
        for(int vertex=0;vertex<count;vertex++){
            int from=sourceVertices[vertex];var tile=vertexTiles[vertex];
            System.arraycopy(source.positions(),from*3,p,vertex*3,3);
            if(light.length!=0)source.copyLight(from,light,vertex*2);
            if(normals.length!=0)source.copyNormal(from,normals,vertex*3);
            colors[vertex]=material.surface().mode()==MaterialAsset.BlendMode.OPAQUE?source.colors()[from]|0xff000000:source.colors()[from];
            uv[vertex*2]=(source.uv()[from*2]-tile.u0)/(tile.u1-tile.u0);
            uv[vertex*2+1]=(source.uv()[from*2+1]-tile.v0)/(tile.v1-tile.v0);
        }
        vertices=new FeatureVertices(p,uv,light,normals,colors,indices);tiles=used.toArray(AtlasReader.Tile[]::new);
    }
    private static boolean hasArea(float[] p,int a,int b,int c){
        double x=(double)p[b]-p[a],y=(double)p[b+1]-p[a+1],z=(double)p[b+2]-p[a+2];
        double x2=(double)p[c]-p[a],y2=(double)p[c+1]-p[a+1],z2=(double)p[c+2]-p[a+2];
        return y*z2!=z*y2 || z*x2!=x*z2 || x*y2!=y*x2;
    }
    public boolean empty(){return materials.length==0;}
    public AtlasReader.Tile[] tiles(){return tiles;}
    public MeshAsset asset(long id){return vertices.asset(id,materials);}
}
