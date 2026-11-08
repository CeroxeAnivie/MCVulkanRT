package top.ceroxe.mcvulkanrt.renderer;

/** An inactive working set must survive a camera turn, without retaining an unbounded world. */
final class TerrainCacheBudget {
    private static final long MIB = 1024L * 1024;
    private static final long FLOOR = 16 * MIB;
    private static final long MAXIMUM = 2048 * MIB;
    private final Long explicitBytes;
    private long peakSelectedBytes;

    TerrainCacheBudget(Long configuredMiB) {
        // Preserve the existing explicit override, including zero to disable the cache.
        explicitBytes = configuredMiB == null ? null : Math.clamp(configuredMiB, 0L, 128L) * MIB;
    }

    long observe(long selectedBytes) {
        return observe(selectedBytes, true);
    }

    long observe(long selectedBytes, boolean stationaryStorage) {
        if (selectedBytes < 0) throw new IllegalArgumentException("Negative terrain working set");
        if (explicitBytes != null) return explicitBytes;
        // Motion changes only the rotating storage's edge. It must not evict valid meshes
        // in the overlapping view area. Native source ownership prunes departed slots.
        // Wide yaw plus pitch sweeps visit several disjoint receiver/caster selections.
        // Two peak sets fit their union without leaving their instances in the TLAS.
        long workingSets = selectedBytes >= MAXIMUM / 2 ? MAXIMUM : selectedBytes * 2;
        peakSelectedBytes = Math.max(peakSelectedBytes, workingSets);
        return Math.max(FLOOR, peakSelectedBytes);
    }

    void reset() { peakSelectedBytes = 0; }
}
