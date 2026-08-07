package top.ceroxe.mcvulkanrt.integration.semantic;

/** Stable, aggregation-friendly reasons for refusing a lossy semantic handoff. */
public enum RtSemanticBlockReason {
    NONE(Category.NONE),

    API_BASELINE_MISMATCH(Category.API),
    API_PUBLIC_CONTRACT_PROBE_FAILED(Category.API),
    API_CAPABILITY_UNKNOWN(Category.API),
    API_TEXTURE_ASSET(Category.API),
    API_MATERIAL_ASSET(Category.API),
    API_MATERIAL_BLEND_MODES(Category.API),
    API_MATERIAL_EMISSIVE(Category.API),
    API_MATERIAL_TRANSMISSION_IOR(Category.API),
    API_MESH_GEOMETRY(Category.API),
    API_MESH_VERTEX_ATTRIBUTES(Category.API),
    API_MESH_TRIANGLE_MATERIALS(Category.API),
    API_SCENE_INSTANCE(Category.API),
    API_INSTANCE_PACKED_LIGHT(Category.API),
    API_SCENE_LIGHT(Category.API),
    API_FRAME_LIGHTMAP(Category.API),
    API_FRAME_FOG(Category.API),
    API_FRAME_ENVIRONMENT(Category.API),
    API_CAMERA_MEDIUM(Category.API),
    API_FRAME_PRIMITIVE_BATCH(Category.API),
    API_INSTANCE_RENDER_STATE(Category.API),
    API_SURFACE_OVERLAY_DEPTH(Category.API),
    API_SURFACE_OVERLAY_MULTIPLY(Category.API),
    API_INSTANCE_DIRECTIONAL_DIFFUSE_LIGHTING(Category.API),
    API_VULKAN_FRAME_INTEROP_EXTENSION(Category.API),

    INPUT_ANIMATION_CLOCK(Category.INPUT),
    INPUT_ENTITY_RENDER_STATE(Category.INPUT),
    INPUT_BLOCK_ENTITY_RENDER_STATE(Category.INPUT),
    INPUT_TRANSIENT_RENDER_STATE(Category.INPUT),
    INPUT_FRAME_ENVIRONMENT(Category.INPUT),
    INPUT_SECTION_SNAPSHOT(Category.INPUT),
    INPUT_RESOLVED_BLOCK_ASSETS(Category.INPUT),
    INPUT_EXACT_MODEL_TINTS(Category.INPUT),
    INPUT_RESOLVED_FLUID_ASSETS(Category.INPUT),
    INPUT_SECTION_AMBIENT_OCCLUSION(Category.INPUT),
    INPUT_ENTITY_COMMON_SNAPSHOT(Category.INPUT),
    INPUT_BLOCK_ENTITY_COMMON_SNAPSHOT(Category.INPUT),

    OWNER_NOT_ESTABLISHED(Category.OWNER),
    INTERNAL_UNCLASSIFIED(Category.INTERNAL);

    private final Category category;

    RtSemanticBlockReason(Category category) {
        this.category = category;
    }

    public Category category() {
        return category;
    }

    public enum Category {
        NONE,
        API,
        INPUT,
        OWNER,
        INTERNAL
    }
}
