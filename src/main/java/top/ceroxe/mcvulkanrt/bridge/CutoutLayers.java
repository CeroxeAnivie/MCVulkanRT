package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.shaders.PrecompiledDisplayShaders;
import static org.lwjgl.opengl.GL45C.*;

/** Current-frame partial coverage, independent of the lighting grid. */
final class CutoutLayers {
    private static StorageBinding heads=new StorageBinding(4),nodes=new StorageBinding(5),spill=new StorageBinding(7);
    static final int SPILL_WORDS=6;
    private static final int NODE_BYTES=24, TILE=16, SPILL_BYTES=SPILL_WORDS*Integer.BYTES;
    private static final boolean TRACE=Boolean.getBoolean("mcvulkanrt.traceCutoutLayers");
    private static final int[] size=new int[2];
    private static int generic,tiles,bankCount;
    private static boolean writing,pending,spillDirty;
    private static RenderPipeline recovery,owners;
    private static GlTexture depthSource;
    private static GpuTexture solidDepth;
    private static GpuTextureView solidView;
    private static org.lwjgl.opengl.GLCapabilities checkedContext;
    private static boolean supportsInterlock;
    private static final java.util.Set<String> reported=new java.util.HashSet<>();

    private static void trace(String reason,GpuTextureView target,GpuTextureView depth){
        if(TRACE && reported.add(reason))MCVulkanRTClient.LOG.info("CUTOUT_LAYERS reason={} target={}x{} depth={} {}x{}",
                reason,target.getWidth(0),target.getHeight(0),depth.texture().getFormat(),depth.getWidth(0),depth.getHeight(0));
    }

    private static boolean canWriteLayers(org.lwjgl.opengl.GLCapabilities caps){
        if(caps==checkedContext)return supportsInterlock;
        boolean barrier=caps.OpenGL45 || caps.GL_ARB_texture_barrier;
        boolean dsa=caps.OpenGL45 || caps.GL_ARB_direct_state_access;
        boolean storage=caps.OpenGL43 || caps.GL_ARB_shader_storage_buffer_object;
        var shader=PrecompiledDisplayShaders.cutoutSupport(caps);
        String reason=shader.rejection();
        if(reason==null){
            if(!barrier)reason="no texture barrier";
            else if(!dsa)reason="no direct state access";
            else if(caps.glCopyImageSubData==0)reason="no copy image";
            else if(!storage || caps.glMemoryBarrier==0)reason="no shader storage or memory barrier";
            else if(glGetInteger(GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS)<8 || glGetInteger(GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS)<1
                    || glGetInteger(GL_MAX_FRAGMENT_SHADER_STORAGE_BLOCKS)<3)reason="insufficient shader storage bindings";
        }
        supportsInterlock=reason==null;
        checkedContext=caps;
        if(TRACE)MCVulkanRTClient.LOG.info("CUTOUT_CAPS gl={} glsl={} arbInterlock={} glSpirv={} spvInterlock={} barrier={} dsa={} ssbo={} copyImage={} supported={} reason={}",
                glGetString(GL_VERSION),shader.glslVersion(),caps.GL_ARB_fragment_shader_interlock,caps.OpenGL46||caps.GL_ARB_gl_spirv,
                shader.spirvInterlock(),barrier,dsa,storage,caps.glCopyImageSubData!=0,supportsInterlock,
                reason!=null?reason:shader.spirvInterlock()?"SPIR-V":"SPIRV-Cross GLSL 450");
        return supportsInterlock;
    }

    static void begin(GpuTextureView target,GpuTextureView depth){
        end();pending=false;
        if(!(target.texture() instanceof GlTexture)){trace("non-GL target",target,depth);return;}
        if(!ShadowPresenter.SUPPORTS_RECEIVER){trace("receiver disabled",target,depth);return;}
        if(!TerrainBridge.writesDiffuseReceiver()){trace("no receiver this frame",target,depth);return;}
        var caps=org.lwjgl.opengl.GL.getCapabilities();
        if(!canWriteLayers(caps))return;
        int w=target.getWidth(0),h=target.getHeight(0);
        if(!(depth.texture() instanceof GlTexture source) || source.getFormat()!=GpuFormat.D32_FLOAT
                || source.getWidth(0)!=w || source.getHeight(0)!=h){trace("incompatible depth",target,depth);return;}
        if(w!=size[0] || h!=size[1]){
            long pixels=(long)w*h;
            long limit=glGetInteger64(GL_MAX_SHADER_STORAGE_BLOCK_SIZE);
            long storage=NODE_BYTES*Math.min(Math.min(limit,192L<<20)/NODE_BYTES,pixels*2);
            int count=Math.ceilDiv(w,TILE)*Math.ceilDiv(h,TILE);
            // Interleave across the image, not a fixed budget per tile. Keep
            // a full tile's average allocation in even the smallest subpool.
            int banks=Integer.highestOneBit((int)Math.min(TILE*TILE,storage/(NODE_BYTES*2*TILE*TILE)));
            long headerBytes=(pixels+count+4+(banks>1?banks:0))*4;
            if(headerBytes>limit || storage<NODE_BYTES || pixels*SPILL_BYTES>limit){trace("SSBO size limit",target,depth);return;}
            var nextHeads=new StorageBinding(4);var nextNodes=new StorageBinding(5);var nextSpill=new StorageBinding(7);
            GpuTexture nextDepth=null;GpuTextureView nextView=null;
            try{
                if(!nextHeads.allocate(headerBytes)||!nextNodes.allocate(storage)||!nextSpill.allocate(pixels*SPILL_BYTES)){
                    trace("SSBO allocation failed",target,depth);return;
                }
                var device=RenderSystem.getDevice();
                nextDepth=device.createTexture(()->"MCVulkanRT solid visibility",GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,
                        GpuFormat.D32_FLOAT,w,h,1,1);
                nextView=device.createTextureView(nextDepth);
                heads.close();nodes.close();spill.close();releaseDepth();
                heads=nextHeads;nodes=nextNodes;spill=nextSpill;solidDepth=nextDepth;solidView=nextView;
                nextHeads=nextNodes=nextSpill=null;nextDepth=null;nextView=null;
                spillDirty=true;tiles=count;bankCount=banks>1?banks:0;size[0]=w;size[1]=h;
            }finally{
                if(nextView!=null)nextView.close();if(nextDepth!=null)nextDepth.close();
                if(nextHeads!=null)nextHeads.close();if(nextNodes!=null)nextNodes.close();if(nextSpill!=null)nextSpill.close();
            }
        }else if(solidView==null){trace("missing solid depth snapshot",target,depth);return;}
        depthSource=source;
        glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
        // An abandoned frame may be followed by a non-participating pass.
        // Do not forget its records until they have actually been cleared.
        if(spillDirty)glClearNamedBufferData(spill.id(),GL_R32UI,GL_RED_INTEGER,GL_UNSIGNED_INT,(java.nio.ByteBuffer)null);
        glClearNamedBufferData(heads.id(),GL_R32UI,GL_RED_INTEGER,GL_UNSIGNED_INT,(java.nio.ByteBuffer)null);
        glNamedBufferSubData(heads.id(),0,size);
        bind();writing=spillDirty=true;
        trace("writing",target,depth);
    }
    static boolean writing(){return writing;}
    // renderGroup submits SOLID before CUTOUT in the same render pass. Never
    // sample its live attachment while full-coverage fragments still write it.
    static void bindSolidDepth(RenderPass pass){
        glCopyImageSubData(depthSource.glId(),GL_TEXTURE_2D,0,0,0,0,
                ((GlTexture)solidDepth).glId(),GL_TEXTURE_2D,0,0,0,0,size[0],size[1],1);
        pass.bindTexture("DepthSampler",solidView,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
    }
    private static void releaseDepth(){
        if(solidView!=null){solidView.close();solidView=null;}
        if(solidDepth!=null){solidDepth.close();solidDepth=null;}
    }
    static void end(){
        if(!writing)return;
        glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
        release();depthSource=null;writing=false;pending=true;
        if(TRACE && WorldFrameCapture.requested()){
            int[] stats=new int[4];
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
            glGetNamedBufferSubData(heads.id(),0,stats);
            long nodesUsed=Integer.toUnsignedLong(stats[2]);
            if(bankCount!=0){
                int[] counters=new int[bankCount];
                long offset=(4L+(long)size[0]*size[1]+tiles)*Integer.BYTES;
                glGetNamedBufferSubData(heads.id(),offset,counters);
                nodesUsed=0;
                for(int value:counters)nodesUsed+=Integer.toUnsignedLong(value);
            }
            MCVulkanRTClient.LOG.info("CUTOUT_FRAME {}x{} nodes={} overflow={}",stats[0],stats[1],nodesUsed,Integer.toUnsignedLong(stats[3]));
        }
    }
    static RenderPipeline.Builder targets(RenderPipeline.Builder builder){
        return builder.withShaderDefine("CUTOUT_LAYERS")
                .withDepthStencilState(new DepthStencilState(CompareOp.ALWAYS_PASS,true))
                .withColorTargetState(1,new ColorTargetState(Optional.empty(),GpuFormat.RGBA8_UNORM,ColorTargetState.WRITE_ALL))
                .withColorTargetState(2,new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL));
    }
    static void draw(RenderPass pass){
        bind();
        try{pass.draw(6*tiles,1,0,0);}
        finally{release();}
    }
    // Lighting can read witnesses in other pixels (including outside an active
    // tile). Keep the opaque depth and motion immutable until all lamps resolve.
    static void publishOwners(com.mojang.blaze3d.systems.CommandEncoder encoder,GpuTextureView depth){
        glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
        if(owners==null)owners=RenderPipeline.builder().withShaderDefine("CUTOUT_LAYERS")
                .withLocation(Identifier.fromNamespaceAndPath("mcvulkanrt","pipeline/cutout_owner"))
                .withVertexShader(Identifier.fromNamespaceAndPath("mcvulkanrt","core/cutout_tiles"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("mcvulkanrt","core/cutout_owner"))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
                .withDepthStencilState(new DepthStencilState(CompareOp.ALWAYS_PASS,true))
                .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA8_UNORM,ColorTargetState.WRITE_ALL))
                .withColorTargetState(1,new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL)).build();
        var descriptor=RenderPassDescriptor.create(()->"Publish cutout surface ownership")
                .withColorAttachment(TerrainDiffuseReceiver.current()).withColorAttachment(TerrainDiffuseReceiver.motion()).withDepthAttachment(depth);
        try(var pass=encoder.createRenderPass(descriptor.withRenderArea(new RenderPass.RenderArea(0,0,size[0],size[1])))){
            pass.setPipeline(owners);
            draw(pass);
        }
        pending=spillDirty=false;
    }
    static void recover(){
        if(!pending)return;
        var target=Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if(!pending(target.width,target.height) || TerrainDiffuseReceiver.current()==null)return;
        if(recovery==null)recovery=targets(RenderPipeline.builder())
                .withLocation(Identifier.fromNamespaceAndPath("mcvulkanrt","pipeline/cutout_recover"))
                .withVertexShader(Identifier.fromNamespaceAndPath("mcvulkanrt","core/cutout_tiles"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("mcvulkanrt","core/cutout_recover"))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
                .withBindGroupLayout(BindGroupLayout.builder().withSampler("NativeSampler").withSampler("DepthSampler")
                        .withSampler("ReceiverMaterialSampler").withSampler("ReceiverMotionSampler").build())
                .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA8_UNORM,ColorTargetState.WRITE_COLOR)).build();
        var descriptor=RenderPassDescriptor.create(()->"Resolve cutout coverage without a light frame")
                .withColorAttachment(target.getColorTextureView()).withColorAttachment(TerrainDiffuseReceiver.current())
                .withColorAttachment(TerrainDiffuseReceiver.motion()).withDepthAttachment(target.getDepthTextureView());
        ShadowPresenter.nativeColorBarrier();
        try(var pass=RenderSystem.getDevice().createCommandEncoder().createRenderPass(descriptor.withRenderArea(new RenderPass.RenderArea(0,0,size[0],size[1])))){
            pass.setPipeline(recovery);
            var nearest=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.bindTexture("NativeSampler",target.getColorTextureView(),nearest);
            pass.bindTexture("DepthSampler",target.getDepthTextureView(),nearest);
            pass.bindTexture("ReceiverMaterialSampler",TerrainDiffuseReceiver.current(),nearest);
            pass.bindTexture("ReceiverMotionSampler",TerrainDiffuseReceiver.motion(),nearest);
            draw(pass);
        }
        pending=spillDirty=false;
    }
    static boolean pending(int w,int h){return pending&&size[0]==w&&size[1]==h;}
    private static void bind(){
        generic=glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        heads.bind();nodes.bind();spill.bind();
    }
    private static void release(){heads.restore();nodes.restore();spill.restore();glBindBuffer(GL_SHADER_STORAGE_BUFFER,generic);}
    static void close(){
        end();releaseDepth();heads.close();nodes.close();spill.close();depthSource=null;
        checkedContext=null;supportsInterlock=false;
        reported.clear();
        size[0]=size[1]=0;tiles=bankCount=generic=0;writing=pending=spillDirty=false;
    }
}
