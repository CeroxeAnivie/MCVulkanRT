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
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4d;

/** Projects RT receiver distances into planes used to reject cross-surface optical upsampling. */
final class OpticalReceiverReconstruction implements AutoCloseable {
    static final RenderPipeline RECEIVER = pass("optical_receiver", "optical_receiver", GpuFormat.RGBA32_FLOAT)
            .withBindGroupLayout(BindGroupLayout.builder().withSampler("ReceiverDistanceSampler")
                    .withSampler("ReceiverMotionSampler").withSampler("DepthSampler")
                    .withUniform("OpticalFrame", UniformType.UNIFORM_BUFFER).build()).build();
    private static final int FRAME_BYTES=224;
    private final ByteBuffer frame = ByteBuffer.allocateDirect(FRAME_BYTES+16+256*4).order(ByteOrder.nativeOrder());
    private final Matrix4d transform = new Matrix4d();
    private final Matrix4d clipFromView=new Matrix4d();
    private Attachment receiver;

    private static RenderPipeline.Builder pass(String name, String fragment, GpuFormat format) {
        return RenderPipeline.builder().withLocation(id("pipeline/" + name)).withVertexShader(id("core/screenquad"))
                .withFragmentShader(id("core/" + fragment)).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(false).withColorTargetState(new ColorTargetState(Optional.empty(), format, ColorTargetState.WRITE_ALL));
    }

    private static Identifier id(String path) { return Identifier.fromNamespaceAndPath("mcvulkanrt", path); }

    void captureDirectReplay(GpuTexture refinement) {
        WorldFrameCapture.directReplay(frame.duplicate().limit(FRAME_BYTES),refinement);
    }
    GpuBufferSlice cameraUniform(CommandEncoder encoder, CameraFrame camera,int probe,boolean indirect,boolean reused,boolean contours) {
        frame.clear();
        // RT input is forward [0,1]; the depth attachment is reverse [0,1].
        double[] projection = camera.projection();
        for (int c = 0; c < 4; c++) for (int r = 0; r < 4; r++)
            transform.set(c, r, r == 2 ? projection[12 + c] - projection[8 + c] : projection[r * 4 + c]);
        clipFromView.set(transform);
        putMatrix(transform.invert());
        putMatrix(camera.worldToViewRotation(transform));
        putMatrix(clipFromView.mul(transform));
        // Keep the probe offset stable for captured optical frames.
        frame.putFloat(0).putFloat(probe).putLong(0);
        boolean motion=top.ceroxe.mcvulkanrt.RenderSettings.SHADOW_RECONSTRUCTION.enabled()
                && top.ceroxe.mcvulkanrt.RenderSettings.SHADOW_MOTION.enabled();
        frame.putInt(indirect?1:0).putInt(motion?1:0).putInt(reused?1:0).putInt(0);
        if(contours)MinecraftLighting.writeReceiverResponse(frame);
        return encoder.transientMemory().uploadGpu(frame.flip(), 256, GpuBuffer.USAGE_UNIFORM);
    }

    Attachment reserve(GpuTextureView distance, GpuTextureView depth) {
        int nextWidth=distance.getWidth(0),nextHeight=distance.getHeight(0);
        if(nextWidth<=0||nextHeight<=0||depth.getWidth(0)<=0||depth.getHeight(0)<=0)
            throw new IllegalArgumentException("Invalid receiver-plane extent");
        return receiver!=null&&ShadowPresenter.matches(receiver.view,nextWidth,nextHeight)?receiver:
                new Attachment("optical receiver planes",GpuFormat.RGBA32_FLOAT,nextWidth,nextHeight);
    }

    void finish(Attachment target,boolean drawn){
        if(target==receiver)return;
        if(!drawn){target.close();return;}
        Attachment previous=receiver;receiver=target;
        if(previous!=null)previous.close();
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

    static final class Attachment implements AutoCloseable {
        final GpuTexture texture;
        final GpuTextureView view;

        Attachment(String name, GpuFormat format, int width, int height) {
            var device = RenderSystem.getDevice();
            GpuTexture created=device.createTexture(() -> "MCVulkanRT " + name, GpuTexture.USAGE_RENDER_ATTACHMENT
                    | GpuTexture.USAGE_TEXTURE_BINDING, format, width, height, 1, 1);
            GpuTextureView createdView;
            try{createdView=device.createTextureView(created);}
            catch(RuntimeException|Error failure){created.close();throw failure;}
            texture=created;view=createdView;
        }

        @Override public void close() { try{view.close();}finally{texture.close();} }
    }
}
