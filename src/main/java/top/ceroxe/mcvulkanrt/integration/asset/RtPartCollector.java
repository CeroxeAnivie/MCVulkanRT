package top.ceroxe.mcvulkanrt.integration.asset;

/** Allocation-free sink used while resolving one immutable block-model decision tree. */
@FunctionalInterface
public interface RtPartCollector {
    void accept(int partId);
}
