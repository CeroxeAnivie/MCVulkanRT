package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.mixin.TextureAtlasAccessor;

/** Atlas-local surface tags. Only pages wholly inside a single stitched sprite qualify. */
final class ReceiverAtlas {
    private static GpuTexture owner, texture;
    private static GpuTextureView view;

    private ReceiverAtlas() {}

    static GpuTextureView lookup(TextureAtlas atlas) {
        var source=atlas.getTexture();
        if(owner==source && view!=null && !view.isClosed() && !texture.isClosed())return view;
        int width=source.getWidth(0),height=source.getHeight(0);
        int page=4;
        while(Math.ceilDiv(Math.max(width,height),page)>2048)page*=2;
        int w=Math.ceilDiv(width,page),h=Math.ceilDiv(height,page);
        var data=MemoryUtil.memCalloc(w*h*4);
        GpuTexture next=null;GpuTextureView nextView=null;
        try {
            int tag=0;
            for(var sprite:((TextureAtlasAccessor)atlas).mcvulkanrt$sprites()) {
                // The normal, finite positive half range has 30 * 1024 codes.
                if(++tag>=30*1024)break;
                int x0=Math.round(sprite.getU0()*width),y0=Math.round(sprite.getV0()*height);
                int x1=Math.round(sprite.getU1()*width),y1=Math.round(sprite.getV1()*height);
                if(x0<0||y0<0||x1>width||y1>height)continue;
                for(int y=Math.ceilDiv(y0,page);y<y1/page;y++){
                    for(int x=Math.ceilDiv(x0,page);x<x1/page;x++){
                        int i=4*(y*w+x);
                        data.put(i,(byte)tag).put(i+1,(byte)(tag>>>8));
                    }
                }
            }
            var device=RenderSystem.getDevice();
            next=device.createTexture(()->"MCVulkanRT receiver atlas pages",GpuTexture.USAGE_COPY_DST
                    |GpuTexture.USAGE_TEXTURE_BINDING,GpuFormat.RGBA8_UNORM,w,h,1,1);
            device.createCommandEncoder().writeToTexture(next,data,0,0,0,0,w,h);
            nextView=device.createTextureView(next);
            close();
            owner=source;texture=next;view=nextView;
            next=null;nextView=null;
            return view;
        } finally {
            MemoryUtil.memFree(data);
            if(nextView!=null)nextView.close();
            if(next!=null)next.close();
        }
    }

    static void close(){
        owner=null;
        if(view!=null){view.close();view=null;}
        if(texture!=null){texture.close();texture=null;}
    }
}
