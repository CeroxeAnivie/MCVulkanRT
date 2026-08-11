package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.Objects;

/** Minecraft-object-free material facts attached to one final prepared draw. */
record RtPreparedMaterialDefinition(
        long resourceGeneration,
        int materialOrdinal,
        String name,
        String pipelineLocation,
        String primaryTextureLocation,
        RtPreparedBlendMode blendMode,
        RtPreparedSampler sampler,
        float alphaCutoutThreshold,
        boolean dissolve,
        boolean emissive,
        boolean useLightmap,
        boolean useOverlay,
        boolean overlayDisabledByShader,
        boolean perFaceLighting,
        boolean noCardinalLighting,
        boolean applyTextureMatrix,
        int textureBindingCount,
        boolean cull,
        boolean writeDepth,
        int depthTestOrdinal,
        int colorWriteMask,
        float depthBiasScale,
        float depthBiasConstant
) {
    RtPreparedMaterialDefinition {
        if (resourceGeneration <= 0L || materialOrdinal < 0 || depthTestOrdinal < -1
                || textureBindingCount < 0 || colorWriteMask < 0 || colorWriteMask > 0x0f) {
            throw new IllegalArgumentException("prepared material identity or state is invalid");
        }
        name = Objects.requireNonNull(name, "name");
        pipelineLocation = Objects.requireNonNull(pipelineLocation, "pipelineLocation");
        blendMode = Objects.requireNonNull(blendMode, "blendMode");
        sampler = Objects.requireNonNull(sampler, "sampler");
        if (alphaCutoutThreshold != -1.0F
                && (!Float.isFinite(alphaCutoutThreshold)
                || alphaCutoutThreshold < 0.0F || alphaCutoutThreshold > 1.0F)) {
            throw new IllegalArgumentException("alphaCutoutThreshold must be -1 or in [0, 1]");
        }
        if (!Float.isFinite(depthBiasScale) || !Float.isFinite(depthBiasConstant)) {
            throw new IllegalArgumentException("prepared material depth bias must be finite");
        }
    }
}
