package top.ceroxe.mcvulkanrt.integration.semantic;

/** Fail-closed guard used by the later G7 consumer when a field is not G6-supported. */
public final class RtSemanticBlockedException extends IllegalStateException {
    private final RtSemanticFeature feature;
    private final RtSemanticBlockReason reason;

    RtSemanticBlockedException(RtSemanticFeature feature, RtSemanticBlockReason reason) {
        super("semantic feature " + feature + " is not supported: " + reason);
        this.feature = feature;
        this.reason = reason;
    }

    public RtSemanticFeature feature() {
        return feature;
    }

    public RtSemanticBlockReason reason() {
        return reason;
    }
}
