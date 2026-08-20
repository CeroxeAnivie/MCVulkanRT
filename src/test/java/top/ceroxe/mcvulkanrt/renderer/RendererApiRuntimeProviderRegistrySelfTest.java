package top.ceroxe.mcvulkanrt.renderer;

/** Verifies single-assignment provider registration and explicit replacement rejection. */
public final class RendererApiRuntimeProviderRegistrySelfTest {
    private RendererApiRuntimeProviderRegistrySelfTest() {
    }

    public static void main(String[] args) {
        verifyBundledProviderIsTheDefault();
        RendererApiRuntimeProviderRegistry.clear();
        RendererApiRuntimeProvider first = () -> {
            throw new AssertionError("registry test provider must not be created");
        };
        RendererApiRuntimeProvider second = () -> {
            throw new AssertionError("registry test provider must not be created");
        };
        RendererApiRuntimeProviderRegistry.install(first);
        require(RendererApiRuntimeProviderRegistry.current().orElseThrow() == first,
                "installed provider was not observable");
        RendererApiRuntimeProviderRegistry.install(first);
        expectFailure(() -> RendererApiRuntimeProviderRegistry.install(second),
                "live provider was replaced");
        expectFailure(() -> RendererApiRuntimeProviderRegistry.remove(second),
                "different provider removed the live registration");
        RendererApiRuntimeProviderRegistry.remove(first);
        require(RendererApiRuntimeProviderRegistry.current().isEmpty(), "provider registration was not removed");
        System.out.println("RENDERER_API_PROVIDER_REGISTRY_OK");
    }

    /**
     * Checks the resolved provider object from the consumer's perspective.  This prevents an
     * enabled runtime from depending on a Fabric-visible ServiceLoader entry for a provider that
     * is intentionally packaged inside this mod.
     */
    private static void verifyBundledProviderIsTheDefault() {
        String provider = System.getProperty("mcvulkanrt.renderer.provider");
        String manifest = System.getProperty("mcvulkanrt.renderer.shaderPackManifest");
        String builtin = System.getProperty("mcvulkanrt.rt.builtin");
        try {
            RendererApiRuntimeProviderRegistry.clear();
            System.clearProperty("mcvulkanrt.renderer.provider");
            System.clearProperty("mcvulkanrt.renderer.shaderPackManifest");
            System.clearProperty("mcvulkanrt.rt.builtin");
            RendererApiRuntimeProvider resolved = RendererApiRuntime.discoverProvider();
            require(resolved instanceof RendererApiBuiltinRuntimeProvider,
                    "unconfigured runtime did not resolve the bundled RT provider");
        } finally {
            restoreProperty("mcvulkanrt.renderer.provider", provider);
            restoreProperty("mcvulkanrt.renderer.shaderPackManifest", manifest);
            restoreProperty("mcvulkanrt.rt.builtin", builtin);
            RendererApiRuntimeProviderRegistry.clear();
        }
    }

    private static void restoreProperty(String key, String value) {
        if (value == null) System.clearProperty(key);
        else System.setProperty(key, value);
    }

    private static void expectFailure(Runnable action, String detail) {
        try {
            action.run();
        } catch (IllegalArgumentException | IllegalStateException expected) {
            return;
        }
        throw new AssertionError(detail);
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
