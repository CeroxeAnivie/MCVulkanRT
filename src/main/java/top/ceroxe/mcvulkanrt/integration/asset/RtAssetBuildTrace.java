package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;

/** Fixed primitive ring; recording a worker completion performs no heap allocation. */
final class RtAssetBuildTrace {
    static final int DEFAULT_CAPACITY = 256;

    private final long[] sequences;
    private final byte[] statuses;
    private final long[] sectionKeys;
    private final long[] levelEpochs;
    private final long[] recordGenerations;
    private final long[] captureTickets;
    private final long[] resourceGenerations;
    private final long[] assetGenerations;
    private final long[] reservedBytes;
    private final long[] durations;
    private long nextSequence;
    private long overwritten;

    RtAssetBuildTrace(int capacity) {
        if (capacity <= 0 || capacity > 4096) {
            throw new IllegalArgumentException("asset trace capacity must be within [1, 4096]");
        }
        sequences = new long[capacity];
        statuses = new byte[capacity];
        sectionKeys = new long[capacity];
        levelEpochs = new long[capacity];
        recordGenerations = new long[capacity];
        captureTickets = new long[capacity];
        resourceGenerations = new long[capacity];
        assetGenerations = new long[capacity];
        reservedBytes = new long[capacity];
        durations = new long[capacity];
    }

    void record(RtAssetBuildCompletion completion) {
        long sequence = nextSequence++;
        int index = (int) (sequence % sequences.length);
        if (sequence >= sequences.length) overwritten++;
        RtSnapshotTaskStamp stamp = completion.stamp();
        RtAssetBuildResult result = completion.result();
        sequences[index] = sequence;
        statuses[index] = (byte) completion.status().ordinal();
        sectionKeys[index] = stamp.key();
        levelEpochs[index] = stamp.levelEpoch();
        recordGenerations[index] = stamp.recordGeneration();
        captureTickets[index] = stamp.captureTicket();
        resourceGenerations[index] = stamp.resources().assetResources().generation();
        assetGenerations[index] = result == null || !result.hasAssetIdentity()
                ? 0L : result.ids().assetGeneration();
        reservedBytes[index] = completion.reservedBytes();
        durations[index] = completion.durationNanos();
    }

    RtAssetBuildTraceEntry entry(long sequence) {
        if (sequence < Math.max(0L, nextSequence - sequences.length) || sequence >= nextSequence) return null;
        int index = (int) (sequence % sequences.length);
        if (sequences[index] != sequence) return null;
        return new RtAssetBuildTraceEntry(
                sequence,
                RtAssetBuildStatus.values()[Byte.toUnsignedInt(statuses[index])],
                sectionKeys[index], levelEpochs[index], recordGenerations[index],
                captureTickets[index], resourceGenerations[index], assetGenerations[index],
                reservedBytes[index], durations[index]
        );
    }

    long nextSequence() {
        return nextSequence;
    }

    long overwritten() {
        return overwritten;
    }
}
