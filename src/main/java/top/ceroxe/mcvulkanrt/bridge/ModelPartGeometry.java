package top.ceroxe.mcvulkanrt.bridge;

import java.util.*;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import top.ceroxe.mcvulkanrt.lighting.EntityLightStates;
import top.ceroxe.rt.renderer.api.AffineTransform;

/** Borrow immutable baked cubes; native animation still supplies every current-frame pose. */
public final class ModelPartGeometry {
    private record Variant(TextureAtlasSprite sprite,int alpha,FeatureVertices vertices) {}
    private record Key(Object owner,Object part,FeatureGeometry.Material material,int occurrence) {}
    private record Scope(Object owner,FeatureGeometry.Material material,TextureAtlasSprite sprite,VertexConsumer shadowOutput) {}
    private static final Map<ModelPart,List<Variant>> geometry=new WeakHashMap<>();
    private static final Map<Key,Integer> occurrences=new HashMap<>();
    private static final float[] transformScratch=new float[12];
    private static Scope scope;
    private static long captures,builds;
    private ModelPartGeometry() {}
    public static void beginFrame(){scope=null;occurrences.clear();captures=builds=0;}
    public static long captures(){return captures;}
    public static long builds(){return builds;}
    public static Object begin(ModelFeatureRenderer.Submit<?> node){
        return beginShadow(node,null);
    }
    public static Object beginShadow(ModelFeatureRenderer.Submit<?> node,VertexConsumer shadowOutput){
        Scope previous=scope;
        Object owner=node.state() instanceof EntityRenderState state?EntityLightStates.owner(state):node.model();
        if(owner==null)owner=node.model();
        scope=new Scope(owner,FeatureGeometry.material(node.renderType()),node.sprite(),shadowOutput);
        return previous;
    }
    public static void end(Object previous){scope=(Scope)previous;}
    /** Only the throwaway vertex output of the CPU shadow supplement can be omitted. */
    public static boolean shadowOutput(VertexConsumer consumer){return scope!=null&&scope.shadowOutput==consumer;}
    public static boolean capture(ModelPart part,List<ModelPart.Cube> cubes,PoseStack.Pose pose,int color){
        if(scope==null||scope.material==null||!FeatureGeometry.worldFrame()||cubes.isEmpty()||!RigidFeatureCapture.canCapture())return false;
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        try {
        int alpha=color>>>24;
        if(alpha==0)return false;
        var variants=geometry.computeIfAbsent(part,key->new ArrayList<>(1));
        FeatureVertices vertices=null;
        for(var variant:variants)if(variant.sprite()==scope.sprite&&variant.alpha()==alpha){vertices=variant.vertices();break;}
        if(vertices==null){vertices=decode(cubes,scope.sprite,alpha);variants.add(new Variant(scope.sprite,alpha,vertices));builds++;}
        if(vertices.indexCount()==0)return false;
        var base=new Key(scope.owner,part,scope.material,0);
        int occurrence=occurrences.merge(base,1,Integer::sum)-1;
        var key=occurrence==0?base:new Key(scope.owner,part,scope.material,occurrence);
        var m=pose.pose();
        float[] elements=transformScratch;
        elements[0]=m.m00();elements[1]=m.m10();elements[2]=m.m20();elements[3]=(float)(m.m30()+FeatureGeometry.absoluteCameraX());
        elements[4]=m.m01();elements[5]=m.m11();elements[6]=m.m21();elements[7]=(float)(m.m31()+FeatureGeometry.absoluteCameraY());
        elements[8]=m.m02();elements[9]=m.m12();elements[10]=m.m22();elements[11]=(float)(m.m32()+FeatureGeometry.absoluteCameraZ());
        var transform=new AffineTransform(elements);
        boolean accepted=FeatureGeometry.add(new FeatureGeometry.Part(scope.material,vertices,2,transform,key));
        if(accepted)captures++;
        return accepted;
        } finally {top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("entity.capture",started);}
    }
    public static FeatureVertices decode(List<ModelPart.Cube> cubes,TextureAtlasSprite sprite,int alpha){
        int quads=0;for(var cube:cubes)quads+=cube.polygons.length;
        float[] positions=new float[quads*12],uv=new float[quads*8];
        int[] colors=new int[quads*4],indices=new int[quads*6];
        Arrays.fill(colors,(alpha<<24)|0x00ffffff);
        int q=0;int[] winding={0,1,2,2,3,0};
        for(var cube:cubes)for(var polygon:cube.polygons){
            var v=polygon.vertices();
            if(v.length!=4)throw new IllegalArgumentException("Native cube polygon is not a quad");
            for(int k=0;k<4;k++){
                int p=(q*4+k)*3,t=(q*4+k)*2;
                positions[p]=v[k].worldX();positions[p+1]=v[k].worldY();positions[p+2]=v[k].worldZ();
                uv[t]=sprite==null?v[k].u():sprite.getU(v[k].u());
                uv[t+1]=sprite==null?v[k].v():sprite.getV(v[k].v());
            }
            for(int k=0;k<6;k++)indices[q*6+k]=q*4+winding[k];q++;
        }
        return new FeatureVertices(positions,uv,new float[0],new float[0],colors,indices);
    }
}
