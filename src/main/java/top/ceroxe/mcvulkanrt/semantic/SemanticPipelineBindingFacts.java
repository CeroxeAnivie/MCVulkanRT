package top.ceroxe.mcvulkanrt.semantic;

/**
 * Immutable pipeline bind witness.  A pipeline bind is only complete when
 * its fixed-function facts and the linked shader ABI that produced them are
 * carried together.  This also permits later frames to bind a cached
 * pipeline without relying on a prepare event from an earlier package.
 */
public record SemanticPipelineBindingFacts(SemanticPipelineFacts pipeline,
        SemanticShaderInterface shaderInterface,
        SemanticStageInterfaceFacts stageInterface, String vertexSource, String fragmentSource) {

    /** Compatibility constructor for bindings created before source facts
     * were carried with the immutable pipeline witness. */
    public SemanticPipelineBindingFacts(SemanticPipelineFacts pipeline,
            SemanticShaderInterface shaderInterface, SemanticStageInterfaceFacts stageInterface) {
        this(pipeline, shaderInterface, stageInterface, null, null);
    }

    public boolean complete() {
        return pipeline != null && pipeline.complete() && shaderInterface != null
                && shaderInterface.complete() && shaderInterface.fingerprint() != 0L
                && stageInterface != null && stageInterface.complete()
                // A pipeline bind must remain self-describing when the
                // prepare callback belonged to an earlier frame. Empty
                // source witnesses would force a consumer to guess the ABI.
                && vertexSource != null && !vertexSource.isBlank()
                && fragmentSource != null && !fragmentSource.isBlank();
    }

    public long stableHash() {
        return (pipeline == null ? 0L : pipeline.stableHash())
                ^ (shaderInterface == null ? 0L : shaderInterface.stableHash())
                ^ (stageInterface == null ? 0L : stageInterface.stableHash())
                ^ (vertexSource == null ? 0L : vertexSource.hashCode())
                ^ (fragmentSource == null ? 0L : ((long) fragmentSource.hashCode() << 32));
    }
}
