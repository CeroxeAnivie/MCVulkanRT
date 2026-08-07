package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Closed G11 transient inventory with explicit rendering/lifetime policy. */
public enum RtTransientKind {
    BLOCK_BREAKING(4_096, Lifetime.FRAME_REPLACED, Depth.SURFACE_EQUAL, Occlusion.WORLD, Ray.PRIMARY),
    ENTITY_FIRE(4_096, Lifetime.FRAME_REPLACED, Depth.TESTED, Occlusion.WORLD, Ray.PRIMARY),
    ENTITY_LEASH(4_096, Lifetime.FRAME_REPLACED, Depth.TESTED, Occlusion.WORLD, Ray.PRIMARY),
    ENTITY_NAME_TAG(4_096, Lifetime.FRAME_REPLACED, Depth.MIXED, Occlusion.PRESENTATION, Ray.NONE),
    ENTITY_SHADOW(65_536, Lifetime.FRAME_REPLACED, Depth.SURFACE_EQUAL, Occlusion.WORLD, Ray.PRIMARY),
    MOVING_BLOCK(4_096, Lifetime.AUTHORITY_HANDOFF, Depth.TESTED, Occlusion.WORLD, Ray.ALL),
    PARTICLE_QUAD(16_384, Lifetime.PARTICLE_OWNER, Depth.MIXED, Occlusion.WORLD, Ray.PRIMARY),
    WEATHER_COLUMN(8_192, Lifetime.FRAME_REPLACED, Depth.TESTED, Occlusion.WORLD, Ray.PRIMARY),
    WORLD_BORDER(1, Lifetime.FRAME_REPLACED, Depth.TESTED, Occlusion.WORLD, Ray.PRIMARY),
    BLOCK_OUTLINE(65_536, Lifetime.FRAME_REPLACED, Depth.MIXED, Occlusion.PRESENTATION, Ray.NONE),
    ENTITY_OUTLINE(65_536, Lifetime.FRAME_REPLACED, Depth.POST_PROCESS, Occlusion.PRESENTATION, Ray.NONE),
    DEBUG_GIZMO(4_096, Lifetime.FRAME_REPLACED, Depth.MIXED, Occlusion.PRESENTATION, Ray.NONE);

    private final int maximumPerFrame;
    private final Lifetime lifetime;
    private final Depth depth;
    private final Occlusion occlusion;
    private final Ray rayParticipation;
    private static final RtTransientKind[] KINDS = values();
    private static final long ALL_KIND_MASK = computeAllKindMask();
    private static final long REPLACEMENT_KIND_MASK = computeReplacementKindMask();

    RtTransientKind(
            int maximumPerFrame,
            Lifetime lifetime,
            Depth depth,
            Occlusion occlusion,
            Ray rayParticipation
    ) {
        this.maximumPerFrame = maximumPerFrame;
        this.lifetime = lifetime;
        this.depth = depth;
        this.occlusion = occlusion;
        this.rayParticipation = rayParticipation;
    }

    public int maximumPerFrame() {
        return maximumPerFrame;
    }

    public Lifetime lifetime() {
        return lifetime;
    }

    public Depth depth() {
        return depth;
    }

    public Occlusion occlusion() {
        return occlusion;
    }

    public Ray rayParticipation() {
        return rayParticipation;
    }

    /** Bit mask of the complete, closed transient inventory declared by this enum. */
    public static long allKindMask() {
        return ALL_KIND_MASK;
    }

    private static long computeAllKindMask() {
        int count = KINDS.length;
        if (count > Long.SIZE) {
            throw new IllegalStateException("transient kind inventory exceeds its 64-bit mask");
        }
        return count == Long.SIZE ? -1L : (1L << count) - 1L;
    }

    /** Kinds whose pixels must participate in the RT world rather than a later presentation pass. */
    public static long replacementKindMask() {
        return REPLACEMENT_KIND_MASK;
    }

    private static long computeReplacementKindMask() {
        long mask = 0L;
        for (RtTransientKind kind : KINDS) {
            if (kind.rayParticipation != Ray.NONE) mask |= 1L << kind.ordinal();
        }
        return mask;
    }

    /** Display-space/diagnostic features intentionally preserved after RT world composition. */
    public static long presentationKindMask() {
        return ALL_KIND_MASK & ~REPLACEMENT_KIND_MASK;
    }

    public enum Lifetime { FRAME_REPLACED, PARTICLE_OWNER, AUTHORITY_HANDOFF }
    public enum Depth { TESTED, SURFACE_EQUAL, MIXED, POST_PROCESS }
    public enum Occlusion { WORLD, PRESENTATION }
    public enum Ray { NONE, PRIMARY, ALL }
}
