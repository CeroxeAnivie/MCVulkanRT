package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class SectionMeshCache {
    private final Object lock = new Object();
    private final SectionMeshBuilder builder;
    private final Map<SectionKey, SectionTriangleMesh> sections = new HashMap<>();
    private long appliedBatches;
    private long builtSections;
    private long removedSections;
    private long totalTrianglesBuilt;
    private long totalEstimatedBytes;
    private long fullResyncClears;

    public SectionMeshCache() {
        this(new SectionMeshBuilder());
    }

    public SectionMeshCache(SectionMeshBuilder builder) {
        this.builder = Objects.requireNonNull(builder, "builder");
    }

    public ApplyResult apply(
            Map<SectionKey, SectionGeometrySnapshot> geometrySections,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        Objects.requireNonNull(geometrySections, "geometrySections");
        Objects.requireNonNull(removedSectionKeys, "removedSectionKeys");

        int builtInBatch = 0;
        int removedInBatch = 0;
        int trianglesInBatch = 0;
        long estimatedBytesInBatch = 0L;
        synchronized (lock) {
            if (fullResyncRequested) {
                sections.clear();
                fullResyncClears++;
            } else {
                removedInBatch = removeSections(removedSectionKeys);
            }

            for (SectionGeometrySnapshot geometry : geometrySections.values()) {
                SectionTriangleMesh mesh = builder.build(geometry);
                sections.put(mesh.key(), mesh);
                builtInBatch++;
                trianglesInBatch += mesh.triangleCount();
                estimatedBytesInBatch += mesh.estimatedBytes();
            }

            if (fullResyncRequested || !geometrySections.isEmpty() || !removedSectionKeys.isEmpty()) {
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
                    totalTrianglesBuilt,
                    totalEstimatedBytes,
                    fullResyncClears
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
            return new Summary(sections.size(), appliedBatches, builtSections, removedSections, totalTrianglesBuilt, totalEstimatedBytes, fullResyncClears);
        }
    }

    private int removeSections(Set<SectionKey> removedSectionKeys) {
        int removedInBatch = 0;
        for (SectionKey key : removedSectionKeys) {
            if (sections.remove(key) != null) {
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
            long totalTrianglesBuilt,
            long totalEstimatedBytes,
            long fullResyncClears
    ) {
    }

    public record Summary(
            int cachedSections,
            long appliedBatches,
            long builtSections,
            long totalRemovedSections,
            long totalTrianglesBuilt,
            long totalEstimatedBytes,
            long fullResyncClears
    ) {
        public String asLogFragment() {
            return "meshCachedSections=" + cachedSections
                    + ", meshAppliedBatches=" + appliedBatches
                    + ", meshBuiltSections=" + builtSections
                    + ", meshRemovedSections=" + totalRemovedSections
                    + ", totalTrianglesBuilt=" + totalTrianglesBuilt
                    + ", totalEstimatedBytes=" + totalEstimatedBytes
                    + ", meshFullResyncClears=" + fullResyncClears;
        }
    }
}
