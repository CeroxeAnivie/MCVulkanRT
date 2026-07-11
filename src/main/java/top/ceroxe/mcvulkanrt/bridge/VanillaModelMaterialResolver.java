package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.mixin.accessor.RenderSetupAccessor;
import top.ceroxe.mcvulkanrt.mixin.accessor.RenderTypeAccessor;
import top.ceroxe.mcvulkanrt.mixin.accessor.TextureBindingAccessor;
import top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Resolves a vanilla model submit pass into renderer-owned RT material state. */
public final class VanillaModelMaterialResolver {
    private static final String PRIMARY_SAMPLER = "Sampler0";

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

        RtTextureCatalog.RegisteredTexture texture;
        if (sprite != null) {
            texture = RtTextureCatalog.registerDynamicTexture(sprite);
        } else {
            Object textureBinding = stateAccessor.mcvulkanrt$textures().get(PRIMARY_SAMPLER);
            if (textureBinding == null) {
                return Optional.empty();
            }
            Identifier textureLocation = ((TextureBindingAccessor) textureBinding).mcvulkanrt$location();
            texture = RtTextureCatalog.registerDynamicTexture(
                    Objects.requireNonNull(textureLocation, "renderType Sampler0 location")
            );
        }

        String renderTypeName = Objects.requireNonNull(renderTypeAccessor.mcvulkanrt$name(), "renderType.name")
                .toLowerCase(Locale.ROOT);
        boolean translucent = renderType.hasBlending();
        boolean alphaCutout = texture.hasTransparentTexels()
                && (renderTypeName.contains("cutout") || renderTypeName.contains("dissolve"));
        int lightEmission = renderTypeName.contains("eyes") || renderTypeName.contains("emissive") ? 15 : 0;
        int foilMode = renderTypeName.contains("glint") ? 1 : 0;
        boolean tinted = tintedColor != -1;
        int tintRgba8 = tinted ? argbToRgba8(tintedColor) : 0xFFFF_FFFF;
        Matrix4f textureTransform = Objects.requireNonNull(
                stateAccessor.mcvulkanrt$textureTransform(),
                "renderType.textureTransform"
        ).createMatrix();

        return Optional.of(new VanillaModelRenderStateAdapter.MaterialPass(
                texture.textureId(),
                tintRgba8,
                tinted,
                alphaCutout,
                translucent,
                lightEmission,
                foilMode,
                uvTransform(textureTransform)
        ));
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
