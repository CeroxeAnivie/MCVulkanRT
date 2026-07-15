package top.ceroxe.mcvulkanrt.bridge.material;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

import java.nio.ByteBuffer;

/** Locks stable, upload-driven runtime texture mirroring without GPU readback. */
public final class RtRuntimeTextureMirrorSelfTest {
    private RtRuntimeTextureMirrorSelfTest() {
    }

    public static void main(String[] args) {
        publishesRuntimeAtlasLazilyWithStableIdentity();
        expandsSingleChannelFontMasksToWhiteRgba();
        System.out.println("RtRuntimeTextureMirrorSelfTest passed");
    }

    private static void publishesRuntimeAtlasLazilyWithStableIdentity() {
        FakeTexture texture = new FakeTexture("font/color", GpuFormat.RGBA8_UNORM, 2, 1);
        FakeTextureView view = new FakeTextureView(texture);
        RtRuntimeTextureMirror.trackFontTexture(texture);
        long revisionBeforeUpload = RtTextureCatalog.revision();
        RtRuntimeTextureMirror.observeWrite(
                texture,
                ByteBuffer.wrap(new byte[]{
                        (byte) 255, 0, 0, (byte) 255,
                        0, (byte) 255, 0, 64
                }),
                0, 0, 0, 0, 2, 1
        );
        require(RtTextureCatalog.revision() == revisionBeforeUpload,
                "runtime upload observation must not publish a catalog generation eagerly");
        RtRuntimeTextureMirror.RegisteredTexture first = RtRuntimeTextureMirror.publishFontTexture(view);
        require(first.textureId() > RtTextureCatalog.MISSING_TEXTURE_ID && first.hasTransparentTexels(),
                "first font atlas use must publish the mirrored RGBA pixels");
        long firstRevision = RtTextureCatalog.revision();
        RtRuntimeTextureMirror.RegisteredTexture second = RtRuntimeTextureMirror.publishFontTexture(view);
        require(second.textureId() == first.textureId() && RtTextureCatalog.revision() == firstRevision,
                "clean runtime atlas reuse must retain its stable id without catalog churn");
    }

    private static void expandsSingleChannelFontMasksToWhiteRgba() {
        FakeTexture texture = new FakeTexture("font/mask", GpuFormat.R8_UNORM, 1, 1);
        FakeTextureView view = new FakeTextureView(texture);
        RtRuntimeTextureMirror.trackFontTexture(texture);
        RtRuntimeTextureMirror.observeWrite(texture, ByteBuffer.wrap(new byte[]{32}), 0, 0, 0, 0, 1, 1);
        RtRuntimeTextureMirror.RegisteredTexture registered = RtRuntimeTextureMirror.publishFontTexture(view);
        require(registered.textureId() > RtTextureCatalog.MISSING_TEXTURE_ID
                        && registered.hasTransparentTexels(),
                "single-channel glyph masks must publish as transparent white RT textures");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeTexture extends GpuTexture {
        private boolean closed;

        private FakeTexture(String label, GpuFormat format, int width, int height) {
            super(USAGE_COPY_DST | USAGE_TEXTURE_BINDING, label, format, width, height, 1, 1);
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }
    }

    private static final class FakeTextureView extends GpuTextureView {
        private boolean closed;

        private FakeTextureView(GpuTexture texture) {
            super(texture, 0, 1);
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }
    }
}
