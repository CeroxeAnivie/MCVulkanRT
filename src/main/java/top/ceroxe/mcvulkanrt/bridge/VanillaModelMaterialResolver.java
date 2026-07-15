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
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Resolves a vanilla model submit pass into renderer-owned RT material state. */
public final class VanillaModelMaterialResolver {
    private static final String PRIMARY_SAMPLER = "Sampler0";
    private static final BlendFunction MULTIPLY = new BlendFunction(
            BlendFactor.DST_COLOR,
            BlendFactor.SRC_COLOR,
            BlendFactor.ONE,
            BlendFactor.ZERO
    );

    private VanillaModelMaterialResolver() {
    }

    public static Optional<VanillaModelRenderStateAdapter.MaterialPass> resolve(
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
        String textureSource;
        if (sprite != null) {
            texture = VanillaMaterialExtractor.registerDynamicTexture(sprite);
            textureSourceKind = "sprite";
            textureSource = sprite.contents() == null || sprite.contents().name() == null
                    ? "unidentifiedSprite"
                    : sprite.contents().name().toString();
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
            texture = VanillaMaterialExtractor.registerDynamicTexture(
                    checkedTextureLocation
            );
            textureSourceKind = "renderTypeSampler0";
            textureSource = checkedTextureLocation.toString();
        }

        VanillaModelRenderStateAdapter.MaterialPass materialPass = materialPass(
                renderType,
                texture.textureId(),
                texture.hasTransparentTexels(),
                tintedColor
        );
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

    static VanillaModelRenderStateAdapter.MaterialPass materialPass(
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
        return new VanillaModelRenderStateAdapter.MaterialPass(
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

    static DynamicMeshInstance.BlendMode classifyBlendFunction(Optional<BlendFunction> blendFunction) {
        Objects.requireNonNull(blendFunction, "blendFunction");
        if (blendFunction.isEmpty() || BlendFunction.GLINT.equals(blendFunction.get())) {
            return DynamicMeshInstance.BlendMode.OPAQUE;
        }
        BlendFunction function = blendFunction.get();
        if (BlendFunction.TRANSLUCENT.equals(function)) {
            return DynamicMeshInstance.BlendMode.TRANSLUCENT;
        }
        if (BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA.equals(function)) {
            return DynamicMeshInstance.BlendMode.PREMULTIPLIED_ALPHA;
        }
        if (BlendFunction.ADDITIVE.equals(function)) {
            return DynamicMeshInstance.BlendMode.ADDITIVE;
        }
        if (BlendFunction.LIGHTNING.equals(function)) {
            return DynamicMeshInstance.BlendMode.LIGHTNING;
        }
        if (BlendFunction.OVERLAY.equals(function)) {
            return DynamicMeshInstance.BlendMode.OVERLAY;
        }
        if (BlendFunction.ENTITY_OUTLINE_BLIT.equals(function)) {
            return DynamicMeshInstance.BlendMode.OUTLINE_BLIT;
        }
        if (BlendFunction.INVERT.equals(function)) {
            return DynamicMeshInstance.BlendMode.INVERT;
        }
        if (MULTIPLY.equals(function)) {
            return DynamicMeshInstance.BlendMode.MULTIPLY;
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

    static VanillaModelRenderStateAdapter.UvTransform uvTransform(Matrix4f matrix) {
        Objects.requireNonNull(matrix, "matrix");
        boolean identity = Float.compare(matrix.m00(), 1.0F) == 0
                && Float.compare(matrix.m11(), 1.0F) == 0
                && Float.compare(matrix.m10(), 0.0F) == 0
                && Float.compare(matrix.m01(), 0.0F) == 0
                && Float.compare(matrix.m30(), 0.0F) == 0
                && Float.compare(matrix.m31(), 0.0F) == 0;
        return new VanillaModelRenderStateAdapter.UvTransform(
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
}
