package top.ceroxe.mcvulkanrt.integration.snapshot;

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

    public int blockStateId(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.haloIndex(localX, localY, localZ);
        requireOpen();
        return slot.voxels[index * 3];
    }

    public int fluidStateId(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.haloIndex(localX, localY, localZ);
        requireOpen();
        return slot.voxels[index * 3 + 1];
    }

    public int packedLight(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.haloIndex(localX, localY, localZ);
        requireOpen();
        return slot.voxels[index * 3 + 2];
    }

    public long modelSeed(int localX, int localY, int localZ) {
        int index = RtSectionSnapshotPool.centerIndex(localX, localY, localZ);
        requireOpen();
        return slot.modelSeeds[index];
    }

    public int tintRgb(RtTintChannel channel, int localX, int localY, int localZ) {
        Objects.requireNonNull(channel, "channel");
        int index = RtSectionSnapshotPool.centerIndex(localX, localY, localZ);
        requireOpen();
        return slot.tints[index * RtSectionSnapshotPool.TINT_CHANNELS + channel.ordinal()];
    }

    public int blockEntityCount() {
        requireOpen();
        return slot.blockEntityCount;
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
}
