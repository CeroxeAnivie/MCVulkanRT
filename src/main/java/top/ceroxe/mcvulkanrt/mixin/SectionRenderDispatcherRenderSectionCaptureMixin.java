package top.ceroxe.mcvulkanrt.mixin;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.core.SectionPos;
import com.mojang.blaze3d.GpuFormat;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;
import top.ceroxe.mcvulkanrt.integration.capture.RtTerrainCaptureRuntime;
import top.ceroxe.mcvulkanrt.integration.capture.RtTerrainCaptureTransaction;
import top.ceroxe.mcvulkanrt.integration.capture.RtVertexLayout;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneRuntime;

/**
 * Thin probe at the last CPU-owned terrain boundary. It observes MeshData bytes before vanilla
 * closes/recycles the staging slice and never changes the upload result or render control flow.
 */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection")
abstract class SectionRenderDispatcherRenderSectionCaptureMixin {
    @Unique
    private final Map<CompiledSectionMesh, RtTerrainCaptureTransaction> mcvulkanrt$pendingCaptures =
            new IdentityHashMap<>();

    @Unique
    private boolean mcvulkanrt$sectionNodeAssigned;

    @Shadow
    public abstract long getSectionNode();

    @Inject(method = "reset", at = @At("HEAD"))
    private void mcvulkanrt$removeResetSection(CallbackInfo callback) {
        mcvulkanrt$discardAllPending();
        // RenderSection.setSectionNode() calls reset() before assigning its first real node. The
        // Java default value 0 is also a valid SectionPos, so value comparison cannot distinguish
        // initialization from an actual section at the world origin.
        if (!mcvulkanrt$sectionNodeAssigned) return;
        long retiredSectionNode = getSectionNode();
        mcvulkanrt$sectionNodeAssigned = false;
        RtTerrainCaptureRuntime.removeSection(retiredSectionNode);
        RtPersistentSceneRuntime.reconcileSection(retiredSectionNode, 0);
    }

    @Inject(method = "setSectionNode", at = @At("RETURN"))
    private void mcvulkanrt$markSectionNodeAssigned(long sectionNode, CallbackInfo callback) {
        mcvulkanrt$sectionNodeAssigned = true;
    }

    @Inject(method = "addSectionBuffersToUberBuffer", at = @At("HEAD"))
    private void mcvulkanrt$captureResolvedTerrain(
            ChunkSectionLayer layer,
            CompiledSectionMesh mesh,
            ByteBuffer vertexBuffer,
            ByteBuffer indexBuffer,
            CallbackInfoReturnable<Boolean> callback
    ) {
        if (layer != ChunkSectionLayer.SOLID && layer != ChunkSectionLayer.CUTOUT
                && layer != ChunkSectionLayer.TRANSLUCENT) return;
        if (mesh == null) return;
        SectionMesh.SectionDraw draw = mesh.getSectionDraw(layer);
        if (draw == null) return;
        // Camera-dependent translucent resort uploads contain only a replacement index buffer.
        // RT geometry is order-independent, so retain the original complete vertex/index capture
        // and do not manufacture an uncommittable pending transaction for each resort.
        if (vertexBuffer == null) return;
        RtTerrainCaptureTransaction transaction = mcvulkanrt$transaction(mesh);
        int stride = layer.vertexFormat().getVertexSize();
        int vertexBytes = vertexBuffer.remaining();
        if (stride <= 0 || vertexBytes % stride != 0) return;
        int indexBytes = indexBuffer == null ? 0 : draw.indexType().bytes;
        int indexCount = indexBuffer == null ? 0 : draw.indexCount();
        if (indexBuffer != null && indexBytes * indexCount != indexBuffer.remaining()) return;
        VertexFormat format = layer.vertexFormat();
        if (!isSupportedTerrainFormat(format)) {
            // The replay contract is format-specific. Capturing an unknown layout would create
            // an apparently valid IR that a downstream decoder could interpret incorrectly.
            RtTerrainCaptureRuntime.rejectExternalMetadata();
            return;
        }
        RtVertexLayout layout = new RtVertexLayout(
                stride,
                offset(format, "Position", 12),
                offset(format, "UV0", 8),
                offset(format, "Color", 4),
                offset(format, "UV2", 4),
                offset(format, "Normal", 4)
        );
        SectionPos section = SectionPos.of(getSectionNode());
        Matrix4f transform = new Matrix4f().translation(
                section.minBlockX(), section.minBlockY(), section.minBlockZ()
        );
        int captureLayer = mcvulkanrt$captureLayer(layer);
        RtMaterialBinding material = RtTerrainCaptureRuntime.materialBinding(captureLayer);
        var captureTransform = new top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrTransform(
                transform.get(new float[16]));
        int vertexCount = vertexBytes / stride;
        if (indexBuffer == null) {
            // Vanilla's null index buffer selects RenderSystem's shared sequential QUADS stream.
            // Materialize that exact stream while the CPU vertex bytes are still owned here.
            RtTerrainCaptureRuntime.stageSequentialQuads(
                    transaction, captureLayer, layout, vertexCount,
                    draw.hasCustomIndexBuffer() ? -1 : draw.indexCount(), material,
                    captureTransform, vertexBuffer);
        } else {
            RtTerrainCaptureRuntime.stageSection(
                    transaction, captureLayer, layout, vertexCount, indexBytes, indexCount,
                    material, captureTransform, vertexBuffer, indexBuffer);
        }
    }

    @Inject(method = "setSectionMesh", at = @At("RETURN"))
    private void mcvulkanrt$commitResolvedTerrain(
            SectionMesh sectionMesh,
            CallbackInfoReturnable<SectionMesh> callback
    ) {
        if (!(sectionMesh instanceof CompiledSectionMesh compiled)) return;
        int expectedLayers = 0;
        if (compiled.getSectionDraw(ChunkSectionLayer.SOLID) != null) expectedLayers |= 1;
        if (compiled.getSectionDraw(ChunkSectionLayer.CUTOUT) != null) expectedLayers |= 2;
        if (compiled.getSectionDraw(ChunkSectionLayer.TRANSLUCENT) != null) expectedLayers |= 4;
        RtTerrainCaptureTransaction transaction;
        synchronized (mcvulkanrt$pendingCaptures) {
            transaction = mcvulkanrt$pendingCaptures.remove(compiled);
        }
        boolean committed;
        if (transaction == null) {
            committed = expectedLayers == 0
                    ? RtTerrainCaptureRuntime.commitEmptySection(getSectionNode())
                    : RtTerrainCaptureRuntime.commitSectionTransaction(
                            RtTerrainCaptureRuntime.beginSectionTransaction(getSectionNode()),
                            expectedLayers);
        } else if (transaction.sectionNode() != getSectionNode()) {
            committed = RtTerrainCaptureRuntime.commitSectionTransaction(transaction, -1);
        } else {
            committed = RtTerrainCaptureRuntime.commitSectionTransaction(transaction, expectedLayers);
        }
        if (committed) {
            RtPersistentSceneRuntime.reconcileSection(getSectionNode(), expectedLayers);
        }
    }

    @Inject(method = "releaseSectionMesh", at = @At("HEAD"))
    private void mcvulkanrt$discardReleasedCandidate(SectionMesh sectionMesh, CallbackInfo callback) {
        if (!(sectionMesh instanceof CompiledSectionMesh compiled)) return;
        RtTerrainCaptureTransaction transaction;
        synchronized (mcvulkanrt$pendingCaptures) {
            transaction = mcvulkanrt$pendingCaptures.remove(compiled);
        }
        RtTerrainCaptureRuntime.discardSectionTransaction(transaction);
    }

    @Unique
    private RtTerrainCaptureTransaction mcvulkanrt$transaction(CompiledSectionMesh mesh) {
        synchronized (mcvulkanrt$pendingCaptures) {
            return mcvulkanrt$pendingCaptures.computeIfAbsent(
                    mesh, ignored -> RtTerrainCaptureRuntime.beginSectionTransaction(getSectionNode()));
        }
    }

    @Unique
    private void mcvulkanrt$discardAllPending() {
        synchronized (mcvulkanrt$pendingCaptures) {
            for (RtTerrainCaptureTransaction transaction : mcvulkanrt$pendingCaptures.values()) {
                RtTerrainCaptureRuntime.discardSectionTransaction(transaction);
            }
            mcvulkanrt$pendingCaptures.clear();
        }
    }

    private static int offset(VertexFormat format, String name, int bytes) {
        VertexFormatElement element = format.getElement(name);
        if (element == null) return -1;
        if (element.offset() + bytes > format.getVertexSize()) return -1;
        return element.offset();
    }

    private static boolean isSupportedTerrainFormat(VertexFormat format) {
        return matches(format, "Position", GpuFormat.RGB32_FLOAT)
                && matches(format, "Color", GpuFormat.RGBA8_UNORM)
                && matches(format, "UV0", GpuFormat.RG32_FLOAT)
                && matches(format, "UV2", GpuFormat.RG16_SINT);
    }

    private static boolean matches(VertexFormat format, String name, GpuFormat expected) {
        VertexFormatElement element = format.getElement(name);
        return element != null && element.format() == expected;
    }

    @Unique
    private static int mcvulkanrt$captureLayer(ChunkSectionLayer layer) {
        return switch (layer) {
            case SOLID -> RtTerrainCaptureRuntime.SOLID_LAYER;
            case CUTOUT -> RtTerrainCaptureRuntime.CUTOUT_LAYER;
            case TRANSLUCENT -> RtTerrainCaptureRuntime.TRANSLUCENT_LAYER;
        };
    }
}
