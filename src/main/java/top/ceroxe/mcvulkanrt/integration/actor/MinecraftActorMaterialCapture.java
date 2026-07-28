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
final class MinecraftActorMaterialCapture {
    private static final int CAPACITY = 1 << 16;
    private static final String PRIMARY_SAMPLER = "Sampler0";
    private static final IdentityHashMap<RenderType, Integer> RENDER_TYPE_IDS =
            new IdentityHashMap<>();
    private static final IdentityHashMap<TextureAtlasSprite, Integer> SPRITE_IDS =
            new IdentityHashMap<>();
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
        SPRITE_IDS.clear();
        nextRenderTypeId = 0;
        nextSpriteId = 0;
    }

    static int renderTypeId(RenderType renderType) {
        Objects.requireNonNull(renderType, "renderType");
        Integer known = RENDER_TYPE_IDS.get(renderType);
        if (known != null) return known;
        if (nextRenderTypeId == CAPACITY) {
            throw new IllegalStateException("actor render-type identity capacity exhausted");
        }
        int id = nextRenderTypeId;
        RtActorRenderTypeDefinition definition = freeze(renderType, id);
        if (!McAuthorityObservers.registerActorRenderType(definition)) {
            throw new IllegalStateException("actor render-type definition was rejected");
        }
        RENDER_TYPE_IDS.put(renderType, id);
        nextRenderTypeId++;
        return id;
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
        SPRITE_IDS.put(sprite, id);
        nextSpriteId++;
        return id;
    }

    private static RtActorRenderTypeDefinition freeze(RenderType renderType, int id) {
        RenderTypeAccessor type = (RenderTypeAccessor) renderType;
        RenderSetup setup = Objects.requireNonNull(type.mcvulkanrt$state(), "renderType.state");
        RenderSetupAccessor state = (RenderSetupAccessor) (Object) setup;
        RenderPipeline pipeline = Objects.requireNonNull(
                state.mcvulkanrt$pipeline(), "renderType.pipeline"
        );
        ColorTargetState color = pipeline.getColorTargetState();
        DepthStencilState depth = pipeline.getDepthStencilState();
        ShaderDefines defines = Objects.requireNonNull(
                pipeline.getShaderDefines(), "pipeline.shaderDefines"
        );
        Matrix4f texture = Objects.requireNonNull(
                state.mcvulkanrt$textureTransform(), "renderType.textureTransform"
        ).createMatrix();
        Map<String, Object> bindings = state.mcvulkanrt$textures();
        Object primary = bindings.get(PRIMARY_SAMPLER);
        Identifier primaryLocation = primary == null ? null
                : ((TextureBindingAccessor) primary).mcvulkanrt$location();
        GpuSampler sampler = primary == null ? null
                : ((TextureBindingAccessor) primary).mcvulkanrt$sampler().get();
        if (sampler == null && primaryLocation != null) {
            sampler = Minecraft.getInstance().getTextureManager()
                    .getTexture(primaryLocation).getSampler();
        }
        RtActorSamplerDefinition samplerDefinition = sampler == null
                ? RtActorSamplerDefinition.SOURCE_DEFAULT
                : new RtActorSamplerDefinition(
                true, sampler.getAddressModeU().ordinal(), sampler.getAddressModeV().ordinal(),
                sampler.getMinFilter().ordinal(), sampler.getMagFilter().ordinal(),
                sampler.getMaxAnisotropy()
        );
        boolean dissolve = hasDefine(defines, "DISSOLVE");
        float alphaCutoutThreshold = alphaCutoutThreshold(defines);
        return new RtActorRenderTypeDefinition(
                resourceGeneration, id,
                Objects.requireNonNull(type.mcvulkanrt$name(), "renderType.name"),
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
                bindings.size(),
                pipeline.isCull(), depth != null && depth.writeDepth(),
                depth == null ? -1 : depth.depthTest().ordinal(),
                color == null ? 0 : color.writeMask(),
                depth == null ? 0.0F : depth.depthBiasScaleFactor(),
                depth == null ? 0.0F : depth.depthBiasConstant(),
                texture.m00(), texture.m10(), texture.m30(),
                texture.m01(), texture.m11(), texture.m31()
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
