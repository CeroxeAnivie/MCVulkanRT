package top.ceroxe.mcvulkanrt.integration.capture;

import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.GpuSampler;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.mixin.RenderSetupAccessor;
import top.ceroxe.mcvulkanrt.mixin.RenderTypeAccessor;
import top.ceroxe.mcvulkanrt.mixin.TextureBindingAccessor;

/** Bounded freezer for the exact RenderType state that produced final vanilla vertices. */
final class RtPreparedMaterialCapture {
    private static final int CAPACITY = 1 << 16;
    private static final String PRIMARY_SAMPLER = "Sampler0";
    private static final IdentityHashMap<RenderType, RtPreparedMaterialDefinition> IDENTITIES =
            new IdentityHashMap<>();
    private static final HashMap<MaterialKey, RtPreparedMaterialDefinition> SEMANTICS =
            new HashMap<>();
    private static long resourceGeneration;

    private RtPreparedMaterialCapture() {
    }

    static synchronized RtPreparedMaterialDefinition capture(
            RenderType renderType,
            long generation
    ) {
        Objects.requireNonNull(renderType, "renderType");
        activate(generation);
        RtPreparedMaterialDefinition known = IDENTITIES.get(renderType);
        if (known != null) return known;

        RenderTypeAccessor type = (RenderTypeAccessor) renderType;
        String name = Objects.requireNonNull(type.mcvulkanrt$name(), "renderType.name");
        RenderSetup setup = Objects.requireNonNull(type.mcvulkanrt$state(), "renderType.state");
        RenderSetupAccessor state = (RenderSetupAccessor) (Object) setup;
        RenderPipeline pipeline = Objects.requireNonNull(
                state.mcvulkanrt$pipeline(), "renderType.pipeline"
        );
        Map<String, Object> bindings = state.mcvulkanrt$textures();
        Object primary = bindings.get(PRIMARY_SAMPLER);
        Identifier primaryLocation = primary == null ? null
                : ((TextureBindingAccessor) primary).mcvulkanrt$location();
        GpuSampler sampler = resolveSampler(primary, primaryLocation);
        ShaderDefines defines = Objects.requireNonNull(
                pipeline.getShaderDefines(), "pipeline.shaderDefines"
        );
        ColorTargetState color = pipeline.getColorTargetState();
        DepthStencilState depth = pipeline.getDepthStencilState();
        MaterialKey key = new MaterialKey(
                name,
                pipeline.getLocation().toString(),
                primaryLocation == null ? null : primaryLocation.toString(),
                RtPreparedBlendMode.classify(color == null ? null : color.blendFunction()),
                sampler(sampler),
                alphaCutoutThreshold(defines),
                hasDefine(defines, "DISSOLVE"),
                hasDefine(defines, "EMISSIVE"),
                state.mcvulkanrt$useLightmap(),
                state.mcvulkanrt$useOverlay(),
                hasDefine(defines, "NO_OVERLAY"),
                hasDefine(defines, "PER_FACE_LIGHTING"),
                hasDefine(defines, "NO_CARDINAL_LIGHTING"),
                hasDefine(defines, "APPLY_TEXTURE_MATRIX"),
                bindings.size(),
                pipeline.isCull(),
                depth != null && depth.writeDepth(),
                depth == null ? -1 : depth.depthTest().ordinal(),
                color == null ? 0 : color.writeMask(),
                depth == null ? 0.0F : depth.depthBiasScaleFactor(),
                depth == null ? 0.0F : depth.depthBiasConstant()
        );
        known = SEMANTICS.get(key);
        if (known != null) return known;
        if (SEMANTICS.size() == CAPACITY) {
            throw new IllegalStateException("prepared material catalog capacity exhausted");
        }
        RtPreparedMaterialDefinition definition = key.definition(
                resourceGeneration, SEMANTICS.size()
        );
        SEMANTICS.put(key, definition);
        // Only the first host object for a semantic identity is retained. Per-frame RenderTypes
        // resolve through the value-keyed catalog and cannot grow the identity map indefinitely.
        IDENTITIES.put(renderType, definition);
        return definition;
    }

    static Matrix4f textureTransform(RenderType renderType) {
        Objects.requireNonNull(renderType, "renderType");
        RenderSetupAccessor state = (RenderSetupAccessor) (Object)
                ((RenderTypeAccessor) renderType).mcvulkanrt$state();
        ShaderDefines defines = state.mcvulkanrt$pipeline().getShaderDefines();
        if (!hasDefine(defines, "APPLY_TEXTURE_MATRIX")) return null;
        Matrix4f matrix = Objects.requireNonNull(
                state.mcvulkanrt$textureTransform(), "renderType.textureTransform"
        ).createMatrix();
        if (!matrix.isFinite()) {
            throw new IllegalStateException("prepared texture transform is not finite");
        }
        return matrix;
    }

    static synchronized RtPreparedMaterialDefinition captureParticle(
            Identifier atlas,
            boolean translucent,
            long generation
    ) {
        Objects.requireNonNull(atlas, "atlas");
        activate(generation);
        String location = atlas.toString();
        MaterialKey key = new MaterialKey(
                "particle/" + (translucent ? "translucent" : "opaque") + "/" + location,
                "minecraft:particle", location,
                translucent ? RtPreparedBlendMode.TRANSLUCENT : RtPreparedBlendMode.OPAQUE,
                RtPreparedSampler.SOURCE_DEFAULT, -1.0F,
                false, false, true, false, true,
                false, false, false, 1, false, true, 0, 0x0f, 0.0F, 0.0F
        );
        RtPreparedMaterialDefinition known = SEMANTICS.get(key);
        if (known != null) return known;
        if (SEMANTICS.size() == CAPACITY) {
            throw new IllegalStateException("prepared material catalog capacity exhausted");
        }
        known = key.definition(resourceGeneration, SEMANTICS.size());
        SEMANTICS.put(key, known);
        return known;
    }

    private static void activate(long generation) {
        if (generation <= 0L) {
            throw new IllegalArgumentException("resource generation must be positive");
        }
        if (generation == resourceGeneration) return;
        if (resourceGeneration != 0L && generation < resourceGeneration) {
            throw new IllegalArgumentException("prepared material generation regressed");
        }
        resourceGeneration = generation;
        IDENTITIES.clear();
        SEMANTICS.clear();
    }

    private static GpuSampler resolveSampler(Object primary, Identifier location) {
        GpuSampler sampler = primary == null ? null
                : ((TextureBindingAccessor) primary).mcvulkanrt$sampler().get();
        if (sampler == null && location != null) {
            sampler = Minecraft.getInstance().getTextureManager().getTexture(location).getSampler();
        }
        return sampler;
    }

    private static RtPreparedSampler sampler(GpuSampler value) {
        return value == null ? RtPreparedSampler.SOURCE_DEFAULT : new RtPreparedSampler(
                true,
                value.getAddressModeU().ordinal(),
                value.getAddressModeV().ordinal(),
                value.getMinFilter().ordinal(),
                value.getMagFilter().ordinal(),
                value.getMaxAnisotropy()
        );
    }

    private static boolean hasDefine(ShaderDefines defines, String name) {
        return defines.flags().contains(name) || defines.values().containsKey(name);
    }

    private static float alphaCutoutThreshold(ShaderDefines defines) {
        String value = defines.values().get("ALPHA_CUTOUT");
        if (value == null) {
            if (defines.flags().contains("ALPHA_CUTOUT")) {
                throw new IllegalStateException("ALPHA_CUTOUT has no numeric threshold");
            }
            return -1.0F;
        }
        try {
            float threshold = Float.parseFloat(value);
            if (!Float.isFinite(threshold) || threshold < 0.0F || threshold > 1.0F) {
                throw new IllegalStateException("ALPHA_CUTOUT threshold is outside [0, 1]");
            }
            return threshold;
        } catch (NumberFormatException invalid) {
            throw new IllegalStateException("ALPHA_CUTOUT threshold is not numeric", invalid);
        }
    }

    private record MaterialKey(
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
        RtPreparedMaterialDefinition definition(long generation, int ordinal) {
            return new RtPreparedMaterialDefinition(
                    generation, ordinal, name, pipelineLocation, primaryTextureLocation,
                    blendMode, sampler, alphaCutoutThreshold, dissolve, emissive, useLightmap,
                    useOverlay, overlayDisabledByShader, perFaceLighting, noCardinalLighting,
                    applyTextureMatrix, textureBindingCount, cull, writeDepth, depthTestOrdinal,
                    colorWriteMask, depthBiasScale, depthBiasConstant
            );
        }
    }
}
