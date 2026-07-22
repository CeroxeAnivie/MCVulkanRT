package top.ceroxe.mcvulkanrt.bridge.runtime;

import java.util.EnumMap;

/** Bridge-local non-overlapping identity domains for persistent renderer-api assets. */
public final class SceneAssetIdAllocator {
    private static final long DOMAIN_SHIFT = 56L;
    private static final long MAX_SEQUENCE = (1L << DOMAIN_SHIFT) - 1L;
    private final EnumMap<Domain, Long> sequences = new EnumMap<>(Domain.class);

    public synchronized long next(Domain domain) {
        if (domain == null) {
            throw new NullPointerException("domain");
        }
        long sequence = sequences.getOrDefault(domain, 0L) + 1L;
        if (sequence <= 0L || sequence > MAX_SEQUENCE) {
            throw new IllegalStateException("asset identity space exhausted for " + domain);
        }
        sequences.put(domain, sequence);
        return ((long) domain.tag << DOMAIN_SHIFT) | sequence;
    }

    public enum Domain {
        SECTION_MESH(1),
        SECTION_INSTANCE(2),
        MATERIAL(3),
        TEXTURE(4),
        DYNAMIC_MESH(5),
        DYNAMIC_INSTANCE(6),
        LIGHT(7);

        private final int tag;

        Domain(int tag) {
            this.tag = tag;
        }
    }
}
