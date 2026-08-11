package top.ceroxe.mcvulkanrt.integration.asset;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Stable API ID namespaces; bounded reload-scoped actor ordinals never enter the global maps. */
public final class RtStableAssetIdLedger {
    private static final int MAX_IDS_PER_NAMESPACE = 1 << 20;
    private static final long COUNTER_MASK = (1L << 58) - 1L;
    private static final Map<String, Long> TEXTURES = new HashMap<>();
    private static final Map<String, Long> MATERIALS = new HashMap<>();

    private RtStableAssetIdLedger() {
    }

    public static synchronized long texture(String key) {
        return allocate(TEXTURES, 1L, key);
    }

    public static synchronized long material(String key) {
        return allocate(MATERIALS, 2L, key);
    }

    public static long actorTexture(int generationOrdinal) {
        return generationScoped(3L, generationOrdinal);
    }

    public static long actorMaterial(int generationOrdinal) {
        return generationScoped(4L, generationOrdinal);
    }

    public static long actorMesh(int generationOrdinal) {
        return generationScoped(5L, generationOrdinal);
    }

    public static long actorInstance(int generationOrdinal) {
        return generationScoped(6L, generationOrdinal);
    }

    public static long transientTexture(int generationOrdinal) {
        return generationScoped(7L, generationOrdinal);
    }

    public static long transientMaterial(int generationOrdinal) {
        return generationScoped(8L, generationOrdinal);
    }

    public static long transientMesh(int generationOrdinal) {
        return generationScoped(9L, generationOrdinal);
    }

    public static long transientInstance(int generationOrdinal) {
        return generationScoped(10L, generationOrdinal);
    }

    /** IDs owned by the capture-first final-geometry lane. */
    public static long preparedTexture(int generationOrdinal) {
        return generationScoped(11L, generationOrdinal);
    }

    public static long preparedMaterial(int generationOrdinal) {
        return generationScoped(12L, generationOrdinal);
    }

    public static long preparedMesh(int generationOrdinal) {
        return generationScoped(13L, generationOrdinal);
    }

    public static long preparedInstance(int generationOrdinal) {
        return generationScoped(14L, generationOrdinal);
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

    private static long generationScoped(long namespace, int ordinal) {
        if (ordinal <= 0 || (ordinal & ~COUNTER_MASK) != 0L) {
            throw new IllegalArgumentException("generation-scoped asset ordinal must be positive");
        }
        return namespace << 58 | ordinal;
    }
}
