package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.opengl.GlTextureView;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.lwjgl.opengl.ARBCopyImage;
import org.lwjgl.opengl.EXTMemoryObject;
import org.lwjgl.opengl.EXTMemoryObjectWin32;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.vulkan.VK11;
import top.ceroxe.rt.renderer.api.FrameCompositionEvidence;
import top.ceroxe.rt.renderer.api.FrameOutputFormat;
import top.ceroxe.rt.renderer.api.FramePresentationEvidence;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceGenerationKey;
import top.ceroxe.rt.renderer.api.ResourceMutationKey;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameCompletionEvidence;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameConsumerCapabilities;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameLease;
import top.ceroxe.rt.renderer.api.interop.ExternalFrameTransport;
import top.ceroxe.rt.renderer.api.interop.ExternalHandleState;
import top.ceroxe.rt.renderer.api.interop.ExternalHandleTransport;
import top.ceroxe.rt.renderer.api.interop.ExternalImageImportProfile;
import top.ceroxe.rt.renderer.api.interop.ExternalMemoryHandleType;
import top.ceroxe.rt.renderer.api.interop.ExternalMemoryRegion;
import top.ceroxe.rt.renderer.api.interop.ExternalSynchronizationContract;

/**
 * OpenGL host adapter for the exact Windows Vulkan external-image contract exposed by the API.
 *
 * <p>The adapter is deliberately render-thread confined.  It imports one provider-owned image,
 * copies it into Minecraft's existing color texture, and holds the external lease until the GL
 * copy fence signals.  A queued copy is consumer acceptance; only the later surface-present hook
 * is allowed to publish visible evidence.</p>
 */
public final class RendererApiOpenGlFrameConsumer implements RendererApiFrameConsumer, AutoCloseable {
    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_RGBA8 = 0x8058;
    private static final int GL_SYNC_GPU_COMMANDS_COMPLETE = 0x9117;
    private static final int GL_SYNC_FLUSH_COMMANDS_BIT = 0x0000_0001;
    private static final int GL_ALREADY_SIGNALED = 0x911A;
    private static final int GL_CONDITION_SATISFIED = 0x911C;
    private static final int GL_WAIT_FAILED = 0x911D;
    private static final ExternalMemoryHandleType MEMORY_TYPE = new ExternalMemoryHandleType(
            ExternalHandleTransport.WINDOWS_HANDLE, "vulkan",
            "opaque-win32-memory-0x" + Integer.toHexString(VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT));
    private static final ExternalFrameTransport TRANSPORT = new ExternalFrameTransport(
            FrameOutputFormat.SDR_RGBA8, MEMORY_TYPE,
            new ExternalImageImportProfile("vulkan", "external-image-opaque-win32", 1),
            ExternalSynchronizationContract.CpuObserved.INSTANCE,
            Set.of(ExternalSynchronizationContract.CpuObserved.INSTANCE));
    private static final ExternalFrameConsumerCapabilities CAPABILITIES =
            new ExternalFrameConsumerCapabilities(java.util.List.of(TRANSPORT));

    private final Deque<PendingImport> pending = new ArrayDeque<>(2);
    private RendererApiExternalFrameBridge bridge;
    private FramePresentationEvidence accepted;
    private long consumerSequence;
    private boolean closed;

    @Override
    public FramePresentationEvidence consume(RenderApiSessionView session,
            FrameCompositionEvidence composition, HostFrameTarget target) {
        guard();
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(composition, "composition");
        Objects.requireNonNull(target, "target");
        if (accepted != null) {
            throw new IllegalStateException("previous RT frame was accepted but not observed at GpuSurface.present");
        }
        retireReady(false);
        if (pending.size() >= 2) {
            throw new IllegalStateException("OpenGL external-frame consumer has two in-flight copies");
        }
        GLCapabilities capabilities = GL.getCapabilities();
        if (!capabilities.GL_EXT_memory_object || !capabilities.GL_EXT_memory_object_win32
                || !capabilities.GL_ARB_copy_image) {
            throw new IllegalStateException("OpenGL lacks exact EXT_memory_object_win32/ARB_copy_image support");
        }
        if (composition.format() != FrameOutputFormat.SDR_RGBA8) {
            throw new IllegalStateException("OpenGL host adapter requires provider-owned SDR_RGBA8 output");
        }
        if (composition.width() != target.width() || composition.height() != target.height()) {
            throw new IllegalArgumentException("composed RT extent differs from Minecraft main target");
        }
        if (!(target.colorView() instanceof GlTextureView colorView)) {
            throw new IllegalStateException("Minecraft main target is not backed by the OpenGL texture backend");
        }
        if (colorView.baseMipLevel() != 0 || colorView.mipLevels() != 1
                || colorView.texture().getFormat() != GpuFormat.RGBA8_UNORM) {
            throw new IllegalStateException("Minecraft main target is not an exact RGBA8 base-level image");
        }

        RendererApiExternalFrameBridge frameBridge = ensureBridge(session.renderer());
        ExternalFrameLease lease = frameBridge.requireLease(frameBridge.pollLatestFrame());
        boolean imported = false;
        int memoryObject = 0;
        int sourceTexture = 0;
        long fence = 0L;
        try {
            validateLease(lease, composition);
            memoryObject = EXTMemoryObject.glCreateMemoryObjectsEXT();
            sourceTexture = GL45C.glCreateTextures(GL_TEXTURE_2D);
            ExternalMemoryRegion region = lease.memoryRegion();
            EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT(memoryObject, region.allocationSizeBytes(),
                    EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, lease.memoryHandle().nativeValue());
            EXTMemoryObject.glTextureStorageMem2DEXT(sourceTexture, 1, GL_RGBA8,
                    composition.width(), composition.height(), memoryObject, region.imageOffsetBytes());
            if (!lease.memoryHandle().markImported()) {
                throw new IllegalStateException("external memory handle import state did not advance");
            }
            imported = true;
            ARBCopyImage.glCopyImageSubData(sourceTexture, GL_TEXTURE_2D, 0, 0, 0, 0,
                    colorView.glId(), GL_TEXTURE_2D, 0, 0, 0, 0,
                    composition.width(), composition.height(), 1);
            fence = GL32C.glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            if (fence == 0L) throw new IllegalStateException("OpenGL did not create an external-frame copy fence");
            ResourceMutationKey output = outputKey(lease);
            FramePresentationEvidence result = new FramePresentationEvidence(output, output.commandSequence(),
                    FramePresentationEvidence.Outcome.CONSUMER_ACCEPTED,
                    OptionalLong.of(++consumerSequence), "RT image copied into Minecraft mainRenderTarget");
            pending.addLast(new PendingImport(lease, memoryObject, sourceTexture, fence));
            accepted = result;
            return result;
        } catch (RuntimeException failure) {
            if (fence != 0L) GL32C.glDeleteSync(fence);
            if (sourceTexture != 0) GL11C.glDeleteTextures(sourceTexture);
            if (memoryObject != 0) EXTMemoryObject.glDeleteMemoryObjectsEXT(memoryObject);
            if (imported) {
                GL11C.glFinish();
                frameBridge.release(lease, new ExternalFrameCompletionEvidence.CpuObserved(
                        lease.descriptor().frameSequence()));
            } else {
                lease.close();
            }
            throw failure;
        }
    }

    @Override
    public Optional<FramePresentationEvidence> onHostPresented() {
        guard();
        FramePresentationEvidence value = accepted;
        if (value == null) return Optional.empty();
        // GpuSurface.present is the host's visibility boundary, but it does not by itself prove
        // that the preceding ARB_copy_image command has completed.  Retire the exact GL fence
        // before publishing VISIBLE; otherwise a queued copy could be reported as a displayed
        // frame and its exported image could be reused while the driver is still reading it.
        retireReady(true);
        accepted = null;
        return Optional.of(new FramePresentationEvidence(value.output(), value.commandSequence(),
                FramePresentationEvidence.Outcome.VISIBLE, value.consumerSequence(),
                "Minecraft GpuSurface.present completed after RT world copy"));
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        while (!pending.isEmpty()) retireOne(true);
        accepted = null;
        if (bridge != null) {
            bridge.close();
            bridge = null;
        }
    }

    private RendererApiExternalFrameBridge ensureBridge(top.ceroxe.rt.renderer.api.Renderer renderer) {
        if (bridge != null) return bridge;
        RendererApiExternalFrameBridge.OpenResult opened = RendererApiExternalFrameBridge.open(renderer, CAPABILITIES);
        if (!opened.accepted()) throw new IllegalStateException("OpenGL external-frame negotiation rejected: " + opened.detail());
        bridge = opened.bridge();
        return bridge;
    }

    private static void validateLease(ExternalFrameLease lease, FrameCompositionEvidence composition) {
        if (!TRANSPORT.equals(lease.transport())) throw new IllegalStateException("external-frame transport changed after negotiation");
        if (lease.descriptor().frameSequence() != composition.frameSequence()
                || lease.descriptor().width() != composition.width()
                || lease.descriptor().height() != composition.height()
                || lease.descriptor().format() != FrameOutputFormat.SDR_RGBA8) {
            throw new IllegalStateException("external lease does not describe the composed current frame");
        }
        if (lease.descriptor().origin() != top.ceroxe.rt.renderer.api.interop.PortableFrameDescriptor.ImageOrigin.TOP_LEFT) {
            throw new IllegalStateException("OpenGL host adapter cannot silently flip external image origin");
        }
        // RendererAPI adapters are allowed to materialize an equivalent value object for the
        // negotiated handle contract.  The contract is a record value, not an object identity;
        // identity comparison rejected valid leases from the Vulkan adapter before import.
        if (!matchesMemoryContract(lease.memoryHandle().handleType(), lease.memoryHandle().state())) {
            throw new IllegalStateException("external memory handle is not the negotiated exported Win32 handle");
        }
        long required = Math.multiplyExact(Math.multiplyExact((long)composition.width(), composition.height()), 4L);
        if (lease.memoryRegion().imageAccessibleBytes() < required) {
            throw new IllegalStateException("external image region is smaller than the RGBA8 frame");
        }
    }

    /** Value-based contract check kept separate so it can be exercised without a native GL context. */
    static boolean matchesMemoryContract(ExternalMemoryHandleType actual, ExternalHandleState state) {
        return MEMORY_TYPE.equals(actual) && state == ExternalHandleState.EXPORTED;
    }

    private static ResourceMutationKey outputKey(ExternalFrameLease lease) {
        return new ResourceMutationKey(new ResourceGenerationKey(
                lease.descriptor().resourceId(), lease.descriptor().resourceVersion()),
                lease.descriptor().frameSequence());
    }

    private void retireReady(boolean wait) {
        while (!pending.isEmpty()) {
            PendingImport head = pending.peekFirst();
            int result = GL32C.glClientWaitSync(head.fence(), GL_SYNC_FLUSH_COMMANDS_BIT,
                    wait ? Long.MAX_VALUE : 0L);
            if (result == GL_ALREADY_SIGNALED || result == GL_CONDITION_SATISFIED) {
                retireOne(false);
                continue;
            }
            if (result == GL_WAIT_FAILED) throw new IllegalStateException("OpenGL external-frame copy fence failed");
            if (wait) throw new IllegalStateException("OpenGL external-frame copy fence did not complete");
            return;
        }
    }

    private void retireOne(boolean wait) {
        PendingImport value = pending.removeFirst();
        int result = GL32C.glClientWaitSync(value.fence(), GL_SYNC_FLUSH_COMMANDS_BIT,
                wait ? Long.MAX_VALUE : 0L);
        if (result != GL_ALREADY_SIGNALED && result != GL_CONDITION_SATISFIED) {
            if (result == GL_WAIT_FAILED) throw new IllegalStateException("OpenGL external-frame copy fence failed");
            throw new IllegalStateException("external-frame copy remained in flight during shutdown");
        }
        GL32C.glDeleteSync(value.fence());
        GL11C.glDeleteTextures(value.sourceTexture());
        EXTMemoryObject.glDeleteMemoryObjectsEXT(value.memoryObject());
        if (bridge == null) throw new IllegalStateException("external-frame bridge closed before lease retirement");
        bridge.release(value.lease(), new ExternalFrameCompletionEvidence.CpuObserved(
                value.lease().descriptor().frameSequence()));
    }

    private void guard() {
        if (closed) throw new IllegalStateException("OpenGL external-frame consumer is closed");
    }

    private record PendingImport(ExternalFrameLease lease, int memoryObject, int sourceTexture, long fence) {
        private PendingImport {
            Objects.requireNonNull(lease, "lease");
            if (memoryObject == 0 || sourceTexture == 0 || fence == 0L) throw new IllegalArgumentException("invalid pending import");
        }
    }
}
