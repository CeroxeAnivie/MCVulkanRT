package top.ceroxe.mcvulkanrt.integration.authority;

/** Bounded first-failure evidence; no live object or unbounded text is retained. */
public record RtAuthorityFailure(
        RtAuthorityFailureCode code,
        long eventSequence,
        int eventType,
        long subjectKey,
        long levelEpoch,
        long expected,
        long actual
) {
}
