package top.ceroxe.mcvulkanrt.renderer;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.locks.ReentrantLock;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.VK10;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;
import top.ceroxe.rt.renderer.api.Renderer;

/**
 * Immediate upload from a completed 4.2.2 readback allocation, without immutable CPU snapshots.
 * The callback runs inside the host/session/slot/buffer locks, after fence polling and before
 * slot retirement. It must consume the pixels synchronously and must never retain the view.
 * No API class or public CpuFrame ownership contract is changed.
 */
final class ScopedFrameReadback {
    enum Result { NOT_READY, PRESENTED, TARGET_UNAVAILABLE }

    @FunctionalInterface
    interface Consumer {
        boolean present(ByteBuffer rgba, int width, int height);
    }

    private static final Access ABI = new Access();

    static Result poll(Renderer renderer, Renderer.FrameSubmissionResult accepted,
            RenderFrameRequest request, Consumer consumer) {
        if (renderer.getClass() != ABI.host) throw new IllegalStateException("Unsupported RT readback host");
        try {
            ReentrantLock lock = (ReentrantLock)ABI.lock.get(renderer);
            lock.lock();
            try {
                invoke(ABI.requireReady, renderer, "consume scoped shadow readback");
                Object session = ABI.session.get(renderer);
                if (session == null || session.getClass() != ABI.sessionType) {
                    throw new IllegalStateException("Unsupported RT readback session");
                }
                synchronized (session) {
                    invoke(ABI.pump, session);
                    Object ring = ABI.ring.get(session);
                    Object slot = invoke(ABI.latest, ring);
                    if (slot == null) return Result.NOT_READY;
                    synchronized (slot) {
                        long sequence = (long)invoke(ABI.sequence, slot);
                        if (sequence < accepted.frameSequence()) return Result.NOT_READY;
                        long revision = (long)invoke(ABI.revision, slot);
                        Object image = invoke(ABI.image, slot);
                        int width = (int)invoke(ABI.width, image), height = (int)invoke(ABI.height, image);
                        if (sequence != accepted.frameSequence() || revision != accepted.scheduledSceneRevision()
                                || width != request.width() || height != request.height()
                                || (int)invoke(ABI.format, image) != VK10.VK_FORMAT_R8G8B8A8_UNORM
                                || !"COMPLETED".equals(((Enum<?>)ABI.state.get(slot)).name())
                                || sequence <= ABI.consumed.getLong(renderer)) {
                            throw new IllegalStateException("Scoped RT frame provenance/format mismatch");
                        }
                        Object buffer = invoke(ABI.readback, slot);
                        boolean presented;
                        synchronized (buffer) {
                            int bytes = Math.multiplyExact(Math.multiplyExact(width, height), 4);
                            if (ABI.closed.getBoolean(buffer) || !ABI.hostVisible.getBoolean(buffer)
                                    || ABI.size.getLong(buffer) < bytes) {
                                throw new IllegalStateException("Scoped RT readback allocation is unavailable");
                            }
                            long allocator = ABI.allocator.getLong(buffer), allocation = ABI.allocation.getLong(buffer);
                            try (var stack = MemoryStack.stackPush()) {
                                var pointer = stack.mallocPointer(1);
                                check(Vma.vmaMapMemory(allocator, allocation, pointer), "map");
                                try {
                                    Vma.vmaInvalidateAllocation(allocator, allocation, 0, bytes);
                                    ByteBuffer view = MemoryUtil.memByteBuffer(pointer.get(0), bytes).asReadOnlyBuffer();
                                    presented = consumer.present(view, width, height);
                                } finally {
                                    Vma.vmaUnmapMemory(allocator, allocation);
                                }
                            }
                        }
                        ABI.consumed.setLong(renderer, sequence);
                        invoke(ABI.discard, ring);
                        return presented ? Result.PRESENTED : Result.TARGET_UNAVAILABLE;
                    }
                }
            } finally {
                lock.unlock();
            }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("RTAPI 4.2.2 scoped readback ABI mismatch", failure);
        }
    }

    private static void check(int result, String operation) {
        if (result != VK10.VK_SUCCESS) throw new IllegalStateException("RT readback " + operation + " failed: " + result);
    }

    private static Object invoke(Method method, Object receiver, Object... arguments) throws ReflectiveOperationException {
        try {
            return method.invoke(receiver, arguments);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
            if (failure.getCause() instanceof Error error) throw error;
            throw failure;
        }
    }

    /** Exact published class fingerprints guard every private lifecycle/allocation dependency. */
    private static final class Access {
        final Class<?> host, sessionType;
        final Field lock, session, consumed, ring, state, allocator, allocation, size, hostVisible, closed;
        final Method requireReady, pump, latest, discard, sequence, revision, image, readback, width, height, format;

        Access() {
            try {
                host = checked("backend.vulkan.VulkanRendererHost", "d421ef74b974bc2cfbee146482f53aee69c806051e157dc271f1dc64b6e0d55b");
                sessionType = checked("backend.vulkan.VulkanGpuSceneRenderingSession", "b1af6f127112047ec753de0708c81670e5d8c106fe7457baece80592ebe540b7");
                Class<?> ringType = checked("backend.vulkan.VulkanGpuSceneFrameRing", "baf593eb4671e91297303982e1802fbe5c5b80a8c522033db2ea2c1135a4bcaa");
                Class<?> slot = checked("backend.vulkan.VulkanFrameSlot", "515818dfae327bb385c6abcd6939be5894390f14df17e80d9b2b1460ecac9bc8");
                Class<?> buffer = checked("rt.device.RtGpuBuffer", "6f885610c033351f05dc2dddb59c93fbcfebf78c769fe97de2e866929fa32ddf");
                lock = field(host, "lifecycleLock"); session = field(host, "session");
                consumed = field(host, "latestRetainedCpuFrameSequence");
                ring = field(sessionType, "frameRing"); state = field(slot, "state");
                allocator = field(buffer, "allocator"); allocation = field(buffer, "allocation");
                size = field(buffer, "sizeBytes"); hostVisible = field(buffer, "hostVisible"); closed = field(buffer, "closed");
                requireReady = method(host, "requireReady", String.class); pump = method(sessionType, "pump");
                latest = method(ringType, "latestCompletedSlot"); discard = method(ringType, "discardAllCompleted");
                sequence = method(slot, "frameSequence"); revision = method(slot, "renderedSceneRevision");
                image = method(slot, "outputImage"); readback = method(slot, "cpuReadback");
                Class<?> imageType = image.getReturnType();
                width = method(imageType, "width"); height = method(imageType, "height"); format = method(imageType, "format");
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("RTAPI 4.2.2 scoped readback is unavailable", failure);
            }
        }

        private static Class<?> checked(String suffix, String expected) throws ReflectiveOperationException {
            String name = "top.ceroxe.rt.renderer." + suffix;
            ClassLoader loader = ScopedFrameReadback.class.getClassLoader();
            try (var stream = loader.getResourceAsStream(name.replace('.', '/') + ".class")) {
                if (stream == null || !expected.equals(HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(stream.readAllBytes())))) {
                    throw new IllegalStateException("Unsupported RTAPI 4.2.2 readback ABI: " + name);
                }
            } catch (java.io.IOException | java.security.NoSuchAlgorithmException failure) {
                throw new IllegalStateException("Could not verify RT readback ABI", failure);
            }
            return Class.forName(name, false, loader);
        }

        private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
            Field field = owner.getDeclaredField(name); field.setAccessible(true); return field;
        }

        private static Method method(Class<?> owner, String name, Class<?>... parameters) throws ReflectiveOperationException {
            Method method = owner.getDeclaredMethod(name, parameters); method.setAccessible(true); return method;
        }
    }
}
