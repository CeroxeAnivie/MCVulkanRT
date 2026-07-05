package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 帧末 batch 消费后的 renderer material cache。
 *
 * <p>cache 保存的是压缩后的 section snapshot，不保存 Minecraft 对象，也不暴露可变
 * 内部 Map。后续 meshlet / BLAS builder 应从这里读取稳定编码，而不是重新扫描世界。</p>
 */
public final class SectionMaterialCache {
    private final Object lock = new Object();
    private final Map<SectionKey, SectionEncodedSnapshot> sections = new HashMap<>();
    private long appliedBatches;
    private long encodedSections;
    private long fullResyncClears;

    public ApplyResult apply(SceneUpdateBatch batch) {
        Objects.requireNonNull(batch, "batch");
        int encodedInBatch = 0;
        Map<SectionKey, SectionEncodedSnapshot> encodedBatch = new HashMap<>();
        synchronized (lock) {
            if (batch.fullResyncRequested()) {
                sections.clear();
                fullResyncClears++;
            }

            for (SectionVoxelSnapshot snapshot : batch.sectionSnapshots().values()) {
                SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(snapshot);
                sections.put(snapshot.key(), encoded);
                encodedBatch.put(snapshot.key(), encoded);
                encodedInBatch++;
            }

            if (batch.hasChanges()) {
                appliedBatches++;
            }
            encodedSections += encodedInBatch;
            return new ApplyResult(
                    appliedBatches,
                    encodedInBatch,
                    sections.size(),
                    encodedSections,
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
            return new Summary(sections.size(), appliedBatches, encodedSections, fullResyncClears);
        }
    }

    public record ApplyResult(
            long appliedBatches,
            int encodedInBatch,
            int cachedSections,
            long totalEncodedSections,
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
            long fullResyncClears
    ) {
        public String asLogFragment() {
            return "cachedSections=" + cachedSections
                    + ", appliedBatches=" + appliedBatches
                    + ", totalEncodedSections=" + totalEncodedSections
                    + ", fullResyncClears=" + fullResyncClears;
        }
    }
}
