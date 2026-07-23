package top.ceroxe.mcvulkanrt.minecraft.terrain;

import java.util.Objects;

/** Offer result retaining the request whose source ownership did not remain in the backlog. */
public record McBacklogOfferResult<S>(
        McBacklogOfferOutcome outcome,
        McSectionCompileRequest<S> displacedRequest
) {
    public McBacklogOfferResult {
        outcome = Objects.requireNonNull(outcome, "outcome");
        if ((outcome == McBacklogOfferOutcome.ENQUEUED) != (displacedRequest == null)) {
            throw new IllegalArgumentException("only a plain enqueue has no displaced request");
        }
    }
}
