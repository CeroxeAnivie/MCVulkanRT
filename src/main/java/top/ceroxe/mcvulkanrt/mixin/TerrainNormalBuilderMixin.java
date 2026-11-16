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

/** MC/Indigo already pass the final normal here, but BLOCK's fast writer discards it. */
@Mixin(BufferBuilder.class)
abstract class TerrainNormalBuilderMixin implements TerrainVertexFrames.Builder {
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
        if(mcvulkanrt$normals==null)return;
        var mesh=cir.getReturnValue();
        if(mesh!=null)((TerrainVertexFrames.Mesh)mesh).mcvulkanrt$normals(mcvulkanrt$normals);
        mcvulkanrt$normals=null;
    }
}
