package top.ceroxe.mcvulkanrt.semantic;

/** Bounded content witness for one render-target attachment at pass end. */
public record SemanticAttachmentFacts(long resourceId, long generation, boolean known,
        long contentFingerprint, long passId, long writeDigest, long writeCount) {
    public boolean complete() {
        return resourceId > 0L && generation > 0L && known && contentFingerprint != 0L && passId > 0L
                && writeDigest != 0L && writeCount > 0L;
    }

    public long stableHash() {
        long value = resourceId ^ generation ^ contentFingerprint ^ passId ^ writeDigest ^ writeCount;
        return known ? value : ~value;
    }
}
