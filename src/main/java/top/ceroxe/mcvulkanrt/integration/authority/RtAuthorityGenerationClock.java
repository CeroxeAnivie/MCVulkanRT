package top.ceroxe.mcvulkanrt.integration.authority;

/** Single-writer generation source shared by all G3 record domains. */
final class RtAuthorityGenerationClock {
    private long lastGeneration;

    long next(RtAuthorityRegistryHealth health) {
        if (lastGeneration == Long.MAX_VALUE) {
            health.failInvalid();
            return Long.MIN_VALUE;
        }
        return ++lastGeneration;
    }

    long last() {
        return lastGeneration;
    }
}
