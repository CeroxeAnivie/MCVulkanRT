package top.ceroxe.mcvulkanrt.integration.scene;

import java.nio.ByteBuffer;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;
import top.ceroxe.mcvulkanrt.integration.capture.RtRasterSemantic;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection;
import top.ceroxe.mcvulkanrt.integration.capture.RtVertexLayout;

/**
 * Immutable backend-neutral mesh resource. It owns resolved bytes, not Minecraft objects, and is
 * persistent across frame submissions until the same geometry identity advances its revision.
 */
public final class RtPersistentMesh {
    private final long identity;
    private final long revision;
    private final int layerId;
    private final int vertexStride;
    private final int vertexCount;
    private final int indexElementBytes;
    private final int indexCount;
    private final ByteBuffer vertexBytes;
    private final ByteBuffer indexBytes;
    private final RtVertexLayout vertexLayout;
    private final RtMaterialBinding material;
    private final RtRasterSemantic rasterSemantic;
    private final long fingerprint;
    private final RtRenderIrSection sourceSection;

    private RtPersistentMesh(
            long identity,
            long revision,
            int layerId,
            int vertexStride,
            int vertexCount,
            int indexElementBytes,
            int indexCount,
            ByteBuffer vertexBytes,
            ByteBuffer indexBytes,
            RtVertexLayout vertexLayout,
            RtMaterialBinding material,
            RtRasterSemantic rasterSemantic,
            long fingerprint,
            RtRenderIrSection sourceSection
    ) {
        if (identity == 0L) throw new IllegalArgumentException("mesh identity must be non-zero");
        if (revision <= 0L) throw new IllegalArgumentException("mesh revision must be positive");
        if (layerId < 0 || vertexStride <= 0 || vertexCount < 0 || indexCount < 0) {
            throw new IllegalArgumentException("mesh metadata is outside its bounded range");
        }
        if (indexElementBytes != 0 && indexElementBytes != 2 && indexElementBytes != 4) {
            throw new IllegalArgumentException("indexElementBytes must be 0, 2, or 4");
        }
        this.vertexLayout = Objects.requireNonNull(vertexLayout, "vertexLayout");
        this.material = Objects.requireNonNull(material, "material");
        this.rasterSemantic = Objects.requireNonNull(rasterSemantic, "rasterSemantic");
        this.sourceSection = Objects.requireNonNull(sourceSection, "sourceSection");
        if (vertexLayout.stride() != vertexStride) {
            throw new IllegalArgumentException("mesh layout stride diverges from metadata");
        }
        ByteBuffer vertices = source(vertexBytes, "vertexBytes");
        ByteBuffer indices = source(indexBytes, "indexBytes");
        long expectedVertices = Math.multiplyExact((long) vertexStride, vertexCount);
        long expectedIndices = Math.multiplyExact((long) indexElementBytes, indexCount);
        if (vertices.remaining() != expectedVertices || indices.remaining() != expectedIndices) {
            throw new IllegalArgumentException("mesh byte lengths diverge from metadata");
        }
        if (Math.addExact(expectedVertices, expectedIndices)
                > RtRenderIrSection.MAX_SECTION_BYTES) {
            throw new IllegalArgumentException("mesh exceeds bounded byte limit");
        }
        this.identity = identity;
        this.revision = revision;
        this.layerId = layerId;
        this.vertexStride = vertexStride;
        this.vertexCount = vertexCount;
        this.indexElementBytes = indexElementBytes;
        this.indexCount = indexCount;
        // RtPersistentMesh is constructed only from RtRenderIrSection.  That type has already
        // copied producer bytes into immutable direct storage, so copying again here would
        // double the persistent scene's resident memory without strengthening the ownership
        // boundary.  Retain a read-only duplicate of the frozen IR storage instead.
        this.vertexBytes = retainFrozen(vertices);
        this.indexBytes = retainFrozen(indices);
        this.fingerprint = fingerprint;
    }

    static RtPersistentMesh fromSection(RtRenderIrSection section) {
        Objects.requireNonNull(section, "section");
        return fromSection(section, section.contentFingerprint());
    }

    static RtPersistentMesh fromSection(RtRenderIrSection section, long fingerprint) {
        Objects.requireNonNull(section, "section");
        return new RtPersistentMesh(
                section.sectionKey(), section.geometryRevision(), section.layerId(),
                section.vertexStride(), section.vertexCount(), section.indexElementBytes(),
                section.indexCount(), section.vertexBytes(), section.indexBytes(),
                section.vertexLayout(), section.material(), section.rasterSemantic(),
                fingerprint, section
        );
    }

    static long fingerprintOf(RtRenderIrSection section) {
        return Objects.requireNonNull(section, "section").contentFingerprint();
    }

    public long identity() {
        return identity;
    }

    public long revision() {
        return revision;
    }

    public int layerId() {
        return layerId;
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
        return vertexBytes.asReadOnlyBuffer().order(vertexBytes.order());
    }

    public ByteBuffer indexBytes() {
        return indexBytes.asReadOnlyBuffer().order(indexBytes.order());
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

    public long fingerprint() {
        return fingerprint;
    }

    boolean retainsSource(RtRenderIrSection section) {
        return sourceSection == section;
    }

    boolean sameContent(RtRenderIrSection section) {
        return sourceSection.sameContent(section);
    }

    public int totalBytes() {
        return Math.addExact(vertexBytes.remaining(), indexBytes.remaining());
    }

    private static ByteBuffer source(ByteBuffer input, String name) {
        return Objects.requireNonNull(input, name).asReadOnlyBuffer().order(input.order());
    }

    private static ByteBuffer retainFrozen(ByteBuffer input) {
        return input.asReadOnlyBuffer().order(input.order());
    }

}
