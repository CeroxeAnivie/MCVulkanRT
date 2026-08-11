package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.server.packs.resources.ResourceManager;
import top.ceroxe.mcvulkanrt.integration.asset.RtExternalTextureResourceGeneration;

/**
 * Process-global, generation-stamped source for capture-first standalone textures.
 *
 * <p>This owner intentionally does not depend on the retired model/resource catalog. The
 * resource manager remains Minecraft-owned; this class publishes only the immutable generation
 * pairing needed by the bounded prepared-geometry worker.</p>
 */
public final class RtCaptureFirstExternalTextureResources {
    private static final AtomicReference<RtExternalTextureResourceGeneration> CURRENT =
            new AtomicReference<>();

    private RtCaptureFirstExternalTextureResources() {
    }

    /** Invalidates worker admission before a new block-atlas generation becomes visible. */
    public static void invalidate() {
        CURRENT.setRelease(null);
    }

    /** Publishes the Minecraft resource view paired with one completed atlas generation. */
    public static void publish(long generation, ResourceManager resources) {
        if (generation <= 0L) {
            throw new IllegalArgumentException("capture-first resource generation must be positive");
        }
        CURRENT.setRelease(RtExternalTextureResourceGeneration.forResources(
                generation, Objects.requireNonNull(resources, "resources")
        ));
    }

    /** Returns a source only when it belongs to the caller's exact resource generation. */
    static RtExternalTextureResourceGeneration current(long expectedGeneration) {
        RtExternalTextureResourceGeneration candidate = CURRENT.getAcquire();
        return candidate != null && candidate.generation() == expectedGeneration
                ? candidate : null;
    }
}
