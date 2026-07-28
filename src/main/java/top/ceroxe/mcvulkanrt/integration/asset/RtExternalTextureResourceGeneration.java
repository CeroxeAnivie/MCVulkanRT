package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.client.renderer.texture.TextureContents;

import java.io.IOException;

import java.util.Objects;
import java.util.Optional;

/** Generation-stamped read-only resource handle for bounded asynchronous standalone textures. */
public final class RtExternalTextureResourceGeneration {
    private static final RtExternalTextureResourceGeneration UNAVAILABLE =
            new RtExternalTextureResourceGeneration(0L, null);

    private final long generation;
    private final ResourceManager resources;

    RtExternalTextureResourceGeneration(long generation, ResourceManager resources) {
        if (generation < 0L) {
            throw new IllegalArgumentException("external texture resource generation is invalid");
        }
        this.generation = generation;
        this.resources = resources;
    }

    static RtExternalTextureResourceGeneration unavailable() { return UNAVAILABLE; }
    static RtExternalTextureResourceGeneration detached(long generation) {
        if (generation <= 0L) throw new IllegalArgumentException("generation must be positive");
        return new RtExternalTextureResourceGeneration(generation, null);
    }

    public static RtExternalTextureResourceGeneration forResources(
            long generation,
            ResourceManager resources
    ) {
        if (generation <= 0L) throw new IllegalArgumentException("generation must be positive");
        return new RtExternalTextureResourceGeneration(
                generation, Objects.requireNonNull(resources, "resources")
        );
    }

    public long generation() { return generation; }
    public boolean available() { return generation > 0L && resources != null; }

    public Optional<Resource> resource(Identifier location) {
        if (!available()) return Optional.empty();
        return resources.getResource(Objects.requireNonNull(location, "location"));
    }

    public TextureContents loadTexture(Identifier location) throws IOException {
        if (!available()) throw new IllegalStateException("external texture resources are unavailable");
        return TextureContents.load(resources, Objects.requireNonNull(location, "location"));
    }
}
