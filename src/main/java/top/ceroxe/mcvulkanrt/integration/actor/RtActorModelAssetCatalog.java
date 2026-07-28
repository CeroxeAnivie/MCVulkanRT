package top.ceroxe.mcvulkanrt.integration.actor;

/** Bounded immutable-asset catalog; a resource generation is replaced atomically as one owner. */
final class RtActorModelAssetCatalog {
    static final int CAPACITY = 1 << 16;
    private long resourceGeneration;
    private RtActorModelAssetDefinition[] assets = new RtActorModelAssetDefinition[CAPACITY];
    private int size;
    private long primitiveBytes;

    boolean register(RtActorModelAssetDefinition definition) {
        if (definition.resourceGeneration() != resourceGeneration) {
            if (definition.resourceGeneration() < resourceGeneration) return false;
            resourceGeneration = definition.resourceGeneration();
            assets = new RtActorModelAssetDefinition[CAPACITY];
            size = 0;
            primitiveBytes = 0L;
        }
        int id = definition.assetId();
        if (id >= CAPACITY) throw new IllegalStateException("actor model asset capacity exhausted");
        RtActorModelAssetDefinition existing = assets[id];
        if (existing != null) {
            if (existing.sameDefinition(definition)) return true;
            throw new IllegalArgumentException("actor model asset identity was redefined");
        }
        assets[id] = definition;
        size++;
        primitiveBytes = Math.addExact(primitiveBytes, definition.primitiveBytes());
        return true;
    }

    boolean contains(long generation, int assetId) {
        return generation == resourceGeneration && assetId >= 0 && assetId < assets.length
                && assets[assetId] != null;
    }

    RtActorModelAssetDefinition asset(long generation, int assetId) {
        return contains(generation, assetId) ? assets[assetId] : null;
    }

    long resourceGeneration() { return resourceGeneration; }
    int size() { return size; }
    long primitiveBytes() { return primitiveBytes; }
}
