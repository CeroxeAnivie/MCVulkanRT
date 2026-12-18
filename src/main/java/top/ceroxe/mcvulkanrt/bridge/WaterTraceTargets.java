package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.Optional;
import org.joml.Vector4f;

/** Only attached to the requested base frame. Keep the production viewport and depth test. */
final class WaterTraceTargets implements AutoCloseable {
    private final String[] names;
    private final GpuTexture[] textures;
    private final GpuTextureView[] views;

    WaterTraceTargets(String... names){
        this.names=names;
        textures=new GpuTexture[names.length];
        views=new GpuTextureView[names.length];
    }
    static void configure(RenderPipeline.Builder builder,int first,int count){
        builder.withShaderDefine("WATER_PATH_TRACE");
        for(int i=0;i<count;i++)builder.withColorTargetState(first+i,
                new ColorTargetState(Optional.empty(),GpuFormat.RGBA32_FLOAT,ColorTargetState.WRITE_ALL));
    }
    RenderPassDescriptor attach(RenderPassDescriptor descriptor,int width,int height){
        var device=RenderSystem.getDevice();
        var encoder=device.createCommandEncoder();
        for(int i=0;i<names.length;i++){
            String name=names[i];
            textures[i]=device.createTexture(()->name,GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_COPY_SRC|GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA32_FLOAT,width,height,1,1);
            views[i]=device.createTextureView(textures[i]);
            encoder.clearColorTexture(textures[i],new Vector4f(-1));
            descriptor=descriptor.withColorAttachment(views[i]);
        }
        return descriptor;
    }
    void capture(){for(int i=0;i<names.length;i++)WorldFrameCapture.signal(names[i],textures[i]);}
    @Override public void close(){
        for(var v:views)if(v!=null)v.close();
        for(var t:textures)if(t!=null)t.close();
    }
}
