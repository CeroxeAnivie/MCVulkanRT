package top.ceroxe.mcvulkanrt.integration.semantic;

/** Translates the G0 capability matrix into explicit, per-feature G6 performance debt. */
final class RtSemanticDebtModel {
    private RtSemanticDebtModel() {
    }

    static long debtMask(
            RtGenericMapping mapping,
            RtSemanticCostClass costClass,
            RtRendererCapabilityMatrix capabilities
    ) {
        long debt = 0L;
        if (mapping.sceneTransaction()
                && !capabilities.supports(RtRendererCapability.DELTA_REFERENCE_VALIDATION)) {
            debt |= RtPerformanceDebt.APPLY_FULL_SCENE_REFERENCE_SCAN.bit();
        }
        if (mapping.accelerationGeneration()
                && !capabilities.supports(RtRendererCapability.DELTA_ACCELERATION_ACTIVE_MAP)) {
            debt |= RtPerformanceDebt.ACCELERATION_ACTIVE_MAP_COPY.bit();
        }
        if (mapping.meshWrite()
                && !capabilities.supports(RtRendererCapability.MESH_ATTRIBUTE_PATCH_WITHOUT_BLAS)) {
            debt |= RtPerformanceDebt.MESH_WRITE_REBUILDS_BLAS.bit();
        }
        if (mapping.textureWrite()
                && !capabilities.supports(RtRendererCapability.TEXTURE_SUBRESOURCE_PATCH)) {
            debt |= RtPerformanceDebt.FULL_TEXTURE_GENERATION_UPLOAD.bit();
        }
        if (costClass == RtSemanticCostClass.TEXTURE_GENERATION
                && !capabilities.supports(RtRendererCapability.SPRITE_ANIMATION_INDIRECTION)) {
            debt |= RtPerformanceDebt.NO_SPRITE_ANIMATION_INDIRECTION.bit();
        }
        if (mapping == RtGenericMapping.MESH_VERTEX_SHADING
                && !capabilities.supports(RtRendererCapability.INSTANCE_CUSTOM_PAYLOAD)) {
            debt |= RtPerformanceDebt.NO_GENERIC_INSTANCE_PAYLOAD.bit();
        }
        if (costClass == RtSemanticCostClass.CPU_DEFORMED_MESH_GENERATION
                && !capabilities.supports(RtRendererCapability.SKINNING_BUFFER)) {
            debt |= RtPerformanceDebt.CPU_DEFORM_UPLOAD_BLAS.bit();
        }
        if (costClass == RtSemanticCostClass.TRANSIENT_MESH_INSTANCE_CHURN
                && !capabilities.supports(RtRendererCapability.TRANSIENT_BATCH)) {
            debt |= RtPerformanceDebt.NO_TRANSIENT_BATCH.bit();
        }
        if (mapping == RtGenericMapping.INSTANCE_TRANSFORM) {
            debt |= RtPerformanceDebt.TRANSFORM_REQUIRES_TLAS_UPDATE.bit();
        }
        return debt;
    }
}
