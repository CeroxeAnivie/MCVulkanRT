package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4d;

/** Projects RT receiver distances into planes used to reject cross-surface optical upsampling. */
final class OpticalReceiverReconstruction implements AutoCloseable {
    private static final RenderPipeline RECEIVER = pass("optical_receiver", "optical_receiver", GpuFormat.RGBA32_FLOAT)
            .withBindGroupLayout(BindGroupLayout.builder().withSampler("ReceiverDistanceSampler")
                    .withSampler("ReceiverMotionSampler").withSampler("DepthSampler")
                    .withUniform("OpticalFrame", UniformType.UNIFORM_BUFFER).build()).build();
    private final ByteBuffer frame = ByteBuffer.allocateDirect(208+16+256*4+FeatureShadowMask.BYTES).order(ByteOrder.nativeOrder());
    private FeatureShadowMask casters;
    private boolean movingLights;
    void featureShadows(FeatureShadowMask mask,boolean moving){casters=mask;movingLights=moving;}
    private final Matrix4d transform = new Matrix4d();
    private final Matrix4d clipFromView=new Matrix4d();
    private Attachment receiver;

    private static RenderPipeline.Builder pass(String name, String fragment, GpuFormat format) {
        return RenderPipeline.builder().withLocation(id("pipeline/" + name)).withVertexShader(id("core/screenquad"))
                .withFragmentShader(id("core/" + fragment)).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(false).withColorTargetState(new ColorTargetState(Optional.empty(), format, ColorTargetState.WRITE_ALL));
    }

    private static Identifier id(String path) { return Identifier.fromNamespaceAndPath("mcvulkanrt", path); }

    GpuBufferSlice cameraUniform(CommandEncoder encoder, CameraFrame camera) {
        return cameraUniform(encoder,camera,0);
    }
    void captureDirectReplay(GpuTexture refinement) {
        WorldFrameCapture.directReplay(frame,refinement);
    }
    GpuBufferSlice cameraUniform(CommandEncoder encoder, CameraFrame camera,int probe) {
        frame.clear();
        // RT input is forward [0,1]; the depth attachment is reverse [0,1].
        double[] projection = camera.projection();
        for (int c = 0; c < 4; c++) for (int r = 0; r < 4; r++)
            transform.set(c, r, r == 2 ? projection[12 + c] - projection[8 + c] : projection[r * 4 + c]);
        clipFromView.set(transform);
        putMatrix(transform.invert());
        putMatrix(camera.worldToViewRotation(transform));
        // Rotation is read as mat3. Keep the integral and fractional origins
        // separate so an emitter boundary preserves subpixel precision.
        frame.putFloat(76,(int)Math.floor(camera.x())&65535);
        frame.putFloat(92,(int)Math.floor(camera.y())&65535);
        frame.putFloat(108,(int)Math.floor(camera.z())&65535);
        frame.putFloat(112,(float)(camera.x()-Math.floor(camera.x())));
        frame.putFloat(116,(float)(camera.y()-Math.floor(camera.y())));
        frame.putFloat(120,(float)(camera.z()-Math.floor(camera.z())));
        // The fourth row/column is metadata, never part of the mat3 rotation.
        frame.putFloat(124,MinecraftLighting.sunAngularRadius(TerrainBridge.rainAmount()));
        putMatrix(clipFromView.mul(transform));
        var sun=TerrainBridge.environment();
        float gain=MinecraftLighting.overheadGain();
        frame.putFloat(MinecraftLighting.openSkyGainFloor()).putFloat(probe)
                .putFloat(sun.sunIntensity()>0 && sun.sunDirectionY()<0 && sun.sunDirectionZ()==0
                        ? sun.sunDirectionX()/sun.sunDirectionY() : 0).putFloat(gain);
        MinecraftLighting.writeReceiverResponse(frame);
        if(casters!=null){
            casters.writeTo(frame,movingLights);
            if(probe==0 && WorldFrameCapture.requested()){
                WorldFrameCapture.casterSubmissions(casters.submissions());
                casters.captureSources();
            }
        }
        else {frame.putLong(0).putLong(0).putLong(0).putLong(0);frame.position(frame.capacity());}
        return encoder.transientMemory().uploadGpu(frame.flip(), 256, GpuBuffer.USAGE_UNIFORM);
    }

    void prepare(CommandEncoder encoder, GpuBufferSlice uniform, GpuTextureView distance, GpuTextureView depth) {
        if (receiver == null) {
            int width = distance.getWidth(0), height = distance.getHeight(0);
            receiver = new Attachment("optical receiver planes", GpuFormat.RGBA32_FLOAT, width, height);
        }
        var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        try (var pass = encoder.createRenderPass(() -> "MCVulkanRT optical receiver planes", receiver.view, Optional.empty())) {
            pass.setPipeline(RECEIVER);
            pass.setUniform("OpticalFrame", uniform);
            pass.bindTexture("ReceiverDistanceSampler", distance, sampler);
            pass.bindTexture("ReceiverMotionSampler", TerrainDiffuseReceiver.motion(), sampler);
            pass.bindTexture("DepthSampler", depth, sampler);
            pass.draw(3, 1, 0, 0);
        }
    }

    private void putMatrix(Matrix4d matrix) {
        for (int c = 0; c < 4; c++) for (int r = 0; r < 4; r++) frame.putFloat((float) matrix.get(c, r));
    }

    GpuTextureView planes() { return receiver.view; }

    @Override public void close() {
        if (receiver == null) return;
        receiver.close();
        receiver = null;
    }

    private static final class Attachment implements AutoCloseable {
        final GpuTexture texture;
        final GpuTextureView view;

        Attachment(String name, GpuFormat format, int width, int height) {
            var device = RenderSystem.getDevice();
            texture = device.createTexture(() -> "MCVulkanRT " + name, GpuTexture.USAGE_RENDER_ATTACHMENT
                    | GpuTexture.USAGE_TEXTURE_BINDING, format, width, height, 1, 1);
            view = device.createTextureView(texture);
        }

        @Override public void close() { view.close(); texture.close(); }
    }
}
