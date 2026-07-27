package top.ceroxe.mcvulkanrt.integration.semantic;

/** Audited public-contract facts and separately tracked performance capabilities. */
public enum RtRendererCapability {
    TEXTURE_ASSET(true, RtSemanticBlockReason.API_TEXTURE_ASSET),
    MATERIAL_ASSET(true, RtSemanticBlockReason.API_MATERIAL_ASSET),
    MATERIAL_BLEND_MODES(true, RtSemanticBlockReason.API_MATERIAL_BLEND_MODES),
    MATERIAL_EMISSIVE(true, RtSemanticBlockReason.API_MATERIAL_EMISSIVE),
    MATERIAL_TRANSMISSION_IOR(true, RtSemanticBlockReason.API_MATERIAL_TRANSMISSION_IOR),
    MESH_GEOMETRY(true, RtSemanticBlockReason.API_MESH_GEOMETRY),
    MESH_VERTEX_ATTRIBUTES(true, RtSemanticBlockReason.API_MESH_VERTEX_ATTRIBUTES),
    MESH_TRIANGLE_MATERIALS(true, RtSemanticBlockReason.API_MESH_TRIANGLE_MATERIALS),
    SCENE_INSTANCE(true, RtSemanticBlockReason.API_SCENE_INSTANCE),
    INSTANCE_PACKED_LIGHT(true, RtSemanticBlockReason.API_INSTANCE_PACKED_LIGHT),
    SCENE_LIGHT(true, RtSemanticBlockReason.API_SCENE_LIGHT),
    FRAME_LIGHTMAP(true, RtSemanticBlockReason.API_FRAME_LIGHTMAP),
    FRAME_FOG(true, RtSemanticBlockReason.API_FRAME_FOG),
    FRAME_ENVIRONMENT(true, RtSemanticBlockReason.API_FRAME_ENVIRONMENT),
    CAMERA_MEDIUM(true, RtSemanticBlockReason.API_CAMERA_MEDIUM),

    TEXTURE_SUBRESOURCE_PATCH(false, RtSemanticBlockReason.NONE),
    SPRITE_ANIMATION_INDIRECTION(false, RtSemanticBlockReason.NONE),
    MESH_ATTRIBUTE_PATCH_WITHOUT_BLAS(false, RtSemanticBlockReason.NONE),
    INSTANCE_CUSTOM_PAYLOAD(false, RtSemanticBlockReason.NONE),
    SKINNING_BUFFER(false, RtSemanticBlockReason.NONE),
    TRANSIENT_BATCH(false, RtSemanticBlockReason.NONE),
    DELTA_REFERENCE_VALIDATION(false, RtSemanticBlockReason.NONE),
    DELTA_ACCELERATION_ACTIVE_MAP(false, RtSemanticBlockReason.NONE);

    private final boolean correctnessCapability;
    private final RtSemanticBlockReason missingReason;

    RtRendererCapability(boolean correctnessCapability, RtSemanticBlockReason missingReason) {
        this.correctnessCapability = correctnessCapability;
        this.missingReason = missingReason;
    }

    public long bit() {
        return 1L << ordinal();
    }

    public boolean correctnessCapability() {
        return correctnessCapability;
    }

    RtSemanticBlockReason missingReason() {
        return missingReason;
    }

    static long mask(RtRendererCapability... capabilities) {
        long result = 0L;
        for (RtRendererCapability capability : capabilities) {
            if (capability == null) throw new NullPointerException("capability");
            result |= capability.bit();
        }
        return result;
    }

    static long knownMask() {
        return (1L << values().length) - 1L;
    }
}
