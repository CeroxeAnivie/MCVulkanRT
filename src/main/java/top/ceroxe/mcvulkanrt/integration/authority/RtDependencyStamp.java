package top.ceroxe.mcvulkanrt.integration.authority;

import java.util.Arrays;

/**
 * Immutable exact G4 dependency vector consumed by later snapshot/build admission.
 *
 * <p>{@link #fingerprint()} is diagnostic only. Correctness validation compares every vector
 * element and never treats a hash match as proof.</p>
 */
public final class RtDependencyStamp {
    public static final int NEIGHBOR_COUNT = 27;

    private final long levelEpoch;
    private final long geometryResourceEpoch;
    private final long materialResourceEpoch;
    private final long assetResourceGeneration;
    private final long renderConfigEpoch;
    private final long centerSectionKey;
    private final long[] sectionKeys;
    private final long[] recordGenerations;
    private final long[] geometryRevisions;
    private final long[] shadingRevisions;
    private final long[] lightRevisions;
    private final long[] biomeRevisions;
    private final long fingerprint;

    RtDependencyStamp(
            long levelEpoch,
            long geometryResourceEpoch,
            long materialResourceEpoch,
            long assetResourceGeneration,
            long renderConfigEpoch,
            long centerSectionKey,
            long[] sectionKeys,
            long[] recordGenerations,
            long[] geometryRevisions,
            long[] shadingRevisions,
            long[] lightRevisions,
            long[] biomeRevisions,
            long fingerprint
    ) {
        requireLength(sectionKeys);
        requireLength(recordGenerations);
        requireLength(geometryRevisions);
        requireLength(shadingRevisions);
        requireLength(lightRevisions);
        requireLength(biomeRevisions);
        this.levelEpoch = levelEpoch;
        this.geometryResourceEpoch = geometryResourceEpoch;
        this.materialResourceEpoch = materialResourceEpoch;
        this.assetResourceGeneration = assetResourceGeneration;
        this.renderConfigEpoch = renderConfigEpoch;
        this.centerSectionKey = centerSectionKey;
        // The constructor is package-private and the tracker transfers fresh arrays that are not
        // retained elsewhere. Public accessors still clone, preserving external immutability.
        this.sectionKeys = sectionKeys;
        this.recordGenerations = recordGenerations;
        this.geometryRevisions = geometryRevisions;
        this.shadingRevisions = shadingRevisions;
        this.lightRevisions = lightRevisions;
        this.biomeRevisions = biomeRevisions;
        this.fingerprint = fingerprint;
    }

    public long levelEpoch() {
        return levelEpoch;
    }

    public long geometryResourceEpoch() {
        return geometryResourceEpoch;
    }

    public long materialResourceEpoch() {
        return materialResourceEpoch;
    }

    public long assetResourceGeneration() {
        return assetResourceGeneration;
    }

    public long renderConfigEpoch() {
        return renderConfigEpoch;
    }

    public long centerSectionKey() {
        return centerSectionKey;
    }

    public long[] sectionKeys() {
        return sectionKeys.clone();
    }

    public long[] recordGenerations() {
        return recordGenerations.clone();
    }

    public long[] geometryRevisions() {
        return geometryRevisions.clone();
    }

    public long[] shadingRevisions() {
        return shadingRevisions.clone();
    }

    public long[] lightRevisions() {
        return lightRevisions.clone();
    }

    public long[] biomeRevisions() {
        return biomeRevisions.clone();
    }

    public long fingerprint() {
        return fingerprint;
    }

    long sectionKeyAt(int index) {
        return sectionKeys[index];
    }

    long recordGenerationAt(int index) {
        return recordGenerations[index];
    }

    long geometryRevisionAt(int index) {
        return geometryRevisions[index];
    }

    long shadingRevisionAt(int index) {
        return shadingRevisions[index];
    }

    long lightRevisionAt(int index) {
        return lightRevisions[index];
    }

    long biomeRevisionAt(int index) {
        return biomeRevisions[index];
    }

    // The dependency factory emits the center at the stable middle slot of the 3x3x3 vector.
    // These scalar accessors let post-Provider residency retain exact content identity without
    // retaining the full 27-neighbor arrays for every resident Section.
    long centerRecordGeneration() {
        return recordGenerations[NEIGHBOR_COUNT / 2];
    }

    long centerGeometryRevision() {
        return geometryRevisions[NEIGHBOR_COUNT / 2];
    }

    long centerShadingRevision() {
        return shadingRevisions[NEIGHBOR_COUNT / 2];
    }

    long centerLightRevision() {
        return lightRevisions[NEIGHBOR_COUNT / 2];
    }

    long centerBiomeRevision() {
        return biomeRevisions[NEIGHBOR_COUNT / 2];
    }

    @Override
    public String toString() {
        return "RtDependencyStamp[levelEpoch=" + levelEpoch
                + ", centerSectionKey=" + centerSectionKey
                + ", fingerprint=" + Long.toUnsignedString(fingerprint)
                + ", generations=" + Arrays.toString(recordGenerations) + ']';
    }

    private static void requireLength(long[] values) {
        if (values == null || values.length != NEIGHBOR_COUNT) {
            throw new IllegalArgumentException("dependency vectors must contain exactly 27 entries");
        }
    }
}
