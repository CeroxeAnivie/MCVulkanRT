package top.ceroxe.mcvulkanrt.integration.asset;

import java.util.Objects;

/** Exact G7 identity lookup used before a G8 scene-removal transaction is assembled. */
public record RtAssetRetirementLookup(Status status, RtSectionAssetIds ids) {
    public RtAssetRetirementLookup {
        Objects.requireNonNull(status, "status");
        if ((status == Status.READY) != (ids != null)) {
            throw new IllegalArgumentException("only a ready retirement carries asset IDs");
        }
    }

    public static RtAssetRetirementLookup absent() {
        return new RtAssetRetirementLookup(Status.ABSENT, null);
    }

    public static RtAssetRetirementLookup busy() {
        return new RtAssetRetirementLookup(Status.BUSY, null);
    }

    public static RtAssetRetirementLookup ready(RtSectionAssetIds ids) {
        return new RtAssetRetirementLookup(Status.READY, Objects.requireNonNull(ids, "ids"));
    }

    public enum Status {
        ABSENT,
        BUSY,
        READY
    }
}
