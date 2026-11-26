package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.textures.*;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.nio.*;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.*;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;

/** A world-aligned height and radiance map for submerged reflection rays leaving the screen. */
final class WaterBed implements AutoCloseable {
    private static final int SIDE=512;
    private static final ChunkSectionLayer[] LAYERS={ChunkSectionLayer.SOLID,ChunkSectionLayer.CUTOUT};
    private static final RenderPipeline FOOTPRINT=RenderPipeline.builder()
            .withLocation(id("pipeline/water_footprint")).withVertexShader(id("core/water_footprint")).withFragmentShader(id("core/water_footprint"))
            .withVertexBinding(0,LiquidMedia.FORMAT).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withCull(false).withDepthStencilState(DepthStencilState.DEFAULT).withBindGroupLayout(LiquidMedia.FRAME)
            .withBindGroupLayout(BindGroupLayout.builder().withUniform("LiquidSection",UniformType.UNIFORM_BUFFER).build())
            .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.R32_FLOAT,ColorTargetState.WRITE_COLOR)).build();
    private static final RenderPipeline PIPELINE=RenderPipeline.builder()
            .withLocation(id("pipeline/water_bed")).withVertexShader(id("core/water_bed")).withFragmentShader(id("core/water_bed"))
            .withVertexBinding(0,DefaultVertexFormat.BLOCK).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withCull(false).withDepthStencilState(DepthStencilState.DEFAULT)
            .withBindGroupLayout(BindGroupLayout.builder().withUniform("BedSection",UniformType.UNIFORM_BUFFER)
                .withSampler("AtlasSampler").withSampler("LightSampler").withSampler("FootprintSampler").build())
            .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL)).build();
    private static Identifier id(String path){return Identifier.fromNamespaceAndPath("mcvulkanrt",path);}
    private final ArrayList<SectionRenderDispatcher.RenderSection> sections=new ArrayList<>();
    private ByteBuffer data=ByteBuffer.allocateDirect(256*32).order(ByteOrder.nativeOrder());
    private GpuTexture color,depth,footprint;
    private GpuTextureView view,depthView,footprintView;
    private long refreshed;
    int x,y,z;
    private int mappedX,mappedY,mappedZ;
    GpuTextureView view(){return view;}
    void anchor(double px,double py,double pz){
        x=(int)Math.floor(px/8)*8;y=(int)Math.floor(py/8)*8;z=(int)Math.floor(pz/8)*8;
    }
    void update(SectionRenderDispatcher dispatcher,long tick,GpuBufferSlice frame,Consumer<RenderPass> drawBoundary){
        if(view!=null && x==mappedX && y==mappedY && z==mappedZ && tick>=refreshed && tick-refreshed<12)return;
        mappedX=x;mappedY=y;mappedZ=z;refreshed=tick;
        var device=RenderSystem.getDevice();
        if(view==null){
            int usage=GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_TEXTURE_BINDING;
            color=device.createTexture(()->"Water bed color and height",usage,GpuFormat.RGBA16_FLOAT,SIDE,SIDE,1,1);
            footprint=device.createTexture(()->"Water footprint",usage,GpuFormat.R32_FLOAT,SIDE,SIDE,1,1);
            depth=device.createTexture(()->"Water bed depth",GpuTexture.USAGE_RENDER_ATTACHMENT,GpuFormat.D32_FLOAT,SIDE,SIDE,1,1);
            view=device.createTextureView(color);depthView=device.createTextureView(depth);
            footprintView=device.createTextureView(footprint);
        }
        OffscreenTerrain.waterBedSections(x,y,z,sections);
        int bytes=Math.max(256,sections.size()*256);
        if(data.capacity()<bytes)data=ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        data.clear();
        for(int i=0;i<sections.size();i++){
            var p=sections.get(i).getRenderOrigin();data.position(i*256);
            data.putFloat(p.getX()-x).putFloat(p.getY()-y).putFloat(p.getZ()-z).putFloat(0);
        }
        data.limit(bytes).position(0);
        var encoder=device.createCommandEncoder();var offsets=encoder.transientMemory().uploadGpu(data,256,GpuBuffer.USAGE_UNIFORM);
        var client=Minecraft.getInstance();var sampler=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        try(var pass=encoder.createRenderPass(()->"Water footprint",footprintView,Optional.of(new Vector4f()),depthView,OptionalDouble.of(0))){
            pass.setPipeline(FOOTPRINT);pass.setUniform("LiquidFrame",frame);drawBoundary.accept(pass);
        }
        try(var pass=encoder.createRenderPass(()->"Submerged terrain map",view,Optional.of(new Vector4f()),depthView,OptionalDouble.of(0))){
            pass.setPipeline(PIPELINE);
            pass.bindTexture("AtlasSampler",client.getTextureManager().getTexture(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS).getTextureView(),sampler);
            pass.bindTexture("LightSampler",client.gameRenderer.lightmap(),sampler);
            pass.bindTexture("FootprintSampler",footprintView,sampler);
            for(int i=0;i<sections.size();i++){
                var mesh=sections.get(i).getSectionMesh();pass.setUniform("BedSection",offsets.slice(i*256L,16));
                for(var layer:LAYERS){
                    var draw=mesh.getSectionDraw(layer);if(draw==null||draw.indexCount()==0)continue;
                    var buffers=dispatcher.getRenderSectionSlice(mesh,layer);if(buffers==null)continue;
                    pass.setVertexBuffer(0,buffers.vertexBuffer().slice(buffers.vertexBufferOffset(),buffers.vertexBuffer().size()-buffers.vertexBufferOffset()));
                    if(draw.hasCustomIndexBuffer()){
                        if(buffers.indexBuffer()==null)continue;
                        pass.setIndexBuffer(buffers.indexBuffer(),draw.indexType());
                        pass.drawIndexed(draw.indexCount(),1,(int)(buffers.indexBufferOffset()/draw.indexType().bytes),0,0);
                    }else{
                        var indices=RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
                        pass.setIndexBuffer(indices.getBuffer(draw.indexCount()),indices.type());pass.drawIndexed(draw.indexCount(),1,0,0,0);
                    }
                }
            }
        }finally{sections.clear();}
    }
    public void close(){
        if(view!=null){view.close();depthView.close();footprintView.close();color.close();depth.close();footprint.close();view=null;}
        sections.clear();
    }
}
