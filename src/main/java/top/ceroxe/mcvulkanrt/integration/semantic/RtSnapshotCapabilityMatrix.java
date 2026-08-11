package top.ceroxe.mcvulkanrt.integration.semantic;

import java.util.Objects;

/** Immutable renderer input surface; a missing input is never inferred from generic API support. */
public record RtSnapshotCapabilityMatrix(long capabilityMask) {
    private static final long BASE_SCENE_CAPABILITIES = RtSnapshotCapability.mask(
            RtSnapshotCapability.RESOURCE_EPOCHS,
            RtSnapshotCapability.IMMUTABLE_RESOLVED_BLOCK_ASSETS,
            RtSnapshotCapability.IMMUTABLE_RESOLVED_FLUID_ASSETS,
            RtSnapshotCapability.EXACT_MODEL_TINTS,
            RtSnapshotCapability.SECTION_AMBIENT_OCCLUSION,
            RtSnapshotCapability.SECTION_BLOCK_FLUID_STATE,
            RtSnapshotCapability.SECTION_NEIGHBOR_HALO,
            RtSnapshotCapability.SECTION_PACKED_LIGHT,
            RtSnapshotCapability.SECTION_MODEL_SEED,
            RtSnapshotCapability.SECTION_BIOME_TINT,
            RtSnapshotCapability.SECTION_BLOCK_ENTITY_POSITIONS,
            RtSnapshotCapability.ENTITY_IDENTITY_TRANSFORM_BOUNDS,
            RtSnapshotCapability.ENTITY_PACKED_LIGHT,
            RtSnapshotCapability.BLOCK_ENTITY_COMMON_STATE,
            RtSnapshotCapability.BLOCK_ENTITY_PACKED_LIGHT
    );
    private static final long CAPTURE_FIRST_G6_CAPABILITIES = BASE_SCENE_CAPABILITIES
            | RtSnapshotCapability.mask(
            // G6 freezes the target-26.2 frame schedule and RGBA8 phases into a bounded
            // resource-generation clock. Geometry snapshots only retain stable material IDs.
            RtSnapshotCapability.ANIMATION_CLOCK,
            RtSnapshotCapability.FRAME_ENVIRONMENT,
            RtSnapshotCapability.ENTITY_RENDER_STATE,
            RtSnapshotCapability.BLOCK_ENTITY_RENDER_STATE,
            RtSnapshotCapability.TRANSIENT_RENDER_STATE
    );

    public RtSnapshotCapabilityMatrix {
        if ((capabilityMask & ~RtSnapshotCapability.knownMask()) != 0L) {
            throw new IllegalArgumentException("snapshot capability mask contains unknown bits");
        }
    }

    public static RtSnapshotCapabilityMatrix baseScene() {
        return new RtSnapshotCapabilityMatrix(BASE_SCENE_CAPABILITIES);
    }

    /**
     * Returns the cumulative capture-first G6 input surface after the dynamic render-state owners
     * have established lifetime, bounded storage, handoff and failure contracts.
     */
    public static RtSnapshotCapabilityMatrix captureFirstG6() {
        return new RtSnapshotCapabilityMatrix(CAPTURE_FIRST_G6_CAPABILITIES);
    }

    public boolean supports(RtSnapshotCapability capability) {
        Objects.requireNonNull(capability, "capability");
        return (capabilityMask & capability.bit()) != 0L;
    }

    /** Test/audit hook that models a future completed snapshot owner without changing G5. */
    public RtSnapshotCapabilityMatrix with(RtSnapshotCapability capability) {
        Objects.requireNonNull(capability, "capability");
        return new RtSnapshotCapabilityMatrix(capabilityMask | capability.bit());
    }

    /** Test/audit hook for conservative input-loss fault injection. */
    public RtSnapshotCapabilityMatrix without(RtSnapshotCapability capability) {
        Objects.requireNonNull(capability, "capability");
        return new RtSnapshotCapabilityMatrix(capabilityMask & ~capability.bit());
    }
}
