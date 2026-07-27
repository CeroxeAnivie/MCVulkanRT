package top.ceroxe.mcvulkanrt.integration.asset;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Process-lifetime stable API IDs. Namespaces make cross-asset collisions impossible. */
final class RtStableAssetIdLedger {
    private static final int MAX_IDS_PER_NAMESPACE = 1 << 20;
    private static final long COUNTER_MASK = (1L << 58) - 1L;
    private static final Map<String, Long> TEXTURES = new HashMap<>();
    private static final Map<String, Long> MATERIALS = new HashMap<>();

    private RtStableAssetIdLedger() {
    }

    static synchronized long texture(String key) {
        return allocate(TEXTURES, 1L, key);
    }

    static synchronized long material(String key) {
        return allocate(MATERIALS, 2L, key);
    }

    private static long allocate(Map<String, Long> ids, long namespace, String key) {
        String checkedKey = Objects.requireNonNull(key, "key");
        Long existing = ids.get(checkedKey);
        if (existing != null) return existing;
        if (ids.size() >= MAX_IDS_PER_NAMESPACE) {
            throw new IllegalStateException("stable resource ID ledger capacity exhausted");
        }
        long ordinal = ids.size() + 1L;
        if ((ordinal & ~COUNTER_MASK) != 0L) throw new IllegalStateException("asset ID counter overflow");
        long id = namespace << 58 | ordinal;
        ids.put(checkedKey, id);
        return id;
    }
}
