package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** Captures the appearance of the exact raster receiver during the existing opaque draw. */
public final class TerrainDiffuseReceiver {
    static final boolean PBR_TRACE=Boolean.getBoolean("mcvulkanrt.tracePbrReceiver");
    private static final boolean GRASS_DIAGNOSTICS=PBR_TRACE||Boolean.getBoolean("mcvulkanrt.diagnoseGrassSurface");
    private static final GpuFormat TRACE_FORMAT=PBR_TRACE?GpuFormat.RGBA32_FLOAT:GpuFormat.RGBA16_FLOAT;
    private static final Identifier SHADER = id("core/terrain_diffuse_receiver");
    private static final GpuTexture[] grassDiagnostics=new GpuTexture[5];
    private static final GpuTextureView[] grassDiagnosticViews=new GpuTextureView[5];
    private static final RenderPipeline SOLID = variant(RenderPipelines.SOLID_TERRAIN, false, false,true), CUTOUT = variant(RenderPipelines.CUTOUT_TERRAIN, true, false,true);
    private static final RenderPipeline DRY = variant(RenderPipelines.SOLID_TERRAIN, false, true,true), FOLIAGE = variant(RenderPipelines.CUTOUT_TERRAIN, true, true,true);
    private static final RenderPipeline DRY_ONLY = variant(RenderPipelines.SOLID_TERRAIN, false, true,false), FOLIAGE_ONLY = variant(RenderPipelines.CUTOUT_TERRAIN, true, true,false);
    private static final RenderPipeline TRANSLUCENT_MAPPED=variant(RenderPipelines.TRANSLUCENT_TERRAIN,true,true,false);
    private static final RenderPipeline LAYERS=variant(RenderPipelines.CUTOUT_TERRAIN,true,false,true,true);
    private static final RenderPipeline DRY_LAYERS=variant(RenderPipelines.CUTOUT_TERRAIN,true,true,true,true);
    public static void precompileSteadyPipelines(){
        var device=RenderSystem.getDevice();
        device.precompilePipeline(SOLID);device.precompilePipeline(CUTOUT);
        device.precompilePipeline(DRY);device.precompilePipeline(FOLIAGE);
        device.precompilePipeline(DRY_ONLY);device.precompilePipeline(FOLIAGE_ONLY);
    }
    private static GpuTextureView detail;
    private static boolean detailLatched;
    private static TerrainWind.Frame wind=TerrainWind.Frame.STILL;
    private static final RainExposure rainExposure=new RainExposure();
    private static GpuBuffer rainColumns;
    private static final GpuBufferSlice[] drySurfaceFrames = new GpuBufferSlice[2];
    private static int nextDrySurfaceFrame;
    private static final java.nio.ByteBuffer sky=java.nio.ByteBuffer.allocateDirect(96).order(java.nio.ByteOrder.nativeOrder());
    private static GpuBufferSlice illumination;
    private static final Vector4fc CLEAR = new Vector4f();
    private static GpuTexture texture;
    private static GpuTextureView view, motionView, atlasPages,drawAtlas;
    private static GpuTextureView rasterDepth;
    private static boolean needsSpatialTags;
    private static GpuTexture motion;
    private static boolean active;
    private static boolean mineralReceiver;

    @Name("mcvulkanrt.DrySurfaceUpload") @StackTrace(false)
    static final class DrySurfaceUpload extends Event {
        long startNs, endNs;
        String operation;
        int slot = -1;
        boolean success;
    }

    private TerrainDiffuseReceiver() {}

    public static void beginFrame() { active = false; rasterDepth=null; mineralReceiver=false; detail=null; illumination=null; atlasPages=drawAtlas=null;
        detailLatched=false;wind=TerrainWind.Frame.STILL; }

    public static RenderPass beginOpaque(CommandEncoder encoder, Supplier<String> label, GpuTextureView color,
            Optional<Vector4fc> clear, GpuTextureView depth, OptionalDouble clearDepth, GpuTextureView atlasView) {
        int width = color.getWidth(0), height = color.getHeight(0);
        active=false;
        if(view==null || view.getWidth(0)!=width || view.getHeight(0)!=height)resizeTargets(width,height);
        drawAtlas=atlasView;
        // The optional near-field indirect pass has its own coarse lattice,
        // even when the direct signal is co-sited. It needs sprite ownership
        // only while it actually produces a contribution.
        needsSpatialTags=!TerrainBridge.alignedLightingGrid(width,height)
                ||(WorldAtmosphere.wantsTerrainAlbedo()&&WorldAtmosphere.needsLocalTransport());
        var blocks=BlockAtlas.get(net.minecraft.client.Minecraft.getInstance());
        atlasPages=TerrainBridge.writesDiffuseReceiver() && (needsSpatialTags||detail!=null||GRASS_DIAGNOSTICS)
                && atlasView.texture()==blocks.getTexture()?ReceiverAtlas.lookup(blocks):null;
        var descriptor=RenderPassDescriptor.create(label).withColorAttachment(color, clear)
                .withColorAttachment(view, Optional.of(CLEAR)).withColorAttachment(motionView, Optional.of(CLEAR));
        if(GRASS_DIAGNOSTICS)for(var diagnosticView:grassDiagnosticViews)descriptor=descriptor.withColorAttachment(diagnosticView,Optional.of(CLEAR));
        CutoutLayers.begin(color,depth);
        try {
            var pass=encoder.createRenderPass(descriptor.withDepthAttachment(depth, clearDepth)
                    .withRenderArea(new RenderPass.RenderArea(0, 0, width, height)));
            active=true;
            rasterDepth=depth;
            return pass;
        } catch(RuntimeException|Error failure){
            CutoutLayers.end();
            throw failure;
        }
    }

    private static void resizeTargets(int width,int height){
        int extras=GRASS_DIAGNOSTICS?grassDiagnostics.length:0;
        var textures=new GpuTexture[2+extras];
        var views=new GpuTextureView[textures.length];
        var device=RenderSystem.getDevice();
        try {
            for(int i=0;i<textures.length;i++){
                String name=i==0?"raster diffuse receiver":i==1?"receiver geometry":"receiver diagnostic "+(i-2);
                var format=i==0?GpuFormat.RGBA8_UNORM:i==1?GpuFormat.RGBA16_FLOAT:TRACE_FORMAT;
                int usage=GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_TEXTURE_BINDING;
                if(i>=2)usage|=GpuTexture.USAGE_COPY_SRC;
                textures[i]=device.createTexture(()->"MCVulkanRT "+name,usage,format,width,height,1,1);
                views[i]=device.createTextureView(textures[i]);
            }
        }catch(RuntimeException|Error failure){
            for(var v:views)if(v!=null)v.close();
            for(var t:textures)if(t!=null)t.close();
            throw failure;
        }
        releaseTarget();
        texture=textures[0];view=views[0];motion=textures[1];motionView=views[1];
        System.arraycopy(textures,2,grassDiagnostics,0,extras);
        System.arraycopy(views,2,grassDiagnosticViews,0,extras);
    }

    /** Selection and raster use exactly one detail/phase publication per world frame. */
    static void latchDetail() {
        if(detailLatched)return;
        detailLatched=true;
        boolean air=WorldAtmosphere.airView();
        boolean ores=top.ceroxe.mcvulkanrt.RenderSettings.ORE_GLOW.enabled() && WorldAtmosphere.dryMineralView();
        LabPbrAtlas.flush();
        boolean rendering=top.ceroxe.mcvulkanrt.RenderStatus.current().mode()==top.ceroxe.mcvulkanrt.RenderStatus.Mode.ACTIVE;
        detail=(air || ores || LabPbrAtlas.present()) && rendering ? DrySurfaceAtlas.ready():null;
        mineralReceiver = ores && detail != null;
        var weights=detail==null||!air?null:DrySurfaceAtlas.windWeights();
        if(detail!=null||rendering&&LabPbrAtlas.modelsPresent()){
            var mc=net.minecraft.client.Minecraft.getInstance();var level=mc.gameRenderer.gameRenderState().levelRenderState;
            var eye=level.cameraRenderState.pos;
            double ticks=level.gameTime+(double)mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
            double t=plantWindTime(ticks,Boolean.getBoolean("mcvulkanrt.freezePlantWind"));
            wind=new TerrainWind.Frame(weights,eye.x,eye.y,eye.z,(float)(t*.91%(2*Math.PI)),(float)(t*1.37%(2*Math.PI)));
        }
    }

    public static void prepareDetail(CommandEncoder encoder, GpuTextureView color) {
        latchDetail();
        boolean air=WorldAtmosphere.airView();
        boolean ores=top.ceroxe.mcvulkanrt.RenderSettings.ORE_GLOW.enabled() && WorldAtmosphere.dryMineralView();
        boolean rendering=top.ceroxe.mcvulkanrt.RenderStatus.current().mode()==top.ceroxe.mcvulkanrt.RenderStatus.Mode.ACTIVE;
        if(detail!=null||rendering&&LabPbrAtlas.modelsPresent()) {
            var mc=net.minecraft.client.Minecraft.getInstance(); var level=mc.gameRenderer.gameRenderState().levelRenderState;
            var state=level.skyRenderState;var eye=level.cameraRenderState.pos;float y=(float)Math.cos(state.sunAngle);
            double ticks=level.gameTime+(double)mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
            boolean frozen=Boolean.getBoolean("mcvulkanrt.freezePlantWind");
            sky.clear();sky.putFloat(-(float)Math.sin(state.sunAngle)).putFloat(y).putFloat(0).putFloat(Math.clamp(y*3,0,1)*state.rainBrightness)
                    .putFloat(wind.periodicX()).putFloat(wind.periodicZ()).putFloat(wind.phaseA()).putFloat(wind.phaseB());
            float rain=air && top.ceroxe.mcvulkanrt.RenderSettings.RAIN_SURFACE_FILM.enabled()
                    ? mc.level.getRainLevel(1) * top.ceroxe.mcvulkanrt.RenderSettings.WETNESS.factor() : 0;
            rainColumns=rainExposure.prepare(encoder,mc.level,level.cameraRenderState.blockPos,rain>.01f);
            float glow = top.ceroxe.mcvulkanrt.RenderSettings.ORE_INTENSITY.factor();
            sky.putFloat((float)(eye.x%512)).putFloat((float)(eye.z%512)).putFloat(rain).putFloat((float)((frozen ? 30.0 : ticks*.05)%256))
                    .putFloat(ores?1:0).putFloat(air?1:0).putFloat(OreVeins.VEIN_RADIANCE*glow).putFloat(OreVeins.SPRITE_RADIANCE*glow);
            // Transform only nocturnal skylight, not light from lamps or a camera vision effect.
            var light=mc.gameRenderer.gameRenderState().lightmapRenderState;
            float moon=air?Math.clamp(-y*4,0,1)*(1-light.nightVisionEffectIntensity):0;
            int zenith=state.skyColor;
            sky.putFloat(moon).putFloat((zenith>>16&255)/255f).putFloat((zenith>>8&255)/255f).putFloat((zenith&255)/255f);
            sky.putFloat(LabPbrAtlas.ready()?1:0).putFloat(PBR_TRACE?1:0).putFloat(0).putFloat(0).flip();
            long uploadStarted=ComponentTiming.start();
            var upload = uploadStarted != 0 && ComponentTiming.windowActive() ? new DrySurfaceUpload() : null;
            if (upload != null) upload.startNs = uploadStarted;
            try {
                if (color.texture() instanceof GlTexture) {
                    // Match the encoder's existing two-frame rotation; don't extend it. GL orders
                    // bufferSubData with draws even if multiple opaque groups run in one frame.
                    // Keep both blocks out of the shared transient allocator's growth path.
                    int slot = nextDrySurfaceFrame;
                    nextDrySurfaceFrame = 1 - slot;
                    illumination = drySurfaceFrames[slot];
                    if (upload != null) {
                        upload.slot = slot;
                        upload.operation = illumination == null ? "gl-allocate" : "gl-update";
                    }
                    if (illumination == null) {
                        illumination = RenderSystem.getDevice().createBuffer(() -> "MCVulkanRT dry surface frame",
                                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, sky).slice();
                        drySurfaceFrames[slot] = illumination;
                        ComponentTiming.count("terrain.drySurfaceUniformAllocations", 1);
                    } else {
                        encoder.writeToBuffer(illumination, sky);
                    }
                } else {
                    if (upload != null) upload.operation = "transient-upload";
                    illumination = encoder.transientMemory().uploadGpu(sky, 256, GpuBuffer.USAGE_UNIFORM);
                }
                if (upload != null) upload.success = true;
            } finally {
                ComponentTiming.end("terrain.drySurfaceUniformUpload", uploadStarted);
                if (upload != null) {
                    upload.endNs = System.nanoTime();
                    upload.commit();
                }
            }
        }
    }

    public static TerrainWind.Frame nativeWindFrame(){return wind.enabled()?wind:TerrainWind.Frame.STILL;}

    private static double plantWindTime(double ticks,boolean frozen){return frozen?30.0:WeatherClock.PLANTS.time(ticks)*.05;}

    static GpuBufferSlice materialFrame(){return illumination;}
    static GpuTextureView windAtlas(){return detail;}
    public static RenderPipeline pipeline(RenderPipeline original) {
        if(original==RenderPipelines.TRANSLUCENT_TERRAIN&&detail!=null&&LabPbrAtlas.ready())return TRANSLUCENT_MAPPED;
        if (!active) {
            if(detail!=null && original==RenderPipelines.SOLID_TERRAIN) return DRY_ONLY;
            if(detail!=null && original==RenderPipelines.CUTOUT_TERRAIN) return FOLIAGE_ONLY;
            return original;
        }
        if (original == RenderPipelines.SOLID_TERRAIN) return detail!=null ? DRY:SOLID;
        if(original==RenderPipelines.CUTOUT_TERRAIN && CutoutLayers.writing())return detail!=null?DRY_LAYERS:LAYERS;
        if (original == RenderPipelines.CUTOUT_TERRAIN) return detail!=null ? FOLIAGE:CUTOUT;
        return original;
    }

    public static void bindDetail(RenderPass pass,RenderPipeline selected) {
        if(selected==SOLID || selected==CUTOUT || selected==DRY || selected==FOLIAGE || selected==LAYERS || selected==DRY_LAYERS){
            // The draw atlas itself is never the size of its page table. Its
            // extent tells the shader to skip the fetch on co-sited solids.
            boolean solid=selected==SOLID||selected==DRY;
            boolean pages=atlasPages!=null&&!atlasPages.isClosed()&&(needsSpatialTags||GRASS_DIAGNOSTICS||!solid);
            pass.bindTexture("ReceiverAtlasSampler",pages?atlasPages:drawAtlas,
                    RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.NEAREST));
        }
        if(selected==LAYERS || selected==DRY_LAYERS)CutoutLayers.bindSolidDepth(pass);
        if(selected!=DRY && selected!=FOLIAGE && selected!=DRY_LAYERS && selected!=DRY_ONLY && selected!=FOLIAGE_ONLY&&selected!=TRANSLUCENT_MAPPED)return;
        pass.setUniform("DrySurfaceFrame",illumination);
        if(selected==DRY || selected==DRY_ONLY)pass.setUniform("RainColumns",rainColumns);
        var nearest=RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.NEAREST);
        pass.bindTexture("HistorySampler",detail,nearest);
        pass.bindTexture("LabPageSampler",LabPbrAtlas.table(detail),nearest);
        pass.bindTexture("LabBoundsSampler",LabPbrAtlas.bounds(detail),nearest);
        pass.bindTexture("LabNormalSampler",LabPbrAtlas.normals(detail),RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.LINEAR,true));
        pass.bindTexture("LabSpecSampler",LabPbrAtlas.specular(detail),RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.NEAREST,true));
    }
    static void captureDiagnostics(String stage){
        if(!GRASS_DIAGNOSTICS||!active)return;
        for(int i=0;i<grassDiagnostics.length;i++)WorldFrameCapture.signal(stage+(PBR_TRACE?"-pbr-":"-grass-")+(i+1),grassDiagnostics[i]);
    }
    private static RenderPipeline variant(RenderPipeline original, boolean cutout, boolean detail, boolean receiver) {
        return variant(original,cutout,detail,receiver,false);
    }
    private static RenderPipeline variant(RenderPipeline original, boolean cutout, boolean detail, boolean receiver,boolean layers) {
        boolean translucent=original==RenderPipelines.TRANSLUCENT_TERRAIN;
        var builder = RenderPipeline.builder().withLocation(id("pipeline/terrain_diffuse_receiver_" + (translucent?"translucent":cutout ? "cutout" : "solid")+(detail?"_relief":"")+(receiver?"":"_only")+(layers?"_layers":"")))
                .withVertexShader(SHADER).withFragmentShader(SHADER)
                .withPrimitiveTopology(original.getPrimitiveTopology()).withCull(original.isCull())
                .withDepthStencilState(original.getDepthStencilState())
                .withColorTargetState(original.getColorTargetState())
                .withVertexBinding(0, original.getVertexFormatBinding(0));
        if(receiver) {
            builder.withColorTargetState(1, new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL))
                    .withColorTargetState(2,new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL));
            if(GRASS_DIAGNOSTICS)for(int i=0;i<grassDiagnostics.length;i++)
                builder.withColorTargetState(3+i,new ColorTargetState(Optional.empty(),TRACE_FORMAT,ColorTargetState.WRITE_ALL));
        } else builder.withShaderDefine("COLOR_ONLY");
        original.getBindGroupLayouts().forEach(builder::withBindGroupLayout);
        if(receiver)builder.withBindGroupLayout(com.mojang.blaze3d.pipeline.BindGroupLayout.builder()
                .withSampler("ReceiverAtlasSampler").build());
        if(detail){var bindings=com.mojang.blaze3d.pipeline.BindGroupLayout.builder().withSampler("HistorySampler")
                .withSampler("LabPageSampler").withSampler("LabBoundsSampler").withSampler("LabNormalSampler").withSampler("LabSpecSampler")
                .withUniform("DrySurfaceFrame",com.mojang.blaze3d.shaders.UniformType.UNIFORM_BUFFER);
            if(!cutout)bindings.withUniform("RainColumns",com.mojang.blaze3d.shaders.UniformType.UNIFORM_BUFFER);
            builder.withShaderDefine("DRY_RELIEF").withBindGroupLayout(bindings.build());}
        if (cutout) builder.withShaderDefine("ALPHA_CUTOUT",translucent?.1f:.5f);
        if(layers)builder.withShaderDefine("CUTOUT_LAYERS").withBindGroupLayout(
                com.mojang.blaze3d.pipeline.BindGroupLayout.builder().withSampler("DepthSampler").build());
        if(translucent)builder.withShaderDefine("LAB_TRANSLUCENT");
        if(GRASS_DIAGNOSTICS&&receiver)builder.withShaderDefine("GRASS_DIAGNOSTIC");
        return builder.build();
    }

    private static Identifier id(String path) { return Identifier.fromNamespaceAndPath("mcvulkanrt", path); }
    static GpuTextureView motion() { return active ? motionView : null; }
    static GpuTextureView currentDepth() { return active ? rasterDepth : null; }
    static GpuTextureView current() { return active ? view : null; }
    public static boolean needsMineralReceiver() { return mineralReceiver; }
    public static boolean dryDetailActive() { return detail != null; }

    public static void close() {
        atlasPages=drawAtlas=null;
        ReceiverAtlas.close();
        CutoutLayers.close();
        releaseTarget();rainExposure.close();rainColumns=null;
        for (int slot = 0; slot < drySurfaceFrames.length; slot++) {
            if (drySurfaceFrames[slot] != null) drySurfaceFrames[slot].buffer().close();
            drySurfaceFrames[slot] = null;
        }
        nextDrySurfaceFrame=0;
        detail=null;illumination=null;detailLatched=false;wind=TerrainWind.Frame.STILL;
    }
    private static void releaseTarget() {
        active = false;
        rasterDepth=null;
        if (motionView != null) { motionView.close(); motionView=null; }
        if (motion != null) { motion.close(); motion=null; }
        if (view != null) { view.close(); view = null; }
        if (texture != null) { texture.close(); texture = null; }
        for(int i=0;i<grassDiagnostics.length;i++){
            if(grassDiagnosticViews[i]!=null){grassDiagnosticViews[i].close();grassDiagnosticViews[i]=null;}
            if(grassDiagnostics[i]!=null){grassDiagnostics[i].close();grassDiagnostics[i]=null;}
        }
    }
}
