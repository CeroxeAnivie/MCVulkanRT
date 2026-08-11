package top.ceroxe.mcvulkanrt.integration.capture;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/**
 * One resolved terrain section whose byte ownership ends at this immutable IR boundary.
 *
 * <p>The normal constructor freezes the producer buffers and derives the content fingerprint from
 * the frozen bytes. The capture runtime has a package-private trusted path because it already
 * hashes the same synchronous staging views before deciding whether a copy is necessary. That
 * keeps the producer bytes single-pass while downstream consumers can validate revisions without
 * rescanning a complete resident scene.</p>
 */
public final class RtRenderIrSection {
    public static final int MAX_SECTION_BYTES = 16 * 1024 * 1024;

    private final long sectionKey;
    private final long geometryRevision;
    private final int layerId;
    private final long materialRevision;
    private final int vertexStride;
    private final int vertexCount;
    private final int indexElementBytes;
    private final int indexCount;
    private final ByteBuffer vertexBytes;
    private final ByteBuffer indexBytes;
    private final RtVertexLayout vertexLayout;
    private final RtMaterialBinding material;
    private final RtRasterSemantic rasterSemantic;
    private final RtRenderIrTransform transform;
    private final long contentFingerprint;

    public RtRenderIrSection(
            long sectionKey,
            long geometryRevision,
            int layerId,
            long materialRevision,
            int vertexStride,
            int vertexCount,
            int indexElementBytes,
            int indexCount,
            ByteBuffer vertexBytes,
            ByteBuffer indexBytes,
            RtVertexLayout vertexLayout,
            RtMaterialBinding material,
            RtRasterSemantic rasterSemantic,
            RtRenderIrTransform transform
    ) {
        this(
                sectionKey, geometryRevision, layerId, materialRevision, vertexStride, vertexCount,
                indexElementBytes, indexCount, vertexBytes, indexBytes, vertexLayout, material,
                rasterSemantic, transform, false, 0L, false
        );
    }

    public RtRenderIrSection(
            long sectionKey,
            long geometryRevision,
            int layerId,
            long materialRevision,
            int vertexStride,
            int vertexCount,
            int indexElementBytes,
            int indexCount,
            ByteBuffer vertexBytes,
            ByteBuffer indexBytes
    ) {
        this(
                sectionKey, geometryRevision, layerId, materialRevision, vertexStride, vertexCount,
                indexElementBytes, indexCount, vertexBytes, indexBytes,
                new RtVertexLayout(vertexStride, vertexStride >= 12 ? 0 : -1,
                        -1, -1, -1, -1),
                new RtMaterialBinding(layerId + 1L, layerId + 1L,
                        layerId == 1 ? 1 : layerId == 2 ? 2 : 0,
                        layerId == 1 ? 0.5F : 0.0F),
                layerId == 1 ? RtRasterSemantic.CUTOUT
                        : layerId == 2 ? RtRasterSemantic.TRANSLUCENT
                        : RtRasterSemantic.OPAQUE,
                RtRenderIrTransform.identity()
        );
    }

    static RtRenderIrSection fromCaptured(
            long sectionKey,
            long geometryRevision,
            int layerId,
            long materialRevision,
            int vertexStride,
            int vertexCount,
            int indexElementBytes,
            int indexCount,
            ByteBuffer vertexBytes,
            ByteBuffer indexBytes,
            RtVertexLayout vertexLayout,
            RtMaterialBinding material,
            RtRasterSemantic rasterSemantic,
            RtRenderIrTransform transform,
            long contentFingerprint
    ) {
        return new RtRenderIrSection(
                sectionKey, geometryRevision, layerId, materialRevision, vertexStride, vertexCount,
                indexElementBytes, indexCount, vertexBytes, indexBytes, vertexLayout, material,
                rasterSemantic, transform, true, contentFingerprint, false
        );
    }

    /**
     * Publishes a staged section with its final lifecycle revision without copying the already
     * frozen producer bytes. The staged object is immutable and owned by the capture transaction,
     * so retaining its direct storage is the only ownership-preserving operation here.
     */
    RtRenderIrSection withGeometryRevision(long revision) {
        if (revision <= 0L) {
            throw new IllegalArgumentException("geometry revision must be positive");
        }
        return new RtRenderIrSection(
                sectionKey, revision, layerId, materialRevision, vertexStride, vertexCount,
                indexElementBytes, indexCount, vertexBytes, indexBytes, vertexLayout, material,
                rasterSemantic, transform, true, contentFingerprint, true
        );
    }

    private RtRenderIrSection(
            long sectionKey,
            long geometryRevision,
            int layerId,
            long materialRevision,
            int vertexStride,
            int vertexCount,
            int indexElementBytes,
            int indexCount,
            ByteBuffer vertexBytes,
            ByteBuffer indexBytes,
            RtVertexLayout vertexLayout,
            RtMaterialBinding material,
            RtRasterSemantic rasterSemantic,
            RtRenderIrTransform transform,
            boolean trustedFingerprint,
            long suppliedFingerprint,
            boolean retainFrozenBytes
    ) {
        if (sectionKey == 0L) {
            throw new IllegalArgumentException("sectionKey must be stable and non-zero");
        }
        if (geometryRevision < 0L || materialRevision < 0L) {
            throw new IllegalArgumentException("revisions must be non-negative");
        }
        if (vertexStride <= 0 || vertexCount < 0 || indexCount < 0) {
            throw new IllegalArgumentException("vertex and index counts must be non-negative");
        }
        if (indexElementBytes != 0 && indexElementBytes != 2 && indexElementBytes != 4) {
            throw new IllegalArgumentException("indexElementBytes must be 0, 2, or 4");
        }
        vertexLayout = Objects.requireNonNull(vertexLayout, "vertexLayout");
        material = Objects.requireNonNull(material, "material");
        rasterSemantic = Objects.requireNonNull(rasterSemantic, "rasterSemantic");
        transform = Objects.requireNonNull(transform, "transform");
        if (vertexLayout.stride() != vertexStride) {
            throw new IllegalArgumentException("vertex layout stride does not match draw stride");
        }
        ByteBuffer vertexSource = source(vertexBytes, "vertexBytes");
        ByteBuffer indexSource = source(indexBytes, "indexBytes");
        long expectedVertexBytes = Math.multiplyExact((long) vertexStride, vertexCount);
        long expectedIndexBytes = Math.multiplyExact((long) indexElementBytes, indexCount);
        if (expectedVertexBytes != vertexSource.remaining()
                || expectedIndexBytes != indexSource.remaining()) {
            throw new IllegalArgumentException(
                    "buffer length does not match draw metadata: vertices=" + vertexSource.remaining()
                            + " expected=" + expectedVertexBytes
                            + " indices=" + indexSource.remaining()
                            + " expected=" + expectedIndexBytes);
        }
        if (Math.addExact(expectedVertexBytes, expectedIndexBytes) > MAX_SECTION_BYTES) {
            throw new IllegalArgumentException("section exceeds bounded IR memory limit");
        }

        this.sectionKey = sectionKey;
        this.geometryRevision = geometryRevision;
        this.layerId = layerId;
        this.materialRevision = materialRevision;
        this.vertexStride = vertexStride;
        this.vertexCount = vertexCount;
        this.indexElementBytes = indexElementBytes;
        this.indexCount = indexCount;
        this.vertexLayout = vertexLayout;
        this.material = material;
        this.rasterSemantic = rasterSemantic;
        this.transform = transform;
        // Validate shape before allocating. This prevents malformed metadata from first consuming
        // a large direct buffer and only then being rejected.
        this.vertexBytes = retainFrozenBytes ? retainFrozen(vertexSource) : freeze(vertexSource);
        this.indexBytes = retainFrozenBytes ? retainFrozen(indexSource) : freeze(indexSource);
        this.contentFingerprint = trustedFingerprint
                ? suppliedFingerprint
                : fingerprintContent(
                        layerId, materialRevision, vertexLayout, vertexCount, indexElementBytes,
                        indexCount, material, rasterSemantic,
                        this.vertexBytes, this.indexBytes);
    }

    static long fingerprintContent(
            int layerId,
            long materialRevision,
            RtVertexLayout layout,
            int vertexCount,
            int indexElementBytes,
            int indexCount,
            RtMaterialBinding material,
            RtRasterSemantic rasterSemantic,
            ByteBuffer vertices,
            ByteBuffer indices
    ) {
        Objects.requireNonNull(layout, "layout");
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(rasterSemantic, "rasterSemantic");
        ByteBuffer vertexView = source(vertices, "vertices");
        ByteBuffer indexView = source(indices, "indices");
        long hash = 0xCBF2_9CE4_8422_2325L;
        hash = mix(hash, layerId);
        hash = mix(hash, materialRevision);
        hash = mix(hash, layout.stride());
        hash = mix(hash, layout.positionOffset());
        hash = mix(hash, layout.uvOffset());
        hash = mix(hash, layout.colorOffset());
        hash = mix(hash, layout.lightOffset());
        hash = mix(hash, layout.normalOffset());
        hash = mix(hash, vertexCount);
        hash = mix(hash, indexElementBytes);
        hash = mix(hash, indexCount);
        hash = mix(hash, material.materialId());
        hash = mix(hash, material.textureId());
        hash = mix(hash, material.blendMode());
        hash = mix(hash, Float.floatToRawIntBits(material.alphaCutoff()));
        hash = mix(hash, rasterSemantic.ordinal());
        hash = mix(hash, vertexView.order() == ByteOrder.LITTLE_ENDIAN ? 1L : 0L);
        hash = mix(hash, indexView.order() == ByteOrder.LITTLE_ENDIAN ? 1L : 0L);
        hash = mixBytes(hash, vertexView);
        return mixBytes(hash, indexView);
    }

    public long sectionKey() {
        return sectionKey;
    }

    public long geometryRevision() {
        return geometryRevision;
    }

    public int layerId() {
        return layerId;
    }

    public long materialRevision() {
        return materialRevision;
    }

    public int vertexStride() {
        return vertexStride;
    }

    public int vertexCount() {
        return vertexCount;
    }

    public int indexElementBytes() {
        return indexElementBytes;
    }

    public int indexCount() {
        return indexCount;
    }

    public ByteBuffer vertexBytes() {
        return RtRenderIr.readOnlyDuplicate(vertexBytes);
    }

    public ByteBuffer indexBytes() {
        return RtRenderIr.readOnlyDuplicate(indexBytes);
    }

    public RtVertexLayout vertexLayout() {
        return vertexLayout;
    }

    public RtMaterialBinding material() {
        return material;
    }

    public RtRasterSemantic rasterSemantic() {
        return rasterSemantic;
    }

    public RtRenderIrTransform transform() {
        return transform;
    }

    public long contentFingerprint() {
        return contentFingerprint;
    }

    public int totalBytes() {
        return Math.addExact(vertexBytes.remaining(), indexBytes.remaining());
    }

    /** Exact collision fallback for a distinct object that claims an already-owned revision. */
    public boolean sameContent(RtRenderIrSection other) {
        if (other == null) return false;
        return layerId == other.layerId
                && materialRevision == other.materialRevision
                && vertexStride == other.vertexStride
                && vertexCount == other.vertexCount
                && indexElementBytes == other.indexElementBytes
                && indexCount == other.indexCount
                && vertexLayout.equals(other.vertexLayout)
                && material.equals(other.material)
                && rasterSemantic == other.rasterSemantic
                && sameBytes(vertexBytes, other.vertexBytes)
                && sameBytes(indexBytes, other.indexBytes);
    }

    private static ByteBuffer source(ByteBuffer input, String name) {
        return Objects.requireNonNull(input, name).asReadOnlyBuffer().order(input.order());
    }

    private static ByteBuffer freeze(ByteBuffer input) {
        ByteBuffer copy = ByteBuffer.allocateDirect(input.remaining()).order(input.order());
        copy.put(input).flip();
        return copy.asReadOnlyBuffer().order(copy.order());
    }

    private static ByteBuffer retainFrozen(ByteBuffer input) {
        return input.asReadOnlyBuffer().order(input.order());
    }

    private static boolean sameBytes(ByteBuffer left, ByteBuffer right) {
        if (left.order() != right.order() || left.remaining() != right.remaining()) return false;
        return left.asReadOnlyBuffer().mismatch(right.asReadOnlyBuffer()) == -1;
    }

    private static long mixBytes(long hash, ByteBuffer source) {
        for (int index = source.position(); index < source.limit(); index++) {
            hash ^= Byte.toUnsignedInt(source.get(index));
            hash *= 0x1000_0000_01B3L;
        }
        return hash;
    }

    private static long mix(long hash, long value) {
        hash ^= value;
        return hash * 0x1000_0000_01B3L;
    }
}
