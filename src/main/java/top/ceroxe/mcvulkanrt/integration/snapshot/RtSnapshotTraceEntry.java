package top.ceroxe.mcvulkanrt.integration.snapshot;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;

/** One cold-path view of the preallocated G5 trace ring. */
public record RtSnapshotTraceEntry(
        long sequence,
        long captureTicket,
        long monotonicNanos,
        RtAuthorityRecordKind kind,
        RtSnapshotCaptureStatus status,
        long key,
        long levelEpoch,
        long recordGeneration,
        long dependencyFingerprint,
        RtSnapshotFailureStage failureStage,
        long durationNanos
) {
}
