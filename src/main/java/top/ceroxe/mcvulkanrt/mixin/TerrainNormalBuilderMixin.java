package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;
import top.ceroxe.mcvulkanrt.bridge.TerrainRoughness;

/** MC/Indigo already pass the final normal here, but BLOCK's fast writer discards it. */
@Mixin(BufferBuilder.class)
abstract class TerrainNormalBuilderMixin implements TerrainVertexFrames.Builder, top.ceroxe.mcvulkanrt.bridge.TerrainSurfaceFlags.Writer,TerrainRoughness.Writer {
    @Unique private TerrainRoughness.Capture mcvulkanrt$roughness;
    @Override public boolean mcvulkanrt$capturesRoughness(){return mcvulkanrt$terrainCapture;}
    @Override public void mcvulkanrt$roughnessQuad(net.minecraft.client.renderer.texture.TextureAtlasSprite sprite){
        if(!mcvulkanrt$terrainCapture)return;
        var contents=sprite.contents();
        byte kind=((TerrainRoughness.Sprite)(Object)contents).mcvulkanrt$roughnessKind();
        if(kind==0)return;
        if(mcvulkanrt$roughness==null)mcvulkanrt$roughness=new TerrainRoughness.Capture();
        mcvulkanrt$roughness.add(vertices,contents.name(),kind==2);
    }
    @Unique private java.util.BitSet mcvulkanrt$emissive;
    @Unique private java.util.BitSet mcvulkanrt$rasterOnly;
    @Override public void mcvulkanrt$rasterOnlyQuads(int first,int count){
        if(mcvulkanrt$rasterOnly==null)mcvulkanrt$rasterOnly=new java.util.BitSet();
        mcvulkanrt$rasterOnly.set(first,first+count);
    }
    @Override public void mcvulkanrt$emissiveVertices(int first,int count){
        if(mcvulkanrt$emissive==null)mcvulkanrt$emissive=new java.util.BitSet();
        mcvulkanrt$emissive.set(first,first+count);
    }
    @Shadow private int vertices;
    @Shadow @Final private boolean blockFormat;
    @Unique private boolean mcvulkanrt$terrainCapture;
    @Unique private TerrainVertexFrames.Capture mcvulkanrt$normals;
    @Override public void mcvulkanrt$captureTerrainNormals(){mcvulkanrt$terrainCapture=blockFormat;}
    @Unique private void mcvulkanrt$normal(int vertex,float x,float y,float z){
        if(!mcvulkanrt$terrainCapture)return;
        if(mcvulkanrt$normals==null)mcvulkanrt$normals=new TerrainVertexFrames.Capture();
        mcvulkanrt$normals.vertex(vertex,x,y,z);
    }
    @Inject(method="addVertex(FFFIFFIIFFF)V",at=@At("HEAD"))
    private void capture(float x,float y,float z,int color,float u,float v,int overlay,int light,float nx,float ny,float nz,CallbackInfo ci){
        mcvulkanrt$normal(vertices,nx,ny,nz);
    }
    @Inject(method="setNormal(FFF)Lcom/mojang/blaze3d/vertex/VertexConsumer;",at=@At("HEAD"))
    private void captureChained(float x,float y,float z,CallbackInfoReturnable<VertexConsumer> cir){
        if(vertices>0)mcvulkanrt$normal(vertices-1,x,y,z);
    }
    @Inject(method="build",at=@At("RETURN"))
    private void attach(CallbackInfoReturnable<MeshData> cir){
        var mesh=cir.getReturnValue();
        if(mesh!=null){
            if(mcvulkanrt$normals!=null)((TerrainVertexFrames.Mesh)mesh).mcvulkanrt$normals(mcvulkanrt$normals);
            if(mcvulkanrt$emissive!=null)((top.ceroxe.mcvulkanrt.bridge.TerrainSurfaceFlags.Mesh)mesh).mcvulkanrt$emissiveVertices(mcvulkanrt$emissive);
            if(mcvulkanrt$rasterOnly!=null)((top.ceroxe.mcvulkanrt.bridge.TerrainSurfaceFlags.Mesh)mesh).mcvulkanrt$rasterOnlyQuads(mcvulkanrt$rasterOnly);
            if(mcvulkanrt$roughness!=null)((TerrainRoughness.Mesh)mesh).mcvulkanrt$roughness(mcvulkanrt$roughness);
        }
        mcvulkanrt$normals=null;mcvulkanrt$emissive=null;mcvulkanrt$rasterOnly=null;mcvulkanrt$roughness=null;
    }
}
