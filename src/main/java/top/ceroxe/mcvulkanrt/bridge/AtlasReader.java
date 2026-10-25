package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** Read the actual composed atlas, including mod textures; never reconstruct resource packs. */
public final class AtlasReader implements AutoCloseable {
    public record Image(long revision, int width, int height, byte[] rgba) {
        public Image { rgba = rgba.clone(); }
        @Override public byte[] rgba() { return rgba.clone(); }
    }
    private GpuTexture source;
    private Image image;
    private boolean pending;
    private long epoch, revision, lastRead;

    public Image poll() {
        GpuTexture current = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTexture();
        if (current != source) { close(); source = current; }
        long now = System.nanoTime();
        if (!pending && (image == null || now - lastRead > 1_000_000_000L)) schedule(current, now);
        return image;
    }

    private void schedule(GpuTexture texture, long now) {
        if (texture.isClosed() || texture.getFormat() != GpuFormat.RGBA8_UNORM) return;
        int width = texture.getWidth(0), height = texture.getHeight(0);
        int bytes = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        long requestEpoch = epoch;
        GpuBuffer readback = RenderSystem.getDevice().createBuffer(() -> "MCVulkanRT atlas readback",
                GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, bytes);
        pending = true; lastRead = now;
        try {
            RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(texture, readback, 0, () -> {
                try (readback; var mapped = readback.map(true, false)) {
                    if (epoch != requestEpoch) return;
                    byte[] rgba = new byte[bytes]; mapped.data().duplicate().get(rgba);
                    image = new Image(++revision, width, height, rgba);
                } catch (RuntimeException failure) {
                    if (epoch == requestEpoch) image = null;
                    MCVulkanRTClient.LOG.warn("Atlas readback failed; original terrain remains active", failure);
                } finally { if (epoch == requestEpoch) pending = false; }
            }, 0);
        } catch (RuntimeException failure) { readback.close(); pending = false; throw failure; }
    }
    @Override public void close() { epoch++; source = null; image = null; pending = false; }
}
