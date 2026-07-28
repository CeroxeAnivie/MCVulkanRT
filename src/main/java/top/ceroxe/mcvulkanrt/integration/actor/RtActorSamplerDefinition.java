package top.ceroxe.mcvulkanrt.integration.actor;

/** Exact vanilla sampler override; absent overrides defer to the source texture metadata. */
public record RtActorSamplerDefinition(
        boolean override,
        int addressUOrdinal,
        int addressVOrdinal,
        int minFilterOrdinal,
        int magFilterOrdinal,
        int maximumAnisotropy
) {
    public static final RtActorSamplerDefinition SOURCE_DEFAULT =
            new RtActorSamplerDefinition(false, -1, -1, -1, -1, 0);

    public RtActorSamplerDefinition {
        if (!override) {
            if (addressUOrdinal != -1 || addressVOrdinal != -1 || minFilterOrdinal != -1
                    || magFilterOrdinal != -1 || maximumAnisotropy != 0) {
                throw new IllegalArgumentException("source-default sampler carried override state");
            }
        } else if (addressUOrdinal < 0 || addressVOrdinal < 0 || minFilterOrdinal < 0
                || magFilterOrdinal < 0 || maximumAnisotropy < 1) {
            throw new IllegalArgumentException("sampler override state is invalid");
        }
    }
}
