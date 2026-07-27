package top.ceroxe.mcvulkanrt.integration.semantic;

/** Smallest honest host update domain for one semantic field. */
public enum RtUpdateGranularity {
    RESOURCE_EPOCH,
    SECTION_CONTENT_REVISION,
    SECTION_SHADING_REVISION,
    TEXTURE_ANIMATION_FRAME,
    MATERIAL_GENERATION,
    INSTANCE_MEMBERSHIP,
    INSTANCE_TRANSFORM,
    INSTANCE_APPEARANCE,
    ENTITY_POSE_FRAME,
    TRANSIENT_FRAME_LIFETIME,
    SCENE_LIGHT_REVISION,
    FRAME_ENVIRONMENT
}
