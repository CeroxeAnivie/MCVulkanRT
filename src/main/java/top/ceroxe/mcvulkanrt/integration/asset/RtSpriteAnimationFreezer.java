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
        NativeImage image = ((SpriteContentsAccessor) (Object) contents).mcvulkanrt$originalImage();
        int imageRows = image.getHeight() / height;
        int totalFrames = Math.multiplyExact(rowSize, imageRows);
        if (rowSize <= 0 || image.getWidth() / width != rowSize
                || maximumFrame >= totalFrames) {
            throw new IllegalStateException("validated sprite animation geometry diverged at freeze");
        }

        byte[][] framePixels = new byte[totalFrames][];
        for (int frameIndex : frameIndices) {
            if (framePixels[frameIndex] != null) continue;
            framePixels[frameIndex] = copyFrame(image, width, height, rowSize, frameIndex);
        }
        return RtAnimatedTextureTimeline.create(
                logicalKey, textureId, width, height,
                frameIndices, frameDurations, animation.mcvulkanrt$interpolateFrames(), framePixels
        );
    }

    static byte[] copyStaticFrame(SpriteContents contents) {
        NativeImage image = ((SpriteContentsAccessor) (Object) contents).mcvulkanrt$originalImage();
        return copyFrame(image, contents.width(), contents.height(),
                image.getWidth() / contents.width(), 0);
    }

    private static byte[] copyFrame(
            NativeImage image,
            int width,
            int height,
            int rowSize,
            int frameIndex
    ) {
        byte[] rgba8 = new byte[Math.multiplyExact(Math.multiplyExact(width, height), 4)];
        int originX = frameIndex % rowSize * width;
        int originY = frameIndex / rowSize * height;
        int cursor = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = image.getPixel(originX + x, originY + y);
                rgba8[cursor++] = (byte) (argb >>> 16);
                rgba8[cursor++] = (byte) (argb >>> 8);
                rgba8[cursor++] = (byte) argb;
                rgba8[cursor++] = (byte) (argb >>> 24);
            }
        }
        return rgba8;
    }
}
