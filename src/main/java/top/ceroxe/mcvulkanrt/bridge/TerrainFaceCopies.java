package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.function.IntUnaryOperator;
import it.unimi.dsi.fastutil.ints.IntArrayList;

/** Producer-marked raster back-face copies; no geometric search or approximate deduplication. */
public final class TerrainFaceCopies {
    private TerrainFaceCopies() {}
    public interface Buffer { void mcvulkanrt$fluidFace(int tintColor,int rasterColor,boolean doubleSided); }
    public interface Mesh {
        void mcvulkanrt$backFaces(int[] firstVertices);
        int[] mcvulkanrt$takeBackFaces();
    }
    /** Record MC's raw RGB and its actual emitted alpha for both copies of the same face. */
    public static void captureTint(IntArrayList tints,int first,int tintColor,int rasterColor,boolean doubleSided) {
        int color=(tintColor&0x00ffffff)|(rasterColor&0xff000000);
        for(int copy=0;copy<(doubleSided?2:1);copy++) {
            tints.add(first+copy*4);
            for(int vertex=0;vertex<4;vertex++)tints.add(color);
        }
    }
    static int[] indices(ByteBuffer vertices,int count,int indexCount,IntUnaryOperator source,int[] backFaces) {
        boolean[] omitted=new boolean[count/4];int previous=-1;
        for(int first:backFaces) {
            if(first<4||first%4!=0||first>count-4||first<=previous)
                throw new IllegalArgumentException("Invalid native fluid back-face copy");
            // FluidRenderer.addFace emits 0,1,2,3 then 0,3,2,1. Prove exact
            // source bytes before dropping only its explicitly marked second quad.
            for(int vertex=0;vertex<4;vertex++) {
                int original=(first-4+((4-vertex)&3))*28,copy=(first+vertex)*28;
                for(int b=0;b<28;b++)if(vertices.get(original+b)!=vertices.get(copy+b))
                    throw new IllegalArgumentException("Native fluid back-face attributes differ");
            }
            omitted[first/4]=true;previous=first;
        }
        int[] indices=new int[Math.subtractExact(indexCount,Math.multiplyExact(backFaces.length,6))];int cursor=0;
        for(int triangle=0;triangle<indexCount;triangle+=3) {
            int a=source.applyAsInt(triangle),b=source.applyAsInt(triangle+1),c=source.applyAsInt(triangle+2);
            if(a/4!=b/4||a/4!=c/4)throw new IllegalArgumentException("Fluid triangle crosses native quads");
            if(!omitted[a/4]) {
                if(cursor>indices.length-3)throw new IllegalArgumentException("Missing native fluid back-face indices");
                indices[cursor++]=a;indices[cursor++]=b;indices[cursor++]=c;
            }
        }
        if(cursor!=indices.length)throw new IllegalArgumentException("Invalid native fluid back-face index count");
        return indices;
    }
}
