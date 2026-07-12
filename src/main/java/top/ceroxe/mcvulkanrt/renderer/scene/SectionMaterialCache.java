package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.LinkedHashMap;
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
    private final Map<SectionKey, SectionEncodedSnapshot> sections = new LinkedHashMap<>(16, 0.75f, true);
    private long appliedBatches;
    private long encodedSections;
    private long removedSections;
    private long evictedSections;
    private long cachedEstimatedBytes;
    private long peakCachedEstimatedBytes;
    private long fullResyncClears;
    private MaterialFacts latestBatchFacts = MaterialFacts.empty();

    public SectionMaterialCache() {
        this(SceneCacheBudget.DEFAULT);
    }

    public SectionMaterialCache(SceneCacheBudget budget) {
        this.budget = Objects.requireNonNull(budget, "budget");
    }

    public ApplyResult apply(SceneUpdateBatch batch) {
        Objects.requireNonNull(batch, "batch");
        Map<SectionKey, SectionEncodedSnapshot> encodedBatch = new LinkedHashMap<>();
        for (SectionVoxelSnapshot snapshot : batch.sectionSnapshots().values()) {
            encodedBatch.put(snapshot.key(), SectionEncodedSnapshot.encode(snapshot));
        }
        return applyPrepared(batch, encodedBatch, MaterialFacts.fromEncoded(encodedBatch.values()));
    }

    public ApplyResult applyPrepared(
            SceneUpdateBatch batch,
            Map<SectionKey, SectionEncodedSnapshot> encodedBatch
    ) {
        return applyPrepared(batch, encodedBatch, MaterialFacts.fromEncoded(encodedBatch.values()));
    }

    public ApplyResult applyPrepared(
            SceneUpdateBatch batch,
            Map<SectionKey, SectionEncodedSnapshot> encodedBatch,
            MaterialFacts batchFacts
    ) {
        return applyPreparedInternal(batch, encodedBatch, batchFacts);
    }

    private ApplyResult applyPreparedInternal(
            SceneUpdateBatch batch,
            Map<SectionKey, SectionEncodedSnapshot> encodedBatch,
            MaterialFacts batchFacts
    ) {
        Objects.requireNonNull(batch, "batch");
        Objects.requireNonNull(encodedBatch, "encodedBatch");
        batchFacts = Objects.requireNonNull(batchFacts, "batchFacts");
        requirePreparedKeys(batch.sectionSnapshots().keySet(), encodedBatch.keySet(), "encodedBatch");
        int encodedInBatch = 0;
        int removedInBatch = 0;
        int evictedInBatch = 0;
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
            evictedInBatch = evictUntilWithinBudget(encodedBatch.keySet());

            if (batch.hasChanges()) {
                appliedBatches++;
            }
            encodedSections += encodedInBatch;
            removedSections += removedInBatch;
            latestBatchFacts = batchFacts;
            return new ApplyResult(
                    appliedBatches,
                    encodedInBatch,
                    removedInBatch,
                    sections.size(),
                    encodedSections,
                    removedSections,
                    evictedInBatch,
                    evictedSections,
                    cachedEstimatedBytes,
                    peakCachedEstimatedBytes,
                    budget.materialBytes(),
                    cachedEstimatedBytes > budget.materialBytes(),
                    fullResyncClears,
                    batchFacts,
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
                    evictedSections,
                    cachedEstimatedBytes,
                    peakCachedEstimatedBytes,
                    budget.materialBytes(),
                    cachedEstimatedBytes > budget.materialBytes(),
                    fullResyncClears,
                    latestBatchFacts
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

    private int evictUntilWithinBudget(Set<SectionKey> protectedKeys) {
        int evictedInBatch = 0;
        while (cachedEstimatedBytes > budget.materialBytes()) {
            boolean evicted = false;
            var iterator = sections.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<SectionKey, SectionEncodedSnapshot> entry = iterator.next();
                if (protectedKeys.contains(entry.getKey())) {
                    continue;
                }
                SectionEncodedSnapshot removed = entry.getValue();
                iterator.remove();
                cachedEstimatedBytes -= removed.estimatedBytes();
                evictedInBatch++;
                evicted = true;
                break;
            }
            if (!evicted) {
                break;
            }
        }
        evictedSections += evictedInBatch;
        return evictedInBatch;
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
            int evictedInBatch,
            long totalEvictedSections,
            long cachedEstimatedBytes,
            long peakCachedEstimatedBytes,
            long budgetBytes,
            boolean overBudget,
            long fullResyncClears,
            MaterialFacts materialFacts,
            Map<SectionKey, SectionEncodedSnapshot> encodedSections
    ) {
        public ApplyResult {
            materialFacts = Objects.requireNonNull(materialFacts, "materialFacts");
            encodedSections = Map.copyOf(Objects.requireNonNull(encodedSections, "encodedSections"));
        }
    }

    public record MaterialFacts(
            long sections,
            long blocks,
            long visibleBlocks,
            long airBlocks,
            long fluidBlocks,
            long emissiveBlocks,
            long mapColorBlocks,
            long missingMapColorVisibleBlocks
    ) {
        public MaterialFacts {
            if ((sections | blocks | visibleBlocks | airBlocks | fluidBlocks | emissiveBlocks
                    | mapColorBlocks | missingMapColorVisibleBlocks) < 0L) {
                throw new IllegalArgumentException("material fact counters must not be negative");
            }
        }

        public static MaterialFacts empty() {
            return new MaterialFacts(0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);
        }

        public static MaterialFacts fromEncoded(Iterable<SectionEncodedSnapshot> encodedSections) {
            Objects.requireNonNull(encodedSections, "encodedSections");
            Builder builder = new Builder();
            for (SectionEncodedSnapshot encoded : encodedSections) {
                builder.add(encoded);
            }
            return builder.build();
        }

        public static MaterialFacts fromEncoded(SectionEncodedSnapshot encodedSection) {
            Objects.requireNonNull(encodedSection, "encodedSection");
            Builder builder = new Builder();
            builder.add(encodedSection);
            return builder.build();
        }

        public MaterialFacts plus(MaterialFacts other) {
            Objects.requireNonNull(other, "other");
            return new MaterialFacts(
                    Math.addExact(sections, other.sections),
                    Math.addExact(blocks, other.blocks),
                    Math.addExact(visibleBlocks, other.visibleBlocks),
                    Math.addExact(airBlocks, other.airBlocks),
                    Math.addExact(fluidBlocks, other.fluidBlocks),
                    Math.addExact(emissiveBlocks, other.emissiveBlocks),
                    Math.addExact(mapColorBlocks, other.mapColorBlocks),
                    Math.addExact(missingMapColorVisibleBlocks, other.missingMapColorVisibleBlocks)
            );
        }

        public double visibleMapColorCoverage() {
            if (visibleBlocks == 0L) {
                return 1.0D;
            }
            return (double) (visibleBlocks - missingMapColorVisibleBlocks) / (double) visibleBlocks;
        }

        public String asLogFragment() {
            return "materialFacts{sections=" + sections
                    + ", blocks=" + blocks
                    + ", visibleBlocks=" + visibleBlocks
                    + ", fluidBlocks=" + fluidBlocks
                    + ", emissiveBlocks=" + emissiveBlocks
                    + ", mapColorBlocks=" + mapColorBlocks
                    + ", missingMapColorVisibleBlocks=" + missingMapColorVisibleBlocks
                    + ", visibleMapColorCoverage=" + String.format(java.util.Locale.ROOT, "%.4f", visibleMapColorCoverage())
                    + "}";
        }

        private static final class Builder {
            private long sections;
            private long blocks;
            private long visibleBlocks;
            private long airBlocks;
            private long fluidBlocks;
            private long emissiveBlocks;
            private long mapColorBlocks;
            private long missingMapColorVisibleBlocks;

            private void add(SectionEncodedSnapshot encoded) {
                Objects.requireNonNull(encoded, "encoded");
                sections++;
                int[] runPaletteIndices = encoded.runPaletteIndices();
                int[] runLengths = encoded.runLengths();
                byte[] fluidPalette = encoded.fluidAmountPalette();
                int[] mapColorPalette = encoded.mapColorPalette();
                byte[] lightPalette = encoded.lightEmissionPalette();
                byte[] flagPalette = encoded.materialFlagPalette();
                for (int run = 0; run < runLengths.length; run++) {
                    int paletteIndex = runPaletteIndices[run];
                    addRepeatedBlock(
                            Byte.toUnsignedInt(fluidPalette[paletteIndex]),
                            mapColorPalette[paletteIndex],
                            Byte.toUnsignedInt(lightPalette[paletteIndex]),
                            Byte.toUnsignedInt(flagPalette[paletteIndex]),
                            runLengths[run]
                    );
                }
            }

            private void addRepeatedBlock(
                    int fluidAmount,
                    int mapColor,
                    int lightEmission,
                    int materialFlags,
                    int count
            ) {
                if (count <= 0) {
                    throw new IllegalArgumentException("material fact run length must be positive");
                }
                blocks += count;
                boolean visible = (materialFlags & SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE) != 0 || fluidAmount > 0;
                if (visible) {
                    visibleBlocks += count;
                    if (mapColor == SectionVoxelSnapshot.NO_MAP_COLOR) {
                        missingMapColorVisibleBlocks += count;
                    }
                }
                if ((materialFlags & SectionVoxelSnapshot.FLAG_AIR) != 0) {
                    airBlocks += count;
                }
                if ((materialFlags & SectionVoxelSnapshot.FLAG_LIQUID) != 0 || fluidAmount > 0) {
                    fluidBlocks += count;
                }
                if (lightEmission > 0) {
                    emissiveBlocks += count;
                }
                if (mapColor != SectionVoxelSnapshot.NO_MAP_COLOR) {
                    mapColorBlocks += count;
                }
            }

            private MaterialFacts build() {
                return new MaterialFacts(
                        sections,
                        blocks,
                        visibleBlocks,
                        airBlocks,
                        fluidBlocks,
                        emissiveBlocks,
                        mapColorBlocks,
                        missingMapColorVisibleBlocks
                );
            }
        }
    }

    public record Summary(
            int cachedSections,
            long appliedBatches,
            long totalEncodedSections,
            long totalRemovedSections,
            long totalEvictedSections,
            long cachedEstimatedBytes,
            long peakCachedEstimatedBytes,
            long budgetBytes,
            boolean overBudget,
            long fullResyncClears,
            MaterialFacts latestBatchFacts
    ) {
        public Summary {
            latestBatchFacts = Objects.requireNonNull(latestBatchFacts, "latestBatchFacts");
        }

        public String asLogFragment() {
            return "cachedSections=" + cachedSections
                    + ", appliedBatches=" + appliedBatches
                    + ", totalEncodedSections=" + totalEncodedSections
                    + ", totalRemovedSections=" + totalRemovedSections
                    + ", materialEvictedSections=" + totalEvictedSections
                    + ", materialCachedBytes=" + cachedEstimatedBytes
                    + ", materialPeakBytes=" + peakCachedEstimatedBytes
                    + ", materialBudgetBytes=" + budgetBytes
                    + ", materialOverBudget=" + overBudget
                    + ", fullResyncClears=" + fullResyncClears
                    + ", " + latestBatchFacts.asLogFragment();
        }
    }
}
