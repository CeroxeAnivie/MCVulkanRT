package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** Owns the opt-in vanilla compiled-mesh smoke aggregate. */
final class CompiledSectionMeshDiagnostics {
    private final Supplier<TerrainBridgeDiagnostics.WorkerSnapshot> workerSnapshot;
    private final IntSupplier inboxPending;
    private final AtomicLong windowStartNanos = new AtomicLong();
    private final AtomicLong sections = new AtomicLong();
    private final AtomicLong layers = new AtomicLong();
    private final AtomicLong vertices = new AtomicLong();
    private final AtomicLong indices = new AtomicLong();
    private final AtomicLong vertexBytes = new AtomicLong();
    private final AtomicLong indexBytes = new AtomicLong();

    CompiledSectionMeshDiagnostics(
            Supplier<TerrainBridgeDiagnostics.WorkerSnapshot> workerSnapshot,
            IntSupplier inboxPending
    ) {
        this.workerSnapshot = Objects.requireNonNull(workerSnapshot, "workerSnapshot");
        this.inboxPending = Objects.requireNonNull(inboxPending, "inboxPending");
    }

    void record(SectionPos sectionPos, SectionCompiler.Results results) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) return;
        long layerCount = 0L;
        long vertexCount = 0L;
        long indexCount = 0L;
        long vertexByteCount = 0L;
        long indexByteCount = 0L;
        String format = "none";
        for (Map.Entry<ChunkSectionLayer, MeshData> entry : results.renderedLayers.entrySet()) {
            MeshData mesh = entry.getValue();
            if (mesh == null) continue;
            MeshData.DrawState draw = mesh.drawState();
            layerCount++;
            vertexCount += draw.vertexCount();
            indexCount += draw.indexCount();
            vertexByteCount += mesh.vertexBuffer().remaining();
            if (mesh.indexBuffer() != null) indexByteCount += mesh.indexBuffer().remaining();
            format = entry.getKey() + ":stride=" + draw.format().getVertexSize()
                    + ",positionOffset=" + draw.format().getElement("Position").offset()
                    + ",topology=" + draw.primitiveTopology()
                    + ",indexType=" + draw.indexType();
        }
        if (layerCount == 0L) return;
        sections.incrementAndGet();
        layers.addAndGet(layerCount);
        vertices.addAndGet(vertexCount);
        indices.addAndGet(indexCount);
        vertexBytes.addAndGet(vertexByteCount);
        indexBytes.addAndGet(indexByteCount);

        long now = System.nanoTime();
        long started = windowStartNanos.get();
        if (started == 0L && !windowStartNanos.compareAndSet(0L, now)) {
            started = windowStartNanos.get();
        } else if (started == 0L) {
            started = now;
        }
        if (now - started < 1_000_000_000L || !windowStartNanos.compareAndSet(started, now)) return;

        TerrainBridgeDiagnostics.WorkerSnapshot worker = workerSnapshot.get();
        MCVulkanRT.LOGGER.info(
                "rt smoke aggregate: T={}ms, aggregate=vanillaCompiledMesh, windowMs={}, sections={}, layers={}, vertices={}, indices={}, vertexBytes={}, indexBytes={}, rtSnapshotsProduced={}, rtSnapshotsPublished={}, rtSnapshotsRejected={}, rtSnapshotFailures={}, rtSnapshotMicros={}, rtSnapshotPayloadBytes={}, rtSnapshotInboxPending={}, lastSection=({}, {}, {}), lastFormat={}",
                RtTakeoverTimeline.elapsedMillis(),
                (now - started) / 1_000_000L,
                sections.getAndSet(0L), layers.getAndSet(0L), vertices.getAndSet(0L), indices.getAndSet(0L),
                vertexBytes.getAndSet(0L), indexBytes.getAndSet(0L),
                worker.produced(), worker.published(), worker.rejected(), worker.failures(),
                worker.nanos() / 1_000L, worker.payloadBytes(), inboxPending.getAsInt(),
                sectionPos.x(), sectionPos.y(), sectionPos.z(), format
        );
    }

    void reset() {
        windowStartNanos.set(0L);
        sections.set(0L);
        layers.set(0L);
        vertices.set(0L);
        indices.set(0L);
        vertexBytes.set(0L);
        indexBytes.set(0L);
    }
}
