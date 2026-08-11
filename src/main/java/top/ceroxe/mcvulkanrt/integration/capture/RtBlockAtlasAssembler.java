package top.ceroxe.mcvulkanrt.integration.capture;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Objects;
import top.ceroxe.rt.renderer.api.TextureAsset;

/**
 * Pure CPU reconstruction of Minecraft's initial atlas blit.
 *
 * <p>Minecraft renders every sprite into its stitched rectangle and samples the sprite with
 * {@code uv = [0,1]} expanded by padding, using nearest/clamp sampling.  Reproducing that
 * operation here keeps G4 independent of a GPU readback and makes the edge behavior testable
 * with synthetic images.</p>
 */
public final class RtBlockAtlasAssembler {
    private RtBlockAtlasAssembler() {
    }

    public record Mip(int width, int height, ByteBuffer rgba8) {
        public Mip {
            if (width <= 0 || height <= 0) throw new IllegalArgumentException("mip extent must be positive");
            ByteBuffer source = Objects.requireNonNull(rgba8, "rgba8").duplicate();
            long expected = Math.multiplyExact(Math.multiplyExact((long) width, height), 4L);
            if (!source.isDirect() || source.remaining() != expected) {
                throw new IllegalArgumentException("mip must be an exact direct RGBA8 image");
            }
            rgba8 = source.slice().order(ByteOrder.nativeOrder()).asReadOnlyBuffer();
        }
    }

    public record Sprite(
            int x,
            int y,
            int padding,
            int width,
            int height,
            int frameIndex,
            int frameRowSize,
            List<Mip> mips
    ) {
        public Sprite {
            if (x < 0 || y < 0 || padding < 0 || width <= 0 || height <= 0
                    || frameIndex < 0 || frameRowSize <= 0) {
                throw new IllegalArgumentException("sprite metadata outside atlas bounds");
            }
            mips = List.copyOf(Objects.requireNonNull(mips, "mips"));
            if (mips.isEmpty()) throw new IllegalArgumentException("sprite mip chain is empty");
        }
    }

    public static RtResolvedTexture assemble(
            long textureId,
            long revision,
            int atlasWidth,
            int atlasHeight,
            int mipLevelCount,
            List<Sprite> sprites
    ) {
        if (atlasWidth <= 0 || atlasHeight <= 0 || mipLevelCount <= 0) {
            throw new IllegalArgumentException("atlas extent or mip count is invalid");
        }
        if (mipLevelCount > TextureAsset.maximumMipLevelCount(atlasWidth, atlasHeight)) {
            throw new IllegalArgumentException("atlas mip count exceeds its extent");
        }
        List<Sprite> inputs = List.copyOf(Objects.requireNonNull(sprites, "sprites"));
        long required = TextureAsset.requiredByteCount(atlasWidth, atlasHeight, mipLevelCount);
        if (required > RtResolvedTexture.MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("atlas payload exceeds bounded memory limit");
        }
        ByteBuffer output = ByteBuffer.allocateDirect(Math.toIntExact(required))
                .order(ByteOrder.nativeOrder());
        long fingerprint = 0xCBF2_9CE4_8422_2325L;
        for (int level = 0; level < mipLevelCount; level++) {
            int levelWidth = Math.max(1, atlasWidth >>> level);
            int levelHeight = Math.max(1, atlasHeight >>> level);
            int levelBase = levelOffset(atlasWidth, atlasHeight, level);
            for (Sprite sprite : inputs) {
                if (level >= sprite.mips().size()) {
                    throw new IllegalArgumentException("sprite mip chain is shorter than atlas chain");
                }
                Mip source = sprite.mips().get(level);
                int sourceFrameWidth = Math.max(1, sprite.width() >>> level);
                int sourceFrameHeight = Math.max(1, sprite.height() >>> level);
                int frameX = Math.multiplyExact(sprite.frameIndex() % sprite.frameRowSize(), sourceFrameWidth);
                int frameY = Math.multiplyExact(sprite.frameIndex() / sprite.frameRowSize(), sourceFrameHeight);
                if (frameX + sourceFrameWidth > source.width()
                        || frameY + sourceFrameHeight > source.height()) {
                    throw new IllegalArgumentException("sprite animation frame exceeds source mip");
                }
                int destinationX = sprite.x() >>> level;
                int destinationY = sprite.y() >>> level;
                int destinationWidth = Math.max(1, (sprite.width() + (sprite.padding() * 2)) >>> level);
                int destinationHeight = Math.max(1, (sprite.height() + (sprite.padding() * 2)) >>> level);
                if (destinationX + destinationWidth > levelWidth
                        || destinationY + destinationHeight > levelHeight) {
                    throw new IllegalArgumentException("sprite padded rectangle exceeds atlas mip");
                }
                for (int dy = 0; dy < destinationHeight; dy++) {
                    double v = ((dy + 0.5D) / destinationHeight)
                            * (1.0D + 2.0D * sprite.padding() / sprite.height())
                            - (double) sprite.padding() / sprite.height();
                    int sourceY = clamp((int) Math.floor(v * sourceFrameHeight), 0, sourceFrameHeight - 1);
                    for (int dx = 0; dx < destinationWidth; dx++) {
                        double u = ((dx + 0.5D) / destinationWidth)
                                * (1.0D + 2.0D * sprite.padding() / sprite.width())
                                - (double) sprite.padding() / sprite.width();
                        int sourceX = clamp((int) Math.floor(u * sourceFrameWidth), 0, sourceFrameWidth - 1);
                        int sourceOffset = ((frameY + sourceY) * source.width() + frameX + sourceX) * 4;
                        int destinationOffset = levelBase
                                + ((destinationY + dy) * levelWidth + destinationX + dx) * 4;
                        for (int channel = 0; channel < 4; channel++) {
                            byte value = source.rgba8().get(sourceOffset + channel);
                            output.put(destinationOffset + channel, value);
                            fingerprint = mix(fingerprint, Byte.toUnsignedInt(value));
                        }
                    }
                }
            }
        }
        output.position(0).limit(Math.toIntExact(required));
        return RtResolvedTexture.of(
                textureId, revision, atlasWidth, atlasHeight, mipLevelCount,
                fingerprint == 0L ? 1L : fingerprint, output.asReadOnlyBuffer());
    }

    private static int clamp(int value, int low, int high) {
        return Math.max(low, Math.min(high, value));
    }

    private static int levelOffset(int width, int height, int level) {
        if (level == 0) return 0;
        return Math.toIntExact(TextureAsset.requiredByteCount(width, height, level));
    }

    private static long mix(long hash, long value) {
        return (hash ^ value) * 0x1000_0000_01B3L;
    }
}
