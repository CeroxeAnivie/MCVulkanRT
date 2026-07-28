package top.ceroxe.mcvulkanrt.integration.actor;

/** Bounded generation owner for frozen render-type and sprite definitions. */
final class RtActorMaterialCatalog {
    static final int CAPACITY = 1 << 16;

    private long resourceGeneration;
    private RtActorRenderTypeDefinition[] renderTypes =
            new RtActorRenderTypeDefinition[CAPACITY];
    private RtActorSpriteDefinition[] sprites = new RtActorSpriteDefinition[CAPACITY];
    private int renderTypeCount;
    private int spriteCount;
    private long retainedBytes;

    boolean register(RtActorRenderTypeDefinition definition) {
        if (!activate(definition.resourceGeneration())) return false;
        int id = definition.renderTypeId();
        if (id >= CAPACITY) throw new IllegalStateException("actor render-type capacity exhausted");
        RtActorRenderTypeDefinition existing = renderTypes[id];
        if (existing != null) {
            if (existing.equals(definition)) return true;
            throw new IllegalArgumentException("actor render-type identity was redefined");
        }
        renderTypes[id] = definition;
        renderTypeCount++;
        retainedBytes = Math.addExact(retainedBytes, definition.primitiveAndStringBytes());
        return true;
    }

    boolean register(RtActorSpriteDefinition definition) {
        if (!activate(definition.resourceGeneration())) return false;
        int id = definition.spriteId();
        if (id >= CAPACITY) throw new IllegalStateException("actor sprite capacity exhausted");
        RtActorSpriteDefinition existing = sprites[id];
        if (existing != null) {
            if (existing.equals(definition)) return true;
            throw new IllegalArgumentException("actor sprite identity was redefined");
        }
        sprites[id] = definition;
        spriteCount++;
        retainedBytes = Math.addExact(retainedBytes, definition.primitiveAndStringBytes());
        return true;
    }

    private boolean activate(long generation) {
        if (generation == resourceGeneration) return true;
        if (generation < resourceGeneration) return false;
        resourceGeneration = generation;
        renderTypes = new RtActorRenderTypeDefinition[CAPACITY];
        sprites = new RtActorSpriteDefinition[CAPACITY];
        renderTypeCount = 0;
        spriteCount = 0;
        retainedBytes = 0L;
        return true;
    }

    RtActorRenderTypeDefinition renderType(long generation, int id) {
        return generation == resourceGeneration && id >= 0 && id < renderTypes.length
                ? renderTypes[id] : null;
    }

    RtActorSpriteDefinition sprite(long generation, int id) {
        return generation == resourceGeneration && id >= 0 && id < sprites.length
                ? sprites[id] : null;
    }

    long resourceGeneration() { return resourceGeneration; }
    int renderTypeCount() { return renderTypeCount; }
    int spriteCount() { return spriteCount; }
    long retainedBytes() { return retainedBytes; }
}
