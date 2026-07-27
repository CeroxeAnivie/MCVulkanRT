package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureStatus;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFailureStage;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

/** Bounded primitive single-writer trace for capture refusal and retry amplification. */
final class RtAssetAdmissionTrace {
    static final int DEFAULT_CAPACITY = 1 << 12;
    private static final long UNPUBLISHED = Long.MIN_VALUE;

    private final int capacity;
    private final int mask;
    private final AtomicLong nextSequence = new AtomicLong();
    private final AtomicLongArray published;
    private final long[] monotonicNanos;
    private final long[] sectionKeys;
    private final long[] dependencyFingerprints;
    private final int[] deferrals;
    private final int[] readyDebts;
    private final int[] deferredDebts;
    private final byte[] captureStatuses;
    private final byte[] preflightAdmissions;
    private final byte[] failureStages;

    RtAssetAdmissionTrace(int capacity) {
        if (capacity <= 0 || Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("admission trace capacity must be a positive power of two");
        }
        this.capacity = capacity;
        mask = capacity - 1;
        published = new AtomicLongArray(capacity);
        for (int index = 0; index < capacity; index++) published.set(index, UNPUBLISHED);
        monotonicNanos = new long[capacity];
        sectionKeys = new long[capacity];
        dependencyFingerprints = new long[capacity];
        deferrals = new int[capacity];
        readyDebts = new int[capacity];
        deferredDebts = new int[capacity];
        captureStatuses = new byte[capacity];
        preflightAdmissions = new byte[capacity];
        failureStages = new byte[capacity];
    }

    synchronized void record(
            long sectionKey,
            RtSectionCaptureAdmission preflightAdmission,
            RtSnapshotCaptureStatus captureStatus,
            RtSnapshotFailureStage failureStage,
            long dependencyFingerprint,
            int deferralCount,
            int readyDebt,
            int deferredDebt
    ) {
        long sequence = nextSequence.getAndIncrement();
        int index = (int) sequence & mask;
        published.set(index, UNPUBLISHED);
        monotonicNanos[index] = System.nanoTime();
        sectionKeys[index] = sectionKey;
        dependencyFingerprints[index] = dependencyFingerprint;
        deferrals[index] = deferralCount;
        readyDebts[index] = readyDebt;
        deferredDebts[index] = deferredDebt;
        preflightAdmissions[index] = (byte) preflightAdmission.ordinal();
        captureStatuses[index] = captureStatus == null ? (byte) -1 : (byte) captureStatus.ordinal();
        failureStages[index] = (byte) failureStage.ordinal();
        published.set(index, sequence);
    }

    synchronized RtAssetAdmissionTraceEntry entry(long sequence) {
        long next = nextSequence.getAcquire();
        if (sequence < Math.max(0L, next - capacity) || sequence >= next) return null;
        int index = (int) sequence & mask;
        if (published.getAcquire(index) != sequence) return null;
        return new RtAssetAdmissionTraceEntry(
                sequence,
                monotonicNanos[index],
                sectionKeys[index],
                RtSectionCaptureAdmission.values()[Byte.toUnsignedInt(preflightAdmissions[index])],
                captureStatuses[index] < 0 ? null
                        : RtSnapshotCaptureStatus.values()[Byte.toUnsignedInt(captureStatuses[index])],
                RtSnapshotFailureStage.values()[Byte.toUnsignedInt(failureStages[index])],
                dependencyFingerprints[index],
                deferrals[index],
                readyDebts[index],
                deferredDebts[index]
        );
    }

    int capacity() {
        return capacity;
    }

    long nextSequence() {
        return nextSequence.getAcquire();
    }

    long overwritten() {
        return Math.max(0L, nextSequence() - capacity);
    }

    long boundedPayloadBytes() {
        // Four long arrays (including publication), three int arrays and three byte arrays.
        return (long) capacity * (Long.BYTES * 4L + Integer.BYTES * 3L + Byte.BYTES * 3L);
    }
}
