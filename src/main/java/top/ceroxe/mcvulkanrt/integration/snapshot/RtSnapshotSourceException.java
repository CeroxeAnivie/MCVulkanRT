package top.ceroxe.mcvulkanrt.integration.snapshot;

import java.util.Objects;

/** Rare-path wrapper that preserves a stable live-read stage without retaining exception text. */
public final class RtSnapshotSourceException extends RuntimeException {
    private final RtSnapshotFailureStage stage;

    public RtSnapshotSourceException(RtSnapshotFailureStage stage, RuntimeException cause) {
        super(null, Objects.requireNonNull(cause, "cause"), false, false);
        this.stage = Objects.requireNonNull(stage, "stage");
        if (stage == RtSnapshotFailureStage.NONE) {
            throw new IllegalArgumentException("source failure stage must identify the failed read");
        }
    }

    public RtSnapshotFailureStage stage() {
        return stage;
    }
}
