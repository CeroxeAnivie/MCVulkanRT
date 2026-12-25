package top.ceroxe.mcvulkanrt.renderer;

import java.nio.FloatBuffer;
import java.util.Arrays;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;
import top.ceroxe.mcvulkanrt.bridge.TerrainWind;
import top.ceroxe.rt.renderer.api.MeshAsset;

/** World-dependent geometry gets an exclusive native definition, not a shared base lease. */
final class WindTerrainMesh {
    final MeshAsset base;
    final TerrainMesh source;
    final TerrainWind.Weights weights;
    final int[] vertices;
    final float[] weight;
    long id;
    boolean published;
    private float[] positions,last,normals,uv,light;
    private int[] colors;

    WindTerrainMesh(MeshAsset base,TerrainMesh source,TerrainWind.Weights weights){
        this.base=base;this.source=source;this.weights=weights;
        var data=source.vertices();var ids=new int[source.vertexCount];var values=new float[ids.length];int used=0;
        for(int i=0;i<ids.length;i++){
            int at=i*source.vertexStride();float w=weights.at(data.getFloat(at+16),data.getFloat(at+20));
            if(w!=0){ids[used]=i;values[used++]=w;}
        }
        vertices=Arrays.copyOf(ids,used);weight=Arrays.copyOf(values,used);
    }
    boolean moves(){return vertices.length!=0;}
    boolean displaced(){return last!=null;}
    private static float[] copy(FloatBuffer input){var a=new float[input.remaining()];input.get(a);return a;}
    MeshAsset update(TerrainWind.Frame frame,TerrainFrame.Location origin){
        if(!moves())return null;
        if(positions==null)positions=copy(base.positions());
        float[] displaced=null;
        for(int i=0;i<vertices.length;i++){
            int at=3*vertices[i];float x=positions[at],z=positions[at+2];
            float wave=frame.wave(origin.x(),origin.y(),origin.z(),x,positions[at+1],z,weight[i]);
            float nx=x+TerrainWind.AXIS_X*wave,nz=z+TerrainWind.AXIS_Z*wave;
            if(nx==x&&nz==z)continue;
            if(displaced==null)displaced=positions.clone();
            displaced[at]=nx;displaced[at+2]=nz;
        }
        if(displaced!=null&&Arrays.equals(last,displaced))return null;
        last=displaced;
        if(displaced==null)return null;
        if(normals==null){
            normals=copy(base.normals());uv=copy(base.textureCoordinates());light=copy(base.lightmapCoordinates());
            var packed=base.vertexColorsRgba8();colors=new int[packed.remaining()];packed.get(colors);
        }
        return MeshAsset.adoptImmutableViews(id,displaced,normals,uv,light,colors,base.triangleIndices(),base.triangleMaterialIds());
    }
}
