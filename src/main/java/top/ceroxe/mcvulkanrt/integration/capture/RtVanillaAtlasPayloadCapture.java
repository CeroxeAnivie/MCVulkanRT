package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;
import top.ceroxe.mcvulkanrt.integration.asset.RtStableAssetIdLedger;

/**
 * CPU-owned atlas registry for final prepared geometry.
 *
 * <p>Every publication is assembled before vanilla releases the sprite NativeImages. The worker
 * side sees only detached read-only buffers keyed by the exact atlas identifier.</p>
 */
public final class RtVanillaAtlasPayloadCapture {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");
    private static final ConcurrentHashMap<String, RtResolvedTexture> LATEST =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, AtomicLong> REVISIONS =
            new ConcurrentHashMap<>();

    private RtVanillaAtlasPayloadCapture() {
    }

    public static boolean enabled() {
        return RtClientRuntimeProfile.current() == RtClientRuntimeProfile.G6_WORLD_COMPOSITION;
    }

    public static Prepared prepare(Identifier location, SpriteLoader.Preparations preparations) {
        if (!enabled()) return null;
        // The terrain lane already assembles the block atlas. Reuse that exact publication rather
        // than doubling reload CPU time and direct-memory residency.
        if (TextureAtlas.LOCATION_BLOCKS.equals(location)) return null;
        String key = Objects.requireNonNull(location, "location").toString();
        long textureId = RtStableAssetIdLedger.texture("minecraft-atlas\0" + key);
        return new Prepared(key, RtVanillaBlockAtlasPayloadCapture.assemble(textureId, preparations));
    }

    public static RtResolvedTexture commit(Prepared prepared) {
        if (prepared == null) return null;
        long revision = REVISIONS.computeIfAbsent(prepared.location, ignored -> new AtomicLong())
                .updateAndGet(previous -> {
                    if (previous == Long.MAX_VALUE) {
                        throw new IllegalStateException("atlas revision exhausted");
                    }
                    return previous + 1L;
                });
        RtResolvedTexture candidate = prepared.payload;
        RtResolvedTexture published = RtResolvedTexture.of(
                candidate.textureId(), revision, candidate.width(), candidate.height(),
                candidate.mipLevelCount(), candidate.contentFingerprint(), candidate.rgba8());
        LATEST.put(prepared.location, published);
        return published;
    }

    public static RtResolvedTexture latest(String location) {
        if (location == null) return null;
        if (TextureAtlas.LOCATION_BLOCKS.toString().equals(location)) {
            return RtVanillaBlockAtlasPayloadCapture.latest();
        }
        return LATEST.get(location);
    }

    /** Bounded diagnostic snapshot; it never exposes the mutable map to worker callers. */
    static String availableLocations() {
        ArrayList<String> locations = new ArrayList<>(LATEST.keySet());
        Collections.sort(locations);
        if (locations.size() > 32) {
            locations.subList(32, locations.size()).clear();
            locations.add("...truncated");
        }
        return locations.toString();
    }

    public static void reject(Identifier location, RuntimeException failure) {
        LOGGER.error("MCVulkanRT capture-first atlas: state=BLOCKED location={} detail={}",
                location, failure.getMessage() == null
                        ? failure.getClass().getSimpleName() : failure.getMessage());
    }

    public static void reset() {
        LATEST.clear();
        REVISIONS.clear();
    }

    public static final class Prepared {
        private final String location;
        private final RtResolvedTexture payload;

        private Prepared(String location, RtResolvedTexture payload) {
            this.location = location;
            this.payload = payload;
        }
    }
}
