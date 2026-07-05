package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class SectionGeometryCache {
    private final Object lock = new Object();
    private final SectionMesher mesher;
    private final Map<SectionKey, SectionGeometrySnapshot> sections = new HashMap<>();
    private long appliedBatches;
    private long builtSections;
    private long removedSections;
    private long totalFacesBuilt;
    private long fullResyncClears;

    public SectionGeometryCache() {
        this(new SectionMesher());
    }

    public SectionGeometryCache(SectionMesher mesher) {
        this.mesher = Objects.requireNonNull(mesher, "mesher");
    }

    public ApplyResult apply(
            Map<SectionKey, SectionEncodedSnapshot> encodedSections,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        Objects.requireNonNull(encodedSections, "encodedSections");
        Objects.requireNonNull(removedSectionKeys, "removedSectionKeys");

        int builtInBatch = 0;
        int removedInBatch = 0;
        int facesInBatch = 0;
        Map<SectionKey, SectionGeometrySnapshot> geometryBatch = new HashMap<>();
        synchronized (lock) {
            if (fullResyncRequested) {
                sections.clear();
                fullResyncClears++;
            } else {
                removedInBatch = removeSections(removedSectionKeys);
            }

            for (SectionEncodedSnapshot encoded : encodedSections.values()) {
                SectionGeometrySnapshot geometry = mesher.build(encoded);
                sections.put(geometry.key(), geometry);
                geometryBatch.put(geometry.key(), geometry);
                builtInBatch++;
                facesInBatch += geometry.faceCount();
            }

            if (fullResyncRequested || !encodedSections.isEmpty() || !removedSectionKeys.isEmpty()) {
                appliedBatches++;
            }
            builtSections += builtInBatch;
            removedSections += removedInBatch;
            totalFacesBuilt += facesInBatch;
            return new ApplyResult(
                    appliedBatches,
                    builtInBatch,
                    removedInBatch,
                    facesInBatch,
                    sections.size(),
                    removedSections,
                    totalFacesBuilt,
                    fullResyncClears,
                    geometryBatch
            );
        }
    }

    public SectionGeometrySnapshot snapshot(SectionKey key) {
        synchronized (lock) {
            return sections.get(key);
        }
    }

    public Summary summary() {
        synchronized (lock) {
            return new Summary(sections.size(), appliedBatches, builtSections, removedSections, totalFacesBuilt, fullResyncClears);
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
            int facesInBatch,
            int cachedSections,
            long totalRemovedSections,
            long totalFacesBuilt,
            long fullResyncClears,
            Map<SectionKey, SectionGeometrySnapshot> geometrySections
    ) {
        public ApplyResult {
            geometrySections = Map.copyOf(Objects.requireNonNull(geometrySections, "geometrySections"));
        }
    }

    public record Summary(
            int cachedSections,
            long appliedBatches,
            long builtSections,
            long totalRemovedSections,
            long totalFacesBuilt,
            long fullResyncClears
    ) {
        public String asLogFragment() {
            return "geometryCachedSections=" + cachedSections
                    + ", geometryAppliedBatches=" + appliedBatches
                    + ", geometryBuiltSections=" + builtSections
                    + ", geometryRemovedSections=" + totalRemovedSections
                    + ", totalFacesBuilt=" + totalFacesBuilt
                    + ", geometryFullResyncClears=" + fullResyncClears;
        }
    }
}
