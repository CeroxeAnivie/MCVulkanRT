package top.ceroxe.mcvulkanrt.renderer.api;

import java.nio.ByteBuffer;
import java.util.Objects;

/** Immutable tightly packed RGBA8 texture generation. */
public final class TextureAsset {
    private final long id;
    private final int width;
    private final int height;
    private final ColorSpace colorSpace;
    private final AddressMode addressU;
    private final AddressMode addressV;
    private final Filter filter;
    private final byte[] rgba8;

    public TextureAsset(
            long id,
            int width,
            int height,
            ColorSpace colorSpace,
            AddressMode addressU,
            AddressMode addressV,
            Filter filter,
            byte[] rgba8
    ) {
        MaterialAsset.requireId(id, "id");
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("texture extent must be positive");
        }
        long requiredBytes = Math.multiplyExact(Math.multiplyExact((long) width, height), 4L);
        if (requiredBytes > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("texture exceeds Java array address space");
        }
        Objects.requireNonNull(rgba8, "rgba8");
        if (rgba8.length != (int) requiredBytes) {
            throw new IllegalArgumentException("RGBA8 byte count does not match texture extent");
        }
        this.id = id;
        this.width = width;
        this.height = height;
        this.colorSpace = Objects.requireNonNull(colorSpace, "colorSpace");
        this.addressU = Objects.requireNonNull(addressU, "addressU");
        this.addressV = Objects.requireNonNull(addressV, "addressV");
        this.filter = Objects.requireNonNull(filter, "filter");
        this.rgba8 = rgba8.clone();
    }

    public long id() { return id; }
    public int width() { return width; }
    public int height() { return height; }
    public ColorSpace colorSpace() { return colorSpace; }
    public AddressMode addressU() { return addressU; }
    public AddressMode addressV() { return addressV; }
    public Filter filter() { return filter; }
    public ByteBuffer rgba8() { return ByteBuffer.wrap(rgba8).asReadOnlyBuffer(); }

    public enum ColorSpace { LINEAR, SRGB }
    public enum AddressMode { REPEAT, CLAMP_TO_EDGE }
    public enum Filter { NEAREST, LINEAR }
}
