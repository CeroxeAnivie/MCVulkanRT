package top.ceroxe.mcvulkanrt.integration.transientstate;

import java.util.Objects;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;

/** Accepted immutable frame primitive publication paired with one G11 environment revision. */
public record RtFramePrimitivePublication(
        long publicationId,
        long environmentRevision,
        long resourceGeneration,
        FramePrimitiveBatch batch
) {
    public RtFramePrimitivePublication {
        if (publicationId <= 0L || environmentRevision <= 0L || resourceGeneration <= 0L) {
            throw new IllegalArgumentException("frame primitive publication identity is invalid");
        }
        batch = Objects.requireNonNull(batch, "batch");
    }
}
