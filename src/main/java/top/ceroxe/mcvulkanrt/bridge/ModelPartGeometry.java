package top.ceroxe.mcvulkanrt.bridge;

import java.util.*;
import org.joml.Matrix4fc;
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
    public interface BakedPart {
        BakedVariants mcvulkanrt$bakedVariants();
    }
    /** Each baked ModelPart owns its decoded variants. Animation only changes the per-draw transform. */
    public static final class BakedVariants {
        private record Variant(TextureAtlasSprite sprite,int alpha,FeatureVertices vertices,Variant next) {}
        private static final class CaptureFamily {
            long epoch=Long.MIN_VALUE;
            int nextOccurrence;
            final ArrayList<CaptureSlot> slots=new ArrayList<>(1);
        }
        private Variant first;
        private final WeakHashMap<Object,HashMap<FeatureGeometry.Material,CaptureFamily>> captureFamilies=new WeakHashMap<>();

        FeatureVertices resolve(List<ModelPart.Cube> cubes,TextureAtlasSprite sprite,int alpha){
            for(var variant=first;variant!=null;variant=variant.next){
                if(variant.sprite==sprite && variant.alpha==alpha)return variant.vertices;
            }
            var vertices=decode(cubes,sprite,alpha);
            first=new Variant(sprite,alpha,vertices,first);
            builds++;
            return vertices;
        }

        FeatureGeometry.Part capture(Object owner,FeatureGeometry.Material material,FeatureVertices vertices,
                Matrix4fc pose,double cameraX,double cameraY,double cameraZ,long epoch){
            var materials=captureFamilies.computeIfAbsent(owner,key->new HashMap<>());
            var family=materials.computeIfAbsent(material,key->new CaptureFamily());
            if(family.epoch!=epoch){family.epoch=epoch;family.nextOccurrence=0;}
            int occurrence=family.nextOccurrence++;
            while(family.slots.size()<=occurrence)family.slots.add(new CaptureSlot());
            return family.slots.get(occurrence).resolve(material,vertices,pose,cameraX,cameraY,cameraZ);
        }
    }
    private static final class CaptureSlot {
        // A published identity must not retain the entity used as the weak owner key.
        private final Object identity=new Object();
        private FeatureGeometry.Part part;

        FeatureGeometry.Part resolve(FeatureGeometry.Material material,FeatureVertices vertices,Matrix4fc matrix,
                double cameraX,double cameraY,double cameraZ){
            float tx=(float)(matrix.m30()+cameraX);
            float ty=(float)(matrix.m31()+cameraY);
            float tz=(float)(matrix.m32()+cameraZ);
            var current=part==null?null:part.transform();
            var transform=current;
            if(current==null||!same(current,matrix.m00(),matrix.m10(),matrix.m20(),tx,
                    matrix.m01(),matrix.m11(),matrix.m21(),ty,
                    matrix.m02(),matrix.m12(),matrix.m22(),tz)){
                transform=new AffineTransform(matrix.m00(),matrix.m10(),matrix.m20(),tx,
                        matrix.m01(),matrix.m11(),matrix.m21(),ty,
                        matrix.m02(),matrix.m12(),matrix.m22(),tz);
            }
            if(part==null||part.vertices()!=vertices||transform!=current)
                part=new FeatureGeometry.Part(material,vertices,2,transform,identity);
            return part;
        }

        private static boolean same(AffineTransform current,float m00,float m10,float m20,float tx,
                float m01,float m11,float m21,float ty,float m02,float m12,float m22,float tz){
            return bits(current.element(0),m00)&&bits(current.element(1),m10)&&bits(current.element(2),m20)&&bits(current.element(3),tx)
                    &&bits(current.element(4),m01)&&bits(current.element(5),m11)&&bits(current.element(6),m21)&&bits(current.element(7),ty)
                    &&bits(current.element(8),m02)&&bits(current.element(9),m12)&&bits(current.element(10),m22)&&bits(current.element(11),tz);
        }
        private static boolean bits(float left,float right){return Float.floatToRawIntBits(left)==Float.floatToRawIntBits(right);}
    }
    private record Scope(Object owner,FeatureGeometry.Material material,TextureAtlasSprite sprite,VertexConsumer shadowOutput) {}
    private static Scope scope;
    private static long captures,builds,captureEpoch;
    private ModelPartGeometry() {}
    public static void beginFrame(){scope=null;captureEpoch++;captures=builds=0;}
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
    public static boolean capture(BakedPart part,List<ModelPart.Cube> cubes,PoseStack.Pose pose,int color){
        if(scope==null||scope.material==null||!FeatureGeometry.worldFrame()||cubes.isEmpty()||!RigidFeatureCapture.canCapture())return false;
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        try {
        int alpha=color>>>24;
        if(alpha==0)return false;
        var variants=part.mcvulkanrt$bakedVariants();
        var vertices=variants.resolve(cubes,scope.sprite,alpha);
        if(vertices.indexCount()==0)return false;
        var captured=variants.capture(scope.owner,scope.material,vertices,pose.pose(),FeatureGeometry.absoluteCameraX(),
                FeatureGeometry.absoluteCameraY(),FeatureGeometry.absoluteCameraZ(),captureEpoch);
        boolean accepted=FeatureGeometry.add(captured);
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
