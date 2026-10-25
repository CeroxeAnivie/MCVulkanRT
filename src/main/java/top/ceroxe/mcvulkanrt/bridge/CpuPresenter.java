package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;

/** Borrow Minecraft's staging allocator and write its main color attachment directly. */
public final class CpuPresenter {
    private CpuPresenter() {}
    public static boolean present(ByteBuffer rgba, int width, int height) {
        var texture = Minecraft.getInstance().gameRenderer.mainRenderTarget().getColorTexture();
        if (texture == null || texture.isClosed() || texture.getFormat() != GpuFormat.RGBA8_UNORM
                || texture.getWidth(0) != width || texture.getHeight(0) != height) return false;
        int bytes = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        if (rgba.remaining() != bytes) throw new IllegalArgumentException("Invalid RT frame size");
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        try (var mapped = encoder.transientMemory().allocateStaging(bytes, 4, GpuBuffer.USAGE_COPY_SRC)) {
            copyFlipped(rgba, mapped.data(), width, height);
            encoder.copyBufferToTexture(mapped.slice(), 0, 0, width, height, texture, 0, 0, width, height, 0, 0);
        }
        return true;
    }
    public static void copyFlipped(ByteBuffer source, ByteBuffer destination, int width, int height) {
        int stride = Math.multiplyExact(width, 4), start = source.position();
        for (int y = height - 1; y >= 0; y--) {
            ByteBuffer row = source.duplicate();
            row.position(start + y * stride).limit(start + (y + 1) * stride);
            destination.put(row);
        }
    }
}
