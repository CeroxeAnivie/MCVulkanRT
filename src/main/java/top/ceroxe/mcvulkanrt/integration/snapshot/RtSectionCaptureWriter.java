package top.ceroxe.mcvulkanrt.integration.snapshot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

import java.util.Arrays;

/** Single-writer validator for one synchronous source-to-pool copy. */
final class RtSectionCaptureWriter implements RtSectionCaptureTarget {
    private RtSectionSnapshotPool.Slot slot;
    private long sectionKey;
    private long leaseToken;
    private int voxelCount;
    private int centerCount;
    private int modelTintCount;
    private int fluidSurfaceCount;
    private int aoOcclusionCount;
    private boolean cardinalLightingWritten;
    private boolean emptySection;

    void begin(RtSectionSnapshotPool.Slot target, long targetSectionKey, long targetLeaseToken) {
        if (slot != null) throw new IllegalStateException("capture writer is already active");
        slot = target;
        sectionKey = targetSectionKey;
        leaseToken = targetLeaseToken;
        voxelCount = 0;
        centerCount = 0;
        modelTintCount = 0;
        fluidSurfaceCount = 0;
        aoOcclusionCount = 0;
        cardinalLightingWritten = false;
        emptySection = false;
        target.emptyCenter = false;
        target.blockEntityCount = 0;
        Arrays.fill(target.voxelCoverage, (byte) 0);
        Arrays.fill(target.centerCoverage, (byte) 0);
        Arrays.fill(target.modelTintCoverage, (byte) 0);
        Arrays.fill(target.fluidSurfaceCoverage, (byte) 0);
        Arrays.fill(target.aoCoverage, 0L);
    }

    @Override
    public void emptySection() {
        activeSlot();
        if (emptySection || voxelCount != 0 || centerCount != 0 || modelTintCount != 0) {
            throw new IllegalStateException("empty Section must be the only capture payload");
        }
        emptySection = true;
    }

    @Override
    public void voxel(
            int localX,
            int localY,
            int localZ,
            int blockStateId,
            int fluidStateId,
            int packedLight,
            float shadeBrightness,
            boolean collisionShapeFullBlock
    ) {
        RtSectionSnapshotPool.Slot target = activeSlot();
        requireNonEmpty();
        if (blockStateId < 0 || fluidStateId < 0) {
            throw new IllegalArgumentException("block/fluid state IDs must be non-negative");
        }
        int index = RtSectionSnapshotPool.haloIndex(localX, localY, localZ);
        if (target.voxelCoverage[index] != 0) {
            throw new IllegalArgumentException("snapshot source wrote a halo voxel twice");
        }
        target.voxelCoverage[index] = 1;
        int base = index * 3;
        target.voxels[base] = blockStateId;
        target.voxels[base + 1] = fluidStateId;
        target.voxels[base + 2] = RtPackedLight.requireVanilla(packedLight);
        if (!Float.isFinite(shadeBrightness) || shadeBrightness < 0.0f || shadeBrightness > 1.0f) {
            throw new IllegalArgumentException("shade brightness must be finite and within [0, 1]");
        }
        target.shadeBrightness[index] = shadeBrightness;
        target.shadingFlags[index] = (byte) (collisionShapeFullBlock ? 1 : 0);
        voxelCount++;
    }

    @Override
    public void aoOcclusion(int localX, int localY, int localZ, boolean translucent) {
        RtSectionSnapshotPool.Slot target = activeSlot();
        requireNonEmpty();
        int index = RtSectionSnapshotPool.aoIndex(localX, localY, localZ);
        int word = index >>> 6;
        long mask = 1L << (index & 63);
        if ((target.aoCoverage[word] & mask) != 0L) {
            throw new IllegalArgumentException("snapshot source wrote an AO cell twice");
        }
        target.aoCoverage[word] |= mask;
        target.aoTranslucency[index] = translucent ? (byte) 1 : 0;
        aoOcclusionCount++;
    }

    @Override
    public void sectionShading(
            boolean ambientOcclusionEnabled,
            float down, float up, float north, float south, float west, float east
    ) {
        RtSectionSnapshotPool.Slot target = activeSlot();
        requireNonEmpty();
        if (cardinalLightingWritten) {
            throw new IllegalArgumentException("snapshot source wrote cardinal lighting twice");
        }
        float[] values = {down, up, north, south, west, east};
        for (int index = 0; index < values.length; index++) {
            float value = values[index];
            if (!Float.isFinite(value) || value < 0.0f || value > 1.0f) {
                throw new IllegalArgumentException("cardinal lighting must be finite and within [0, 1]");
            }
            target.cardinalLighting[index] = value;
        }
        target.ambientOcclusionEnabled = ambientOcclusionEnabled;
        cardinalLightingWritten = true;
    }

    @Override
    public void centerVoxel(
            int localX,
            int localY,
            int localZ,
            long modelSeed
    ) {
        RtSectionSnapshotPool.Slot target = activeSlot();
        requireNonEmpty();
        int index = RtSectionSnapshotPool.centerIndex(localX, localY, localZ);
        if (target.centerCoverage[index] != 0) {
            throw new IllegalArgumentException("snapshot source wrote a center voxel twice");
        }
        target.centerCoverage[index] = 1;
        target.modelSeeds[index] = modelSeed;
        centerCount++;
    }

    @Override
    public void modelTints(
            int localX,
            int localY,
            int localZ,
            int count,
            int color0,
            int color1,
            int color2,
            int color3
    ) {
        RtSectionSnapshotPool.Slot target = activeSlot();
        requireNonEmpty();
        int index = RtSectionSnapshotPool.centerIndex(localX, localY, localZ);
        if (target.modelTintCoverage[index] != 0) {
            throw new IllegalArgumentException("snapshot source wrote model tints twice");
        }
        if (count < 0 || count > RtSectionSnapshotPool.MODEL_TINTS) {
            throw new IllegalArgumentException("model tint count exceeds the fixed slot shape");
        }
        target.modelTintCoverage[index] = 1;
        target.modelTintCounts[index] = (byte) count;
        int base = index * RtSectionSnapshotPool.MODEL_TINTS;
        // Slot reuse does not require clearing inactive colors: readers are bounded by count.
        // Avoiding four unconditional stores for every one of 4096 cells keeps untinted worlds
        // on the original G5 hot-path cost while preserving an exact fixed-capacity shape.
        for (int offset = 0; offset < count; offset++) {
            int color = switch (offset) {
                case 0 -> color0;
                case 1 -> color1;
                case 2 -> color2;
                case 3 -> color3;
                default -> throw new AssertionError(offset);
            };
            target.modelTints[base + offset] = requireRgb(color);
        }
        modelTintCount++;
    }

    @Override
    public void blockEntity(long blockPos) {
        RtSectionSnapshotPool.Slot target = activeSlot();
        requireNonEmpty();
        if (target.blockEntityCount >= RtSectionSnapshotPool.MAX_BLOCK_ENTITIES) {
            throw new IllegalArgumentException("Section contains more block entities than block cells");
        }
        if (SectionPos.blockToSectionCoord(BlockPos.getX(blockPos)) != SectionPos.x(sectionKey)
                || SectionPos.blockToSectionCoord(BlockPos.getY(blockPos)) != SectionPos.y(sectionKey)
                || SectionPos.blockToSectionCoord(BlockPos.getZ(blockPos)) != SectionPos.z(sectionKey)) {
            throw new IllegalArgumentException("block entity does not belong to the captured Section");
        }
        target.blockEntityPositions[target.blockEntityCount++] = blockPos;
    }

    @Override
    public void fluidSurface(
            int localX, int localY, int localZ,
            int tintRgb, float flowX, float flowZ
    ) {
        RtSectionSnapshotPool.Slot target = activeSlot();
        requireNonEmpty();
        int index = RtSectionSnapshotPool.centerIndex(localX, localY, localZ);
        if (target.fluidSurfaceCoverage[index] != 0) {
            throw new IllegalArgumentException("snapshot source wrote fluid surface inputs twice");
        }
        if (!Float.isFinite(flowX) || !Float.isFinite(flowZ)) {
            throw new IllegalArgumentException("fluid flow must be finite");
        }
        target.fluidSurfaceCoverage[index] = 1;
        int base = index * 3;
        target.fluidSurface[base] = requireRgb(tintRgb);
        target.fluidSurface[base + 1] = Float.floatToRawIntBits(flowX);
        target.fluidSurface[base + 2] = Float.floatToRawIntBits(flowZ);
        fluidSurfaceCount++;
    }

    void finish() {
        RtSectionSnapshotPool.Slot target = activeSlot();
        try {
            if (emptySection) {
                if (target.blockEntityCount != 0) {
                    throw new IllegalArgumentException("empty Section retained block entities");
                }
                target.emptyCenter = true;
                return;
            }
            if (voxelCount != RtSectionSnapshotPool.HALO_VOLUME
                    || centerCount != RtSectionSnapshotPool.SECTION_VOLUME) {
                throw new IllegalArgumentException(
                        "snapshot source did not fill the complete Section/halo: voxels="
                                + voxelCount + ", centers=" + centerCount
                );
            }
            if (!cardinalLightingWritten) {
                throw new IllegalArgumentException("snapshot source did not write cardinal lighting");
            }
            if (aoOcclusionCount != RtSectionSnapshotPool.AO_VOLUME) {
                throw new IllegalArgumentException("snapshot source did not fill the complete AO halo");
            }
            if (modelTintCount != RtSectionSnapshotPool.SECTION_VOLUME) {
                throw new IllegalArgumentException("snapshot source did not fill model tint slots");
            }
            if (fluidSurfaceCount != RtSectionSnapshotPool.SECTION_VOLUME) {
                throw new IllegalArgumentException("snapshot source did not fill fluid surface inputs");
            }
            Arrays.sort(target.blockEntityPositions, 0, target.blockEntityCount);
            for (int index = 1; index < target.blockEntityCount; index++) {
                if (target.blockEntityPositions[index - 1] == target.blockEntityPositions[index]) {
                    throw new IllegalArgumentException("snapshot source emitted a duplicate block entity");
                }
            }
        } finally {
            deactivate();
        }
    }

    void abort() {
        deactivate();
    }

    private RtSectionSnapshotPool.Slot activeSlot() {
        RtSectionSnapshotPool.Slot target = slot;
        if (target == null || target.leaseToken.getAcquire() != leaseToken) {
            throw new IllegalStateException("capture target is inactive or its lease was superseded");
        }
        return target;
    }

    private void deactivate() {
        slot = null;
        sectionKey = 0L;
        leaseToken = 0L;
        emptySection = false;
        cardinalLightingWritten = false;
        aoOcclusionCount = 0;
    }

    private void requireNonEmpty() {
        if (emptySection) throw new IllegalStateException("empty Section cannot accept cell payload");
    }

    private static int requireRgb(int rgb) {
        if ((rgb & 0xff00_0000) != 0) {
            throw new IllegalArgumentException("model tint must be an RGB24 value");
        }
        return rgb;
    }
}
