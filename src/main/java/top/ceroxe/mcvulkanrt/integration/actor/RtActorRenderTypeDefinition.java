package top.ceroxe.mcvulkanrt.integration.actor;

import java.util.Objects;

/** Immutable, Minecraft-object-free definition of one resource-generation render pass. */
public record RtActorRenderTypeDefinition(
        long resourceGeneration,
        int renderTypeId,
        String name,
        String pipelineLocation,
        String primaryTextureLocation,
        RtActorBlendMode blendMode,
        RtActorSamplerDefinition sampler,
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
        float depthBiasConstant,
        float textureM00,
        float textureM10,
        float textureM30,
        float textureM01,
        float textureM11,
        float textureM31
) {
    public RtActorRenderTypeDefinition {
        if (resourceGeneration <= 0L || renderTypeId < 0 || depthTestOrdinal < -1
                || textureBindingCount < 0 || colorWriteMask < 0 || colorWriteMask > 0x0f) {
            throw new IllegalArgumentException("invalid actor render-type identity or state");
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
        requireFinite(depthBiasScale, "depthBiasScale");
        requireFinite(depthBiasConstant, "depthBiasConstant");
        requireFinite(textureM00, "textureM00");
        requireFinite(textureM10, "textureM10");
        requireFinite(textureM30, "textureM30");
        requireFinite(textureM01, "textureM01");
        requireFinite(textureM11, "textureM11");
        requireFinite(textureM31, "textureM31");
    }

    long primitiveAndStringBytes() {
        return 2L * Long.BYTES + 5L * Integer.BYTES + 7L * Float.BYTES
                + 11L * Byte.BYTES + 5L * Integer.BYTES
                + stringBytes(name) + stringBytes(pipelineLocation)
                + stringBytes(primaryTextureLocation);
    }

    private static long stringBytes(String value) {
        return value == null ? 0L : (long) value.length() * Character.BYTES;
    }

    private static void requireFinite(float value, String field) {
        if (!Float.isFinite(value)) throw new IllegalArgumentException(field + " must be finite");
    }
}
