package top.ceroxe.mcvulkanrt.integration.semantic;

import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.CAMERA_MEDIUM;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.FRAME_ENVIRONMENT;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.FRAME_FOG;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.FRAME_LIGHTMAP;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.FRAME_PRIMITIVE_BATCH;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.VULKAN_FRAME_INTEROP_EXTENSION;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.INSTANCE_PACKED_LIGHT;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.INSTANCE_DIRECTIONAL_DIFFUSE_LIGHTING;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.INSTANCE_RENDER_STATE;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.MATERIAL_ASSET;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.MATERIAL_BLEND_MODES;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.MATERIAL_EMISSIVE;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.MATERIAL_TRANSMISSION_IOR;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.MESH_GEOMETRY;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.MESH_TRIANGLE_MATERIALS;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.MESH_VERTEX_ATTRIBUTES;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.SCENE_INSTANCE;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.SCENE_LIGHT;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.SURFACE_OVERLAY_DEPTH;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.SURFACE_OVERLAY_MULTIPLY;
import static top.ceroxe.mcvulkanrt.integration.semantic.RtRendererCapability.TEXTURE_ASSET;

/** Reusable mapping policies keep the feature inventory declarative instead of growing a giant enum. */
final class RtSemanticPolicies {
    private RtSemanticPolicies() {
    }

    static RtSemanticPolicy sectionState() {
        return policyWithInput(RtGenericMapping.CPU_SECTION_MESH,
                RtUpdateGranularity.SECTION_CONTENT_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_BLOCK_FLUID_STATE), MESH_GEOMETRY);
    }

    static RtSemanticPolicy sectionModel() {
        return policyWithInput(RtGenericMapping.CPU_SECTION_MESH,
                RtUpdateGranularity.SECTION_CONTENT_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_BLOCK_FLUID_STATE,
                        RtSnapshotCapability.SECTION_NEIGHBOR_HALO,
                        RtSnapshotCapability.SECTION_MODEL_SEED,
                        RtSnapshotCapability.RESOURCE_EPOCHS,
                        RtSnapshotCapability.IMMUTABLE_RESOLVED_BLOCK_ASSETS), MESH_GEOMETRY);
    }

    static RtSemanticPolicy sectionSeed() {
        return policyWithInput(RtGenericMapping.CPU_SECTION_MESH,
                RtUpdateGranularity.SECTION_CONTENT_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_MODEL_SEED), MESH_GEOMETRY);
    }

    static RtSemanticPolicy sectionNeighborhood() {
        return policyWithInput(RtGenericMapping.CPU_SECTION_MESH,
                RtUpdateGranularity.SECTION_CONTENT_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_BLOCK_FLUID_STATE,
                        RtSnapshotCapability.SECTION_NEIGHBOR_HALO,
                        RtSnapshotCapability.IMMUTABLE_RESOLVED_BLOCK_ASSETS), MESH_GEOMETRY);
    }

    static RtSemanticPolicy sectionSurface() {
        return policyWithInput(RtGenericMapping.CPU_SECTION_MESH,
                RtUpdateGranularity.SECTION_CONTENT_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_BLOCK_FLUID_STATE,
                        RtSnapshotCapability.SECTION_NEIGHBOR_HALO,
                        RtSnapshotCapability.RESOURCE_EPOCHS,
                        RtSnapshotCapability.IMMUTABLE_RESOLVED_BLOCK_ASSETS,
                        RtSnapshotCapability.EXACT_MODEL_TINTS),
                TEXTURE_ASSET, MATERIAL_ASSET, MESH_GEOMETRY,
                MESH_VERTEX_ATTRIBUTES, MESH_TRIANGLE_MATERIALS);
    }

    static RtSemanticPolicy sectionNeighborhoodShading() {
        return policyWithInput(RtGenericMapping.MESH_VERTEX_SHADING,
                RtUpdateGranularity.SECTION_SHADING_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_BLOCK_FLUID_STATE,
                        RtSnapshotCapability.SECTION_NEIGHBOR_HALO,
                        RtSnapshotCapability.SECTION_AMBIENT_OCCLUSION),
                MESH_GEOMETRY, MESH_VERTEX_ATTRIBUTES);
    }

    static RtSemanticPolicy sectionLight() {
        return policyWithInput(RtGenericMapping.MESH_VERTEX_SHADING,
                RtUpdateGranularity.SECTION_SHADING_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_PACKED_LIGHT),
                MESH_GEOMETRY, MESH_VERTEX_ATTRIBUTES);
    }

    static RtSemanticPolicy exactModelTint() {
        return policyWithInput(RtGenericMapping.MESH_VERTEX_SHADING,
                RtUpdateGranularity.SECTION_SHADING_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.EXACT_MODEL_TINTS),
                MESH_GEOMETRY, MESH_VERTEX_ATTRIBUTES);
    }

    static RtSemanticPolicy sectionBiomeTint() {
        return policyWithInput(RtGenericMapping.MESH_VERTEX_SHADING,
                RtUpdateGranularity.SECTION_SHADING_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_BIOME_TINT),
                MESH_GEOMETRY, MESH_VERTEX_ATTRIBUTES);
    }

    static RtSemanticPolicy fluidNeighborhood() {
        return policyWithInput(RtGenericMapping.CPU_SECTION_MESH,
                RtUpdateGranularity.SECTION_CONTENT_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_BLOCK_FLUID_STATE,
                        RtSnapshotCapability.SECTION_NEIGHBOR_HALO,
                        RtSnapshotCapability.IMMUTABLE_RESOLVED_FLUID_ASSETS), MESH_GEOMETRY);
    }

    static RtSemanticPolicy fluidSurface() {
        return policyWithInput(RtGenericMapping.CPU_SECTION_MESH,
                RtUpdateGranularity.SECTION_CONTENT_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_BLOCK_FLUID_STATE,
                        RtSnapshotCapability.SECTION_NEIGHBOR_HALO,
                        RtSnapshotCapability.RESOURCE_EPOCHS,
                        RtSnapshotCapability.IMMUTABLE_RESOLVED_FLUID_ASSETS),
                TEXTURE_ASSET, MATERIAL_ASSET, MESH_GEOMETRY,
                MESH_VERTEX_ATTRIBUTES, MESH_TRIANGLE_MATERIALS);
    }

    static RtSemanticPolicy fluidTint() {
        return policyWithInput(RtGenericMapping.MESH_VERTEX_SHADING,
                RtUpdateGranularity.SECTION_SHADING_REVISION,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_BIOME_TINT,
                        RtSnapshotCapability.IMMUTABLE_RESOLVED_FLUID_ASSETS),
                MESH_GEOMETRY, MESH_VERTEX_ATTRIBUTES);
    }

    static RtSemanticPolicy opaqueMaterialFromResources() {
        return policyWithInput(RtGenericMapping.MATERIAL_ONLY,
                RtUpdateGranularity.MATERIAL_GENERATION,
                RtSemanticCostClass.MATERIAL_GENERATION,
                snapshots(RtSnapshotCapability.RESOURCE_EPOCHS,
                        RtSnapshotCapability.IMMUTABLE_RESOLVED_BLOCK_ASSETS), MATERIAL_ASSET);
    }

    static RtSemanticPolicy cutoutMaterialFromResources() {
        return policyWithInput(RtGenericMapping.MATERIAL_ONLY,
                RtUpdateGranularity.MATERIAL_GENERATION,
                RtSemanticCostClass.MATERIAL_GENERATION,
                snapshots(RtSnapshotCapability.RESOURCE_EPOCHS,
                        RtSnapshotCapability.IMMUTABLE_RESOLVED_BLOCK_ASSETS),
                MATERIAL_ASSET, MATERIAL_BLEND_MODES);
    }

    static RtSemanticPolicy translucentMaterialFromResources() {
        return policyWithInput(RtGenericMapping.MATERIAL_ONLY,
                RtUpdateGranularity.MATERIAL_GENERATION,
                RtSemanticCostClass.MATERIAL_GENERATION,
                snapshots(RtSnapshotCapability.RESOURCE_EPOCHS,
                        RtSnapshotCapability.IMMUTABLE_RESOLVED_BLOCK_ASSETS),
                MATERIAL_ASSET, MATERIAL_BLEND_MODES, MATERIAL_TRANSMISSION_IOR);
    }

    static RtSemanticPolicy emissiveMaterialFromSectionState() {
        return policyWithInput(RtGenericMapping.MATERIAL_ONLY,
                RtUpdateGranularity.MATERIAL_GENERATION,
                RtSemanticCostClass.MATERIAL_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_BLOCK_FLUID_STATE,
                        RtSnapshotCapability.RESOURCE_EPOCHS,
                        RtSnapshotCapability.IMMUTABLE_RESOLVED_BLOCK_ASSETS),
                MATERIAL_ASSET, MATERIAL_EMISSIVE);
    }

    static RtSemanticPolicy translucentMaterialFromSectionState() {
        return policyWithInput(RtGenericMapping.MATERIAL_ONLY,
                RtUpdateGranularity.MATERIAL_GENERATION,
                RtSemanticCostClass.MATERIAL_GENERATION,
                snapshots(RtSnapshotCapability.SECTION_BLOCK_FLUID_STATE,
                        RtSnapshotCapability.RESOURCE_EPOCHS,
                        RtSnapshotCapability.IMMUTABLE_RESOLVED_FLUID_ASSETS),
                MATERIAL_ASSET, MATERIAL_BLEND_MODES, MATERIAL_TRANSMISSION_IOR);
    }

    static RtSemanticPolicy cameraMedium() {
        return policyWithInput(RtGenericMapping.CAMERA_MEDIUM,
                RtUpdateGranularity.FRAME_ENVIRONMENT,
                RtSemanticCostClass.FRAME_CONSTANTS,
                snapshots(RtSnapshotCapability.FRAME_ENVIRONMENT),
                FRAME_ENVIRONMENT, CAMERA_MEDIUM);
    }

    static RtSemanticPolicy frameLightmap() {
        return policyWithInput(RtGenericMapping.FRAME_LIGHTMAP,
                RtUpdateGranularity.FRAME_ENVIRONMENT,
                RtSemanticCostClass.FRAME_CONSTANTS,
                snapshots(RtSnapshotCapability.FRAME_ENVIRONMENT), FRAME_LIGHTMAP);
    }

    static RtSemanticPolicy frameFog() {
        return policyWithInput(RtGenericMapping.FRAME_FOG,
                RtUpdateGranularity.FRAME_ENVIRONMENT,
                RtSemanticCostClass.FRAME_CONSTANTS,
                snapshots(RtSnapshotCapability.FRAME_ENVIRONMENT), FRAME_FOG);
    }

    static RtSemanticPolicy frameEnvironment() {
        return policyWithInput(RtGenericMapping.FRAME_ENVIRONMENT,
                RtUpdateGranularity.FRAME_ENVIRONMENT,
                RtSemanticCostClass.FRAME_CONSTANTS,
                snapshots(RtSnapshotCapability.FRAME_ENVIRONMENT), FRAME_ENVIRONMENT);
    }

    static RtSemanticPolicy entityLight() {
        return policyWithInput(RtGenericMapping.INSTANCE_PACKED_LIGHT,
                RtUpdateGranularity.INSTANCE_APPEARANCE,
                RtSemanticCostClass.INSTANCE_APPEARANCE,
                snapshots(RtSnapshotCapability.ENTITY_PACKED_LIGHT),
                SCENE_INSTANCE, INSTANCE_PACKED_LIGHT);
    }

    static RtSemanticPolicy entityDirectionalLighting() {
        return policyWithInput(RtGenericMapping.INSTANCE_DIRECTIONAL_LIGHTING,
                RtUpdateGranularity.INSTANCE_APPEARANCE,
                RtSemanticCostClass.INSTANCE_APPEARANCE,
                snapshots(RtSnapshotCapability.ENTITY_RENDER_STATE),
                SCENE_INSTANCE, INSTANCE_RENDER_STATE, INSTANCE_DIRECTIONAL_DIFFUSE_LIGHTING);
    }

    static RtSemanticPolicy blockEntityLight() {
        return policyWithInput(RtGenericMapping.INSTANCE_PACKED_LIGHT,
                RtUpdateGranularity.INSTANCE_APPEARANCE,
                RtSemanticCostClass.INSTANCE_APPEARANCE,
                snapshots(RtSnapshotCapability.BLOCK_ENTITY_PACKED_LIGHT),
                SCENE_INSTANCE, INSTANCE_PACKED_LIGHT);
    }

    static RtSemanticPolicy sceneLight() {
        return policyWithInput(RtGenericMapping.SCENE_LIGHT,
                RtUpdateGranularity.SCENE_LIGHT_REVISION,
                RtSemanticCostClass.SCENE_LIGHT_UPDATE,
                snapshots(RtSnapshotCapability.FRAME_ENVIRONMENT), SCENE_LIGHT);
    }

    static RtSemanticPolicy spriteAnimation() {
        return policyWithInput(RtGenericMapping.TEXTURE_MATERIAL,
                RtUpdateGranularity.TEXTURE_ANIMATION_FRAME,
                RtSemanticCostClass.TEXTURE_GENERATION,
                snapshots(RtSnapshotCapability.ANIMATION_CLOCK,
                        RtSnapshotCapability.RESOURCE_EPOCHS), TEXTURE_ASSET, MATERIAL_ASSET);
    }

    static RtSemanticPolicy entityPose() {
        return entityRenderState();
    }

    static RtSemanticPolicy entityRenderState() {
        return policyWithInput(RtGenericMapping.CPU_DEFORMED_MESH_INSTANCE,
                RtUpdateGranularity.ENTITY_POSE_FRAME,
                RtSemanticCostClass.CPU_DEFORMED_MESH_GENERATION,
                snapshots(RtSnapshotCapability.ENTITY_RENDER_STATE),
                TEXTURE_ASSET, MATERIAL_ASSET, MESH_GEOMETRY,
                MESH_VERTEX_ATTRIBUTES, MESH_TRIANGLE_MATERIALS, SCENE_INSTANCE);
    }

    static RtSemanticPolicy blockEntityRenderState() {
        return policyWithInput(RtGenericMapping.CPU_DEFORMED_MESH_INSTANCE,
                RtUpdateGranularity.ENTITY_POSE_FRAME,
                RtSemanticCostClass.CPU_DEFORMED_MESH_GENERATION,
                snapshots(RtSnapshotCapability.BLOCK_ENTITY_RENDER_STATE),
                TEXTURE_ASSET, MATERIAL_ASSET, MESH_GEOMETRY,
                MESH_VERTEX_ATTRIBUTES, MESH_TRIANGLE_MATERIALS, SCENE_INSTANCE);
    }

    static RtSemanticPolicy entityMembership() {
        return policyWithInput(RtGenericMapping.INSTANCE_MEMBERSHIP,
                RtUpdateGranularity.INSTANCE_MEMBERSHIP,
                RtSemanticCostClass.INSTANCE_TRANSFORM,
                snapshots(RtSnapshotCapability.ENTITY_IDENTITY_TRANSFORM_BOUNDS), SCENE_INSTANCE);
    }

    static RtSemanticPolicy entityTransform() {
        return policyWithInput(RtGenericMapping.INSTANCE_TRANSFORM,
                RtUpdateGranularity.INSTANCE_TRANSFORM,
                RtSemanticCostClass.INSTANCE_TRANSFORM,
                snapshots(RtSnapshotCapability.ENTITY_IDENTITY_TRANSFORM_BOUNDS), SCENE_INSTANCE);
    }

    static RtSemanticPolicy entityMeshInstance() {
        return policyWithInput(RtGenericMapping.MESH_INSTANCE,
                RtUpdateGranularity.INSTANCE_MEMBERSHIP,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.ENTITY_IDENTITY_TRANSFORM_BOUNDS),
                MATERIAL_ASSET, MESH_GEOMETRY, MESH_TRIANGLE_MATERIALS, SCENE_INSTANCE);
    }

    static RtSemanticPolicy blockEntityMembership() {
        return policyWithInput(RtGenericMapping.INSTANCE_MEMBERSHIP,
                RtUpdateGranularity.INSTANCE_MEMBERSHIP,
                RtSemanticCostClass.INSTANCE_TRANSFORM,
                snapshots(RtSnapshotCapability.SECTION_BLOCK_ENTITY_POSITIONS), SCENE_INSTANCE);
    }

    static RtSemanticPolicy blockEntityMeshInstance() {
        return policyWithInput(RtGenericMapping.MESH_INSTANCE,
                RtUpdateGranularity.INSTANCE_MEMBERSHIP,
                RtSemanticCostClass.SECTION_MESH_GENERATION,
                snapshots(RtSnapshotCapability.BLOCK_ENTITY_COMMON_STATE,
                        RtSnapshotCapability.RESOURCE_EPOCHS),
                MATERIAL_ASSET, MESH_GEOMETRY, MESH_TRIANGLE_MATERIALS, SCENE_INSTANCE);
    }

    static RtSemanticPolicy transientSceneState() {
        return policyWithInput(RtGenericMapping.TRANSIENT_MESH_INSTANCE,
                RtUpdateGranularity.TRANSIENT_FRAME_LIFETIME,
                RtSemanticCostClass.TRANSIENT_MESH_INSTANCE_CHURN,
                snapshots(RtSnapshotCapability.TRANSIENT_RENDER_STATE),
                TEXTURE_ASSET, MATERIAL_ASSET, MESH_GEOMETRY,
                MESH_VERTEX_ATTRIBUTES, MESH_TRIANGLE_MATERIALS, SCENE_INSTANCE);
    }

    static RtSemanticPolicy framePrimitiveState() {
        return policyWithInput(RtGenericMapping.FRAME_PRIMITIVE_BATCH,
                RtUpdateGranularity.TRANSIENT_FRAME_LIFETIME,
                RtSemanticCostClass.TRANSIENT_MESH_INSTANCE_CHURN,
                snapshots(RtSnapshotCapability.TRANSIENT_RENDER_STATE),
                TEXTURE_ASSET, MATERIAL_ASSET, MESH_GEOMETRY,
                MESH_VERTEX_ATTRIBUTES, MESH_TRIANGLE_MATERIALS,
                FRAME_PRIMITIVE_BATCH, INSTANCE_RENDER_STATE);
    }

    static RtSemanticPolicy surfaceFramePrimitiveState() {
        return policyWithInput(RtGenericMapping.FRAME_PRIMITIVE_BATCH,
                RtUpdateGranularity.TRANSIENT_FRAME_LIFETIME,
                RtSemanticCostClass.TRANSIENT_MESH_INSTANCE_CHURN,
                snapshots(RtSnapshotCapability.TRANSIENT_RENDER_STATE),
                TEXTURE_ASSET, MATERIAL_ASSET, MESH_GEOMETRY,
                MESH_VERTEX_ATTRIBUTES, MESH_TRIANGLE_MATERIALS,
                FRAME_PRIMITIVE_BATCH, INSTANCE_RENDER_STATE, SURFACE_OVERLAY_DEPTH);
    }

    static RtSemanticPolicy breakingOverlayState() {
        return policyWithInput(RtGenericMapping.FRAME_PRIMITIVE_BATCH,
                RtUpdateGranularity.TRANSIENT_FRAME_LIFETIME,
                RtSemanticCostClass.TRANSIENT_MESH_INSTANCE_CHURN,
                snapshots(RtSnapshotCapability.TRANSIENT_RENDER_STATE),
                TEXTURE_ASSET, MATERIAL_ASSET, MESH_GEOMETRY,
                MESH_VERTEX_ATTRIBUTES, MESH_TRIANGLE_MATERIALS,
                FRAME_PRIMITIVE_BATCH, INSTANCE_RENDER_STATE,
                SURFACE_OVERLAY_DEPTH, SURFACE_OVERLAY_MULTIPLY);
    }

    static RtSemanticPolicy postRtPresentationState() {
        return policyWithInput(RtGenericMapping.POST_RT_PRESENTATION,
                RtUpdateGranularity.TRANSIENT_FRAME_LIFETIME,
                RtSemanticCostClass.FRAME_CONSTANTS,
                snapshots(RtSnapshotCapability.TRANSIENT_RENDER_STATE),
                VULKAN_FRAME_INTEROP_EXTENSION);
    }

    static RtSemanticPolicy cloudState() {
        return policyWithInput(RtGenericMapping.TRANSIENT_MESH_INSTANCE,
                RtUpdateGranularity.FRAME_ENVIRONMENT,
                RtSemanticCostClass.TRANSIENT_MESH_INSTANCE_CHURN,
                snapshots(RtSnapshotCapability.FRAME_ENVIRONMENT),
                TEXTURE_ASSET, MATERIAL_ASSET, MESH_GEOMETRY,
                MESH_VERTEX_ATTRIBUTES, MESH_TRIANGLE_MATERIALS, SCENE_INSTANCE);
    }

    static RtSemanticPolicy distantEnvironmentGeometry() {
        return policyWithInput(RtGenericMapping.MESH_INSTANCE,
                RtUpdateGranularity.FRAME_ENVIRONMENT,
                RtSemanticCostClass.MATERIAL_GENERATION,
                snapshots(RtSnapshotCapability.FRAME_ENVIRONMENT),
                MATERIAL_ASSET, MESH_GEOMETRY, MESH_TRIANGLE_MATERIALS, SCENE_INSTANCE);
    }

    private static RtSemanticPolicy policyWithInput(
            RtGenericMapping mapping,
            RtUpdateGranularity granularity,
            RtSemanticCostClass costClass,
            long snapshotCapabilities,
            RtRendererCapability... capabilities
    ) {
        return new RtSemanticPolicy(mapping, granularity, costClass,
                RtRendererCapability.mask(capabilities), snapshotCapabilities);
    }

    private static long snapshots(RtSnapshotCapability... capabilities) {
        return RtSnapshotCapability.mask(capabilities);
    }
}
