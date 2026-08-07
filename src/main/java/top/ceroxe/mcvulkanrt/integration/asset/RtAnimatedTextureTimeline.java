package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.rt.renderer.api.TextureAsset;

import java.util.Arrays;
import java.util.Objects;

/** Immutable vanilla-tick texture timeline; every phase keeps one stable public texture ID. */
final class RtAnimatedTextureTimeline {
    static final int MAX_PHASES = 1 << 14;
    static final long MAX_RETAINED_BYTES = 16L << 20;

    private final String logicalKey;
    private final TextureAsset[] phases;
    private final long retainedPixelBytes;

    private RtAnimatedTextureTimeline(
            String logicalKey,
            TextureAsset[] phases,
            long retainedPixelBytes
    ) {
        this.logicalKey = Objects.requireNonNull(logicalKey, "logicalKey");
        this.phases = phases;
        this.retainedPixelBytes = retainedPixelBytes;
    }

    static RtAnimatedTextureTimeline create(
            String logicalKey,
            long textureId,
            int width,
            int height,
            int[] frameIndices,
            int[] frameDurations,
            boolean interpolate,
            byte[][] framePixels
    ) {
        return create(logicalKey, textureId, width, height, 1,
                frameIndices, frameDurations, interpolate, framePixels);
    }

    static RtAnimatedTextureTimeline create(
            String logicalKey,
            long textureId,
            int width,
            int height,
            int mipLevelCount,
            int[] frameIndices,
            int[] frameDurations,
            boolean interpolate,
            byte[][] framePixels
    ) {
        Objects.requireNonNull(frameIndices, "frameIndices");
        Objects.requireNonNull(frameDurations, "frameDurations");
        Objects.requireNonNull(framePixels, "framePixels");
        if (textureId < 0L || width <= 0 || height <= 0
                || frameIndices.length <= 1 || frameIndices.length != frameDurations.length) {
            throw new IllegalArgumentException("animated texture metadata is invalid");
        }
        int pixelBytes = Math.toIntExact(TextureAsset.requiredByteCount(
                width, height, mipLevelCount
        ));
        int phaseCount = 0;
        for (int index = 0; index < frameIndices.length; index++) {
            int frame = frameIndices[index];
            int duration = frameDurations[index];
            if (frame < 0 || frame >= framePixels.length || duration <= 0
                    || framePixels[frame] == null || framePixels[frame].length != pixelBytes) {
                throw new IllegalArgumentException("animated texture frame is invalid");
            }
            phaseCount = Math.addExact(phaseCount, duration);
            if (phaseCount > MAX_PHASES) {
                throw new IllegalArgumentException("animated texture exceeds the phase bound");
            }
        }

        TextureAsset[] phases = new TextureAsset[phaseCount];
        TextureAsset[] exactFrames = new TextureAsset[framePixels.length];
        long retainedBytes = 0L;
        int cursor = 0;
        for (int entry = 0; entry < frameIndices.length; entry++) {
            int current = frameIndices[entry];
            int next = frameIndices[(entry + 1) % frameIndices.length];
            int duration = frameDurations[entry];
            TextureAsset exact = exactFrames[current];
            if (exact == null) {
                exact = texture(textureId, width, height, mipLevelCount, framePixels[current]);
                exactFrames[current] = exact;
                retainedBytes = Math.addExact(retainedBytes, pixelBytes);
            }
            phases[cursor++] = exact;
            for (int subFrame = 1; subFrame < duration; subFrame++) {
                if (!interpolate || current == next) {
                    phases[cursor++] = exact;
                    continue;
                }
                byte[] blended = blend(framePixels[current], framePixels[next], subFrame, duration);
                phases[cursor++] = texture(textureId, width, height, mipLevelCount, blended);
                retainedBytes = Math.addExact(retainedBytes, pixelBytes);
            }
            if (retainedBytes > MAX_RETAINED_BYTES) {
                throw new IllegalArgumentException("animated texture exceeds the retained-byte bound");
            }
        }
        return new RtAnimatedTextureTimeline(logicalKey, phases, retainedBytes);
    }

    String logicalKey() {
        return logicalKey;
    }

    int phaseCount() {
        return phases.length;
    }

    TextureAsset phase(int index) {
        return phases[index];
    }

    TextureAsset initialTexture() {
        return phases[0];
    }

    long retainedPixelBytes() {
        return retainedPixelBytes;
    }

    private static TextureAsset texture(long id, int width, int height, byte[] rgba8) {
        return texture(id, width, height, 1, rgba8);
    }

    private static TextureAsset texture(
            long id, int width, int height, int mipLevelCount, byte[] rgba8
    ) {
        TextureAsset.Builder builder = TextureAsset.builder(id, width, height)
                .addressModes(TextureAsset.AddressMode.CLAMP_TO_EDGE,
                        TextureAsset.AddressMode.CLAMP_TO_EDGE)
                .filter(TextureAsset.Filter.NEAREST);
        if (mipLevelCount == 1) builder.pixelsRgba8(rgba8);
        else builder.mipChainRgba8(mipLevelCount, rgba8);
        return builder
                .build();
    }

    private static byte[] blend(byte[] current, byte[] next, int subFrame, int duration) {
        byte[] result = Arrays.copyOf(current, current.length);
        // Vanilla encodes the interpolation progress into gl_VertexID at 1/1000 precision before
        // the RGBA8_UNORM shader mix. Preserve that truncation; using the exact rational phase can
        // differ by one channel LSB and makes the detached RT texture visibly drift from the atlas.
        float rawProgress = (float) subFrame / (float) duration;
        float vanillaProgress = (int) (rawProgress * 1000.0f) / 1000.0f;
        for (int index = 0; index < result.length; index++) {
            int from = Byte.toUnsignedInt(current[index]);
            int to = Byte.toUnsignedInt(next[index]);
            result[index] = (byte) Math.round(from + (to - from) * vanillaProgress);
        }
        return result;
    }
}
