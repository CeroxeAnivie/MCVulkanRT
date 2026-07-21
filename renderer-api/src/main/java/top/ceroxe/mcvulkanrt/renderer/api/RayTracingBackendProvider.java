package top.ceroxe.mcvulkanrt.renderer.api;

/** Service-provider boundary implemented by a renderer backend module. */
public interface RayTracingBackendProvider {
    String id();

    /** Higher values win when several compatible providers are installed. */
    default int priority() {
        return 0;
    }

    /** Read-only capability check; must not retain native resources. */
    boolean available();

    RayTracingRenderer open(RendererConfiguration configuration);
}
