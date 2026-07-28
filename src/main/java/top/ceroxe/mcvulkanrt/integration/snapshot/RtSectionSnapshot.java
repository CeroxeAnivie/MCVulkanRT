package top.ceroxe.mcvulkanrt.integration.snapshot;

import net.minecraft.core.Direction;

import java.util.Objects;

/**
 * Immutable, pooled 16³ Section plus one-voxel halo. No Minecraft object reference crosses
 * this boundary; closing the lease is mandatory and use-after-close is rejected.
 */
public final class RtSectionSnapshot implements AutoCloseable {
    private final RtSnapshotFactory owner;
    private final RtSectionSnapshotPool.Slot slot;
    private final long leaseToken;
    private final RtSnapshotTaskStamp stamp;

    RtSectionSnapshot(
            RtSnapshotFactory owner,
            RtSectionSnapshotPool.Slot slot,
            long leaseToken,
            RtSnapshotTaskStamp stamp
    ) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.slot = Objects.requireNonNull(slot, "slot");
        this.leaseToken = leaseToken;
        this.stamp = Objects.requireNonNull(stamp, "stamp");
    }

    public RtSnapshotTaskStamp stamp() {
        requireOpen();
        return stamp;
    }

    /** True when G5 proved that the center Section is all air and omitted unused halo payload. */
    public boolean emptyCenter() {
        requireOpen();
        return slot.emptyCenter;
    }

    public int blockStateId(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.haloIndex(localX, localY, localZ);
        requireOpen();
        requirePayload();
        return slot.voxels[index * 3];
    }

    public int fluidStateId(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.haloIndex(localX, localY, localZ);
        requireOpen();
        requirePayload();
        return slot.voxels[index * 3 + 1];
    }

    public int packedLight(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.haloIndex(localX, localY, localZ);
        requireOpen();
        requirePayload();
        return slot.voxels[index * 3 + 2];
    }

    public float shadeBrightness(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.haloIndex(localX, localY, localZ);
        requireOpen();
        requirePayload();
        return slot.shadeBrightness[index];
    }

    public boolean aoTranslucent(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.aoIndex(localX, localY, localZ);
        requireOpen();
        requirePayload();
        return slot.aoTranslucency[index] != 0;
    }

    public boolean collisionShapeFullBlock(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.haloIndex(localX, localY, localZ);
        requireOpen();
        requirePayload();
        return (slot.shadingFlags[index] & 1) != 0;
    }

    public float cardinalLighting(Direction direction) {
        requireOpen();
        requirePayload();
        return slot.cardinalLighting[direction.ordinal()];
    }

    public boolean ambientOcclusionEnabled() {
        requireOpen();
        requirePayload();
        return slot.ambientOcclusionEnabled;
    }

    public long modelSeed(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.centerIndex(localX, localY, localZ);
        requireOpen();
        requirePayload();
        return slot.modelSeeds[index];
    }

    public int modelTintRgb(int localX, int localY, int localZ, int tintIndex) {
        if (tintIndex < 0) throw new IllegalArgumentException("tintIndex must be non-negative");
        int index = RtSectionSnapshotPool.centerIndex(localX, localY, localZ);
        requireOpen();
        requirePayload();
        int blockStateId = slot.voxels[RtSectionSnapshotPool.haloIndex(localX, localY, localZ) * 3];
        int count = Byte.toUnsignedInt(slot.modelTintCounts[index]);
        if (stamp.resources().assetResources().tintIndexCount(blockStateId) != count) {
            throw new IllegalStateException("snapshot tint shape does not match its resource generation");
        }
        for (int offset = 0; offset < count; offset++) {
            if (stamp.resources().assetResources().tintIndex(blockStateId, offset) == tintIndex) {
                return slot.modelTints[index * RtSectionSnapshotPool.MODEL_TINTS + offset];
            }
        }
        throw new IllegalArgumentException("model did not declare the requested tint index");
    }

    public int blockEntityCount() {
        requireOpen();
        return slot.blockEntityCount;
    }

    public int fluidTintRgb(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.centerIndex(localX, localY, localZ) * 3;
        requireOpen();
        requirePayload();
        return slot.fluidSurface[index];
    }

    public float fluidFlowX(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.centerIndex(localX, localY, localZ) * 3 + 1;
        requireOpen();
        requirePayload();
        return Float.intBitsToFloat(slot.fluidSurface[index]);
    }

    public float fluidFlowZ(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.centerIndex(localX, localY, localZ) * 3 + 2;
        requireOpen();
        requirePayload();
        return Float.intBitsToFloat(slot.fluidSurface[index]);
    }

    public long blockEntityPosition(int index) {
        requireOpen();
        if (index < 0 || index >= slot.blockEntityCount) {
            throw new IndexOutOfBoundsException("block entity index is outside the captured range");
        }
        return slot.blockEntityPositions[index];
    }

    public boolean isOpen() {
        return slot.leaseToken.getAcquire() == leaseToken;
    }

    @Override
    public void close() {
        owner.release(slot, leaseToken);
    }

    private void requireOpen() {
        if (!isOpen()) throw new IllegalStateException("Section snapshot lease is closed or superseded");
    }

    private void requirePayload() {
        if (slot.emptyCenter) {
            throw new IllegalStateException("all-air Section snapshot has no voxel payload");
        }
    }
}
