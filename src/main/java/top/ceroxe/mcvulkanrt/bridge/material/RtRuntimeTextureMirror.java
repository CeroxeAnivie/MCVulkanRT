package top.ceroxe.mcvulkanrt.bridge.material;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

/** Mirrors runtime-created font atlas uploads into stable renderer-owned RT textures. */
public final class RtRuntimeTextureMirror {
    private static final Object LOCK = new Object();
    private static final Map<GpuTexture, TextureMirror> TEXTURES = new WeakHashMap<>();

    private RtRuntimeTextureMirror() {
    }

    public static void trackFontTexture(GpuTexture texture) {
        Objects.requireNonNull(texture, "texture");
        GpuFormat format = texture.getFormat();
        if (format != GpuFormat.R8_UNORM && format != GpuFormat.RGBA8_UNORM) {
            throw new IllegalArgumentException("font atlas must use R8 or RGBA8 UNORM storage");
        }
        synchronized (LOCK) {
            TEXTURES.computeIfAbsent(texture, TextureMirror::new);
        }
    }

    public static void observeWrite(
            GpuTexture destination,
            ByteBuffer source,
            int mipLevel,
            int depthOrLayer,
            int destinationX,
            int destinationY,
            int width,
            int height
    ) {
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(source, "source");
        if (mipLevel != 0 || depthOrLayer != 0 || width <= 0 || height <= 0) {
            return;
        }
        GpuFormat format = destination.getFormat();
        if (format != GpuFormat.R8_UNORM && format != GpuFormat.RGBA8_UNORM) {
            return;
        }
        int bytesPerPixel = format.blockSize();
        int requiredBytes = Math.multiplyExact(Math.multiplyExact(width, height), bytesPerPixel);
        ByteBuffer pixels = source.duplicate();
        if (pixels.remaining() < requiredBytes) {
            throw new IllegalArgumentException("runtime texture upload is smaller than its declared extent");
        }
        synchronized (LOCK) {
            TextureMirror mirror = TEXTURES.get(destination);
            if (mirror == null) {
                return;
            }
            mirror.write(
                    pixels,
                    destinationX,
                    destinationY,
                    width,
                    height,
                    format == GpuFormat.R8_UNORM
            );
        }
    }

    public static RegisteredTexture publishFontTexture(GpuTextureView textureView) {
        Objects.requireNonNull(textureView, "textureView");
        GpuTexture texture = Objects.requireNonNull(textureView.texture(), "textureView.texture");
        synchronized (LOCK) {
            TextureMirror mirror = TEXTURES.get(texture);
            if (mirror == null) {
                return new RegisteredTexture(RtTextureCatalog.MISSING_TEXTURE_ID, true);
            }
            return mirror.publish();
        }
    }

    public record RegisteredTexture(int textureId, boolean hasTransparentTexels) {
        public RegisteredTexture {
            if (textureId < 0) {
                throw new IllegalArgumentException("runtime texture id must not be negative");
            }
        }
    }

    private static final class TextureMirror {
        private final String name;
        private final int width;
        private final int height;
        private final int[] rgba8Pixels;
        private int textureId = -1;
        private boolean dirty;

        private TextureMirror(GpuTexture texture) {
            width = texture.getWidth(0);
            height = texture.getHeight(0);
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("runtime texture dimensions must be positive");
            }
            rgba8Pixels = new int[Math.multiplyExact(width, height)];
            name = "mcvulkanrt:runtime/"
                    + sanitize(texture.getLabel())
                    + '/'
                    + Integer.toUnsignedString(System.identityHashCode(texture), 16);
        }

        private void write(
                ByteBuffer source,
                int destinationX,
                int destinationY,
                int uploadWidth,
                int uploadHeight,
                boolean alphaMask
        ) {
            if (destinationX < 0 || destinationY < 0
                    || destinationX + uploadWidth > width
                    || destinationY + uploadHeight > height) {
                throw new IllegalArgumentException("runtime texture upload exceeds mirrored extent");
            }
            int sourceOffset = source.position();
            int bytesPerPixel = alphaMask ? 1 : 4;
            for (int row = 0; row < uploadHeight; row++) {
                int destinationRow = (destinationY + row) * width + destinationX;
                int sourceRow = sourceOffset + row * uploadWidth * bytesPerPixel;
                for (int column = 0; column < uploadWidth; column++) {
                    int pixelOffset = sourceRow + column * bytesPerPixel;
                    int red;
                    int green;
                    int blue;
                    int alpha;
                    if (alphaMask) {
                        red = 255;
                        green = 255;
                        blue = 255;
                        alpha = Byte.toUnsignedInt(source.get(pixelOffset));
                    } else {
                        red = Byte.toUnsignedInt(source.get(pixelOffset));
                        green = Byte.toUnsignedInt(source.get(pixelOffset + 1));
                        blue = Byte.toUnsignedInt(source.get(pixelOffset + 2));
                        alpha = Byte.toUnsignedInt(source.get(pixelOffset + 3));
                    }
                    rgba8Pixels[destinationRow + column] = red
                            | (green << 8)
                            | (blue << 16)
                            | (alpha << 24);
                }
            }
            dirty = true;
        }

        private RegisteredTexture publish() {
            if (textureId < 0) {
                RtTextureCatalog.RegisteredTexture registered = RtTextureCatalog.registerTexture(
                        name,
                        width,
                        height,
                        rgba8Pixels
                );
                textureId = registered.textureId();
                dirty = false;
                return new RegisteredTexture(textureId, registered.hasTransparentTexels());
            }
            if (dirty) {
                RtTextureCatalog.replaceTexturePixels(textureId, rgba8Pixels);
                dirty = false;
            }
            return new RegisteredTexture(textureId, true);
        }

        private static String sanitize(String label) {
            if (label == null || label.isBlank()) {
                return "unnamed";
            }
            StringBuilder result = new StringBuilder(label.length());
            for (int index = 0; index < label.length(); index++) {
                char character = label.charAt(index);
                result.append(Character.isLetterOrDigit(character) || character == '-' || character == '_'
                        ? character
                        : '_');
            }
            return result.toString();
        }
    }
}
