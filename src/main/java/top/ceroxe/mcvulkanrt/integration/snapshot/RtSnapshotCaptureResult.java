package top.ceroxe.mcvulkanrt.integration.snapshot;

import java.util.Objects;

/** Structured non-blocking G5 admission result. A snapshot exists only for {@code CAPTURED}. */
public record RtSnapshotCaptureResult<T>(RtSnapshotCaptureStatus status, T snapshot) {
    public RtSnapshotCaptureResult {
        Objects.requireNonNull(status, "status");
        if ((status == RtSnapshotCaptureStatus.CAPTURED) != (snapshot != null)) {
            throw new IllegalArgumentException("snapshot presence must exactly match CAPTURED status");
        }
    }

    public static <T> RtSnapshotCaptureResult<T> captured(T snapshot) {
        return new RtSnapshotCaptureResult<>(
                RtSnapshotCaptureStatus.CAPTURED,
                Objects.requireNonNull(snapshot, "snapshot")
        );
    }

    public static <T> RtSnapshotCaptureResult<T> rejected(RtSnapshotCaptureStatus status) {
        if (status == RtSnapshotCaptureStatus.CAPTURED) {
            throw new IllegalArgumentException("CAPTURED requires a snapshot");
        }
        return new RtSnapshotCaptureResult<>(status, null);
    }
}
