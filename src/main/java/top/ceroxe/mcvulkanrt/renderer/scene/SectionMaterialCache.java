package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 帧末 batch 消费后的 renderer material cache。
 *
 * <p>cache 保存的是压缩后的 section snapshot，不保存 Minecraft 对象，也不暴露可变
 * 内部 Map。后续 meshlet / BLAS builder 应从这里读取稳定编码，而不是重新扫描世界。</p>
 */
public final class SectionMaterialCache {
    private final Object lock = new Object();
    private final SceneCacheBudget budget;
    private final Map<SectionKey, SectionEncodedSnapshot> sections = new HashMap<>();
    private long appliedBatches;
    private long encodedSections;
    private long removedSections;
    private long cachedEstimatedBytes;
    private long peakCachedEstimatedBytes;
    private long fullResyncClears;

    public SectionMaterialCache() {
        this(SceneCacheBudget.DEFAULT);
    }

    public SectionMaterialCache(SceneCacheBudget budget) {
        this.budget = Objects.requireNonNull(budget, "budget");
    }

    public ApplyResult apply(SceneUpdateBatch batch) {
        Objects.requireNonNull(batch, "batch");
        Map<SectionKey, SectionEncodedSnapshot> encodedBatch = new HashMap<>();
        for (SectionVoxelSnapshot snapshot : batch.sectionSnapshots().values()) {
            encodedBatch.put(snapshot.key(), SectionEncodedSnapshot.encode(snapshot));
        }
        return applyPrepared(batch, encodedBatch);
    }

    public ApplyResult applyPrepared(
            SceneUpdateBatch batch,
            Map<SectionKey, SectionEncodedSnapshot> encodedBatch
    ) {
        Objects.requireNonNull(batch, "batch");
        Objects.requireNonNull(encodedBatch, "encodedBatch");
        requirePreparedKeys(batch.sectionSnapshots().keySet(), encodedBatch.keySet(), "encodedBatch");
        int encodedInBatch = 0;
        int removedInBatch = 0;
        synchronized (lock) {
            if (batch.fullResyncRequested()) {
                sections.clear();
                cachedEstimatedBytes = 0L;
                fullResyncClears++;
            } else {
                removedInBatch = removeSections(batch.removedSections());
            }

            for (Map.Entry<SectionKey, SectionEncodedSnapshot> entry : encodedBatch.entrySet()) {
                replaceSection(entry.getKey(), entry.getValue());
                encodedInBatch++;
            }

            if (batch.hasChanges()) {
                appliedBatches++;
            }
            encodedSections += encodedInBatch;
            removedSections += removedInBatch;
            return new ApplyResult(
                    appliedBatches,
                    encodedInBatch,
                    removedInBatch,
                    sections.size(),
                    encodedSections,
                    removedSections,
                    cachedEstimatedBytes,
                    peakCachedEstimatedBytes,
                    budget.materialBytes(),
                    cachedEstimatedBytes > budget.materialBytes(),
                    fullResyncClears,
                    encodedBatch
            );
        }
    }

    public SectionEncodedSnapshot snapshot(SectionKey key) {
        synchronized (lock) {
            return sections.get(key);
        }
    }

    public Summary summary() {
        synchronized (lock) {
            return new Summary(
                    sections.size(),
                    appliedBatches,
                    encodedSections,
                    removedSections,
                    cachedEstimatedBytes,
                    peakCachedEstimatedBytes,
                    budget.materialBytes(),
                    cachedEstimatedBytes > budget.materialBytes(),
                    fullResyncClears
            );
        }
    }

    private void replaceSection(SectionKey key, SectionEncodedSnapshot encoded) {
        SectionEncodedSnapshot previous = sections.put(key, encoded);
        if (previous != null) {
            cachedEstimatedBytes -= previous.estimatedBytes();
        }
        cachedEstimatedBytes += encoded.estimatedBytes();
        peakCachedEstimatedBytes = Math.max(peakCachedEstimatedBytes, cachedEstimatedBytes);
    }

    private int removeSections(Set<SectionKey> removedSectionKeys) {
        int removedInBatch = 0;
        for (SectionKey key : removedSectionKeys) {
            SectionEncodedSnapshot removed = sections.remove(key);
            if (removed != null) {
                cachedEstimatedBytes -= removed.estimatedBytes();
                removedInBatch++;
            }
        }
        return removedInBatch;
    }

    private static void requirePreparedKeys(Set<SectionKey> expected, Set<SectionKey> actual, String name) {
        if (!actual.equals(expected)) {
            throw new IllegalArgumentException(name + " keys must match batch section snapshots");
        }
    }

    public record ApplyResult(
            long appliedBatches,
            int encodedInBatch,
            int removedInBatch,
            int cachedSections,
            long totalEncodedSections,
            long totalRemovedSections,
            long cachedEstimatedBytes,
            long peakCachedEstimatedBytes,
            long budgetBytes,
            boolean overBudget,
            long fullResyncClears,
            Map<SectionKey, SectionEncodedSnapshot> encodedSections
    ) {
        public ApplyResult {
            encodedSections = Map.copyOf(Objects.requireNonNull(encodedSections, "encodedSections"));
        }
    }

    public record Summary(
            int cachedSections,
            long appliedBatches,
            long totalEncodedSections,
            long totalRemovedSections,
            long cachedEstimatedBytes,
            long peakCachedEstimatedBytes,
            long budgetBytes,
            boolean overBudget,
            long fullResyncClears
    ) {
        public String asLogFragment() {
            return "cachedSections=" + cachedSections
                    + ", appliedBatches=" + appliedBatches
                    + ", totalEncodedSections=" + totalEncodedSections
                    + ", totalRemovedSections=" + totalRemovedSections
                    + ", materialCachedBytes=" + cachedEstimatedBytes
                    + ", materialPeakBytes=" + peakCachedEstimatedBytes
                    + ", materialBudgetBytes=" + budgetBytes
                    + ", materialOverBudget=" + overBudget
                    + ", fullResyncClears=" + fullResyncClears;
        }
    }
}
