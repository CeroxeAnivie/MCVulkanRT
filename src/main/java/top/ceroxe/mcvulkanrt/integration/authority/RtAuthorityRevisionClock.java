package top.ceroxe.mcvulkanrt.integration.authority;

/** Single-writer source for exact, monotonic G4 input revisions. */
final class RtAuthorityRevisionClock {
    private long lastRevision;

    long next(RtAuthorityRegistryHealth health) {
        if (lastRevision == Long.MAX_VALUE) {
            health.failInvalid();
            return Long.MIN_VALUE;
        }
        return ++lastRevision;
    }

    long last() {
        return lastRevision;
    }
}
