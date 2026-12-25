package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import com.mojang.blaze3d.textures.GpuTexture;
import java.nio.ByteBuffer;
import org.joml.Vector4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.GpuTextureContent;

@Mixin(targets="com.mojang.blaze3d.opengl.GlCommandEncoder")
abstract class GlTextureWritesMixin {
    @Inject(method="writeToTexture",at=@At("RETURN"))
    private void mcvulkanrt$upload(GpuTexture dst,ByteBuffer src,int mip,int layer,int x,int y,int w,int h,CallbackInfo ci){
        if(mip==0)GpuTextureContent.written(dst);
    }
    @Inject(method="copyBufferToTexture",at=@At("RETURN"))
    private void mcvulkanrt$uploadBuffer(GpuBufferSlice src,int sx,int sy,int sw,int sh,GpuTexture dst,
            int x,int y,int w,int h,int mip,int layer,CallbackInfo ci){
        if(mip==0)GpuTextureContent.written(dst);
    }
    @Inject(method="copyTextureToTexture",at=@At("RETURN"))
    private void mcvulkanrt$blit(GpuTexture src,GpuTexture dst,int mip,int x,int y,int sx,int sy,int w,int h,CallbackInfo ci){
        // The current encoder's blit actually binds level zero.
        GpuTextureContent.written(dst);
    }
    @Inject(method="clearColorTexture",at=@At("RETURN"))
    private void mcvulkanrt$clear(GpuTexture color,Vector4fc value,CallbackInfo ci){GpuTextureContent.written(color);}
    @Inject(method="clearColorAndDepthTextures(Lcom/mojang/blaze3d/textures/GpuTexture;Lorg/joml/Vector4fc;Lcom/mojang/blaze3d/textures/GpuTexture;D)V",at=@At("RETURN"))
    private void mcvulkanrt$clearColorDepth(GpuTexture color,Vector4fc value,GpuTexture depth,double depthValue,CallbackInfo ci){
        GpuTextureContent.written(color);
    }
    @Inject(method="clearColorAndDepthTextures(Lcom/mojang/blaze3d/textures/GpuTexture;Lorg/joml/Vector4fc;Lcom/mojang/blaze3d/textures/GpuTexture;DIIII)V",at=@At("RETURN"))
    private void mcvulkanrt$clearRegion(GpuTexture color,Vector4fc value,GpuTexture depth,double depthValue,
            int x,int y,int w,int h,CallbackInfo ci){GpuTextureContent.written(color);}
    @Inject(method="createRenderPass",at=@At("RETURN"))
    private void mcvulkanrt$renderTarget(RenderPassDescriptor descriptor,CallbackInfoReturnable<?> ci){
        // Any attachment is potentially drawn to, even when no clear was requested.
        // Feature selection and readback happen outside the pass on the render thread.
        var colors=descriptor.colorAttachments();
        for(int i=0;i<colors.size();i++){
            var color=colors.get(i);
            if(color!=null)GpuTextureContent.written(color.textureView().texture());
        }
    }
}
