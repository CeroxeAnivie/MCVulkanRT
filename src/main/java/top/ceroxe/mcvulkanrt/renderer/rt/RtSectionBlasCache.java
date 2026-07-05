package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.vulkan.VkDevice;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Renderer section mesh 到 Vulkan BLAS 的第一层生产缓存。
 *
 * <p>这个缓存只持有已经 build 完成的 BLAS storage。vertex/index upload buffer 和 scratch
 * buffer 都是构建过程临时资源，会在同步提交完成后立即释放；这样可以先把 section
 * lifecycle 和 GPU AS lifecycle 对齐，后续再引入更复杂的异步 build queue。</p>
 */
final class RtSectionBlasCache implements AutoCloseable {
    private final VkDevice device;
    private final long allocator;
    private final RtCommandContext commandContext;
    private final int scratchAlignmentBytes;
    private final Map<SectionKey, RtAccelerationStructure> sections = new HashMap<>();
    private final Map<SectionKey, Integer> sectionTriangleCounts = new HashMap<>();
    private long appliedBatches;
    private long builtSections;
    private long removedSections;
    private long emptyMeshes;
    private long fullResyncClears;
    private long cachedTriangles;
    private long totalTrianglesBuilt;
    private boolean closed;

    RtSectionBlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes
    ) {
        this.device = Objects.requireNonNull(device, "device");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        this.allocator = allocator;
        this.commandContext = Objects.requireNonNull(commandContext, "commandContext");
        if (scratchAlignmentBytes <= 0) {
            throw new IllegalArgumentException("scratchAlignmentBytes must be positive");
        }
        this.scratchAlignmentBytes = scratchAlignmentBytes;
    }

    synchronized void apply(
            Collection<SectionTriangleMesh> builtMeshes,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        Objects.requireNonNull(builtMeshes, "builtMeshes");
        Objects.requireNonNull(removedSectionKeys, "removedSectionKeys");
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }

        if (fullResyncRequested) {
            closeAllSections();
            sections.clear();
            sectionTriangleCounts.clear();
            cachedTriangles = 0L;
            fullResyncClears++;
        } else {
            removeSections(removedSectionKeys);
        }

        for (SectionTriangleMesh mesh : builtMeshes) {
            replaceSection(mesh);
        }

        if (fullResyncRequested || !builtMeshes.isEmpty() || !removedSectionKeys.isEmpty()) {
            appliedBatches++;
        }
    }

    synchronized String summary(String name) {
        return name
                + "{cachedSections=" + sections.size()
                + ", appliedBatches=" + appliedBatches
                + ", builtSections=" + builtSections
                + ", removedSections=" + removedSections
                + ", emptyMeshes=" + emptyMeshes
                + ", cachedTriangles=" + cachedTriangles
                + ", totalTrianglesBuilt=" + totalTrianglesBuilt
                + ", fullResyncClears=" + fullResyncClears
                + "}";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        closeAllSections();
        sections.clear();
        sectionTriangleCounts.clear();
        cachedTriangles = 0L;
    }

    private void replaceSection(SectionTriangleMesh mesh) {
        Objects.requireNonNull(mesh, "mesh");
        if (mesh.triangleCount() == 0) {
            emptyMeshes++;
            removeSection(mesh.key());
            return;
        }

        RtAccelerationStructure blas = RtAccelerationStructure.buildSectionBlas(
                device,
                allocator,
                commandContext,
                scratchAlignmentBytes,
                mesh
        );
        SectionKey key = mesh.key();
        RtAccelerationStructure previous = sections.get(key);
        Integer previousTriangles = sectionTriangleCounts.get(key);
        if (previous != null) {
            try {
                previous.close();
            } catch (RuntimeException ex) {
                blas.close();
                throw ex;
            }
        }

        sections.put(key, blas);
        sectionTriangleCounts.put(key, mesh.triangleCount());
        builtSections++;
        cachedTriangles += mesh.triangleCount();
        if (previousTriangles != null) {
            cachedTriangles -= previousTriangles;
        }
        totalTrianglesBuilt += mesh.triangleCount();
    }

    private void removeSections(Set<SectionKey> removedSectionKeys) {
        for (SectionKey key : removedSectionKeys) {
            removeSection(key);
        }
    }

    private void removeSection(SectionKey key) {
        RtAccelerationStructure removed = sections.remove(key);
        if (removed != null) {
            removed.close();
            Integer triangles = sectionTriangleCounts.remove(key);
            if (triangles != null) {
                cachedTriangles -= triangles;
            }
            removedSections++;
        }
    }

    private void closeAllSections() {
        RuntimeException failure = null;
        for (Map.Entry<SectionKey, RtAccelerationStructure> entry : sections.entrySet()) {
            try {
                entry.getValue().close();
            } catch (RuntimeException ex) {
                RuntimeException wrapped = new IllegalStateException("failed to close section BLAS: " + entry.getKey(), ex);
                if (failure == null) {
                    failure = wrapped;
                } else {
                    failure.addSuppressed(wrapped);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
