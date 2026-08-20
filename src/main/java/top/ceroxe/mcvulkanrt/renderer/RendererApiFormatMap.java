package top.ceroxe.mcvulkanrt.renderer;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.rt.renderer.api.TextureFormat;

/**
 * Exact texture-format intersection between captured semantics and RendererAPI 3.1.4.
 *
 * <p>This is intentionally an intersection, not a best-effort conversion table. Re-labeling a
 * normalized, integer, depth-stencil, or packed texture as a nearby format changes shader-visible
 * bits and would make a partial renderer look complete. Callers must reject formats outside this
 * table until the API can represent them exactly.</p>
 */
public final class RendererApiFormatMap {
    private static final Map<SemanticFormat, TextureFormat> EXACT_TEXTURE_FORMATS = exactTextureFormats();

    private RendererApiFormatMap() {
    }

    /**
     * Returns the RendererAPI representation only when every stored texel bit keeps its meaning.
     */
    public static Optional<TextureFormat> findExactTextureFormat(SemanticFormat format) {
        return Optional.ofNullable(EXACT_TEXTURE_FORMATS.get(Objects.requireNonNull(format, "format")));
    }

    /**
     * Requires one exact format mapping for an asset that is about to cross into RendererAPI.
     */
    public static TextureFormat requireExactTextureFormat(SemanticFormat format) {
        return findExactTextureFormat(format).orElseThrow(() -> new IllegalStateException(
                "RendererAPI 3.1.4 cannot represent captured texture format exactly: " + format));
    }

    /** Returns the fixed, immutable exact-format intersection for diagnostics and self-tests. */
    public static Map<SemanticFormat, TextureFormat> exactTextureFormats() {
        EnumMap<SemanticFormat, TextureFormat> result = new EnumMap<>(SemanticFormat.class);
        result.put(SemanticFormat.R8_UNORM, TextureFormat.R8_UNORM);
        result.put(SemanticFormat.RG8_UNORM, TextureFormat.RG8_UNORM);
        result.put(SemanticFormat.RGBA8_UNORM, TextureFormat.RGBA8_UNORM);
        result.put(SemanticFormat.R16_FLOAT, TextureFormat.R16_FLOAT);
        result.put(SemanticFormat.RG16_FLOAT, TextureFormat.RG16_FLOAT);
        result.put(SemanticFormat.RGBA16_FLOAT, TextureFormat.RGBA16_FLOAT);
        result.put(SemanticFormat.R32_FLOAT, TextureFormat.R32_FLOAT);
        result.put(SemanticFormat.RG32_FLOAT, TextureFormat.RG32_FLOAT);
        result.put(SemanticFormat.RGBA32_FLOAT, TextureFormat.RGBA32_FLOAT);
        result.put(SemanticFormat.D32_FLOAT, TextureFormat.D32_FLOAT);
        return Map.copyOf(result);
    }
}
