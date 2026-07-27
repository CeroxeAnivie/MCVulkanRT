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

    void begin(RtSectionSnapshotPool.Slot target, long targetSectionKey, long targetLeaseToken) {
        if (slot != null) throw new IllegalStateException("capture writer is already active");
        slot = target;
        sectionKey = targetSectionKey;
        leaseToken = targetLeaseToken;
        voxelCount = 0;
        centerCount = 0;
        target.blockEntityCount = 0;
        Arrays.fill(target.voxelCoverage, (byte) 0);
        Arrays.fill(target.centerCoverage, (byte) 0);
    }

    @Override
    public void voxel(
            int localX,
            int localY,
            int localZ,
            int blockStateId,
            int fluidStateId,
            int packedLight
    ) {
        RtSectionSnapshotPool.Slot target = activeSlot();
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
        voxelCount++;
    }

    @Override
    public void centerVoxel(
            int localX,
            int localY,
            int localZ,
            long modelSeed,
            int grassTintRgb,
            int foliageTintRgb,
            int dryFoliageTintRgb,
            int waterTintRgb
    ) {
        RtSectionSnapshotPool.Slot target = activeSlot();
        int index = RtSectionSnapshotPool.centerIndex(localX, localY, localZ);
        if (target.centerCoverage[index] != 0) {
            throw new IllegalArgumentException("snapshot source wrote a center voxel twice");
        }
        target.centerCoverage[index] = 1;
        target.modelSeeds[index] = modelSeed;
        int base = index * RtSectionSnapshotPool.TINT_CHANNELS;
        target.tints[base] = requireRgb(grassTintRgb);
        target.tints[base + 1] = requireRgb(foliageTintRgb);
        target.tints[base + 2] = requireRgb(dryFoliageTintRgb);
        target.tints[base + 3] = requireRgb(waterTintRgb);
        centerCount++;
    }

    @Override
    public void blockEntity(long blockPos) {
        RtSectionSnapshotPool.Slot target = activeSlot();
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

    void finish() {
        RtSectionSnapshotPool.Slot target = activeSlot();
        try {
            if (voxelCount != RtSectionSnapshotPool.HALO_VOLUME
                    || centerCount != RtSectionSnapshotPool.SECTION_VOLUME) {
                throw new IllegalArgumentException(
                        "snapshot source did not fill the complete Section/halo: voxels="
                                + voxelCount + ", centers=" + centerCount
                );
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
    }

    private static int requireRgb(int rgb) {
        if ((rgb & 0xff00_0000) != 0) {
            throw new IllegalArgumentException("biome tint must be an RGB24 value");
        }
        return rgb;
    }
}
