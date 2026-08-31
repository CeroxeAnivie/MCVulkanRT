package top.ceroxe.mcvulkanrt.semantic;

/**
 * Scalar witness that a resource generation was already initialized before
 * the current package window. It records no synthetic write and therefore
 * cannot be confused with an attachment checkpoint.
 */
public record SemanticContentWitness(long resourceId, long generation, long contentFingerprint) {
    public boolean complete() {
        return resourceId > 0L && generation > 0L && contentFingerprint != 0L;
    }
}
