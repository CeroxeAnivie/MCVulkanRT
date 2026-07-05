package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

public final class SectionGeometryCache {
    private final Object lock = new Object();
    private final SectionMesher mesher;
    private final Map<SectionKey, SectionGeometrySnapshot> sections = new HashMap<>();
    private long appliedBatches;
    private long builtSections;
    private long totalFacesBuilt;
    private long fullResyncClears;

    public SectionGeometryCache() {
        this(new SectionMesher());
    }

    public SectionGeometryCache(SectionMesher mesher) {
        this.mesher = Objects.requireNonNull(mesher, "mesher");
    }

    public ApplyResult apply(Map<SectionKey, SectionEncodedSnapshot> encodedSections, boolean fullResyncRequested) {
        Objects.requireNonNull(encodedSections, "encodedSections");

        int builtInBatch = 0;
        int facesInBatch = 0;
        Map<SectionKey, SectionGeometrySnapshot> geometryBatch = new HashMap<>();
        synchronized (lock) {
            if (fullResyncRequested) {
                sections.clear();
                fullResyncClears++;
            }

            for (SectionEncodedSnapshot encoded : encodedSections.values()) {
                SectionGeometrySnapshot geometry = mesher.build(encoded);
                sections.put(geometry.key(), geometry);
                geometryBatch.put(geometry.key(), geometry);
                builtInBatch++;
                facesInBatch += geometry.faceCount();
            }

            if (fullResyncRequested || !encodedSections.isEmpty()) {
                appliedBatches++;
            }
            builtSections += builtInBatch;
            totalFacesBuilt += facesInBatch;
            return new ApplyResult(
                    appliedBatches,
                    builtInBatch,
                    facesInBatch,
                    sections.size(),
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
            return new Summary(sections.size(), appliedBatches, builtSections, totalFacesBuilt, fullResyncClears);
        }
    }

    public record ApplyResult(
            long appliedBatches,
            int builtInBatch,
            int facesInBatch,
            int cachedSections,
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
            long totalFacesBuilt,
            long fullResyncClears
    ) {
        public String asLogFragment() {
            return "geometryCachedSections=" + cachedSections
                    + ", geometryAppliedBatches=" + appliedBatches
                    + ", geometryBuiltSections=" + builtSections
                    + ", totalFacesBuilt=" + totalFacesBuilt
                    + ", geometryFullResyncClears=" + fullResyncClears;
        }
    }
}
