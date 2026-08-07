package top.ceroxe.mcvulkanrt.integration.asset;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import top.ceroxe.mcvulkanrt.mixin.SpriteAnimatedTextureAccessor;
import top.ceroxe.mcvulkanrt.mixin.SpriteAnimationFrameAccessor;
import top.ceroxe.mcvulkanrt.mixin.SpriteContentsAccessor;

import java.util.List;

/** Reload-thread adapter from private validated Minecraft metadata to a detached timeline. */
final class RtSpriteAnimationFreezer {
    private RtSpriteAnimationFreezer() {
    }

    static RtAnimatedTextureTimeline freeze(
            SpriteContents contents,
            String logicalKey,
            long textureId
    ) {
        Object rawAnimation = ((RtSpriteAnimationMetadataCarrier) (Object) contents)
                .mcvulkanrt$animationMetadata();
        if (rawAnimation == null) return null;
        SpriteAnimatedTextureAccessor animation = (SpriteAnimatedTextureAccessor) rawAnimation;
        List<?> sourceFrames = animation.mcvulkanrt$frames();
        if (sourceFrames.size() <= 1) return null;

        int[] frameIndices = new int[sourceFrames.size()];
        int[] frameDurations = new int[sourceFrames.size()];
        int maximumFrame = -1;
        for (int index = 0; index < sourceFrames.size(); index++) {
            SpriteAnimationFrameAccessor frame = (SpriteAnimationFrameAccessor) sourceFrames.get(index);
            frameIndices[index] = frame.mcvulkanrt$index();
            frameDurations[index] = frame.mcvulkanrt$time();
            maximumFrame = Math.max(maximumFrame, frameIndices[index]);
        }

        int width = contents.width();
        int height = contents.height();
        int rowSize = animation.mcvulkanrt$frameRowSize();
        SpriteContentsAccessor accessor = (SpriteContentsAccessor) (Object) contents;
        NativeImage image = accessor.mcvulkanrt$originalImage();
        NativeImage[] mipImages = accessor.mcvulkanrt$byMipLevel();
        int imageRows = image.getHeight() / height;
        int totalFrames = Math.multiplyExact(rowSize, imageRows);
        if (rowSize <= 0 || image.getWidth() / width != rowSize
                || maximumFrame >= totalFrames) {
            throw new IllegalStateException("validated sprite animation geometry diverged at freeze");
        }

        byte[][] framePixels = new byte[totalFrames][];
        for (int frameIndex : frameIndices) {
            if (framePixels[frameIndex] != null) continue;
            framePixels[frameIndex] = copyMipChain(
                    mipImages, width, height, rowSize, frameIndex
            );
        }
        return RtAnimatedTextureTimeline.create(
                logicalKey, textureId, width, height, mipImages.length,
                frameIndices, frameDurations, animation.mcvulkanrt$interpolateFrames(), framePixels
        );
    }

    static byte[] copyStaticFrame(SpriteContents contents) {
        NativeImage[] images = ((SpriteContentsAccessor) (Object) contents).mcvulkanrt$byMipLevel();
        NativeImage image = images[0];
        return copyMipChain(images, contents.width(), contents.height(),
                image.getWidth() / contents.width(), 0);
    }

    static int mipLevelCount(SpriteContents contents) {
        return ((SpriteContentsAccessor) (Object) contents).mcvulkanrt$byMipLevel().length;
    }

    private static byte[] copyMipChain(
            NativeImage[] images,
            int width,
            int height,
            int rowSize,
            int frameIndex
    ) {
        if (images == null || images.length == 0) {
            throw new IllegalStateException("sprite mip chain is empty");
        }
        int bytes = Math.toIntExact(top.ceroxe.rt.renderer.api.TextureAsset.requiredByteCount(
                width, height, images.length
        ));
        byte[] rgba8 = new byte[bytes];
        int cursor = 0;
        for (int level = 0; level < images.length; level++) {
            NativeImage image = images[level];
            int mipWidth = Math.max(1, width >> level);
            int mipHeight = Math.max(1, height >> level);
            int originX = frameIndex % rowSize * width >> level;
            int originY = frameIndex / rowSize * height >> level;
            if (image == null || originX < 0 || originY < 0
                    || originX + mipWidth > image.getWidth()
                    || originY + mipHeight > image.getHeight()) {
                throw new IllegalStateException("sprite mip geometry diverged at freeze");
            }
            cursor = copyFrame(
                    image, originX, originY, mipWidth, mipHeight, rgba8, cursor
            );
        }
        if (cursor != rgba8.length) {
            throw new IllegalStateException("sprite mip byte count diverged at freeze");
        }
        return rgba8;
    }

    private static int copyFrame(
            NativeImage image,
            int originX,
            int originY,
            int width,
            int height,
            byte[] rgba8,
            int cursor
    ) {
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = image.getPixel(originX + x, originY + y);
                rgba8[cursor++] = (byte) (argb >>> 16);
                rgba8[cursor++] = (byte) (argb >>> 8);
                rgba8[cursor++] = (byte) argb;
                rgba8[cursor++] = (byte) (argb >>> 24);
            }
        }
        return cursor;
    }
}
