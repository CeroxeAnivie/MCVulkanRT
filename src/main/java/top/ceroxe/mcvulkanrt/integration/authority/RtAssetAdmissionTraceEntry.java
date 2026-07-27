package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureStatus;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFailureStage;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission;

/** Cold-path view of one fixed G4-to-G7 admission trace entry. */
public record RtAssetAdmissionTraceEntry(
        long sequence,
        long monotonicNanos,
        long sectionKey,
        RtSectionCaptureAdmission preflightAdmission,
        RtSnapshotCaptureStatus captureStatus,
        RtSnapshotFailureStage failureStage,
        long dependencyFingerprint,
        int deferrals,
        int readyDebt,
        int deferredDebt
) {
}
