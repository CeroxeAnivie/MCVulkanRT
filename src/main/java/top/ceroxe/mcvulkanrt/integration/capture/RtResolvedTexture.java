package top.ceroxe.mcvulkanrt.integration.capture;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;
import top.ceroxe.rt.renderer.api.TextureAsset;

/**
 * One detached, generation-stamped Minecraft texture payload.
 *
 * <p>The producer allocates the buffer once, fills it before publication, and exposes only
 * read-only duplicates afterwards.  The class deliberately has no Minecraft or GPU references;
 * this is the ownership boundary consumed by the G4 API translator.</p>
 */
public final class RtResolvedTexture {
    public static final long MAX_PAYLOAD_BYTES = 512L * 1024L * 1024L;

    private final long textureId;
    private final long revision;
    private final int width;
    private final int height;
    private final int mipLevelCount;
    private final long contentFingerprint;
    private final ByteBuffer rgba8;

    private RtResolvedTexture(
            long textureId,
            long revision,
            int width,
            int height,
            int mipLevelCount,
            long contentFingerprint,
            ByteBuffer rgba8
    ) {
        if (textureId == 0L) throw new IllegalArgumentException("texture identity must be non-zero");
        if (revision <= 0L) throw new IllegalArgumentException("texture revision must be positive");
        if (contentFingerprint == 0L) {
            throw new IllegalArgumentException("texture content fingerprint must be non-zero");
        }
        long required = TextureAsset.requiredByteCount(width, height, mipLevelCount);
        if (required > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("texture payload exceeds bounded memory limit");
        }
        ByteBuffer source = Objects.requireNonNull(rgba8, "rgba8").duplicate();
        if (!source.isDirect() || !source.isReadOnly() || source.remaining() != required) {
            throw new IllegalArgumentException("texture payload must be an exact read-only direct mip chain");
        }
        this.textureId = textureId;
        this.revision = revision;
        this.width = width;
        this.height = height;
        this.mipLevelCount = mipLevelCount;
        this.contentFingerprint = contentFingerprint;
        this.rgba8 = source.slice().order(ByteOrder.nativeOrder()).asReadOnlyBuffer();
    }

    /** Creates a detached texture from an already-owned read-only direct mip chain. */
    public static RtResolvedTexture of(
            long textureId,
            long revision,
            int width,
            int height,
            int mipLevelCount,
            long contentFingerprint,
            ByteBuffer rgba8
    ) {
        return new RtResolvedTexture(
                textureId, revision, width, height, mipLevelCount, contentFingerprint, rgba8);
    }

    public long textureId() { return textureId; }
    public long revision() { return revision; }
    public int width() { return width; }
    public int height() { return height; }
    public int mipLevelCount() { return mipLevelCount; }
    public long contentFingerprint() { return contentFingerprint; }

    /** Returns an independent read-only view positioned at the first byte. */
    public ByteBuffer rgba8() { return rgba8.duplicate(); }

    public int mipWidth(int level) {
        checkLevel(level);
        return Math.max(1, width >>> level);
    }

    public int mipHeight(int level) {
        checkLevel(level);
        return Math.max(1, height >>> level);
    }

    public int mipByteOffset(int level) {
        checkLevel(level);
        return level == 0 ? 0 : Math.toIntExact(TextureAsset.requiredByteCount(width, height, level));
    }

    private void checkLevel(int level) {
        if (level < 0 || level >= mipLevelCount) {
            throw new IllegalArgumentException("mip level outside texture generation");
        }
    }
}
