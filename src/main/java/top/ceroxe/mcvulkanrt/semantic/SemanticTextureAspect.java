package top.ceroxe.mcvulkanrt.semantic;

/** Exact aspect exposed by a captured texture view, including the source API's combined case. */
public enum SemanticTextureAspect {
    UNSPECIFIED,
    COLOR,
    DEPTH,
    STENCIL,
    DEPTH_STENCIL;

    public static SemanticTextureAspect fromFormatAspect(SemanticFormat.Aspect aspect) {
        return switch (aspect) {
            case COLOR -> COLOR;
            case DEPTH -> DEPTH;
            case STENCIL -> STENCIL;
            case DEPTH_STENCIL -> DEPTH_STENCIL;
        };
    }
}
