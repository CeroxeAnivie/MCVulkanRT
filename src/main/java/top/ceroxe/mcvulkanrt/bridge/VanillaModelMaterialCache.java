package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialPass;

import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Client-resource-lifetime cache for resolved vanilla model passes.
 *
 * <p>The resolver deliberately uses Minecraft object identities as keys. That
 * makes this cache a resource-lifecycle owner, not a world-lifecycle owner:
 * its contents survive dimension changes but are retired on reload and client
 * teardown. Keeping the owner separate prevents the material-classification
 * code from silently acquiring a second lifecycle responsibility.</p>
 */
final class VanillaModelMaterialCache {
    private static final int CAPACITY = 512;

    private final Object lock = new Object();
    private long resourceGeneration = 1L;
    private final LinkedHashMap<VanillaModelMaterialResolver.TextureKey, VanillaMaterialExtractor.RegisteredTexture>
            textures = new LinkedHashMap<>(CAPACITY, 0.75F, true);
    private final LinkedHashMap<VanillaModelMaterialResolver.MaterialKey, VanillaMaterialPass>
            materials = new LinkedHashMap<>(CAPACITY, 0.75F, true);

    VanillaMaterialExtractor.RegisteredTexture texture(
            ResourceGeneration generation,
            VanillaModelMaterialResolver.TextureKey key,
            Supplier<VanillaMaterialExtractor.RegisteredTexture> resolve
    ) {
        Objects.requireNonNull(generation, "generation");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(resolve, "resolve");
        synchronized (lock) {
            VanillaMaterialExtractor.RegisteredTexture cached = generation.value == resourceGeneration
                    ? textures.get(key)
                    : null;
            if (cached != null) {
                return cached;
            }
        }
        VanillaMaterialExtractor.RegisteredTexture resolved = Objects.requireNonNull(resolve.get(), "resolved texture");
        synchronized (lock) {
            /*
             * Resolution intentionally runs outside the cache lock because atlas pixel copies may
             * be expensive. A reload can therefore retire this lease while resolution is in flight.
             * The resolved value may finish for its caller, but it must never resurrect an old
             * TextureAtlasSprite/RenderType identity inside the new resource generation.
             */
            if (generation.value == resourceGeneration) {
                VanillaMaterialExtractor.RegisteredTexture concurrent = textures.get(key);
                if (concurrent != null) {
                    return concurrent;
                }
                textures.put(key, resolved);
                trim(textures);
            }
        }
        return resolved;
    }

    VanillaMaterialPass material(ResourceGeneration generation, VanillaModelMaterialResolver.MaterialKey key) {
        synchronized (lock) {
            Objects.requireNonNull(generation, "generation");
            Objects.requireNonNull(key, "key");
            return generation.value == resourceGeneration ? materials.get(key) : null;
        }
    }

    void rememberMaterial(
            ResourceGeneration generation,
            VanillaModelMaterialResolver.MaterialKey key,
            VanillaMaterialPass material
    ) {
        synchronized (lock) {
            Objects.requireNonNull(generation, "generation");
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(material, "material");
            if (generation.value != resourceGeneration) {
                return;
            }
            materials.put(key, material);
            trim(materials);
        }
    }

    void resetClientResources() {
        synchronized (lock) {
            resourceGeneration = Math.addExact(resourceGeneration, 1L);
            textures.clear();
            materials.clear();
        }
    }

    ResourceGeneration generation() {
        synchronized (lock) {
            return new ResourceGeneration(resourceGeneration);
        }
    }

    CacheSummary summary() {
        synchronized (lock) {
            return new CacheSummary(textures.size(), materials.size());
        }
    }

    private static void trim(LinkedHashMap<?, ?> cache) {
        while (cache.size() > CAPACITY) {
            cache.remove(cache.keySet().iterator().next());
        }
    }

    record CacheSummary(int textureEntries, int materialEntries) {
        CacheSummary {
            if (textureEntries < 0 || materialEntries < 0) {
                throw new IllegalArgumentException("material cache counts must not be negative");
            }
        }
    }

    record ResourceGeneration(long value) {
        ResourceGeneration {
            if (value <= 0L) {
                throw new IllegalArgumentException("resource generation must be positive");
            }
        }
    }
}
