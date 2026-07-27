package top.ceroxe.mcvulkanrt.integration.snapshot;

import java.util.Objects;

/** Structured non-blocking G5 admission result. A snapshot exists only for {@code CAPTURED}. */
public record RtSnapshotCaptureResult<T>(
        RtSnapshotCaptureStatus status,
        T snapshot,
        RtSnapshotFailureStage failureStage,
        long dependencyFingerprint
) {
    public RtSnapshotCaptureResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(failureStage, "failureStage");
        if ((status == RtSnapshotCaptureStatus.CAPTURED) != (snapshot != null)) {
            throw new IllegalArgumentException("snapshot presence must exactly match CAPTURED status");
        }
        if (status == RtSnapshotCaptureStatus.CAPTURED
                && failureStage != RtSnapshotFailureStage.NONE) {
            throw new IllegalArgumentException("captured snapshot cannot retain a failure stage");
        }
    }

    public static <T> RtSnapshotCaptureResult<T> captured(T snapshot) {
        return captured(snapshot, 0L);
    }

    public static <T> RtSnapshotCaptureResult<T> captured(T snapshot, long dependencyFingerprint) {
        return new RtSnapshotCaptureResult<>(
                RtSnapshotCaptureStatus.CAPTURED,
                Objects.requireNonNull(snapshot, "snapshot"),
                RtSnapshotFailureStage.NONE,
                dependencyFingerprint
        );
    }

    public static <T> RtSnapshotCaptureResult<T> rejected(RtSnapshotCaptureStatus status) {
        return rejected(status, RtSnapshotFailureStage.NONE, 0L);
    }

    public static <T> RtSnapshotCaptureResult<T> rejected(
            RtSnapshotCaptureStatus status,
            RtSnapshotFailureStage failureStage,
            long dependencyFingerprint
    ) {
        if (status == RtSnapshotCaptureStatus.CAPTURED) {
            throw new IllegalArgumentException("CAPTURED requires a snapshot");
        }
        return new RtSnapshotCaptureResult<>(status, null, failureStage, dependencyFingerprint);
    }
}
