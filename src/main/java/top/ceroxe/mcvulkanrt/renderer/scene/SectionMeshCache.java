package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class SectionMeshCache {
    private final Object lock = new Object();
    private final SectionMeshBuilder builder;
    private final SceneCacheBudget budget;
    private final Map<SectionKey, SectionTriangleMesh> sections = new HashMap<>();
    private long appliedBatches;
    private long builtSections;
    private long removedSections;
    private long totalTrianglesBuilt;
    private long totalEstimatedBytes;
    private long cachedEstimatedBytes;
    private long peakCachedEstimatedBytes;
    private long fullResyncClears;

    public SectionMeshCache() {
        this(new SectionMeshBuilder(), SceneCacheBudget.DEFAULT);
    }

    public SectionMeshCache(SectionMeshBuilder builder) {
        this(builder, SceneCacheBudget.DEFAULT);
    }

    public SectionMeshCache(SectionMeshBuilder builder, SceneCacheBudget budget) {
        this.builder = Objects.requireNonNull(builder, "builder");
        this.budget = Objects.requireNonNull(budget, "budget");
    }

    public ApplyResult apply(
            Map<SectionKey, SectionGeometrySnapshot> geometrySections,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        Objects.requireNonNull(geometrySections, "geometrySections");
        Objects.requireNonNull(removedSectionKeys, "removedSectionKeys");
        Map<SectionKey, SectionTriangleMesh> builtMeshesInBatch = new HashMap<>();
        for (SectionGeometrySnapshot geometry : geometrySections.values()) {
            SectionTriangleMesh mesh = builder.build(geometry);
            builtMeshesInBatch.put(mesh.key(), mesh);
        }
        return applyPrepared(builtMeshesInBatch, removedSectionKeys, fullResyncRequested);
    }

    public ApplyResult applyPrepared(
            Map<SectionKey, SectionTriangleMesh> builtMeshesInBatch,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        Objects.requireNonNull(builtMeshesInBatch, "builtMeshesInBatch");
        Objects.requireNonNull(removedSectionKeys, "removedSectionKeys");

        int builtInBatch = 0;
        int removedInBatch = 0;
        int trianglesInBatch = 0;
        long estimatedBytesInBatch = 0L;
        synchronized (lock) {
            if (fullResyncRequested) {
                sections.clear();
                cachedEstimatedBytes = 0L;
                fullResyncClears++;
            } else {
                removedInBatch = removeSections(removedSectionKeys);
            }

            for (Map.Entry<SectionKey, SectionTriangleMesh> entry : builtMeshesInBatch.entrySet()) {
                SectionTriangleMesh mesh = entry.getValue();
                if (!entry.getKey().equals(mesh.key())) {
                    throw new IllegalArgumentException("builtMeshesInBatch key must match mesh key");
                }
                replaceSection(entry.getKey(), mesh);
                builtInBatch++;
                trianglesInBatch += mesh.triangleCount();
                estimatedBytesInBatch += mesh.estimatedBytes();
            }

            if (fullResyncRequested || !builtMeshesInBatch.isEmpty() || !removedSectionKeys.isEmpty()) {
                appliedBatches++;
            }
            builtSections += builtInBatch;
            removedSections += removedInBatch;
            totalTrianglesBuilt += trianglesInBatch;
            totalEstimatedBytes += estimatedBytesInBatch;
            return new ApplyResult(
                    appliedBatches,
                    builtInBatch,
                    removedInBatch,
                    trianglesInBatch,
                    estimatedBytesInBatch,
                    sections.size(),
                    removedSections,
                    cachedEstimatedBytes,
                    peakCachedEstimatedBytes,
                    budget.meshBytes(),
                    cachedEstimatedBytes > budget.meshBytes(),
                    totalTrianglesBuilt,
                    totalEstimatedBytes,
                    fullResyncClears,
                    builtMeshesInBatch
            );
        }
    }

    public SectionTriangleMesh snapshot(SectionKey key) {
        synchronized (lock) {
            return sections.get(key);
        }
    }

    public Summary summary() {
        synchronized (lock) {
            return new Summary(
                    sections.size(),
                    appliedBatches,
                    builtSections,
                    removedSections,
                    cachedEstimatedBytes,
                    peakCachedEstimatedBytes,
                    budget.meshBytes(),
                    cachedEstimatedBytes > budget.meshBytes(),
                    totalTrianglesBuilt,
                    totalEstimatedBytes,
                    fullResyncClears
            );
        }
    }

    private void replaceSection(SectionKey key, SectionTriangleMesh mesh) {
        SectionTriangleMesh previous = sections.put(key, mesh);
        if (previous != null) {
            cachedEstimatedBytes -= previous.estimatedBytes();
        }
        cachedEstimatedBytes += mesh.estimatedBytes();
        peakCachedEstimatedBytes = Math.max(peakCachedEstimatedBytes, cachedEstimatedBytes);
    }

    private int removeSections(Set<SectionKey> removedSectionKeys) {
        int removedInBatch = 0;
        for (SectionKey key : removedSectionKeys) {
            SectionTriangleMesh removed = sections.remove(key);
            if (removed != null) {
                cachedEstimatedBytes -= removed.estimatedBytes();
                removedInBatch++;
            }
        }
        return removedInBatch;
    }

    public record ApplyResult(
            long appliedBatches,
            int builtInBatch,
            int removedInBatch,
            int trianglesInBatch,
            long estimatedBytesInBatch,
            int cachedSections,
            long totalRemovedSections,
            long cachedEstimatedBytes,
            long peakCachedEstimatedBytes,
            long budgetBytes,
            boolean overBudget,
            long totalTrianglesBuilt,
            long totalEstimatedBytes,
            long fullResyncClears,
            Map<SectionKey, SectionTriangleMesh> builtMeshes
    ) {
        public ApplyResult {
            builtMeshes = Map.copyOf(Objects.requireNonNull(builtMeshes, "builtMeshes"));
        }
    }

    public record Summary(
            int cachedSections,
            long appliedBatches,
            long builtSections,
            long totalRemovedSections,
            long cachedEstimatedBytes,
            long peakCachedEstimatedBytes,
            long budgetBytes,
            boolean overBudget,
            long totalTrianglesBuilt,
            long totalEstimatedBytes,
            long fullResyncClears
    ) {
        public String asLogFragment() {
            return "meshCachedSections=" + cachedSections
                    + ", meshAppliedBatches=" + appliedBatches
                    + ", meshBuiltSections=" + builtSections
                    + ", meshRemovedSections=" + totalRemovedSections
                    + ", meshCachedBytes=" + cachedEstimatedBytes
                    + ", meshPeakBytes=" + peakCachedEstimatedBytes
                    + ", meshBudgetBytes=" + budgetBytes
                    + ", meshOverBudget=" + overBudget
                    + ", totalTrianglesBuilt=" + totalTrianglesBuilt
                    + ", totalEstimatedBytes=" + totalEstimatedBytes
                    + ", meshFullResyncClears=" + fullResyncClears;
        }
    }
}
