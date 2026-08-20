package top.ceroxe.mcvulkanrt.semantic;

/**
 * Optional lifecycle signal for a synchronous sink that can become terminal independently of
 * the vanilla command source.  It is intentionally separate from {@link SemanticCommandSink}
 * so the command sink remains a pure void callback contract.
 */
public interface SemanticCommandSinkLifecycle {
    boolean acceptsCommands();
}
