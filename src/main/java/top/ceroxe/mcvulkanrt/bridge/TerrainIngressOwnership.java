package top.ceroxe.mcvulkanrt.bridge;

import java.util.concurrent.atomic.AtomicLong;

/** Canonical monotonic ownership counters for terrain ingress and reuse. */
final class TerrainIngressOwnership {
    private final AtomicLong firstAdmissions = new AtomicLong();
    private final AtomicLong contentAdmissions = new AtomicLong();
    private final AtomicLong reextractAfterEviction = new AtomicLong();
    private final AtomicLong sourceReuses = new AtomicLong();
    private final AtomicLong residentPromotions = new AtomicLong();
    private final AtomicLong bootstrapPinClears = new AtomicLong();
    private final AtomicLong lightRefreshesCoveredByChunk = new AtomicLong();

    void recordFirstAdmission() { firstAdmissions.incrementAndGet(); }
    void recordContentAdmission() { contentAdmissions.incrementAndGet(); }
    void recordReextractAfterEviction() { reextractAfterEviction.incrementAndGet(); }
    void recordSourceReuse() { sourceReuses.incrementAndGet(); }
    void recordResidentPromotion() { residentPromotions.incrementAndGet(); }
    void recordBootstrapPinClear() { bootstrapPinClears.incrementAndGet(); }
    void recordLightRefreshCoveredByChunk() { lightRefreshesCoveredByChunk.incrementAndGet(); }

    Snapshot snapshot() {
        return new Snapshot(
                firstAdmissions.get(), contentAdmissions.get(), reextractAfterEviction.get(),
                sourceReuses.get(), residentPromotions.get(), bootstrapPinClears.get(),
                lightRefreshesCoveredByChunk.get()
        );
    }

    void reset() {
        firstAdmissions.set(0L);
        contentAdmissions.set(0L);
        reextractAfterEviction.set(0L);
        sourceReuses.set(0L);
        residentPromotions.set(0L);
        bootstrapPinClears.set(0L);
        lightRefreshesCoveredByChunk.set(0L);
    }

    record Snapshot(
            long firstAdmissions,
            long contentAdmissions,
            long reextractAfterEviction,
            long sourceReuses,
            long residentPromotions,
            long bootstrapPinClears,
            long lightRefreshesCoveredByChunk
    ) {
    }
}
