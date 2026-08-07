package top.ceroxe.mcvulkanrt.integration.semantic;

import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.blockEntityLight;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.blockEntityMembership;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.blockEntityMeshInstance;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.blockEntityRenderState;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.cameraMedium;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.cloudState;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.distantEnvironmentGeometry;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.entityLight;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.entityDirectionalLighting;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.entityMembership;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.entityMeshInstance;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.entityPose;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.entityRenderState;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.entityTransform;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.frameEnvironment;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.frameFog;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.frameLightmap;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.fluidNeighborhood;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.fluidSurface;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.fluidTint;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.cutoutMaterialFromResources;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.emissiveMaterialFromSectionState;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.opaqueMaterialFromResources;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.translucentMaterialFromResources;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.translucentMaterialFromSectionState;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.sceneLight;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.sectionLight;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.sectionModel;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.sectionNeighborhood;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.sectionNeighborhoodShading;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.sectionSeed;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.sectionState;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.sectionSurface;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.exactModelTint;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.breakingOverlayState;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.framePrimitiveState;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.postRtPresentationState;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.sectionBiomeTint;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.spriteAnimation;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.surfaceFramePrimitiveState;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticPolicies.transientSceneState;

/**
 * Closed G6 feature inventory. Adding a semantic field necessarily changes the enum cardinality,
 * classification fingerprint, tests and audit report instead of silently falling through.
 */
public enum RtSemanticFeature {
    BLOCK_STATE_IDENTITY(RtSemanticDomain.BLOCK, sectionState()),
    BLOCK_MODEL_GEOMETRY(RtSemanticDomain.BLOCK, sectionModel()),
    BLOCK_MATERIAL_UV(RtSemanticDomain.BLOCK, sectionSurface()),
    BLOCK_RANDOM_MODEL_SEED(RtSemanticDomain.BLOCK, sectionSeed()),
    BLOCK_FACE_VISIBILITY(RtSemanticDomain.BLOCK, sectionNeighborhood()),
    BLOCK_AMBIENT_OCCLUSION(RtSemanticDomain.BLOCK, sectionNeighborhoodShading()),
    BLOCK_EMISSIVE_RESPONSE(RtSemanticDomain.BLOCK, emissiveMaterialFromSectionState()),

    FLUID_STATE_IDENTITY(RtSemanticDomain.FLUID, sectionState()),
    FLUID_SURFACE_HEIGHT(RtSemanticDomain.FLUID, fluidNeighborhood()),
    FLUID_FACE_VISIBILITY(RtSemanticDomain.FLUID, fluidNeighborhood()),
    FLUID_FLOW_VECTOR_UV(RtSemanticDomain.FLUID, fluidSurface()),
    FLUID_STILL_MATERIAL(RtSemanticDomain.FLUID, fluidSurface()),
    FLUID_FLOWING_MATERIAL(RtSemanticDomain.FLUID, fluidSurface()),
    FLUID_OVERLAY_MATERIAL(RtSemanticDomain.FLUID, fluidSurface()),
    FLUID_TINT(RtSemanticDomain.FLUID, fluidTint()),
    FLUID_SURFACE_TRANSMISSION_IOR(RtSemanticDomain.FLUID, translucentMaterialFromSectionState()),
    FLUID_DEPTH_GEOMETRY(RtSemanticDomain.FLUID, fluidNeighborhood()),
    FLUID_CAMERA_MEDIUM(RtSemanticDomain.FLUID, cameraMedium()),

    MATERIAL_SOLID_LAYER(RtSemanticDomain.MATERIAL, opaqueMaterialFromResources()),
    MATERIAL_CUTOUT_ALPHA(RtSemanticDomain.MATERIAL, cutoutMaterialFromResources()),
    MATERIAL_TRANSLUCENT_TRANSMISSION(RtSemanticDomain.MATERIAL, translucentMaterialFromResources()),

    LIGHT_SECTION_BLOCK_SKY(RtSemanticDomain.LIGHT, sectionLight()),
    LIGHT_FRAME_LIGHTMAP(RtSemanticDomain.LIGHT, frameLightmap()),
    LIGHT_ENTITY_PACKED(RtSemanticDomain.LIGHT, entityLight()),
    LIGHT_BLOCK_ENTITY_PACKED(RtSemanticDomain.LIGHT, blockEntityLight()),
    LIGHT_DYNAMIC_SCENE(RtSemanticDomain.LIGHT, sceneLight()),

    TINT_BIOME_GRASS(RtSemanticDomain.TINT, exactModelTint()),
    TINT_BIOME_FOLIAGE(RtSemanticDomain.TINT, exactModelTint()),
    TINT_BIOME_DRY_FOLIAGE(RtSemanticDomain.TINT, exactModelTint()),
    TINT_BIOME_WATER(RtSemanticDomain.TINT, sectionBiomeTint()),

    ANIMATION_BLOCK_SPRITE(RtSemanticDomain.ANIMATION, spriteAnimation()),
    ANIMATION_FLUID_SPRITE(RtSemanticDomain.ANIMATION, spriteAnimation()),
    ANIMATION_ENTITY_POSE(RtSemanticDomain.ANIMATION, entityPose()),
    ANIMATION_BLOCK_ENTITY(RtSemanticDomain.ANIMATION, blockEntityRenderState()),

    ENTITY_MEMBERSHIP(RtSemanticDomain.ENTITY, entityMembership()),
    ENTITY_RENDERER_GEOMETRY_MATERIAL(RtSemanticDomain.ENTITY, entityRenderState()),
    ENTITY_TRANSFORM(RtSemanticDomain.ENTITY, entityTransform()),
    ENTITY_BOUNDS_VISIBILITY(RtSemanticDomain.ENTITY, entityMeshInstance()),
    ENTITY_PACKED_LIGHT(RtSemanticDomain.ENTITY, entityLight()),
    ENTITY_DIRECTIONAL_LIGHTING(RtSemanticDomain.ENTITY, entityDirectionalLighting()),
    ENTITY_OVERLAY(RtSemanticDomain.ENTITY, entityRenderState()),
    ENTITY_FIRE(RtSemanticDomain.ENTITY, transientSceneState()),
    ENTITY_LEASH(RtSemanticDomain.ENTITY, transientSceneState()),
    ENTITY_NAME_TAG(RtSemanticDomain.ENTITY, postRtPresentationState()),
    ENTITY_SHADOW(RtSemanticDomain.ENTITY, surfaceFramePrimitiveState()),

    BLOCK_ENTITY_MEMBERSHIP(RtSemanticDomain.BLOCK_ENTITY, blockEntityMembership()),
    BLOCK_ENTITY_COMMON_STATE(RtSemanticDomain.BLOCK_ENTITY, blockEntityMeshInstance()),
    BLOCK_ENTITY_RENDERER_STATE(RtSemanticDomain.BLOCK_ENTITY, blockEntityRenderState()),
    BLOCK_ENTITY_GLOBAL_RENDERING(RtSemanticDomain.BLOCK_ENTITY, blockEntityRenderState()),

    TRANSIENT_BLOCK_BREAKING(RtSemanticDomain.TRANSIENT, breakingOverlayState()),
    TRANSIENT_PARTICLES(RtSemanticDomain.TRANSIENT, transientSceneState()),
    TRANSIENT_WEATHER(RtSemanticDomain.TRANSIENT, transientSceneState()),
    TRANSIENT_MOVING_BLOCK(RtSemanticDomain.TRANSIENT, framePrimitiveState()),
    TRANSIENT_WORLD_BORDER(RtSemanticDomain.TRANSIENT, transientSceneState()),
    TRANSIENT_BLOCK_OUTLINE(RtSemanticDomain.TRANSIENT, postRtPresentationState()),
    TRANSIENT_ENTITY_OUTLINE(RtSemanticDomain.TRANSIENT, postRtPresentationState()),
    TRANSIENT_DEBUG_GIZMOS(RtSemanticDomain.TRANSIENT, postRtPresentationState()),

    ENVIRONMENT_SKY_RADIANCE(RtSemanticDomain.ENVIRONMENT, frameEnvironment()),
    ENVIRONMENT_SUN(RtSemanticDomain.ENVIRONMENT, frameEnvironment()),
    ENVIRONMENT_MOON(RtSemanticDomain.ENVIRONMENT, distantEnvironmentGeometry()),
    ENVIRONMENT_STARS(RtSemanticDomain.ENVIRONMENT, distantEnvironmentGeometry()),
    ENVIRONMENT_DISTANCE_FOG(RtSemanticDomain.ENVIRONMENT, frameFog()),
    ENVIRONMENT_CLOUDS(RtSemanticDomain.ENVIRONMENT, cloudState()),
    ENVIRONMENT_LIGHTNING(RtSemanticDomain.ENVIRONMENT, sceneLight()),
    ENVIRONMENT_NIGHT_VISION(RtSemanticDomain.ENVIRONMENT, frameLightmap()),
    ENVIRONMENT_DARKNESS(RtSemanticDomain.ENVIRONMENT, frameLightmap()),
    ENVIRONMENT_BOSS_DARKENING(RtSemanticDomain.ENVIRONMENT, frameLightmap()),
    ENVIRONMENT_GAME_TIME(RtSemanticDomain.ENVIRONMENT, frameEnvironment());

    private final RtSemanticDomain domain;
    private final RtGenericMapping mapping;
    private final RtUpdateGranularity granularity;
    private final RtSemanticCostClass costClass;
    private final long requiredCapabilities;
    private final long requiredSnapshotCapabilities;

    RtSemanticFeature(RtSemanticDomain domain, RtSemanticPolicy policy) {
        this.domain = domain;
        mapping = policy.mapping();
        granularity = policy.granularity();
        costClass = policy.costClass();
        requiredCapabilities = policy.requiredCapabilities();
        requiredSnapshotCapabilities = policy.requiredSnapshotCapabilities();
    }

    public RtSemanticDomain domain() {
        return domain;
    }

    RtGenericMapping mapping() {
        return mapping;
    }

    RtUpdateGranularity granularity() {
        return granularity;
    }

    RtSemanticCostClass costClass() {
        return costClass;
    }

    long requiredCapabilities() {
        return requiredCapabilities;
    }

    long requiredSnapshotCapabilities() {
        return requiredSnapshotCapabilities;
    }
}
