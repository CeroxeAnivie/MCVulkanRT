package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.OptionalDouble;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.*;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.LightLayer;
import org.joml.Matrix4d;
import org.joml.Vector4f;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.rt.renderer.api.Rgb;

/** Retained native boundaries, exact straight-ray absorption and bounded screen-space surface optics. */
public final class LiquidMedia {
    static final VertexFormat FORMAT=VertexFormat.builder(0).addAttribute("Position",GpuFormat.RGB32_FLOAT)
            .addAttribute("Extinction",GpuFormat.RGB32_FLOAT).addAttribute("UV0",GpuFormat.RG32_FLOAT)
            .addAttribute("Color",GpuFormat.RGBA8_UNORM).addAttribute("Light",GpuFormat.R32_UINT)
            .addAttribute("Optics",GpuFormat.RGBA32_FLOAT).addAttribute("VolumePosition",GpuFormat.RGB32_FLOAT).addAttribute("SurfaceSlope",GpuFormat.RG32_FLOAT).build();
    static final BindGroupLayout FRAME=BindGroupLayout.builder().withUniform("LiquidFrame",UniformType.UNIFORM_BUFFER).build();
    private static final int SECTION_BYTES = 160;
    // For T = exp(-sigma * d), scaling sigma by 1/1.2 moves every threshold to 1.2 * d.
    private static final float EXTINCTION_SCALE = 1f / 1.2f;
    // 96 std140 records fit the minimum 16 KiB uniform block and align to 256 bytes.
    private static final int BATCH_SECTIONS = 96;
    private static final int BATCH_BYTES = BATCH_SECTIONS * SECTION_BYTES;
    private static final RenderPipeline BOUNDARY = boundary(false), BATCH_BOUNDARY = boundary(true);
    private static RenderPipeline boundary(boolean batched) {
        var builder = RenderPipeline.builder().withLocation(id(batched ? "pipeline/liquid_boundary_batch" : "pipeline/liquid_boundary"))
            .withVertexShader(id("core/liquid_boundary")).withFragmentShader(id("core/liquid_boundary"))
            .withVertexBinding(0,FORMAT).withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
            .withBindGroupLayout(FRAME)
            .withBindGroupLayout(BindGroupLayout.builder().withUniform("LiquidSection",UniformType.UNIFORM_BUFFER).withSampler("DepthSampler").build())
            .withColorTargetState(new ColorTargetState(Optional.of(BlendFunction.ADDITIVE),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL));
        if (batched) builder.withShaderDefine("BATCH_SECTIONS", BATCH_SECTIONS);
        return builder.build();
    }
    private static final RenderPipeline INTERIOR=RenderPipeline.builder().withLocation(id("pipeline/liquid_interior"))
            .withVertexShader(id("core/screenquad")).withFragmentShader(id("core/liquid_interior"))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).withBindGroupLayout(FRAME)
            .withBindGroupLayout(BindGroupLayout.builder().withSampler("DepthSampler").build())
            .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL)).build();
    private static final RenderPipeline COMPOSITE=RenderPipeline.builder().withLocation(id("pipeline/liquid_composite"))
            .withVertexShader(id("core/screenquad")).withFragmentShader(id("core/liquid_composite"))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).withBindGroupLayout(FRAME)
            .withBindGroupLayout(BindGroupLayout.builder().withSampler("NativeSampler").withSampler("OpticalDepthSampler").withSampler("LightSampler").build())
            .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA8_UNORM,ColorTargetState.WRITE_COLOR)).build();
    private static final RenderPipeline SURFACE = surface(false, false), IMMERSED_SURFACE = surface(true, false);
    private static final RenderPipeline BATCH_SURFACE = surface(false, true), BATCH_IMMERSED_SURFACE = surface(true, true);
    private static RenderPipeline surface(boolean immersed, boolean batched) {
        var name = immersed ? "pipeline/liquid_surface_immersed" : "pipeline/liquid_surface";
        var builder = RenderPipeline.builder().withLocation(id(batched ? name + "_batch" : name))
            .withVertexShader(id("core/liquid_boundary")).withFragmentShader(id("core/liquid_surface")).withShaderDefine("SURFACE_PASS")
            .withVertexBinding(0,FORMAT).withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
            .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL,immersed))
            .withBindGroupLayout(FRAME)
            .withBindGroupLayout(BindGroupLayout.builder().withUniform("LiquidSection",UniformType.UNIFORM_BUFFER)
                .withUniform("Globals",UniformType.UNIFORM_BUFFER).withUniform("Projection",UniformType.UNIFORM_BUFFER)
                .withSampler("DepthSampler").withSampler("SceneSampler").withSampler("NativeSampler").withSampler("OpticalDepthSampler").withSampler("LightSampler").build())
            .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA8_UNORM,ColorTargetState.WRITE_COLOR));
        if (batched) builder.withShaderDefine("BATCH_SECTIONS", BATCH_SECTIONS);
        return builder.build();
    }
    private static final LiquidVertexArena ARENA = new LiquidVertexArena();
    private static final IntBuffer FIRST_VERTICES = ByteBuffer.allocateDirect(BATCH_SECTIONS * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
    private static final IntBuffer VERTEX_COUNTS = ByteBuffer.allocateDirect(BATCH_SECTIONS * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
    private static boolean batchSections;
    private static final IdentityHashMap<LiquidMesh,Cached> GPU=new IdentityHashMap<>();
    private static final ArrayList<Draw> SELECTED=new ArrayList<>();
    private static int selected;
    private static boolean selectedEmissive;
    private static final Vector4f ZERO_OPTICAL=new Vector4f();
    private static final ByteBuffer FRAME_DATA=ByteBuffer.allocateDirect(256).order(ByteOrder.nativeOrder());
    private static ByteBuffer sectionData=ByteBuffer.allocateDirect(256*64).order(ByteOrder.nativeOrder());
    private static final Matrix4d transform=new Matrix4d();
    private static final org.joml.Matrix4f terrainView=new org.joml.Matrix4f();
    private static GpuBufferSlice terrainProjection;
    public static void terrainView(org.joml.Matrix4fc view){terrainView.set(view);}
    private static GpuTexture optical,sceneColor,nativeColor,sceneDepth;
    private static GpuTexture surfaceDepth;
    private static GpuTextureView surfaceDepthView;
    private static GpuTextureView opticalView,sceneView,nativeView,depthView;
    private static CameraRenderState state;
    private static CameraFrame camera;
    private static Object level;
    private static long frame,lastEffect;
    private static boolean prepared,liquidFog,worldFrame;
    private static int replacedFog;
    private static float fogEnd=96;
    private static final Vector4f sourceColor=new Vector4f();
    // A negative index keeps native fog colors that already include lighting.
    private static int waterHazeLightIndex = -1;
    private static LiquidOptics.Profile interior;
    private static float density=1;
    private static GpuBufferSlice uniform,sections;
    private static boolean reported,dryVerified;
    private static long compositedFrames;
    private static int visitedSections,availableVertices;
    private static final long EPOCH=System.nanoTime();
    private static final class Draw { int firstVertex;LiquidMesh mesh;int x,y,z;Cached gpu;}
    private static final class Cached {final GpuBuffer buffer;long touched;Cached(GpuBuffer buffer){this.buffer=buffer;}}
    private LiquidMedia(){}
    private static Identifier id(String name){return Identifier.fromNamespaceAndPath("mcvulkanrt",name);}
    public static boolean enabled(){return !Boolean.getBoolean("mcvulkanrt.disableLiquidMedia")&&!Boolean.getBoolean("mcvulkanrt.disabled");}
    public static long compositedFrames(){return compositedFrames;}
    public static boolean dryIdentityVerified(){return dryVerified;}
    public static int selectedSections(){return selected;}
    public static String diagnostics(){return "visited="+visitedSections+" availableVertices="+availableVertices+" cached="+GPU.size();}
    public static boolean submerged(){return interior!=null;}
    public static String profile(){return interior==null?"air":interior.emissive()?"lava":"water";}

    public static void replaceFog(FogData fog,Camera view,ClientLevel world,float distance){
        replacedFog=0;
        if(!enabled())return;
        var pos=BlockPos.containing(view.position());
        var fluid=world.getFluidState(pos);var p=LiquidOptics.profile(fluid);
        if(p==null||view.position().y>=pos.getY()+fluid.getHeight(world,pos))return;
        sourceColor.set(fog.color);fogEnd=Math.max(1,fog.environmentalEnd);replacedFog=1;
        fog.environmentalStart=Float.MAX_VALUE;fog.environmentalEnd=Float.MAX_VALUE;
        fog.skyEnd=Float.MAX_VALUE;fog.cloudEnd=Float.MAX_VALUE;
    }
    public static void begin(CameraRenderState current){
        var world=Minecraft.getInstance().level;
        if(world!=level){close();level=world;}
        state=current;frame++;worldFrame=true;prepared=false;camera=null;uniform=null;liquidFog=replacedFog!=0;replacedFog=0;
        interior=null;density=1;waterHazeLightIndex=-1;
        if(world!=null&&enabled()){
            var pos=BlockPos.containing(current.pos);var f=world.getFluidState(pos);
            if(!f.isEmpty()&&current.pos.y<pos.getY()+f.getHeight(world,pos))interior=LiquidOptics.at(f,world,pos);
            if(interior!=null&&liquidFog)density=Math.clamp((interior.emissive()?1:96)/fogEnd,.025f,4f);
            else sourceColor.set(0,0,0,1);
            if(interior!=null&&LiquidOptics.profile(f)==LiquidOptics.WATER){
                // Water extinction already includes turbidity. Vanilla temporarily shortens
                // fog range on entry; multiplying by its reciprocal blackens the same water twice.
                density=1;
                waterHazeLightIndex = world.getBrightness(LightLayer.SKY, pos) * 16
                        + world.getBrightness(LightLayer.BLOCK, pos);
                setWaterHaze(interior.medium().absorption().blue());
            }
        }
        // Reclaim on dry frames too. No retained world/mesh references after expiry.
        if((frame&63)==0){
            var it=GPU.values().iterator();while(it.hasNext()){var entry=it.next();if(frame-entry.touched>180){entry.buffer.close();it.remove();}}
            ARENA.expire(frame);
            if(optical!=null&&frame-lastEffect>180)closeTargets();
        }
    }
    private static void setWaterHaze(float blueExtinction){
        // Same material transitions as the surface, with darker colors for the distant haze.
        float inland=smoothUnit((blueExtinction-.043f)/(.079f-.043f));
        float silt=smoothUnit((blueExtinction-.086f)/(.148f-.086f));
        sourceColor.set(
                lerp(lerp(.075f,.092f,inland),.28f,silt),
                lerp(lerp(.40f,.22f,inland),.31f,silt),
                lerp(lerp(.37f,.47f,inland),.14f,silt),1);
    }
    private static float smoothUnit(float x){x=Math.clamp(x,0f,1f);return x*x*(3f-2f*x);}
    private static float lerp(float a,float b,float t){return a+(b-a)*t;}
    public static void beginSelection(){for(int i=0;i<selected;i++){var d=SELECTED.get(i);d.mesh=null;d.gpu=null;}selected=0;selectedEmissive=false;visitedSections=availableVertices=0;}
    public static void select(RenderSection section,SectionMesh mesh){
        visitedSections++;
        if(!enabled()||!(mesh instanceof LiquidMesh.Owner owner))return;
        var liquid=owner.mcvulkanrt$liquid();availableVertices+=liquid.vertexCount();if(liquid.vertexCount()==0)return;
        if(selected==SELECTED.size())SELECTED.add(new Draw());
        selectedEmissive|=liquid.hasEmissive();
        var d=SELECTED.get(selected++);var p=section.getRenderOrigin();d.mesh=liquid;d.x=p.getX();d.y=p.getY();d.z=p.getZ();
    }
    public static void prepare(CameraFrame current){camera=current;}
    public static void camera(CameraFrame current){camera=current;}
    /** Absorb opaque light before native translucent textures, particles and surfaces are drawn. */
    public static void beforeTranslucent(){
        if(!worldFrame||prepared||camera==null||state==null||!enabled())return;
        if(selected==0&&interior==null){if(Boolean.getBoolean("mcvulkanrt.checkLiquidDryIdentity")){dryVerified=true;MCVulkanRTClient.LOG.info("LIQUID_DRY_IDENTITY: no liquid selected, no render pass or color write");}return;}
        var target=Minecraft.getInstance().gameRenderer.mainRenderTarget();if(target.getDepthTextureView()==null)return;
        ensureTarget(target.width,target.height,target.getDepthTexture().getFormat());lastEffect=frame;
        var encoder=RenderSystem.getDevice().createCommandEncoder();
        encoder.copyTextureToTexture(target.getColorTexture(),sceneColor,0,0,0,0,0,target.width,target.height);
        // Reflective mapping can minify far more than the direct view. A retained
        // color pyramid prevents screen-space reflections from aliasing its texels.
        if(selected>0&&!Boolean.getBoolean("mcvulkanrt.disableLiquidSurface")&&sceneColor instanceof com.mojang.blaze3d.opengl.GlTexture texture){
            org.lwjgl.opengl.GL45.glTextureParameteri(texture.glId(),org.lwjgl.opengl.GL12.GL_TEXTURE_MAX_LEVEL,sceneColor.getMipLevels()-1);
            org.lwjgl.opengl.GL45.glGenerateTextureMipmap(texture.glId());
        }
        encoder.copyTextureToTexture(target.getDepthTexture(),sceneDepth,0,0,0,0,0,target.width,target.height);
        var cameraWorld=matrix(camera.cameraToWorld());
        var clipFromWorld=new Matrix4d().m22(-1).m32(1).mul(matrix(camera.projection()))
                .mul(new Matrix4d(cameraWorld).invert().translate(state.pos.x,state.pos.y,state.pos.z));
        FRAME_DATA.clear();putMatrix(FRAME_DATA,new Matrix4d(clipFromWorld).invert());putMatrix(FRAME_DATA,clipFromWorld);
        FRAME_DATA.putFloat((float)(cameraWorld.m30()-state.pos.x)).putFloat((float)(cameraWorld.m31()-state.pos.y)).putFloat((float)(cameraWorld.m32()-state.pos.z)).putFloat(0);
        var sigma=interior==null?Rgb.ZERO:interior.medium().absorption();
        FRAME_DATA.putFloat(sigma.red()).putFloat(sigma.green()).putFloat(sigma.blue()).putFloat(interior==null?0:interior.medium().indexOfRefraction());
        FRAME_DATA.putFloat(interior!=null?sourceColor.x:0).putFloat(interior!=null?sourceColor.y:0).putFloat(interior!=null?sourceColor.z:0).putFloat(waterHazeLightIndex);
        FRAME_DATA.putFloat(Math.max(32,state.depthFar)).putFloat(density*EXTINCTION_SCALE).putFloat(Boolean.getBoolean("mcvulkanrt.liquidFreezeTime")?0:(float)(((System.nanoTime()-EPOCH)*1e-9)%4096)).putFloat(Boolean.getBoolean("mcvulkanrt.liquidShowNormals")?2:liquidFog?1:0);
        var env=TerrainBridge.environment();
        FRAME_DATA.putFloat(env.skyRed()).putFloat(env.skyGreen()).putFloat(env.skyBlue()).putFloat(MinecraftLighting.skyFactor());
        FRAME_DATA.putFloat(-env.sunDirectionX()).putFloat(-env.sunDirectionY()).putFloat(-env.sunDirectionZ()).putFloat(env.sunIntensity());
        FRAME_DATA.putFloat(env.sunRed()).putFloat(env.sunGreen()).putFloat(env.sunBlue()).putFloat(0);
        FRAME_DATA.putFloat((float)(state.pos.x%4096)).putFloat((float)(state.pos.y%4096)).putFloat((float)(state.pos.z%4096)).putFloat(0);
        FRAME_DATA.flip();
        uniform=encoder.transientMemory().uploadGpu(FRAME_DATA,256,GpuBuffer.USAGE_UNIFORM);
        var sampler=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        if(interior!=null)try(var pass=encoder.createRenderPass(()->"MCVulkanRT liquid interior",opticalView,Optional.empty())){
            pass.setPipeline(INTERIOR);pass.setUniform("LiquidFrame",uniform);pass.bindTexture("DepthSampler",depthView,sampler);pass.draw(3,1,0,0);
        }
        batchSections = target.getColorTexture() instanceof com.mojang.blaze3d.opengl.GlTexture
                && org.lwjgl.opengl.GL.getCapabilities().GL_ARB_shader_draw_parameters
                && !Boolean.getBoolean("mcvulkanrt.disableLiquidBatching");
        int stride = batchSections ? SECTION_BYTES : 256;
        int sectionBytes = batchSections ? Math.ceilDiv(selected, BATCH_SECTIONS) * BATCH_BYTES : selected * stride;
        if(sectionData.capacity()<sectionBytes)sectionData=ByteBuffer.allocateDirect(Integer.highestOneBit(sectionBytes-1)<<1).order(ByteOrder.nativeOrder());
        sectionData.clear();
        for(int i=0;i<selected;i++){
            var d = SELECTED.get(i);
            if (batchSections) d.firstVertex = ARENA.use(encoder, d.mesh, frame);
            else d.gpu = retainedMesh(d.mesh);
            sectionData.position(i * stride);putMatrix(sectionData,transform.set(clipFromWorld).translate(d.x-state.pos.x,d.y-state.pos.y,d.z-state.pos.z));
            sectionData.putFloat((float)(d.x-state.pos.x)).putFloat((float)(d.y-state.pos.y)).putFloat((float)(d.z-state.pos.z)).putFloat(0);
            terrainView.get(sectionData.position(),sectionData);sectionData.position(sectionData.position()+64);
            sectionData.putInt(d.x).putInt(d.y).putInt(d.z).putInt(0);
        }
        if(selected>0){
            terrainProjection=RenderSystem.getProjectionMatrixBuffer();
            sectionData.limit(sectionBytes).position(0);sections=encoder.transientMemory().uploadGpu(sectionData,256,GpuBuffer.USAGE_UNIFORM);
            try(var pass=encoder.createRenderPass(()->"MCVulkanRT analytical liquid boundaries",opticalView,interior==null?Optional.of(ZERO_OPTICAL):Optional.empty())){
                pass.setPipeline(batchSections ? BATCH_BOUNDARY : BOUNDARY);pass.setUniform("LiquidFrame",uniform);pass.bindTexture("DepthSampler",depthView,sampler);
                drawSections(pass);
            }
        }
        try(var pass=encoder.createRenderPass(()->"MCVulkanRT liquid absorption",target.getColorTextureView(),Optional.empty())){
            pass.setPipeline(COMPOSITE);pass.setUniform("LiquidFrame",uniform);pass.bindTexture("NativeSampler",sceneView,sampler);pass.bindTexture("OpticalDepthSampler",opticalView,sampler);
            pass.bindTexture("LightSampler",Minecraft.getInstance().gameRenderer.levelLightmap(),sampler);
            pass.draw(3,1,0,0);
        }
        if(Boolean.getBoolean("mcvulkanrt.checkLiquidDryIdentity")&&!dryVerified)verifyDry(target.getColorTexture(),target.width,target.height);
        prepared=true;
        if(!reported){reported=true;MCVulkanRTClient.LOG.info("LIQUID_MEDIA_READY: nativeBoundaries=true, analyticAbsorption=true, fresnel=true, refraction=true, boundedSSR=true, extraRtRays=0, volumeSteps=0, sections={}",selected);}
    }
    /** Only native visible liquid pixels receive surface optics; other translucent layers keep their depth. */
    public static void composite(){
        worldFrame=false;if(!prepared||uniform==null)return;
        var target=Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if(selected>0&&!Boolean.getBoolean("mcvulkanrt.disableLiquidSurface")){
            var encoder=RenderSystem.getDevice().createCommandEncoder();
            if(selectedEmissive){
                if(nativeColor==null){
                    nativeColor=RenderSystem.getDevice().createTexture(()->"MCVulkanRT liquid native surfaces",GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,GpuFormat.RGBA8_UNORM,target.width,target.height,1,1);
                    nativeView=RenderSystem.getDevice().createTextureView(nativeColor);
                }
                encoder.copyTextureToTexture(target.getColorTexture(),nativeColor,0,0,0,0,0,target.width,target.height);
            }
            boolean immersed=interior!=null&&!interior.emissive();
            if(surfaceDepth==null){var device=RenderSystem.getDevice();surfaceDepth=device.createTexture(()->"MCVulkanRT water interface visibility",GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_RENDER_ATTACHMENT,sceneDepth.getFormat(),target.width,target.height,1,1);surfaceDepthView=device.createTextureView(surfaceDepth);}
            // Above water, test against the opaque snapshot captured before vanilla
            // translucent water writes its own depth; otherwise tiny raster-depth
            // differences make the custom surface alternate with the vanilla one.
            var visibilityDepthView=target.getDepthTextureView();
            if(!immersed){
                encoder.copyTextureToTexture(sceneDepth,surfaceDepth,0,0,0,0,0,target.width,target.height);
                visibilityDepthView=surfaceDepthView;
            }
            try(var pass=encoder.createRenderPass(()->"MCVulkanRT liquid reflection and refraction",target.getColorTextureView(),Optional.empty(),visibilityDepthView,OptionalDouble.empty())){
                pass.setPipeline(batchSections ? (immersed ? BATCH_IMMERSED_SURFACE : BATCH_SURFACE) : (immersed ? IMMERSED_SURFACE : SURFACE));pass.setUniform("LiquidFrame",uniform);
                pass.setUniform("Globals",RenderSystem.getGlobalSettingsUniform());pass.setUniform("Projection",terrainProjection);
                var sampler=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
                pass.bindTexture("DepthSampler",depthView,sampler);pass.bindTexture("SceneSampler",sceneView,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR,true));
                pass.bindTexture("NativeSampler",selectedEmissive?nativeView:sceneView,sampler);pass.bindTexture("OpticalDepthSampler",opticalView,sampler);
                pass.bindTexture("LightSampler",Minecraft.getInstance().gameRenderer.levelLightmap(),sampler);
                drawSections(pass);
            }
        }
        compositedFrames++;prepared=false;
    }
    private static void verifyDry(GpuTexture output,int width,int height){
        if(!(output instanceof com.mojang.blaze3d.opengl.GlTexture out)||!(sceneColor instanceof com.mojang.blaze3d.opengl.GlTexture in)||!(optical instanceof com.mojang.blaze3d.opengl.GlTexture depth))return;
        int w=32,h=32,x=width/2-w/2,y=height/2-h/2;
        int rowLength=org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_PACK_ROW_LENGTH);
        org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_PACK_ROW_LENGTH,0);
        try(var stack=org.lwjgl.system.MemoryStack.stackPush()){
            var before=stack.malloc(w*h*4);var after=stack.malloc(w*h*4);var opticalData=stack.mallocFloat(w*h*4);
            org.lwjgl.opengl.GL45.glGetTextureSubImage(in.glId(),0,x,y,0,w,h,1,org.lwjgl.opengl.GL11.GL_RGBA,org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE,before);
            org.lwjgl.opengl.GL45.glGetTextureSubImage(out.glId(),0,x,y,0,w,h,1,org.lwjgl.opengl.GL11.GL_RGBA,org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE,after);
            org.lwjgl.opengl.GL45.glGetTextureSubImage(depth.glId(),0,x,y,0,w,h,1,org.lwjgl.opengl.GL11.GL_RGBA,org.lwjgl.opengl.GL11.GL_FLOAT,opticalData);
            for(int i=0;i<w*h;i++)for(int c=0;c<3;c++){
                if(Math.abs(opticalData.get(i*4+c))>1e-5)throw new AssertionError("Dry view contains liquid optical depth");
                if(before.get(i*4+c)!=after.get(i*4+c))throw new AssertionError("Dry pixel changed in the same frame");
            }
            dryVerified=true;MCVulkanRTClient.LOG.info("LIQUID_DRY_IDENTITY: sameFrame=true exactPixels={}",w*h);
        }finally{org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_PACK_ROW_LENGTH,rowLength);}
    }
    private static Cached retainedMesh(LiquidMesh mesh) {
        var cached = GPU.get(mesh);
        if (cached == null) {
            var data = org.lwjgl.system.MemoryUtil.memAlloc(mesh.vertices().length * Float.BYTES);
            try {
                data.asFloatBuffer().put(mesh.vertices());
                cached = new Cached(RenderSystem.getDevice().createBuffer(() -> "MCVulkanRT retained liquid boundary", GpuBuffer.USAGE_VERTEX, data));
            } finally {
                org.lwjgl.system.MemoryUtil.memFree(data);
            }
            GPU.put(mesh, cached);
        }
        cached.touched = frame;
        return cached;
    }

    private static void drawSections(com.mojang.blaze3d.systems.RenderPass pass) {
        if (!batchSections) {
            for (int i = 0; i < selected; i++) {
                var draw = SELECTED.get(i);
                pass.setUniform("LiquidSection", sections.slice(i * 256L, SECTION_BYTES));
                pass.setVertexBuffer(0, draw.gpu.buffer.slice());
                pass.draw(draw.mesh.vertexCount(), 1, 0, 0);
            }
            return;
        }
        pass.setVertexBuffer(0, ARENA.buffer().slice());
        for (int start = 0; start < selected; start += BATCH_SECTIONS) {
            int count = Math.min(BATCH_SECTIONS, selected - start);
            FIRST_VERTICES.clear();
            VERTEX_COUNTS.clear();
            for (int i = 0; i < count; i++) {
                var draw = SELECTED.get(start + i);
                FIRST_VERTICES.put(draw.firstVertex);
                VERTEX_COUNTS.put(draw.mesh.vertexCount());
            }
            pass.setUniform("LiquidSection", sections.slice((long) start * SECTION_BYTES, BATCH_BYTES));
            pass.multiDraw(FIRST_VERTICES.flip(), VERTEX_COUNTS.flip(), count);
        }
    }
    private static void ensureTarget(int width,int height,GpuFormat depthFormat){
        if(optical!=null&&(optical.getWidth(0)!=width||optical.getHeight(0)!=height||sceneDepth.getFormat()!=depthFormat))closeTargets();
        if(optical!=null)return;
        var device=RenderSystem.getDevice();
        optical=device.createTexture(()->"MCVulkanRT liquid optical depth",GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_TEXTURE_BINDING,GpuFormat.RGBA16_FLOAT,width,height,1,1);opticalView=device.createTextureView(optical);
        int usage=GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING;
        sceneColor=device.createTexture(()->"MCVulkanRT liquid opaque color",usage,GpuFormat.RGBA8_UNORM,width,height,1,Math.min(7,32-Integer.numberOfLeadingZeros(Math.max(width,height))));sceneView=device.createTextureView(sceneColor);
        sceneDepth=device.createTexture(()->"MCVulkanRT liquid scene depth",usage|GpuTexture.USAGE_COPY_SRC|GpuTexture.USAGE_RENDER_ATTACHMENT,depthFormat,width,height,1,1);depthView=device.createTextureView(sceneDepth);
    }
    private static Matrix4d matrix(double[] rows){var m=new Matrix4d();for(int r=0;r<4;r++)for(int c=0;c<4;c++)m.set(c,r,rows[r*4+c]);return m;}
    private static void putMatrix(ByteBuffer data,Matrix4d m){for(int c=0;c<4;c++)for(int r=0;r<4;r++)data.putFloat((float)m.get(c,r));}
    private static void closeTargets(){
        if(surfaceDepthView!=null)surfaceDepthView.close();if(surfaceDepth!=null)surfaceDepth.close();surfaceDepthView=null;surfaceDepth=null;
        if(opticalView!=null)opticalView.close();if(optical!=null)optical.close();if(sceneView!=null)sceneView.close();if(sceneColor!=null)sceneColor.close();
        if(nativeView!=null)nativeView.close();if(nativeColor!=null)nativeColor.close();if(depthView!=null)depthView.close();if(sceneDepth!=null)sceneDepth.close();
        opticalView=null;optical=null;sceneView=null;sceneColor=null;nativeView=null;nativeColor=null;depthView=null;sceneDepth=null;
    }
    public static void close(){ARENA.close();for(var cached:GPU.values())cached.buffer.close();GPU.clear();SELECTED.clear();selected=0;closeTargets();prepared=false;worldFrame=false;camera=null;uniform=null;sections=null;state=null;interior=null;reported=false;}
}
