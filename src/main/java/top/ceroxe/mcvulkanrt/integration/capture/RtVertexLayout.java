package top.ceroxe.mcvulkanrt.integration.capture;

/** Resolved byte layout needed by both the vanilla replay and RT translators. */
public record RtVertexLayout(
        int stride,
        int positionOffset,
        int uvOffset,
        int colorOffset,
        int lightOffset,
        int normalOffset
) {
    public RtVertexLayout {
        if (stride <= 0 || stride % 4 != 0) {
            throw new IllegalArgumentException("vertex stride must be a positive multiple of four");
        }
        validateOffset(positionOffset, stride, 12, "positionOffset");
        validateOffset(uvOffset, stride, 8, "uvOffset");
        validateOffset(colorOffset, stride, 4, "colorOffset");
        validateOffset(lightOffset, stride, 4, "lightOffset");
        validateOffset(normalOffset, stride, 4, "normalOffset");
    }

    private static void validateOffset(int offset, int stride, int bytes, String name) {
        if (offset != -1 && (offset < 0 || offset + bytes > stride)) {
            throw new IllegalArgumentException(name + " is outside the vertex stride");
        }
    }
}
