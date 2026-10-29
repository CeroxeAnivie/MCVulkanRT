package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import org.lwjgl.opengl.*;
import org.lwjgl.system.MemoryStack;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;
import static org.lwjgl.opengl.EXTMemoryObject.*;
import static org.lwjgl.opengl.EXTSemaphore.*;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL32.*;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;

/** External-image copies stay on the GPU. A fence retires each exclusive producer lease. */
public final class GpuFrameCopy implements AutoCloseable {
    private final Map<Long, Imported> imports = new HashMap<>();
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private int semaphore;
    private final byte[] deviceUuid;
    private final Map<Long, QueuedSync> queuedSync = new HashMap<>();
    private int width, height;

    public static boolean supported() {
        var caps = GL.getCapabilities();
        return (caps.OpenGL45 || (caps.GL_ARB_direct_state_access && caps.GL_ARB_copy_image))
                && caps.GL_EXT_memory_object_win32 && caps.GL_EXT_semaphore_win32;
    }

    public GpuFrameCopy(byte[] uuid) {
        deviceUuid = uuid.clone();
        semaphore = GlExternalSemaphore.create(uuid);
        // Producer completion is CPU-observed. This semaphore supplies the GL layout barriers.
        try {
            nglSignalSemaphoreEXT(semaphore, 0, 0L, 0, 0L, 0L);
            checkGl("initialize external layout semaphore");
        } catch (RuntimeException failure) {
            glDeleteSemaphoresEXT(semaphore); semaphore = 0; throw failure;
        }
    }

    public static byte[] deviceUuid() { return GlExternalSemaphore.deviceUuid(); }

    public void prepare(int width, int height) {
        retire(false);
        if (this.width != width || this.height != height) {
            clearImages();
            this.width = width; this.height = height;
        }
    }

    public void copy(GpuFrameLease lease, int destination) {
        top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.imports(imports.size(),pending.size());
        boolean queued = false;
        boolean readyWaitQueued = false;
        boolean doneSignaled = false;
        boolean doneAccepted = false;
        GpuFrameLease.AcquireSignal ready = lease.acquireSignal().orElse(null);
        QueuedSync sync = null;
        try (var diagnostic=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.EXTERNAL_COPY);var gpuDiagnostic=top.ceroxe.mcvulkanrt.diagnostics.GlCosts.begin(2);var stack = MemoryStack.stackPush()) {
            var d = lease.descriptor();
            if (d.width() != width || d.height() != height || d.format().value() != VK10.VK_FORMAT_R8G8B8A8_UNORM
                    || d.imageType().value() != VK10.VK_IMAGE_TYPE_2D || d.imageTiling().value() != VK10.VK_IMAGE_TILING_OPTIMAL
                    || d.imageLayout().value() != VK10.VK_IMAGE_LAYOUT_GENERAL || d.imageCreateFlags().value() != 0
                    || d.sharingMode().value() != VK10.VK_SHARING_MODE_EXCLUSIVE
                    || (d.imageUsage().value() & VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT) == 0
                    || d.mipLevels() != 1 || d.arrayLayers() != 1 || d.sampleCount().value() != VK10.VK_SAMPLE_COUNT_1_BIT
                    || !lease.consumerCompletionCapabilities().cpuCompleted())
                throw new IllegalStateException("Unsupported external shadow image contract");
            if (lease.memoryHandle().handleType().value() != VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT
                    || lease.memoryHandle().importDisposition() != GpuFrameLease.ImportDisposition.CALLER_RETAINS_HANDLE)
                throw new IllegalStateException("Expected retained opaque Win32 memory handle");
            if (ready != null) {
                if (ready.kind() != GpuFrameLease.SemaphoreKind.BINARY || ready.timelineValue() != 0L
                        || !lease.consumerCompletionCapabilities().supports(GpuFrameLease.SemaphoreKind.BINARY)
                        || ready.handle().handleType().value() != VK11.VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT
                        || ready.handle().importDisposition() != GpuFrameLease.ImportDisposition.CALLER_RETAINS_HANDLE)
                    throw new IllegalStateException("Unsupported queued ready semaphore");
                long readyHandle = ready.handle().value();
                sync = queuedSync.get(d.resourceId());
                if (sync == null) {
                    int importedReady = glGenSemaphoresEXT();
                    try {
                        EXTSemaphoreWin32.glImportSemaphoreWin32HandleEXT(importedReady,
                                EXTSemaphoreWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, readyHandle);
                        checkGl("import API ready semaphore");
                        sync = new QueuedSync(readyHandle, importedReady, GlExternalSemaphore.createShared(deviceUuid));
                        queuedSync.put(d.resourceId(), sync);
                    } catch(RuntimeException failure) { glDeleteSemaphoresEXT(importedReady); throw failure; }
                }
                if (sync.readyHandle != readyHandle) throw new IllegalStateException("ready payload changed without a new resource ID");
                ready.handle().markImported();
            }
            // Materialize on EVERY lease: the provider performs the external ownership release here.
            long handle = lease.memoryHandle().value();
            Imported image = imports.get(d.resourceId());
            if (image == null) {
                image = importImage(d, handle, lease.memoryHandle());
                imports.put(d.resourceId(), image);
            } else image.validate(d);
            var textures = stack.ints(image.texture);
            var layouts = stack.ints(GL_LAYOUT_GENERAL_EXT);
            nglWaitSemaphoreEXT(sync == null ? semaphore : sync.ready, 0, 0L, 1, org.lwjgl.system.MemoryUtil.memAddress(textures),
                    org.lwjgl.system.MemoryUtil.memAddress(layouts));
            checkGl("wait API ready");
            readyWaitQueued = ready != null;
            GL43.glCopyImageSubData(image.texture, GL_TEXTURE_2D, 0, 0, 0, 0,
                    destination, GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
            nglSignalSemaphoreEXT(sync == null ? semaphore : sync.done.gl, 0, 0L, 1, org.lwjgl.system.MemoryUtil.memAddress(textures),
                    org.lwjgl.system.MemoryUtil.memAddress(layouts));
            doneSignaled = sync != null;
            if (sync != null) {
                glFlush();
                checkGl("signal GL copy done");
                lease.release(sync.done.completion());
                doneAccepted = true;
                lease.close();
                queued = true;
                return;
            }
            long fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            if (fence == 0) throw new IllegalStateException("Cannot fence external frame copy");
            pending.addLast(new Pending(lease, fence)); queued = true;
            glFlush();
            checkGl("copy external shadow image");
        } finally {
            if (!queued) {
                // Failure may have queued access. Completion must precede producer reuse even on errors.
                if (sync != null && ready != null && ready.handle().state() == GpuFrameLease.HandleState.IMPORTED
                        && !readyWaitQueued) {
                    nglWaitSemaphoreEXT(sync.ready, 0, 0L, 0, 0L, 0L);
                    checkGl("drain unused API ready");
                }
                if (sync != null && doneSignaled && !doneAccepted) {
                    // A failed Vulkan done import leaves a signalled binary payload. Consume it
                    // before its next signal, then publish CPU proof after this recovery finishes.
                    nglWaitSemaphoreEXT(sync.done.gl, 0, 0L, 0, 0L, 0L);
                    checkGl("drain unaccepted GL done");
                }
                glFinish();
                if (ready != null && ready.handle().state() != GpuFrameLease.HandleState.IMPORTED
                        && !readyWaitQueued && lease.memoryHandle().state() != GpuFrameLease.HandleState.IMPORTED)
                    lease.close(); // Provider owns the unimported ready signal and drains it.
                else release(lease);
            }
        }
    }

    public void retire(boolean wait) {
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (!pending.isEmpty()) {
            var next = pending.getFirst();
            int result = glClientWaitSync(next.fence, GL_SYNC_FLUSH_COMMANDS_BIT, wait ? 1_000_000L : 0L);
            if (result == GL_WAIT_FAILED) throw new IllegalStateException("External copy fence failed");
            if (result == GL_TIMEOUT_EXPIRED) {
                if (!wait) return;
                if (System.nanoTime() >= deadline) throw new IllegalStateException("External copy retirement timed out");
                continue;
            }
            release(next.lease);
            glDeleteSync(next.fence);
            pending.removeFirst();
        }
    }

    private static void release(GpuFrameLease lease) {
        if (lease.state() == GpuFrameLease.LeaseState.ACTIVE) lease.release(new GpuFrameLease.CpuCompleted());
        lease.close();
    }

    private static Imported importImage(GpuFrameLease.FrameDescriptor d, long handle,
            GpuFrameLease.ExportedNativeHandle<GpuFrameLease.VulkanMemoryHandleType> owner) {
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.IMAGE_IMPORT)) {
        int memory = glCreateMemoryObjectsEXT(), texture = 0;
        try {
            glMemoryObjectParameteriEXT(memory, GL_DEDICATED_MEMORY_OBJECT_EXT, d.dedicatedAllocation() ? GL_TRUE : GL_FALSE);
            EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT(memory, d.allocationSize(),
                    EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, handle);
            checkGl("import shadow image memory");
            if (!owner.markImported()) throw new IllegalStateException("Memory already imported");
            texture = GL45.glCreateTextures(GL_TEXTURE_2D);
            GL45.glTextureParameteri(texture, GL_TEXTURE_TILING_EXT, GL_OPTIMAL_TILING_EXT);
            glTextureStorageMem2DEXT(texture, 1, GL_RGBA8, d.width(), d.height(), memory, d.allocationOffset());
            checkGl("bind external shadow image");
            return new Imported(texture, memory, d);
        } catch (RuntimeException failure) {
            if (texture != 0) glDeleteTextures(texture);
            glDeleteMemoryObjectsEXT(memory);
            throw failure;
        }

        }
    }

    private void clearImages() {
        retire(true);
        glFinish();
        for (var sync : queuedSync.values()) { glDeleteSemaphoresEXT(sync.ready); sync.done.close(); }
        queuedSync.clear();
        for (var image : imports.values()) { glDeleteTextures(image.texture); glDeleteMemoryObjectsEXT(image.memory); }
        imports.clear();
    }

    static void checkGl(String operation) {
        int error = glGetError();
        if (error != GL_NO_ERROR) throw new IllegalStateException(operation + ": GL error 0x" + Integer.toHexString(error));
    }

    @Override public void close() {
        clearImages();
        glFinish();
        for (var sync : queuedSync.values()) { glDeleteSemaphoresEXT(sync.ready); sync.done.close(); }
        queuedSync.clear();
        if (semaphore != 0) { glDeleteSemaphoresEXT(semaphore); semaphore = 0; }
        width = height = 0;
    }

    private record QueuedSync(long readyHandle, int ready, GlExternalSemaphore.Shared done) {}
    private record Pending(GpuFrameLease lease, long fence) {}
    private record Imported(int texture, int memory, GpuFrameLease.FrameDescriptor descriptor) {
        void validate(GpuFrameLease.FrameDescriptor next) {
            if (!descriptor.toBuilder().frameSequence(next.frameSequence()).renderedSceneRevision(next.renderedSceneRevision()).build().equals(next))
                throw new IllegalStateException("External allocation metadata changed without a new resource ID");
        }
    }
}
