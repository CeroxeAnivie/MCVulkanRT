package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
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
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/** Captures the appearance of the exact raster receiver during the existing opaque draw. */
public final class TerrainDiffuseReceiver {
    private static final boolean GRASS_DIAGNOSTICS=Boolean.getBoolean("mcvulkanrt.diagnoseGrassSurface");
    private static final Identifier SHADER = id("core/terrain_diffuse_receiver");
    private static final GpuTexture[] grassDiagnostics=new GpuTexture[5];
    private static final GpuTextureView[] grassDiagnosticViews=new GpuTextureView[5];
    private static final RenderPipeline SOLID = variant(RenderPipelines.SOLID_TERRAIN, false, false,true), CUTOUT = variant(RenderPipelines.CUTOUT_TERRAIN, true, false,true);
    private static final RenderPipeline DRY = variant(RenderPipelines.SOLID_TERRAIN, false, true,true), FOLIAGE = variant(RenderPipelines.CUTOUT_TERRAIN, true, true,true);
    private static final RenderPipeline DRY_ONLY = variant(RenderPipelines.SOLID_TERRAIN, false, true,false), FOLIAGE_ONLY = variant(RenderPipelines.CUTOUT_TERRAIN, true, true,false);
    private static GpuTextureView detail;
    private static final RainExposure rainExposure=new RainExposure();
    private static com.mojang.blaze3d.buffers.GpuBuffer rainColumns;
    private static final java.nio.ByteBuffer sky=java.nio.ByteBuffer.allocateDirect(80).order(java.nio.ByteOrder.nativeOrder());
    private static com.mojang.blaze3d.buffers.GpuBufferSlice illumination;
    private static final Vector4fc CLEAR = new Vector4f();
    private static GpuTexture texture;
    private static GpuTextureView view, motionView;
    private static GpuTexture motion;
    private static boolean active;
    private static boolean mineralReceiver;

    private TerrainDiffuseReceiver() {}

    public static void beginFrame() { active = false; mineralReceiver=false; detail=null; illumination=null; }

    public static RenderPass beginOpaque(CommandEncoder encoder, Supplier<String> label, GpuTextureView color,
            Optional<Vector4fc> clear, GpuTextureView depth, OptionalDouble clearDepth) {
        int width = color.getWidth(0), height = color.getHeight(0);
        if (view == null || view.getWidth(0) != width || view.getHeight(0) != height) {
            releaseTarget();
            var device = RenderSystem.getDevice();
            texture = device.createTexture(() -> "MCVulkanRT raster diffuse receiver", GpuTexture.USAGE_RENDER_ATTACHMENT
                    | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM, width, height, 1, 1);
            view = device.createTextureView(texture);
            motion = device.createTexture(() -> "MCVulkanRT receiver displacement", GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RG16_FLOAT,width,height,1,1);
            motionView = device.createTextureView(motion);
            if(GRASS_DIAGNOSTICS)for(int i=0;i<grassDiagnostics.length;i++){
                final int index=i;
                grassDiagnostics[i]=device.createTexture(()->"MCVulkanRT grass receiver diagnostic "+index,
                        GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_TEXTURE_BINDING|GpuTexture.USAGE_COPY_SRC,
                        GpuFormat.RGBA16_FLOAT,width,height,1,1);
                grassDiagnosticViews[i]=device.createTextureView(grassDiagnostics[i]);
            }
        }
        active = true;
        var descriptor=RenderPassDescriptor.create(label).withColorAttachment(color, clear)
                .withColorAttachment(view, Optional.of(CLEAR)).withColorAttachment(motionView, Optional.of(CLEAR));
        if(GRASS_DIAGNOSTICS)for(var diagnosticView:grassDiagnosticViews)descriptor=descriptor.withColorAttachment(diagnosticView,Optional.of(CLEAR));
        return encoder.createRenderPass(descriptor.withDepthAttachment(depth, clearDepth)
                .withRenderArea(new RenderPass.RenderArea(0, 0, width, height)));
    }

    public static void prepareDetail(CommandEncoder encoder) {
        boolean air=WorldAtmosphere.airView();
        boolean ores=top.ceroxe.mcvulkanrt.RenderSettings.ORE_GLOW.enabled() && WorldAtmosphere.dryMineralView();
        detail=(air || ores) && top.ceroxe.mcvulkanrt.RenderStatus.current().mode()==top.ceroxe.mcvulkanrt.RenderStatus.Mode.ACTIVE ? DrySurfaceAtlas.ready():null;
        mineralReceiver = ores && detail != null;
        if(detail!=null) {
            var mc=net.minecraft.client.Minecraft.getInstance(); var level=mc.gameRenderer.gameRenderState().levelRenderState;
            var state=level.skyRenderState;var eye=level.cameraRenderState.pos;float y=(float)Math.cos(state.sunAngle);
            double t=Boolean.getBoolean("mcvulkanrt.freezePlantWind") ? 30.0
                    : (level.gameTime+(double)mc.getDeltaTracker().getGameTimeDeltaPartialTick(false))*.05;
            sky.clear();sky.putFloat(-(float)Math.sin(state.sunAngle)).putFloat(y).putFloat(0).putFloat(Math.clamp(y*3,0,1)*state.rainBrightness)
                    .putFloat((float)(eye.x%64)).putFloat((float)(eye.z%64)).putFloat((float)(t*.91%(2*Math.PI))).putFloat((float)(t*1.37%(2*Math.PI)));
            float rain=air && top.ceroxe.mcvulkanrt.RenderSettings.RAIN_SURFACE_FILM.enabled() ? mc.level.getRainLevel(1) : 0;
            rainColumns=rainExposure.prepare(encoder,mc.level,level.cameraRenderState.blockPos,rain>.01f);
            sky.putFloat((float)(eye.x%512)).putFloat((float)(eye.z%512)).putFloat(rain).putFloat((float)(t%256))
                    .putFloat(ores?1:0).putFloat(air?1:0).putFloat(OreVeins.VEIN_RADIANCE).putFloat(OreVeins.SPRITE_RADIANCE);
            // Transform only nocturnal skylight, not light from lamps or a camera vision effect.
            var light=mc.gameRenderer.gameRenderState().lightmapRenderState;
            float moon=air?Math.clamp(-y*4,0,1)*(1-light.nightVisionEffectIntensity):0;
            int zenith=state.skyColor;
            sky.putFloat(moon).putFloat((zenith>>16&255)/255f).putFloat((zenith>>8&255)/255f).putFloat((zenith&255)/255f).flip();
            illumination=encoder.transientMemory().uploadGpu(sky,256,com.mojang.blaze3d.buffers.GpuBuffer.USAGE_UNIFORM);
        }
    }

    public static RenderPipeline pipeline(RenderPipeline original) {
        if (!active) {
            if(detail!=null && original==RenderPipelines.SOLID_TERRAIN) return DRY_ONLY;
            if(detail!=null && original==RenderPipelines.CUTOUT_TERRAIN) return FOLIAGE_ONLY;
            return original;
        }
        if (original == RenderPipelines.SOLID_TERRAIN) return detail!=null ? DRY:SOLID;
        if (original == RenderPipelines.CUTOUT_TERRAIN) return detail!=null ? FOLIAGE:CUTOUT;
        return original;
    }

    public static void bindDetail(RenderPass pass,RenderPipeline selected) {
        if(selected!=DRY && selected!=FOLIAGE && selected!=DRY_ONLY && selected!=FOLIAGE_ONLY)return;
        pass.setUniform("DrySurfaceFrame",illumination);
        if(selected==DRY || selected==DRY_ONLY)pass.setUniform("RainColumns",rainColumns);
        pass.bindTexture("HistorySampler",detail,RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.NEAREST));
    }
    static void captureDiagnostics(String stage){
        if(!GRASS_DIAGNOSTICS||!active)return;
        for(int i=0;i<grassDiagnostics.length;i++)WorldFrameCapture.signal(stage+"-grass-"+(i+1),grassDiagnostics[i]);
    }
    private static RenderPipeline variant(RenderPipeline original, boolean cutout, boolean detail, boolean receiver) {
        var builder = RenderPipeline.builder().withLocation(id("pipeline/terrain_diffuse_receiver_" + (cutout ? "cutout" : "solid")+(detail?"_relief":"")+(receiver?"":"_only")))
                .withVertexShader(SHADER).withFragmentShader(SHADER)
                .withPrimitiveTopology(original.getPrimitiveTopology()).withCull(original.isCull())
                .withDepthStencilState(original.getDepthStencilState())
                .withColorTargetState(original.getColorTargetState())
                .withVertexBinding(0, original.getVertexFormatBinding(0));
        if(receiver) {
            builder.withColorTargetState(1, new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL))
                    .withColorTargetState(2,new ColorTargetState(Optional.empty(),GpuFormat.RG16_FLOAT,ColorTargetState.WRITE_ALL));
            if(GRASS_DIAGNOSTICS)for(int i=0;i<grassDiagnostics.length;i++)
                builder.withColorTargetState(3+i,new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL));
        } else builder.withShaderDefine("COLOR_ONLY");
        original.getBindGroupLayouts().forEach(builder::withBindGroupLayout);
        if(detail){var bindings=com.mojang.blaze3d.pipeline.BindGroupLayout.builder().withSampler("HistorySampler")
                .withUniform("DrySurfaceFrame",com.mojang.blaze3d.shaders.UniformType.UNIFORM_BUFFER);
            if(!cutout)bindings.withUniform("RainColumns",com.mojang.blaze3d.shaders.UniformType.UNIFORM_BUFFER);
            builder.withShaderDefine("DRY_RELIEF").withBindGroupLayout(bindings.build());}
        if (cutout) builder.withShaderDefine("ALPHA_CUTOUT", .5f);
        if(GRASS_DIAGNOSTICS&&receiver)builder.withShaderDefine("GRASS_DIAGNOSTIC");
        return builder.build();
    }

    private static Identifier id(String path) { return Identifier.fromNamespaceAndPath("mcvulkanrt", path); }
    static GpuTextureView motion() { return active ? motionView : null; }
    static GpuTextureView current() { return active ? view : null; }
    public static boolean needsMineralReceiver() { return mineralReceiver; }
    public static boolean dryDetailActive() { return detail != null; }

    public static void close() {
        releaseTarget();rainExposure.close();rainColumns=null;
    }
    private static void releaseTarget() {
        active = false;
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
