package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.SectionPos;

/** Captures and exactly validates immutable 27-neighbor G4 version vectors. */
final class RtDependencyStampFactory {
    private final RtChunkMembershipIndex chunks;
    private long readyCaptures;
    private long rejectedCaptures;
    private long validations;
    private long staleRejections;

    RtDependencyStampFactory(RtChunkMembershipIndex chunks) {
        this.chunks = chunks;
    }

    RtDependencyStamp capture(
            long centerSectionKey,
            long levelEpoch,
            long geometryResourceEpoch,
            long materialResourceEpoch,
            long assetResourceGeneration,
            long renderConfigEpoch
    ) {
        RtSectionRecord center = chunks.activeSection(centerSectionKey, levelEpoch);
        if (center == null || !RtContentReadiness.dependenciesReady(center, chunks, levelEpoch)) {
            rejectedCaptures++;
            return null;
        }
        int centerX = SectionPos.x(centerSectionKey);
        int centerY = SectionPos.y(centerSectionKey);
        int centerZ = SectionPos.z(centerSectionKey);
        long[] keys = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] generations = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] geometry = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] shading = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] light = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] biome = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        int index = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    long key = SectionPos.asLong(centerX + dx, centerY + dy, centerZ + dz);
                    keys[index] = key;
                    RtSectionRecord dependency = chunks.activeSection(key, levelEpoch);
                    if (dependency != null) {
                        generations[index] = dependency.generation;
                        geometry[index] = dependency.geometryInputRevision;
                        shading[index] = dependency.shadingInputRevision;
                        light[index] = dependency.lightRevision;
                        biome[index] = dependency.biomeTintRevision;
                    }
                    index++;
                }
            }
        }
        long fingerprint = fingerprint(
                levelEpoch, geometryResourceEpoch, materialResourceEpoch, assetResourceGeneration,
                renderConfigEpoch,
                keys, generations, geometry, shading, light, biome
        );
        readyCaptures++;
        return new RtDependencyStamp(
                levelEpoch, geometryResourceEpoch, materialResourceEpoch, assetResourceGeneration,
                renderConfigEpoch,
                centerSectionKey, keys, generations, geometry, shading, light, biome, fingerprint
        );
    }

    boolean validate(
            RtDependencyStamp stamp,
            long levelEpoch,
            long geometryResourceEpoch,
            long materialResourceEpoch,
            long assetResourceGeneration,
            long renderConfigEpoch
    ) {
        validations++;
        if (stamp == null
                || stamp.levelEpoch() != levelEpoch
                || stamp.geometryResourceEpoch() != geometryResourceEpoch
                || stamp.materialResourceEpoch() != materialResourceEpoch
                || stamp.assetResourceGeneration() != assetResourceGeneration
                || stamp.renderConfigEpoch() != renderConfigEpoch) return stale();
        for (int index = 0; index < RtDependencyStamp.NEIGHBOR_COUNT; index++) {
            RtSectionRecord section = chunks.activeSection(stamp.sectionKeyAt(index), levelEpoch);
            if (section == null) {
                if (stamp.recordGenerationAt(index) != 0L) return stale();
                continue;
            }
            if (!RtContentReadiness.ready(section, chunks, levelEpoch)
                    || section.generation != stamp.recordGenerationAt(index)
                    || section.geometryInputRevision != stamp.geometryRevisionAt(index)
                    || section.shadingInputRevision != stamp.shadingRevisionAt(index)
                    || section.lightRevision != stamp.lightRevisionAt(index)
                    || section.biomeTintRevision != stamp.biomeRevisionAt(index)) return stale();
        }
        return true;
    }

    long readyCaptures() {
        return readyCaptures;
    }

    long rejectedCaptures() {
        return rejectedCaptures;
    }

    long validations() {
        return validations;
    }

    long staleRejections() {
        return staleRejections;
    }

    void rejectCapture() {
        rejectedCaptures++;
    }

    private boolean stale() {
        staleRejections++;
        return false;
    }

    private static long fingerprint(
            long levelEpoch,
            long geometryResourceEpoch,
            long materialResourceEpoch,
            long assetResourceGeneration,
            long renderConfigEpoch,
            long[] keys,
            long[] generations,
            long[] geometry,
            long[] shading,
            long[] light,
            long[] biome
    ) {
        long hash = mix(0x9E37_79B9_7F4A_7C15L, levelEpoch);
        hash = mix(hash, geometryResourceEpoch);
        hash = mix(hash, materialResourceEpoch);
        hash = mix(hash, assetResourceGeneration);
        hash = mix(hash, renderConfigEpoch);
        for (int index = 0; index < keys.length; index++) {
            hash = mix(hash, keys[index]);
            hash = mix(hash, generations[index]);
            hash = mix(hash, geometry[index]);
            hash = mix(hash, shading[index]);
            hash = mix(hash, light[index]);
            hash = mix(hash, biome[index]);
        }
        return hash;
    }

    private static long mix(long hash, long value) {
        long mixed = value + 0x9E37_79B9_7F4A_7C15L;
        mixed = (mixed ^ mixed >>> 30) * 0xBF58_476D_1CE4_E5B9L;
        mixed = (mixed ^ mixed >>> 27) * 0x94D0_49BB_1331_11EBL;
        mixed ^= mixed >>> 31;
        return Long.rotateLeft(hash ^ mixed, 27) * 5L + 0x52DC_E729L;
    }
}
