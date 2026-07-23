package top.ceroxe.mcvulkanrt.bridge.material;

import com.mojang.blaze3d.platform.NativeImage;

import java.util.Objects;

/**
 * Pure conversion from Minecraft-owned image storage to renderer-owned texel arrays.
 *
 * <p>Every returned array is newly owned by the bridge. Keeping frame bounds, mip-origin
 * scaling, and ARGB-to-RGBA conversion in one component prevents resource loading and
 * animation publication from developing subtly different pixel semantics.</p>
 */
final class VanillaTexturePixels {
    private VanillaTexturePixels() {
    }

    static int[][] snapshotMipArgb(NativeImage[] sourceMipImages) {
        Objects.requireNonNull(sourceMipImages, "sourceMipImages");
        if (sourceMipImages.length == 0) {
            throw new IllegalArgumentException("sprite mip chain must not be empty");
        }
        int[][] sourceMipArgb = new int[sourceMipImages.length][];
        for (int level = 0; level < sourceMipImages.length; level++) {
            NativeImage image = Objects.requireNonNull(sourceMipImages[level], "source mip image");
            sourceMipArgb[level] = image.getPixels();
        }
        return sourceMipArgb;
    }

    static int[] copyFrameRgba8(
            int[] sourceArgb,
            int imageWidth,
            int imageHeight,
            int frameWidth,
            int frameHeight,
            int frameIndex,
            int frameRowSize
    ) {
        Objects.requireNonNull(sourceArgb, "sourceArgb");
        if (imageWidth <= 0 || imageHeight <= 0 || frameWidth <= 0 || frameHeight <= 0 || frameRowSize <= 0) {
            throw new IllegalArgumentException("texture frame dimensions must be positive");
        }
        if (sourceArgb.length != Math.multiplyExact(imageWidth, imageHeight)) {
            throw new IllegalArgumentException("source image pixel count does not match dimensions");
        }
        if (frameIndex < 0) {
            throw new IllegalArgumentException("animation frame index must not be negative: " + frameIndex);
        }
        int frameX = Math.multiplyExact(frameIndex % frameRowSize, frameWidth);
        int frameY = Math.multiplyExact(frameIndex / frameRowSize, frameHeight);
        if (frameX + frameWidth > imageWidth || frameY + frameHeight > imageHeight) {
            throw new IllegalArgumentException("animation frame index exceeds source image bounds: " + frameIndex);
        }
        return copyRegionRgba8(sourceArgb, imageWidth, imageHeight, frameX, frameY, frameWidth, frameHeight);
    }

    static int[][] copyFrameMipRgba8(
            NativeImage[] sourceMipImages,
            int[][] sourceMipArgb,
            int frameWidth,
            int frameHeight,
            int frameIndex,
            int frameRowSize
    ) {
        Objects.requireNonNull(sourceMipImages, "sourceMipImages");
        Objects.requireNonNull(sourceMipArgb, "sourceMipArgb");
        if (sourceMipImages.length == 0 || sourceMipArgb.length != sourceMipImages.length) {
            throw new IllegalArgumentException("sprite mip images and pixels must describe one chain");
        }
        int[] imageWidths = new int[sourceMipImages.length];
        int[] imageHeights = new int[sourceMipImages.length];
        for (int level = 0; level < sourceMipImages.length; level++) {
            NativeImage image = Objects.requireNonNull(sourceMipImages[level], "source mip image");
            imageWidths[level] = image.getWidth();
            imageHeights[level] = image.getHeight();
        }
        return copyFrameMipRgba8(
                imageWidths, imageHeights, sourceMipArgb,
                frameWidth, frameHeight, frameIndex, frameRowSize
        );
    }

    static int[][] copyFrameMipRgba8(
            int[] imageWidths,
            int[] imageHeights,
            int[][] sourceMipArgb,
            int frameWidth,
            int frameHeight,
            int frameIndex,
            int frameRowSize
    ) {
        Objects.requireNonNull(imageWidths, "imageWidths");
        Objects.requireNonNull(imageHeights, "imageHeights");
        Objects.requireNonNull(sourceMipArgb, "sourceMipArgb");
        if (imageWidths.length == 0 || imageHeights.length != imageWidths.length
                || sourceMipArgb.length != imageWidths.length) {
            throw new IllegalArgumentException("sprite mip dimensions and pixels must describe one chain");
        }
        if (frameWidth <= 0 || frameHeight <= 0 || frameRowSize <= 0 || frameIndex < 0) {
            throw new IllegalArgumentException("sprite frame dimensions and index must be valid");
        }
        int frameColumn = frameIndex % frameRowSize;
        int frameRow = frameIndex / frameRowSize;
        int[][] frameMipPixels = new int[imageWidths.length][];
        for (int level = 0; level < imageWidths.length; level++) {
            int levelWidth = Math.max(1, frameWidth >> level);
            int levelHeight = Math.max(1, frameHeight >> level);
            int frameX = Math.multiplyExact(frameColumn, frameWidth) >> level;
            int frameY = Math.multiplyExact(frameRow, frameHeight) >> level;
            frameMipPixels[level] = copyRegionRgba8(
                    Objects.requireNonNull(sourceMipArgb[level], "source mip pixels"),
                    imageWidths[level], imageHeights[level],
                    frameX, frameY, levelWidth, levelHeight
            );
        }
        return frameMipPixels;
    }

    static boolean hasTransparentTexels(int[] rgba8Pixels) {
        Objects.requireNonNull(rgba8Pixels, "rgba8Pixels");
        for (int pixel : rgba8Pixels) {
            if (((pixel >>> 24) & 0xFF) < 255) return true;
        }
        return false;
    }

    private static int[] copyRegionRgba8(
            int[] sourceArgb,
            int imageWidth,
            int imageHeight,
            int x0,
            int y0,
            int width,
            int height
    ) {
        if (imageWidth <= 0 || imageHeight <= 0
                || sourceArgb.length != Math.multiplyExact(imageWidth, imageHeight)
                || x0 < 0 || y0 < 0 || width <= 0 || height <= 0
                || x0 + width > imageWidth || y0 + height > imageHeight) {
            throw new IllegalArgumentException("sprite mip frame exceeds source image bounds");
        }
        int[] pixels = new int[Math.multiplyExact(width, height)];
        for (int y = 0; y < height; y++) {
            int sourceRow = (y0 + y) * imageWidth + x0;
            int targetRow = y * width;
            for (int x = 0; x < width; x++) {
                pixels[targetRow + x] = argbToRgba8(sourceArgb[sourceRow + x]);
            }
        }
        return pixels;
    }

    private static int argbToRgba8(int argb) {
        int alpha = (argb >>> 24) & 0xFF;
        int red = (argb >>> 16) & 0xFF;
        int green = (argb >>> 8) & 0xFF;
        int blue = argb & 0xFF;
        return (red & 0xFF)
                | ((green & 0xFF) << 8)
                | ((blue & 0xFF) << 16)
                | ((alpha & 0xFF) << 24);
    }
}
