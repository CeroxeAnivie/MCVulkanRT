package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.BlendFactor;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.diagnostics.RtMaterialDiagnostics;
import top.ceroxe.mcvulkanrt.mixin.accessor.RenderSetupAccessor;
import top.ceroxe.mcvulkanrt.mixin.accessor.RenderTypeAccessor;
import top.ceroxe.mcvulkanrt.mixin.accessor.TextureBindingAccessor;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialPass;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.LinkedHashMap;

/** Resolves a vanilla model submit pass into renderer-owned RT material state. */
public final class VanillaModelMaterialResolver {
    private static final String PRIMARY_SAMPLER = "Sampler0";
    private static final int CACHE_LIMIT = 512;
    private static final Object CACHE_LOCK = new Object();
    private static final LinkedHashMap<TextureKey, VanillaMaterialExtractor.RegisteredTexture> TEXTURE_CACHE =
            new LinkedHashMap<>(CACHE_LIMIT, 0.75F, true);
    private static final LinkedHashMap<MaterialKey, VanillaMaterialPass> MATERIAL_CACHE =
            new LinkedHashMap<>(CACHE_LIMIT, 0.75F, true);
    private static final BlendFunction MULTIPLY = new BlendFunction(
            BlendFactor.DST_COLOR,
            BlendFactor.SRC_COLOR,
            BlendFactor.ONE,
            BlendFactor.ZERO
    );

    private VanillaModelMaterialResolver() {
    }

    public static Optional<VanillaMaterialPass> resolve(
            RenderType renderType,
            TextureAtlasSprite sprite,
            int tintedColor
    ) {
        Objects.requireNonNull(renderType, "renderType");
        RenderTypeAccessor renderTypeAccessor = (RenderTypeAccessor) renderType;
        RenderSetup state = Objects.requireNonNull(renderTypeAccessor.mcvulkanrt$state(), "renderType.state");
        RenderSetupAccessor stateAccessor = (RenderSetupAccessor) (Object) state;
        String renderTypeName = Objects.requireNonNull(renderTypeAccessor.mcvulkanrt$name(), "renderType.name");

        VanillaMaterialExtractor.RegisteredTexture texture;
        String textureSourceKind;
        String textureSource = "";
        TextureKey textureKey;
        if (sprite != null) {
            textureKey = TextureKey.sprite(sprite);
            texture = cachedTexture(textureKey, () -> VanillaMaterialExtractor.registerDynamicTexture(sprite));
            textureSourceKind = "sprite";
        } else {
            Object textureBinding = stateAccessor.mcvulkanrt$textures().get(PRIMARY_SAMPLER);
            if (textureBinding == null) {
                RtMaterialDiagnostics.vanillaModelMaterialSkipped(renderTypeName, "missingSampler0");
                return Optional.empty();
            }
            Identifier textureLocation = ((TextureBindingAccessor) textureBinding).mcvulkanrt$location();
            Identifier checkedTextureLocation = Objects.requireNonNull(
                    textureLocation,
                    "renderType Sampler0 location"
            );
            textureKey = TextureKey.identifier(checkedTextureLocation);
            texture = cachedTexture(
                    textureKey,
                    () -> VanillaMaterialExtractor.registerDynamicTexture(checkedTextureLocation)
            );
            textureSourceKind = "renderTypeSampler0";
        }

        MaterialKey materialKey = new MaterialKey(
                renderType,
                texture.textureId(),
                texture.hasTransparentTexels(),
                tintedColor
        );
        VanillaMaterialPass materialPass = cachedMaterial(materialKey);
        if (materialPass == null) {
            materialPass = materialPass(
                renderType,
                texture.textureId(),
                texture.hasTransparentTexels(),
                tintedColor
            );
            /*
             * Do not freeze animated UV transforms (notably glint-style render
             * types).  Stable entity/body materials are the hot path and can be
             * cached by immutable render-state identity; animated passes remain
             * fully resolved every frame to preserve vanilla motion.
             */
            if (!materialPass.uvTransform().wrap()) {
                cacheMaterial(materialKey, materialPass);
            }
        }
        RtMaterialDiagnostics.vanillaModelMaterialResolved(
                renderTypeName,
                textureSourceKind,
                textureSource,
                texture.textureId(),
                materialPass.tintRgba8(),
                materialPass.tinted(),
                materialPass.alphaCutout(),
                materialPass.blendMode(),
                materialPass.lightEmission(),
                materialPass.foilMode(),
                materialPass.outlineRgba8(),
                materialPass.outlineOnly(),
                materialPass.alwaysOnTop(),
                materialPass.overlayEnabled(),
                DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS,
                materialPass.uvTransform().wrap()
        );
        return Optional.of(materialPass);
    }

    private static VanillaMaterialExtractor.RegisteredTexture cachedTexture(
            TextureKey key,
            TextureSupplier supplier
    ) {
        synchronized (CACHE_LOCK) {
            VanillaMaterialExtractor.RegisteredTexture cached = TEXTURE_CACHE.get(key);
            if (cached != null) {
                return cached;
            }
        }
        VanillaMaterialExtractor.RegisteredTexture resolved = supplier.get();
        synchronized (CACHE_LOCK) {
            TEXTURE_CACHE.put(key, resolved);
            trimCache(TEXTURE_CACHE);
        }
        return resolved;
    }

    private static VanillaMaterialPass cachedMaterial(MaterialKey key) {
        synchronized (CACHE_LOCK) {
            return MATERIAL_CACHE.get(key);
        }
    }

    private static void cacheMaterial(MaterialKey key, VanillaMaterialPass material) {
        synchronized (CACHE_LOCK) {
            MATERIAL_CACHE.put(key, material);
            trimCache(MATERIAL_CACHE);
        }
    }

    private static void trimCache(LinkedHashMap<?, ?> cache) {
        while (cache.size() > CACHE_LIMIT) {
            Object eldest = cache.keySet().iterator().next();
            cache.remove(eldest);
        }
    }

    static VanillaMaterialPass materialPass(
            RenderType renderType,
            int textureId,
            boolean hasTransparentTexels,
            int tintedColor
    ) {
        Objects.requireNonNull(renderType, "renderType");
        if (textureId < 0) {
            throw new IllegalArgumentException("model texture id must not be negative");
        }
        RenderSetup state = Objects.requireNonNull(
                ((RenderTypeAccessor) renderType).mcvulkanrt$state(),
                "renderType.state"
        );
        RenderSetupAccessor stateAccessor = (RenderSetupAccessor) (Object) state;
        RenderPipeline pipeline = Objects.requireNonNull(stateAccessor.mcvulkanrt$pipeline(), "renderType.pipeline");
        ShaderDefines shaderDefines = Objects.requireNonNull(pipeline.getShaderDefines(), "pipeline.shaderDefines");
        Optional<BlendFunction> blendFunction = primaryBlendFunction(pipeline);
        boolean glint = blendFunction.filter(BlendFunction.GLINT::equals).isPresent();
        boolean alphaCutout = hasTransparentTexels
                && (hasShaderDefine(shaderDefines, "ALPHA_CUTOUT")
                || hasShaderDefine(shaderDefines, "DISSOLVE"));
        boolean tinted = tintedColor != -1;
        Matrix4f textureTransform = Objects.requireNonNull(
                stateAccessor.mcvulkanrt$textureTransform(),
                "renderType.textureTransform"
        ).createMatrix();
        return new VanillaMaterialPass(
                textureId,
                tinted ? argbToRgba8(tintedColor) : 0xFFFF_FFFF,
                tinted,
                alphaCutout,
                classifyBlendFunction(blendFunction),
                hasShaderDefine(shaderDefines, "EMISSIVE") ? 15 : 0,
                glint ? 1 : 0,
                0,
                false,
                false,
                stateAccessor.mcvulkanrt$useOverlay(),
                DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS,
                uvTransform(textureTransform)
        );
    }

    static RtBlendMode classifyBlendFunction(Optional<BlendFunction> blendFunction) {
        Objects.requireNonNull(blendFunction, "blendFunction");
        if (blendFunction.isEmpty() || BlendFunction.GLINT.equals(blendFunction.get())) {
            return RtBlendMode.OPAQUE;
        }
        BlendFunction function = blendFunction.get();
        if (BlendFunction.TRANSLUCENT.equals(function)) {
            return RtBlendMode.TRANSLUCENT;
        }
        if (BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA.equals(function)) {
            return RtBlendMode.PREMULTIPLIED_ALPHA;
        }
        if (BlendFunction.ADDITIVE.equals(function)) {
            return RtBlendMode.ADDITIVE;
        }
        if (BlendFunction.LIGHTNING.equals(function)) {
            return RtBlendMode.LIGHTNING;
        }
        if (BlendFunction.OVERLAY.equals(function)) {
            return RtBlendMode.OVERLAY;
        }
        if (BlendFunction.ENTITY_OUTLINE_BLIT.equals(function)) {
            return RtBlendMode.OUTLINE_BLIT;
        }
        if (BlendFunction.INVERT.equals(function)) {
            return RtBlendMode.INVERT;
        }
        if (MULTIPLY.equals(function)) {
            return RtBlendMode.MULTIPLY;
        }
        throw new IllegalArgumentException("unsupported vanilla blend function: " + function);
    }

    static Optional<BlendFunction> primaryBlendFunction(RenderPipeline pipeline) {
        Objects.requireNonNull(pipeline, "pipeline");
        ColorTargetState[] colorTargets = pipeline.getColorTargetStates();
        if (colorTargets == null || colorTargets.length == 0 || colorTargets[0] == null) {
            return Optional.empty();
        }
        return colorTargets[0].blendFunction();
    }

    static boolean hasShaderDefine(ShaderDefines shaderDefines, String name) {
        Objects.requireNonNull(shaderDefines, "shaderDefines");
        Objects.requireNonNull(name, "name");
        return shaderDefines.flags().contains(name) || shaderDefines.values().containsKey(name);
    }

    static VanillaMaterialPass.UvTransform uvTransform(Matrix4f matrix) {
        Objects.requireNonNull(matrix, "matrix");
        boolean identity = Float.compare(matrix.m00(), 1.0F) == 0
                && Float.compare(matrix.m11(), 1.0F) == 0
                && Float.compare(matrix.m10(), 0.0F) == 0
                && Float.compare(matrix.m01(), 0.0F) == 0
                && Float.compare(matrix.m30(), 0.0F) == 0
                && Float.compare(matrix.m31(), 0.0F) == 0;
        return new VanillaMaterialPass.UvTransform(
                matrix.m00(),
                matrix.m10(),
                matrix.m30(),
                matrix.m01(),
                matrix.m11(),
                matrix.m31(),
                !identity
        );
    }

    private static int argbToRgba8(int argb) {
        int alpha = (argb >>> 24) & 0xFF;
        int red = (argb >>> 16) & 0xFF;
        int green = (argb >>> 8) & 0xFF;
        int blue = argb & 0xFF;
        return red | (green << 8) | (blue << 16) | (alpha << 24);
    }

    @FunctionalInterface
    private interface TextureSupplier {
        VanillaMaterialExtractor.RegisteredTexture get();
    }

    private record TextureKey(TextureAtlasSprite sprite, Identifier identifier) {
        static TextureKey sprite(TextureAtlasSprite sprite) {
            return new TextureKey(Objects.requireNonNull(sprite, "sprite"), null);
        }

        static TextureKey identifier(Identifier identifier) {
            return new TextureKey(null, Objects.requireNonNull(identifier, "identifier"));
        }
    }

    private record MaterialKey(
            RenderType renderType,
            int textureId,
            boolean transparent,
            int tintedColor
    ) {
        private MaterialKey {
            Objects.requireNonNull(renderType, "renderType");
            if (textureId < 0) {
                throw new IllegalArgumentException("material cache texture id must not be negative");
            }
        }
    }
}
