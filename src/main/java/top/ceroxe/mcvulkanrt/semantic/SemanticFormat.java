package top.ceroxe.mcvulkanrt.semantic;

/**
 * API-neutral storage formats used by textures and vertex attributes.
 *
 * <p>The names deliberately follow standard GPU format notation. Keeping the
 * exact component encoding here prevents a translator from silently reducing
 * integer, normalized, floating-point, depth, or stencil data to a color-only
 * approximation.</p>
 */
public enum SemanticFormat {
    R8_UNORM(ComponentEncoding.UNORM, 8, 1, Aspect.COLOR),
    R8_SNORM(ComponentEncoding.SNORM, 8, 1, Aspect.COLOR),
    RG8_UNORM(ComponentEncoding.UNORM, 8, 2, Aspect.COLOR),
    RG8_SNORM(ComponentEncoding.SNORM, 8, 2, Aspect.COLOR),
    RGB8_UNORM(ComponentEncoding.UNORM, 8, 3, Aspect.COLOR),
    RGB8_SNORM(ComponentEncoding.SNORM, 8, 3, Aspect.COLOR),
    RGBA8_UNORM(ComponentEncoding.UNORM, 8, 4, Aspect.COLOR),
    RGBA8_SNORM(ComponentEncoding.SNORM, 8, 4, Aspect.COLOR),
    R16_UNORM(ComponentEncoding.UNORM, 16, 1, Aspect.COLOR),
    R16_SNORM(ComponentEncoding.SNORM, 16, 1, Aspect.COLOR),
    RG16_UNORM(ComponentEncoding.UNORM, 16, 2, Aspect.COLOR),
    RG16_SNORM(ComponentEncoding.SNORM, 16, 2, Aspect.COLOR),
    RGB16_UNORM(ComponentEncoding.UNORM, 16, 3, Aspect.COLOR),
    RGB16_SNORM(ComponentEncoding.SNORM, 16, 3, Aspect.COLOR),
    RGBA16_UNORM(ComponentEncoding.UNORM, 16, 4, Aspect.COLOR),
    RGBA16_SNORM(ComponentEncoding.SNORM, 16, 4, Aspect.COLOR),
    R8_UINT(ComponentEncoding.UINT, 8, 1, Aspect.COLOR),
    R8_SINT(ComponentEncoding.SINT, 8, 1, Aspect.COLOR),
    RG8_UINT(ComponentEncoding.UINT, 8, 2, Aspect.COLOR),
    RG8_SINT(ComponentEncoding.SINT, 8, 2, Aspect.COLOR),
    RGB8_UINT(ComponentEncoding.UINT, 8, 3, Aspect.COLOR),
    RGB8_SINT(ComponentEncoding.SINT, 8, 3, Aspect.COLOR),
    RGBA8_UINT(ComponentEncoding.UINT, 8, 4, Aspect.COLOR),
    RGBA8_SINT(ComponentEncoding.SINT, 8, 4, Aspect.COLOR),
    R16_UINT(ComponentEncoding.UINT, 16, 1, Aspect.COLOR),
    R16_SINT(ComponentEncoding.SINT, 16, 1, Aspect.COLOR),
    RG16_UINT(ComponentEncoding.UINT, 16, 2, Aspect.COLOR),
    RG16_SINT(ComponentEncoding.SINT, 16, 2, Aspect.COLOR),
    RGB16_UINT(ComponentEncoding.UINT, 16, 3, Aspect.COLOR),
    RGB16_SINT(ComponentEncoding.SINT, 16, 3, Aspect.COLOR),
    RGBA16_UINT(ComponentEncoding.UINT, 16, 4, Aspect.COLOR),
    RGBA16_SINT(ComponentEncoding.SINT, 16, 4, Aspect.COLOR),
    R32_UINT(ComponentEncoding.UINT, 32, 1, Aspect.COLOR),
    R32_SINT(ComponentEncoding.SINT, 32, 1, Aspect.COLOR),
    RG32_UINT(ComponentEncoding.UINT, 32, 2, Aspect.COLOR),
    RG32_SINT(ComponentEncoding.SINT, 32, 2, Aspect.COLOR),
    RGB32_UINT(ComponentEncoding.UINT, 32, 3, Aspect.COLOR),
    RGB32_SINT(ComponentEncoding.SINT, 32, 3, Aspect.COLOR),
    RGBA32_UINT(ComponentEncoding.UINT, 32, 4, Aspect.COLOR),
    RGBA32_SINT(ComponentEncoding.SINT, 32, 4, Aspect.COLOR),
    R16_FLOAT(ComponentEncoding.FLOAT, 16, 1, Aspect.COLOR),
    RG16_FLOAT(ComponentEncoding.FLOAT, 16, 2, Aspect.COLOR),
    RGB16_FLOAT(ComponentEncoding.FLOAT, 16, 3, Aspect.COLOR),
    RGBA16_FLOAT(ComponentEncoding.FLOAT, 16, 4, Aspect.COLOR),
    R32_FLOAT(ComponentEncoding.FLOAT, 32, 1, Aspect.COLOR),
    RG32_FLOAT(ComponentEncoding.FLOAT, 32, 2, Aspect.COLOR),
    RGB32_FLOAT(ComponentEncoding.FLOAT, 32, 3, Aspect.COLOR),
    RGBA32_FLOAT(ComponentEncoding.FLOAT, 32, 4, Aspect.COLOR),
    RGB10A2_UNORM(ComponentEncoding.PACKED, 32, 1, Aspect.COLOR),
    RGB10A2_UINT(ComponentEncoding.PACKED, 32, 1, Aspect.COLOR),
    RG11B10_FLOAT(ComponentEncoding.PACKED, 32, 1, Aspect.COLOR),
    D32_FLOAT(ComponentEncoding.PACKED, 32, 1, Aspect.DEPTH),
    D32_FLOAT_S8_UINT(ComponentEncoding.PACKED, 64, 1, Aspect.DEPTH_STENCIL),
    D24_UNORM_S8_UINT(ComponentEncoding.PACKED, 32, 1, Aspect.DEPTH_STENCIL),
    D16_UNORM(ComponentEncoding.PACKED, 16, 1, Aspect.DEPTH),
    S8_UINT(ComponentEncoding.PACKED, 8, 1, Aspect.STENCIL);

    private final ComponentEncoding encoding;
    private final int componentBits;
    private final int componentCount;
    private final Aspect aspect;

    SemanticFormat(ComponentEncoding encoding, int componentBits, int componentCount, Aspect aspect) {
        this.encoding = encoding;
        this.componentBits = componentBits;
        this.componentCount = componentCount;
        this.aspect = aspect;
    }

    public ComponentEncoding encoding() {
        return encoding;
    }

    public int componentBits() {
        return componentBits;
    }

    public int componentCount() {
        return componentCount;
    }

    public int byteSize() {
        return Math.multiplyExact(componentBits / Byte.SIZE, componentCount);
    }

    public int byteAlignment() {
        return componentBits / Byte.SIZE;
    }

    public Aspect aspect() {
        return aspect;
    }

    public enum ComponentEncoding {
        UNORM,
        SNORM,
        UINT,
        SINT,
        FLOAT,
        PACKED
    }

    public enum Aspect {
        COLOR,
        DEPTH,
        STENCIL,
        DEPTH_STENCIL
    }
}
