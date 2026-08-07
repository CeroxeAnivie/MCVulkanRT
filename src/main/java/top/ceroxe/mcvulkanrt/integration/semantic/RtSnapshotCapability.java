package top.ceroxe.mcvulkanrt.integration.semantic;

/** Exact immutable G5 input families available to the G6 adapter. */
public enum RtSnapshotCapability {
    RESOURCE_EPOCHS,
    IMMUTABLE_RESOLVED_BLOCK_ASSETS,
    EXACT_MODEL_TINTS,
    IMMUTABLE_RESOLVED_FLUID_ASSETS,
    SECTION_AMBIENT_OCCLUSION,
    SECTION_BLOCK_FLUID_STATE,
    SECTION_NEIGHBOR_HALO,
    SECTION_PACKED_LIGHT,
    SECTION_MODEL_SEED,
    SECTION_BIOME_TINT,
    SECTION_BLOCK_ENTITY_POSITIONS,
    ENTITY_IDENTITY_TRANSFORM_BOUNDS,
    ENTITY_PACKED_LIGHT,
    BLOCK_ENTITY_COMMON_STATE,
    BLOCK_ENTITY_PACKED_LIGHT,

    ANIMATION_CLOCK,
    ENTITY_RENDER_STATE,
    BLOCK_ENTITY_RENDER_STATE,
    TRANSIENT_RENDER_STATE,
    FRAME_ENVIRONMENT;

    private static final long KNOWN_MASK = (1L << values().length) - 1L;

    public long bit() {
        return 1L << ordinal();
    }

    static long mask(RtSnapshotCapability... capabilities) {
        long result = 0L;
        for (RtSnapshotCapability capability : capabilities) {
            if (capability == null) throw new NullPointerException("capability");
            result |= capability.bit();
        }
        return result;
    }

    static long knownMask() {
        return KNOWN_MASK;
    }
}
