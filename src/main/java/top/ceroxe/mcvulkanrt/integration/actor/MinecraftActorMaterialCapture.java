package top.ceroxe.mcvulkanrt.integration.actor;

import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.GpuSampler;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import top.ceroxe.mcvulkanrt.mixin.RenderSetupAccessor;
import top.ceroxe.mcvulkanrt.mixin.RenderTypeAccessor;
import top.ceroxe.mcvulkanrt.mixin.SpriteContentsAccessor;
import top.ceroxe.mcvulkanrt.mixin.TextureBindingAccessor;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;

/** Cold-on-first-identity freezer for exact vanilla model material facts. */
public final class MinecraftActorMaterialCapture {
    private static final int CAPACITY = 1 << 16;
    private static final String PRIMARY_SAMPLER = "Sampler0";
    private static final IdentityHashMap<RenderType, Integer> RENDER_TYPE_IDS =
            new IdentityHashMap<>();
    private static final RtActorRenderTypeSemanticTable RENDER_TYPE_SEMANTICS =
            new RtActorRenderTypeSemanticTable();
    private static final IdentityHashMap<TextureAtlasSprite, Integer> SPRITE_IDS =
            new IdentityHashMap<>();
    private static final RtActorSpriteDefinition[] SPRITE_DEFINITIONS =
            new RtActorSpriteDefinition[CAPACITY];
    private static final RtActorRenderTypeDefinition[] RENDER_TYPE_DEFINITIONS =
            new RtActorRenderTypeDefinition[CAPACITY];
    private static final boolean[] RENDER_TYPE_REGISTERED = new boolean[CAPACITY];
    private static long resourceGeneration;
    private static int nextRenderTypeId;
    private static int nextSpriteId;

    private MinecraftActorMaterialCapture() {
    }

    static void activateGeneration(long generation) {
        if (generation <= 0L) throw new IllegalArgumentException("resource generation must be positive");
        if (generation == resourceGeneration) return;
        resourceGeneration = generation;
        RENDER_TYPE_IDS.clear();
        RENDER_TYPE_SEMANTICS.clear();
        java.util.Arrays.fill(RENDER_TYPE_DEFINITIONS, 0, nextRenderTypeId, null);
        java.util.Arrays.fill(RENDER_TYPE_REGISTERED, 0, nextRenderTypeId, false);
        SPRITE_IDS.clear();
        java.util.Arrays.fill(SPRITE_DEFINITIONS, 0, nextSpriteId, null);
        nextRenderTypeId = 0;
        nextSpriteId = 0;
    }

    static int renderTypeId(RenderType renderType) {
        RtActorRenderTypeDefinition definition = captureRenderType(renderType, resourceGeneration);
        int id = definition.renderTypeId();
        if (RENDER_TYPE_REGISTERED[id]) return id;
        if (!McAuthorityObservers.registerActorRenderType(definition)) {
            throw new IllegalStateException("actor render-type definition was rejected");
        }
        RENDER_TYPE_REGISTERED[id] = true;
        return id;
    }

    /**
     * Freezes a render type without publishing it into the historical actor owner.
     * Final-geometry capture owns the resulting immutable definition directly.
     */
    public static synchronized RtActorRenderTypeDefinition captureRenderType(
            RenderType renderType,
            long generation
    ) {
        Objects.requireNonNull(renderType, "renderType");
        activateGeneration(generation);
        Integer known = RENDER_TYPE_IDS.get(renderType);
        if (known != null) return RENDER_TYPE_DEFINITIONS[known];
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
        int semanticId = RENDER_TYPE_SEMANTICS.find(
                name, pipeline, primaryLocation,
                sampler != null,
                sampler == null ? -1 : sampler.getAddressModeU().ordinal(),
                sampler == null ? -1 : sampler.getAddressModeV().ordinal(),
                sampler == null ? -1 : sampler.getMinFilter().ordinal(),
                sampler == null ? -1 : sampler.getMagFilter().ordinal(),
                sampler == null ? 0 : sampler.getMaxAnisotropy(),
                state.mcvulkanrt$useLightmap(), state.mcvulkanrt$useOverlay(), bindings.size()
        );
        if (semanticId >= 0) {
            RENDER_TYPE_IDS.put(renderType, semanticId);
            return Objects.requireNonNull(RENDER_TYPE_DEFINITIONS[semanticId]);
        }
        if (nextRenderTypeId == CAPACITY) {
            throw new IllegalStateException("actor render-type identity capacity exhausted");
        }
        int id = nextRenderTypeId;
        RtActorSamplerDefinition samplerDefinition = samplerDefinition(sampler);
        RtActorRenderTypeDefinition definition = freeze(
                id, name, pipeline, primaryLocation, samplerDefinition, state, bindings.size()
        );
        RENDER_TYPE_DEFINITIONS[id] = definition;
        RENDER_TYPE_SEMANTICS.insert(
                name, pipeline, primaryLocation,
                sampler != null,
                sampler == null ? -1 : sampler.getAddressModeU().ordinal(),
                sampler == null ? -1 : sampler.getAddressModeV().ordinal(),
                sampler == null ? -1 : sampler.getMinFilter().ordinal(),
                sampler == null ? -1 : sampler.getMagFilter().ordinal(),
                sampler == null ? 0 : sampler.getMaxAnisotropy(),
                state.mcvulkanrt$useLightmap(), state.mcvulkanrt$useOverlay(), bindings.size(), id
        );
        // Retain at most the first host object for one semantic identity. Fresh per-frame
        // RenderTypes find the canonical semantic entry and are never added to this strong map.
        RENDER_TYPE_IDS.put(renderType, id);
        nextRenderTypeId++;
        return definition;
    }

    public static Matrix4f textureTransform(RenderType renderType) {
        Objects.requireNonNull(renderType, "renderType");
        RenderSetupAccessor state = (RenderSetupAccessor) (Object)
                ((RenderTypeAccessor) renderType).mcvulkanrt$state();
        ShaderDefines defines = state.mcvulkanrt$pipeline().getShaderDefines();
        if (!hasDefine(defines, "APPLY_TEXTURE_MATRIX")) return null;
        Matrix4f matrix = Objects.requireNonNull(
                state.mcvulkanrt$textureTransform(), "renderType.textureTransform"
        ).createMatrix();
        if (!matrix.isFinite()) {
            throw new IllegalStateException("actor texture transform is not finite");
        }
        return matrix;
    }

    static int retainedRenderTypeIdentityCount() {
        return RENDER_TYPE_IDS.size();
    }

    static int renderTypeSemanticCount() {
        return RENDER_TYPE_SEMANTICS.size();
    }

    static int spriteId(TextureAtlasSprite sprite) {
        if (sprite == null) return -1;
        Integer known = SPRITE_IDS.get(sprite);
        if (known != null) return known;
        if (nextSpriteId == CAPACITY) {
            throw new IllegalStateException("actor sprite identity capacity exhausted");
        }
        int id = nextSpriteId;
        var transparency = sprite.transparency();
        int transparencyFlags = (transparency.hasTransparent() ? 1 : 0)
                | (transparency.hasTranslucent() ? 2 : 0);
        int mipLevelCount = ((SpriteContentsAccessor) (Object) sprite.contents())
                .mcvulkanrt$byMipLevel().length;
        RtActorSpriteDefinition definition = new RtActorSpriteDefinition(
                resourceGeneration, id, sprite.atlasLocation().toString(),
                sprite.contents().name().toString(), sprite.contents().width(),
                sprite.contents().height(), mipLevelCount, sprite.isAnimated(), transparencyFlags
        );
        if (!McAuthorityObservers.registerActorSprite(definition)) {
            throw new IllegalStateException("actor sprite definition was rejected");
        }
        SPRITE_DEFINITIONS[id] = definition;
        SPRITE_IDS.put(sprite, id);
        nextSpriteId++;
        return id;
    }

    static RtActorSpriteDefinition spriteDefinition(int spriteId) {
        if (spriteId < 0 || spriteId >= nextSpriteId) return null;
        RtActorSpriteDefinition definition = SPRITE_DEFINITIONS[spriteId];
        return definition != null && definition.resourceGeneration() == resourceGeneration
                ? definition : null;
    }

    private static RtActorRenderTypeDefinition freeze(
            int id,
            String name,
            RenderPipeline pipeline,
            Identifier primaryLocation,
            RtActorSamplerDefinition samplerDefinition,
            RenderSetupAccessor state,
            int textureBindingCount
    ) {
        ColorTargetState color = pipeline.getColorTargetState();
        DepthStencilState depth = pipeline.getDepthStencilState();
        ShaderDefines defines = Objects.requireNonNull(
                pipeline.getShaderDefines(), "pipeline.shaderDefines"
        );
        boolean dissolve = hasDefine(defines, "DISSOLVE");
        float alphaCutoutThreshold = alphaCutoutThreshold(defines);
        return new RtActorRenderTypeDefinition(
                resourceGeneration, id,
                name,
                pipeline.getLocation().toString(),
                primaryLocation == null ? null : primaryLocation.toString(),
                RtActorBlendMode.classify(color == null ? null : color.blendFunction()),
                samplerDefinition,
                alphaCutoutThreshold, dissolve,
                hasDefine(defines, "EMISSIVE"),
                state.mcvulkanrt$useLightmap(), state.mcvulkanrt$useOverlay(),
                hasDefine(defines, "NO_OVERLAY"),
                hasDefine(defines, "PER_FACE_LIGHTING"),
                hasDefine(defines, "NO_CARDINAL_LIGHTING"),
                hasDefine(defines, "APPLY_TEXTURE_MATRIX"),
                textureBindingCount,
                pipeline.isCull(), depth != null && depth.writeDepth(),
                depth == null ? -1 : depth.depthTest().ordinal(),
                color == null ? 0 : color.writeMask(),
                depth == null ? 0.0F : depth.depthBiasScaleFactor(),
                depth == null ? 0.0F : depth.depthBiasConstant()
        );
    }

    private static GpuSampler resolveSampler(Object primary, Identifier primaryLocation) {
        GpuSampler sampler = primary == null ? null
                : ((TextureBindingAccessor) primary).mcvulkanrt$sampler().get();
        if (sampler == null && primaryLocation != null) {
            sampler = Minecraft.getInstance().getTextureManager()
                    .getTexture(primaryLocation).getSampler();
        }
        return sampler;
    }

    private static RtActorSamplerDefinition samplerDefinition(GpuSampler sampler) {
        return sampler == null ? RtActorSamplerDefinition.SOURCE_DEFAULT
                : new RtActorSamplerDefinition(
                true, sampler.getAddressModeU().ordinal(), sampler.getAddressModeV().ordinal(),
                sampler.getMinFilter().ordinal(), sampler.getMagFilter().ordinal(),
                sampler.getMaxAnisotropy()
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
}
