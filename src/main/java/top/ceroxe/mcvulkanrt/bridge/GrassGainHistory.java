package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.joml.Matrix4d;

/** Two delivered base frames; trace and comparison draws never advance the pair. */
final class GrassGainHistory implements AutoCloseable {
    private final GpuTextureView[] views = new GpuTextureView[2];
    private final ByteBuffer frame = ByteBuffer.allocateDirect(80).order(ByteOrder.nativeOrder());
    private int index;
    private CameraFrame previous;
    GpuBufferSlice uniform;

    void prepare(CommandEncoder encoder, CameraFrame camera, boolean compatible) {
        if (views[0] == null || views[0].getWidth(0) != camera.width || views[0].getHeight(0) != camera.height) {
            close();
            var device = RenderSystem.getDevice();
            for (int i = 0; i < views.length; ++i) {
                var texture = device.createTexture(() -> "MCVulkanRT grass direct gain", GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA16_FLOAT, camera.width, camera.height, 1, 1);
                views[i] = device.createTextureView(texture);
            }
        }
        boolean valid = compatible && previous != null && Math.abs(camera.x()-previous.x()) < 2 && Math.abs(camera.y()-previous.y()) < 2 && Math.abs(camera.z()-previous.z()) < 2;
        var transform = valid ? ShadowMotion.previousFromCurrent(camera, previous) : new Matrix4d();
        frame.clear();
        for (int c=0;c<4;c++) for (int r=0;r<4;r++) frame.putFloat((float)transform.get(c,r));
        frame.putFloat(valid?(float)(camera.x()-previous.x()):0).putFloat(0).putFloat(valid?(float)(camera.z()-previous.z()):0).putFloat(valid?1:0).flip();
        uniform = encoder.transientMemory().uploadGpu(frame, 256, GpuBuffer.USAGE_UNIFORM);
    }
    GpuTextureView read() { return views[index]; }
    GpuTextureView write() { return views[1-index]; }
    void commit(CameraFrame camera) { index=1-index; previous=camera; }
    void invalidate() { previous=null; }
    public void close() {
        invalidate(); uniform=null;
        for(int i=0;i<views.length;i++) if(views[i]!=null){var texture=views[i].texture(); views[i].close(); texture.close(); views[i]=null;}
    }
}
