package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import java.util.Optional;

/**
 * Render-start registration point for a host-owned RendererAPI provider.
 *
 * <p>ServiceLoader remains available for packaged integrations, but a Minecraft host often has
 * to construct its shader pack from runtime paths and OpenGL adapters before the client entry
 * point starts.  This registry provides that explicit hand-off without reflection or a second
 * provider discovery pass.  Registration is single-assignment until the same provider is removed;
 * replacing a live provider would strand its frame ring and is therefore rejected.</p>
 */
public final class RendererApiRuntimeProviderRegistry {
    private static RendererApiRuntimeProvider provider;

    private RendererApiRuntimeProviderRegistry() {
    }

    public static synchronized void install(RendererApiRuntimeProvider value) {
        Objects.requireNonNull(value, "provider");
        if (provider != null && provider != value) {
            throw new IllegalStateException("a RendererAPI provider is already registered");
        }
        provider = value;
    }

    public static synchronized Optional<RendererApiRuntimeProvider> current() {
        return Optional.ofNullable(provider);
    }

    public static synchronized void remove(RendererApiRuntimeProvider value) {
        Objects.requireNonNull(value, "provider");
        if (provider != null && provider != value) {
            throw new IllegalArgumentException("registered RendererAPI provider differs");
        }
        provider = null;
    }

    /** Test and shutdown hook; removing an unregistered provider is intentionally a no-op. */
    public static synchronized void clear() {
        provider = null;
    }
}
