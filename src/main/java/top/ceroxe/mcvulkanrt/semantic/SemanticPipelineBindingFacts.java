package top.ceroxe.mcvulkanrt.semantic;

/**
 * Immutable pipeline bind witness.  A pipeline bind is only complete when
 * its fixed-function facts and the linked shader ABI that produced them are
 * carried together.  This also permits later frames to bind a cached
 * pipeline without relying on a prepare event from an earlier package.
 */
public record SemanticPipelineBindingFacts(SemanticPipelineFacts pipeline,
        SemanticShaderInterface shaderInterface,
        SemanticStageInterfaceFacts stageInterface) {
    public boolean complete() {
        return pipeline != null && pipeline.complete() && shaderInterface != null
                && shaderInterface.complete() && shaderInterface.fingerprint() != 0L
                && stageInterface != null && stageInterface.complete();
    }

    public long stableHash() {
        return (pipeline == null ? 0L : pipeline.stableHash())
                ^ (shaderInterface == null ? 0L : shaderInterface.stableHash())
                ^ (stageInterface == null ? 0L : stageInterface.stableHash());
    }
}
