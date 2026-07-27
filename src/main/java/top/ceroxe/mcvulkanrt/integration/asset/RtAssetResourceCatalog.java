package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.client.resources.model.ModelManager;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Atomic production publication point; old generations remain valid through snapshot references. */
public final class RtAssetResourceCatalog {
    private static final AtomicLong NEXT_GENERATION = new AtomicLong();
    private static final AtomicReference<RtAssetResourceGeneration> CURRENT =
            new AtomicReference<>(RtAssetResourceGeneration.unavailable());

    private RtAssetResourceCatalog() {
    }

    public static RtAssetResourceGeneration current() {
        return CURRENT.getAcquire();
    }

    public static long publish(ModelManager modelManager) {
        long generation = NEXT_GENERATION.updateAndGet(previous -> {
            if (previous == Long.MAX_VALUE) throw new IllegalStateException("resource generation overflow");
            return previous + 1L;
        });
        RtAssetResourceGeneration built = RtAssetResourceCatalogBuilder.build(modelManager, generation);
        CURRENT.setRelease(built);
        return generation;
    }
}
