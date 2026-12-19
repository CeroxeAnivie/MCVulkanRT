package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.*;
import com.mojang.blaze3d.textures.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.RenderSettings;
import static top.ceroxe.mcvulkanrt.RenderSettings.*;

/** GPU exposure meter and finite-duration shutter. No host readbacks or per-frame scene copies on the gameplay path. */
final class PhotographicSensor {
    private static final GpuFormat HALF = GpuFormat.RGBA16_FLOAT, DISPLAY = GpuFormat.RGBA8_UNORM;
    private static final RenderPipeline METER = pipeline("sensor_meter", GpuFormat.RGBA32_FLOAT, true, "InSampler", "HistorySampler");
    private static final RenderPipeline INTEGRATE = pipeline("sensor_integrate", HALF, false, "InSampler", "NativeSampler", "HistorySampler");
    private static final RenderPipeline LATCH = pipeline("sensor_latch", HALF, false, "InSampler", "NativeSampler");
    private static final RenderPipeline COLUMNS = pipeline("sensor_columns", HALF, true, "InSampler", "NativeSampler", "HistorySampler");
    private static final RenderPipeline FINISH = pipeline("sensor_finish", DISPLAY, true,
            "InSampler", "NativeSampler", "HistorySampler", "SceneSampler", "DepthSampler");
    private static final ByteBuffer controls = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder());
    private static final Image[] meters = {new Image(),new Image()}, sums = {new Image(),new Image()};
    private static final Image photograph = new Image(), snapshot = new Image(), columns = new Image();
    private static final PhotographicLut lut = new PhotographicLut(() -> Minecraft.getInstance().getResourceManager());
    private static GpuBufferSlice frame;
    private static GpuTextureView frameLut;
    private static int slot, width, height;
    private static long previousNanos, revision;
    private static Object level;
    private static Vec3 eye;

    private PhotographicSensor() {}
    private static RenderPipeline pipeline(String path, GpuFormat format, boolean withControls, String... samplers) {
        var group = BindGroupLayout.builder();
        if(withControls) group.withUniform("SensorFrame",UniformType.UNIFORM_BUFFER);
        for(var name:samplers) group.withSampler(name);
        var id=Identifier.fromNamespaceAndPath("mcvulkanrt","core/"+path);
        return RenderPipeline.builder().withLocation(id).withVertexShader(Identifier.fromNamespaceAndPath("mcvulkanrt","core/screenquad"))
                .withFragmentShader(id).withBindGroupLayout(group.build()).withCull(false).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withColorTargetState(new ColorTargetState(Optional.empty(),format,format==DISPLAY?ColorTargetState.WRITE_COLOR:ColorTargetState.WRITE_ALL)).build();
    }

    static boolean directPrint() {
        return PHOTO_COLOR.value() == PRINT_COLOR && !PHOTO_EXPOSURE.enabled() && !PHOTO_TRAILS.enabled()
                && !PHOTO_RECORDING.enabled() && !PHOTO_LENS.enabled() && !PHOTO_DETAIL.enabled();
    }

    static GpuTextureView meter(RenderTarget target, boolean gradeAlreadyApplied) {
        int mode=PHOTO_EXPOSURE.value(), grade=PHOTO_COLOR.value(), recording=PHOTO_RECORDING.value();
        boolean trails=PHOTO_TRAILS.enabled();
        var mc = Minecraft.getInstance();
        frameLut = lut.select(RenderSystem.getDevice(), grade);
        if (grade == PhotographicLut.GRADE && frameLut == null) grade = 0;
        if(gradeAlreadyApplied || (mode==0 && grade==0 && recording==0 && !trails)) { closeSensorImages(); return null; }
        var pos=mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState.pos;
        long now=System.nanoTime(); float dt=(now-previousNanos)*1e-9f;
        boolean reset=previousNanos==0 || level!=mc.level || eye.distanceToSqr(pos)>32*32 || dt>.25f ||
                width!=target.width || height!=target.height || revision!=RenderSettings.revision();
        previousNanos=now; level=mc.level; eye=pos; width=target.width; height=target.height; revision=RenderSettings.revision();
        controls.clear(); controls.putFloat(mode).putFloat(CameraExposure.aperture(PHOTO_APERTURE.value()))
                .putFloat(1f/CameraExposure.shutterDenominator(PHOTO_SHUTTER.value())).putFloat(CameraExposure.iso(PHOTO_ISO.value())/100f)
                .putFloat(reset?1f/60f:Math.clamp(dt,.00001f,.25f)).putFloat(reset?1:0).putFloat(PHOTO_METERING.value())
                .putFloat(CameraExposure.compensation(PHOTO_COMPENSATION.value())).putFloat(grade).putFloat(recording)
                .putFloat(ADAPTATION.factor()).putFloat(trails?1:0).flip();
        var encoder=RenderSystem.getDevice().createCommandEncoder();
        var meterFrame=encoder.transientMemory().uploadGpu(controls,256,GpuBuffer.USAGE_UNIFORM);
        // The meter does not consume the recording cadence. Never rescale the shutter clock.
        frame = meterFrame;
        if (recording != 0) {
            controls.rewind().putFloat(40, (now/33_333_333L)&0xfffff);
            frame = encoder.transientMemory().uploadGpu(controls,256,GpuBuffer.USAGE_UNIFORM);
        }
        slot^=1;
        for(var meter:meters) meter.ensure(2,1,GpuFormat.RGBA32_FLOAT,false);
        try(var pass=encoder.createRenderPass(()->"MCVulkanRT camera metering",meters[slot].view,Optional.empty())) {
            pass.setPipeline(METER); pass.setUniform("SensorFrame",meterFrame);
            bind(pass,"InSampler",target.getColorTextureView()); bind(pass,"HistorySampler",meters[1-slot].view); pass.draw(3,1,0,0);
        }
        return meters[slot].view;
    }

    static void finish(RenderTarget target, GpuTextureView meter) {
        if(meter==null) return;
        var encoder=RenderSystem.getDevice().createCommandEncoder();
        var source=target.getColorTextureView(); GpuTextureView previous;
        if(PHOTO_TRAILS.enabled()) {
            snapshot.close();
            for(var sum:sums) sum.ensure(width,height,HALF,false);
            photograph.ensure(width,height,HALF,false);
            try(var pass=encoder.createRenderPass(()->"MCVulkanRT shutter integration",sums[slot].view,Optional.empty())) {
                pass.setPipeline(INTEGRATE); bind(pass,"InSampler",source); bind(pass,"NativeSampler",meter);
                bind(pass,"HistorySampler",sums[1-slot].view); pass.draw(3,1,0,0);
            }
            try(var pass=encoder.createRenderPass(()->"MCVulkanRT shutter release",photograph.view,Optional.empty())) {
                pass.setPipeline(LATCH); bind(pass,"InSampler",sums[slot].view); bind(pass,"NativeSampler",meter); pass.draw(3,1,0,0);
            }
            source=sums[slot].view; previous=photograph.view;
        } else {
            for(var sum:sums) sum.close(); photograph.close();
            snapshot.ensure(width,height,DISPLAY,true);
            encoder.copyTextureToTexture(target.getColorTexture(),snapshot.texture,0,0,0,0,0,width,height);
            source=snapshot.view; previous=source;
        }
        var columnView=meter;
        if(PHOTO_RECORDING.value()>=3) {
            columns.ensure(Math.min(width,960),1,HALF,false);columnView=columns.view;
            try(var pass=encoder.createRenderPass(()->"MCVulkanRT sensor column charge",columnView,Optional.empty())) {
                pass.setPipeline(COLUMNS);pass.setUniform("SensorFrame",frame);
                bind(pass,"InSampler",source);bind(pass,"NativeSampler",meter);bind(pass,"HistorySampler",previous);pass.draw(3,1,0,0);
            }
        } else columns.close();
        try(var pass=encoder.createRenderPass(()->"MCVulkanRT photographic response",target.getColorTextureView(),Optional.empty())) {
            pass.setPipeline(FINISH); pass.setUniform("SensorFrame",frame); bind(pass,"InSampler",source);
            bind(pass,"NativeSampler",meter); bind(pass,"HistorySampler",previous); bind(pass,"SceneSampler",columnView);
            // The existing depth slot is free in this pass. Style 7 is the only branch that samples it.
            bind(pass,"DepthSampler",frameLut != null ? frameLut : meter);
            pass.draw(3,1,0,0);
        }
    }
    private static void bind(RenderPass pass,String name,GpuTextureView view) {
        pass.bindTexture(name,view,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
    }
    static void close() {
        lut.close();
        frameLut = null;
        closeSensorImages();
    }

    private static void closeSensorImages() {
        if(previousNanos==0) return;
        for(var meter:meters) meter.close(); for(var sum:sums) sum.close(); snapshot.close(); photograph.close();columns.close();
        previousNanos=0; frame=null; eye=null; level=null;
    }
    private static final class Image {
        private GpuTexture texture; private GpuTextureView view;
        void ensure(int w,int h,GpuFormat format,boolean copy) {
            if(texture!=null && texture.getWidth(0)==w && texture.getHeight(0)==h) return;
            close(); var device=RenderSystem.getDevice();
            texture=device.createTexture(()->"MCVulkanRT camera image",GpuTexture.USAGE_TEXTURE_BINDING |
                    (copy?GpuTexture.USAGE_COPY_DST:GpuTexture.USAGE_RENDER_ATTACHMENT),format,w,h,1,1);
            view=device.createTextureView(texture);
        }
        void close() { if(view!=null){view.close();view=null;} if(texture!=null){texture.close();texture=null;} }
    }
}
