package top.ceroxe.mcvulkanrt.integration.capture;

/** Detached sampler state for one final vanilla texture binding. */
record RtPreparedSampler(
        boolean override,
        int addressUOrdinal,
        int addressVOrdinal,
        int minFilterOrdinal,
        int magFilterOrdinal,
        int maximumAnisotropy
) {
    static final RtPreparedSampler SOURCE_DEFAULT = new RtPreparedSampler(
            false, -1, -1, -1, -1, 1
    );

    RtPreparedSampler {
        if (maximumAnisotropy < 1) {
            throw new IllegalArgumentException("sampler anisotropy must be positive");
        }
        if (override && (addressUOrdinal < 0 || addressVOrdinal < 0
                || minFilterOrdinal < 0 || magFilterOrdinal < 0)) {
            throw new IllegalArgumentException("overridden sampler ordinals must be non-negative");
        }
        if (!override && (addressUOrdinal != -1 || addressVOrdinal != -1
                || minFilterOrdinal != -1 || magFilterOrdinal != -1)) {
            throw new IllegalArgumentException("source-default sampler must not retain ordinals");
        }
    }
}
