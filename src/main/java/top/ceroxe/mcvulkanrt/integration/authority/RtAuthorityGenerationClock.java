package top.ceroxe.mcvulkanrt.integration.authority;

/** Single-writer generation source shared by all G3 record domains. */
final class RtAuthorityGenerationClock {
    private long lastGeneration;

    long next(RtAuthorityRegistryHealth health) {
        if (lastGeneration == Long.MAX_VALUE) {
            health.failInvalid();
            throw new IllegalStateException("G3 authority generation exhausted");
        }
        return ++lastGeneration;
    }

    long last() {
        return lastGeneration;
    }
}
