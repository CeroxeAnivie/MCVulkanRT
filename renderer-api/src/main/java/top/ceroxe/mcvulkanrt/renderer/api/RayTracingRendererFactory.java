package top.ceroxe.mcvulkanrt.renderer.api;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/** Deterministic provider discovery without a compile-time dependency on renderer-core. */
public final class RayTracingRendererFactory {
    private RayTracingRendererFactory() {
    }

    public static RayTracingRenderer open() {
        return open(RendererConfiguration.defaults());
    }

    public static RayTracingRenderer open(RendererConfiguration configuration) {
        Objects.requireNonNull(configuration, "configuration");
        List<RayTracingBackendProvider> providers = discover(Thread.currentThread().getContextClassLoader());
        for (RayTracingBackendProvider provider : providers) {
            if (provider.available()) {
                return Objects.requireNonNull(
                        provider.open(configuration),
                        () -> "renderer provider returned null: " + provider.id()
                );
            }
        }
        throw new IllegalStateException("no installed renderer provider is available: " + providerIds(providers));
    }

    static List<RayTracingBackendProvider> discover(ClassLoader classLoader) {
        ClassLoader loader = classLoader == null ? RayTracingRendererFactory.class.getClassLoader() : classLoader;
        List<RayTracingBackendProvider> providers = new ArrayList<>();
        try {
            ServiceLoader.load(RayTracingBackendProvider.class, loader).forEach(providers::add);
        } catch (ServiceConfigurationError error) {
            throw new IllegalStateException("renderer provider discovery failed", error);
        }
        for (RayTracingBackendProvider provider : providers) {
            String id = provider.id();
            if (id == null || id.isBlank()) {
                throw new IllegalStateException("renderer provider id must not be blank: " + provider.getClass().getName());
            }
        }
        providers.sort(Comparator.comparingInt(RayTracingBackendProvider::priority).reversed()
                .thenComparing(RayTracingBackendProvider::id));
        return List.copyOf(providers);
    }

    private static String providerIds(List<RayTracingBackendProvider> providers) {
        return providers.stream().map(RayTracingBackendProvider::id).toList().toString();
    }
}
