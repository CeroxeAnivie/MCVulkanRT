package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.util.function.Supplier;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.PngInfo;
import net.minecraft.util.Unit;
import org.slf4j.Logger;

/** Optional PNG strip of sRGB color samples, owned by the photographic render path. */
final class PhotographicLut implements AutoCloseable {
    static final int GRADE = 7;
    static final Identifier RESOURCE = Identifier.fromNamespaceAndPath("mcvulkanrt", "textures/camera/color_lut.png");
    private static final int MAX_EDGE = 64;
    private static final int MAX_PNG_BYTES = 2 * 1024 * 1024;
    private static final int PNG_DIMENSIONS_BYTES = 24;
    private static final Logger LOGGER = LogUtils.getLogger();
    private final Supplier<ResourceManager> clientResources;
    // One manager for the client's lifetime. Releasing the GPU image must retain this registration.
    private ResourceManager resources;
    private boolean tried;
    private GpuTexture texture;
    private GpuTextureView view;

    PhotographicLut(Supplier<ResourceManager> clientResources) {
        this.clientResources = clientResources;
    }

    /** Called on the render thread. A missing or invalid strip is cached until reload or deselection. */
    GpuTextureView select(GpuDevice device, int grade) {
        if (grade != GRADE) {
            close();
            return null;
        }
        if (resources == null) {
            resources = clientResources.get();
            if (resources instanceof ReloadableResourceManager reloadable) {
                reloadable.registerReloadListener((state, preparation, barrier, apply) ->
                        barrier.wait(Unit.INSTANCE).thenRunAsync(this::close, apply));
            }
        }
        if (!tried) {
            tried = true;
            var resource = resources.getResource(RESOURCE);
            if (resource.isPresent()) {
                var entry = resource.get();
                try (var input = entry.open(); var image = readStrip(input)) {
                    texture = device.createTexture(() -> "MCVulkanRT photographic LUT", GpuTexture.USAGE_COPY_DST
                            | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM, image.getWidth(), image.getHeight(), 1, 1);
                    device.createCommandEncoder().writeToTexture(texture, image);
                    view = device.createTextureView(texture);
                } catch (IOException | RuntimeException failure) {
                    releaseTexture();
                    LOGGER.warn("Skipping photographic LUT: resource={}, pack={}, reason={}",
                            RESOURCE, entry.sourcePackId(), failure.getMessage());
                }
            }
        }
        return view;
    }

    // Check bounds before the native decoder allocates the image. N^2 by N covers N horizontal N-by-N blue slices.
    static NativeImage readStrip(InputStream input) throws IOException {
        var stream = new PushbackInputStream(input, PNG_DIMENSIONS_BYTES);
        byte[] header = stream.readNBytes(PNG_DIMENSIONS_BYTES);
        var info = PngInfo.fromBytes(header);
        int n = info.height();
        if (n < 2 || n > MAX_EDGE || info.width() != n * n) {
            throw new IOException("Expected N² × N with 2 ≤ N ≤ 64, got " + info.width() + " × " + n);
        }
        stream.unread(header);
        byte[] png = stream.readNBytes(MAX_PNG_BYTES + 1);
        if (png.length > MAX_PNG_BYTES) throw new IOException("PNG exceeds 2 MiB");
        return NativeImage.read(png);
    }

    @Override public void close() {
        releaseTexture();
        tried = false;
    }

    private void releaseTexture() {
        if (view != null) { view.close(); view = null; }
        if (texture != null) { texture.close(); texture = null; }
    }
}
