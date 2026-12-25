package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.texture.DynamicTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.DynamicTextureRevision;
import top.ceroxe.mcvulkanrt.bridge.GpuTextureContent;

@Mixin(DynamicTexture.class)
abstract class DynamicTextureMixin implements DynamicTextureRevision {
    @Unique private long mcvulkanrt$revision;
    @Unique private boolean mcvulkanrt$watched;
    @Unique private Upload mcvulkanrt$lastUpload;
    @Inject(method="upload",at=@At("RETURN"))
    private void uploaded(CallbackInfo ci) {
        mcvulkanrt$revision++;
        if(!mcvulkanrt$watched)return;
        mcvulkanrt$lastUpload=null;
        var self=(DynamicTexture)(Object)this;var pixels=self.getPixels();var texture=self.getTexture();
        if(texture==null||pixels==null||pixels.isClosed()||texture.isClosed())return;
        if(pixels.format()!=com.mojang.blaze3d.platform.NativeImage.Format.RGBA)return;
        int width=pixels.getWidth(),height=pixels.getHeight();
        if(4L*width*height>4L*1024*1024||width!=texture.getWidth(0)||height!=texture.getHeight(0))return;
        byte[] rgba=new byte[width*height*4];
        for(int y=0;y<height;y++)for(int x=0;x<width;x++){
            int color=pixels.getPixel(x,y),p=(y*width+x)*4;
            rgba[p]=(byte)(color>>>16);rgba[p+1]=(byte)(color>>>8);rgba[p+2]=(byte)color;rgba[p+3]=(byte)(color>>>24);
        }
        long revision=texture instanceof GpuTextureContent content?content.mcvulkanrt$contentRevision():mcvulkanrt$revision;
        mcvulkanrt$lastUpload=new Upload(texture,revision,width,height,rgba);
    }
    @Inject(method="close",at=@At("HEAD"))
    private void mcvulkanrt$releaseUpload(CallbackInfo ci){mcvulkanrt$stopWatchingUpload();}
    @Override public long mcvulkanrt$revision() { return mcvulkanrt$revision; }
    @Override public Upload mcvulkanrt$watchUpload(){mcvulkanrt$watched=true;return mcvulkanrt$lastUpload;}
    @Override public void mcvulkanrt$stopWatchingUpload(){mcvulkanrt$lastUpload=null;mcvulkanrt$watched=false;}
}
