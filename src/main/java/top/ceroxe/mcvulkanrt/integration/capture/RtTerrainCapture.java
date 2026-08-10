package top.ceroxe.mcvulkanrt.integration.capture;

import java.nio.ByteBuffer;

/**
 * CPU-side capture entry point. It accepts only already-resolved bytes and draw metadata; it never
 * reads World, Chunk, BlockState, GPU buffers, or a live RenderSection identity.
 */
public final class RtTerrainCapture {
    private RtTerrainCapture() {
    }

    public static RtRenderIrSection captureSection(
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
        return new RtRenderIrSection(
                sectionKey,
                geometryRevision,
                layerId,
                materialRevision,
                vertexStride,
                vertexCount,
                indexElementBytes,
                indexCount,
                vertexBytes,
                indexBytes
        );
    }

    public static RtRenderIrSection captureSection(
            long sectionKey,
            long geometryRevision,
            int layerId,
            long materialRevision,
            RtVertexLayout vertexLayout,
            int vertexCount,
            int indexElementBytes,
            int indexCount,
            RtMaterialBinding material,
            RtRasterSemantic rasterSemantic,
            RtRenderIrTransform transform,
            ByteBuffer vertexBytes,
            ByteBuffer indexBytes
    ) {
        return new RtRenderIrSection(
                sectionKey, geometryRevision, layerId, materialRevision, vertexLayout.stride(),
                vertexCount, indexElementBytes, indexCount, vertexBytes, indexBytes, vertexLayout,
                material, rasterSemantic, transform
        );
    }

    /**
     * Capture-runtime path for a digest already computed from the synchronous producer views.
     * Package visibility prevents arbitrary downstream callers from asserting an unverified
     * fingerprint while avoiding a second full byte scan after the immutable copy is made.
     */
    static RtRenderIrSection captureSection(
            long sectionKey,
            long geometryRevision,
            int layerId,
            long materialRevision,
            RtVertexLayout vertexLayout,
            int vertexCount,
            int indexElementBytes,
            int indexCount,
            RtMaterialBinding material,
            RtRasterSemantic rasterSemantic,
            RtRenderIrTransform transform,
            long contentFingerprint,
            ByteBuffer vertexBytes,
            ByteBuffer indexBytes
    ) {
        return RtRenderIrSection.fromCaptured(
                sectionKey, geometryRevision, layerId, materialRevision, vertexLayout.stride(),
                vertexCount, indexElementBytes, indexCount, vertexBytes, indexBytes, vertexLayout,
                material, rasterSemantic, transform, contentFingerprint
        );
    }
}
