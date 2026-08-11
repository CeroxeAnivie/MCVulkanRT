package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;
import top.ceroxe.mcvulkanrt.integration.asset.RtSpriteAnimationMetadataCarrier;
import top.ceroxe.mcvulkanrt.mixin.SpriteAnimatedTextureAccessor;
import top.ceroxe.mcvulkanrt.mixin.SpriteAnimationFrameAccessor;
import top.ceroxe.mcvulkanrt.mixin.SpriteContentsAccessor;
import top.ceroxe.mcvulkanrt.mixin.TextureAtlasSpriteAccessor;

/**
 * Captures a complete block-atlas mip chain while Minecraft still owns its NativeImages.
 *
 * <p>This is intentionally a reload-boundary operation.  The runtime never keeps a
 * {@link SpriteContents}, {@link TextureAtlasSprite}, or NativeImage reference after
 * {@link #prepare(SpriteLoader.Preparations)} returns.</p>
 */
public final class RtVanillaBlockAtlasPayloadCapture {
    public static final String ENABLE_PROPERTY = "mcvulkanrt.captureFirst.apiTranslation";
    private static final long TEXTURE_ID = RtTerrainCaptureRuntime.BLOCK_ATLAS_TEXTURE_ID;
    private static final AtomicReference<RtResolvedTexture> LATEST = new AtomicReference<>();
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(
            "MCVulkanRT/CaptureFirst");

    private RtVanillaBlockAtlasPayloadCapture() {
    }

    public static boolean enabled() {
        return RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION
                || Boolean.getBoolean(ENABLE_PROPERTY);
    }

    /** Builds a detached candidate before vanilla begins the GPU upload. */
    public static Prepared prepare(SpriteLoader.Preparations preparations) {
        if (!enabled()) return null;
        return new Prepared(assemble(TEXTURE_ID, preparations));
    }

    /** Shared CPU atlas assembly used by the final-geometry material path. */
    static RtResolvedTexture assemble(long textureId, SpriteLoader.Preparations preparations) {
        if (preparations == null || preparations.width() <= 0 || preparations.height() <= 0
                || preparations.mipLevel() < 0) {
            throw new IllegalArgumentException("atlas preparations are invalid");
        }
        CompletableFuture<Void> ready = preparations.readyForUpload();
        if (ready == null || !ready.isDone() || ready.isCompletedExceptionally()) {
            throw new IllegalStateException("atlas CPU mip preparation is not complete");
        }
        ready.join();
        List<RtBlockAtlasAssembler.Sprite> sprites = new ArrayList<>(preparations.regions().size());
        for (TextureAtlasSprite sprite : preparations.regions().values()) {
            if (sprite == null || sprite.contents() == null) {
                throw new IllegalStateException("atlas contains a null sprite");
            }
            SpriteContents contents = sprite.contents();
            SpriteContentsAccessor contentsAccessor = (SpriteContentsAccessor) (Object) contents;
            var sourceMips = contentsAccessor.mcvulkanrt$byMipLevel();
            if (sourceMips == null || sourceMips.length < preparations.mipLevel() + 1) {
                throw new IllegalStateException("sprite mip chain is shorter than atlas preparation");
            }
            int frameIndex = 0;
            int frameRowSize = 1;
            Object rawAnimation = ((RtSpriteAnimationMetadataCarrier) (Object) contents)
                    .mcvulkanrt$animationMetadata();
            if (rawAnimation != null) {
                SpriteAnimatedTextureAccessor animation = (SpriteAnimatedTextureAccessor) rawAnimation;
                frameRowSize = animation.mcvulkanrt$frameRowSize();
                List<?> frames = animation.mcvulkanrt$frames();
                if (frames == null || frames.isEmpty()) {
                    throw new IllegalStateException("animated sprite has no validated frames");
                }
                frameIndex = ((SpriteAnimationFrameAccessor) frames.get(0)).mcvulkanrt$index();
            }
            List<RtBlockAtlasAssembler.Mip> mips = new ArrayList<>(preparations.mipLevel() + 1);
            for (int level = 0; level <= preparations.mipLevel(); level++) {
                var image = sourceMips[level];
                if (image == null) throw new IllegalStateException("sprite mip image is null");
                mips.add(new RtBlockAtlasAssembler.Mip(
                        image.getWidth(), image.getHeight(), image.getPixelBytes()));
            }
            sprites.add(new RtBlockAtlasAssembler.Sprite(
                    sprite.getX(), sprite.getY(),
                    ((TextureAtlasSpriteAccessor) (Object) sprite).mcvulkanrt$padding(),
                    contents.width(), contents.height(), frameIndex, frameRowSize, mips));
        }
        // Revision is assigned only after vanilla's upload returns successfully.  The temporary
        // positive value satisfies the detached payload invariant without publishing the candidate.
        return RtBlockAtlasAssembler.assemble(
                textureId, 1L, preparations.width(), preparations.height(),
                preparations.mipLevel() + 1, sprites);
    }

    /** Publishes a prepared candidate after vanilla has completed its upload. */
    public static RtResolvedTexture commit(Prepared prepared, long revision) {
        if (prepared == null) return null;
        if (revision <= 0L) throw new IllegalArgumentException("atlas revision must be positive");
        RtResolvedTexture candidate = prepared.payload;
        RtResolvedTexture published = RtResolvedTexture.of(
                candidate.textureId(), revision, candidate.width(), candidate.height(),
                candidate.mipLevelCount(), candidate.contentFingerprint(), candidate.rgba8());
        LATEST.set(published);
        return published;
    }

    public static RtResolvedTexture latest() {
        return LATEST.get();
    }

    /** Records a capture failure without changing vanilla's upload outcome. */
    public static void reject(RuntimeException failure) {
        LOGGER.error("MCVulkanRT capture-first block atlas: state=BLOCKED code=ATLAS_PAYLOAD detail={}",
                failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage());
    }

    public static void reset() {
        LATEST.set(null);
    }

    public static final class Prepared {
        private final RtResolvedTexture payload;

        private Prepared(RtResolvedTexture payload) {
            this.payload = payload;
        }

        public long fingerprint() {
            return payload.contentFingerprint();
        }
    }
}
