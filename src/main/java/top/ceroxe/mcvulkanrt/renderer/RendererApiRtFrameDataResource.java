package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.util.EnumSet;
import java.util.Objects;
import top.ceroxe.rt.renderer.api.BufferResource;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.ByteRange;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.ResourceData;
import top.ceroxe.rt.renderer.api.ResourceSlice;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.WriteBufferCommand;

/**
 * Creates a provider-owned frame-state buffer and validates its one-frame upload.
 *
 * <p>Camera, environment, and other global values are not guessed here. A shader-pack supplies
 * the exact bytes through its {@link RendererApiRtCapturedResolvers.FrameDataEncoder}; this class
 * only gives those bytes bounded, explicit GPU ownership before a trace consumes them.</p>
 */
public final class RendererApiRtFrameDataResource {
    private RendererApiRtFrameDataResource() {
    }

    public static Output create(long resourceId, int byteSize) {
        return create(resourceId, ResourceVersion.initial(), byteSize);
    }

    /**
     * Creates a replacement generation for a stable slot identity.  The version is part of the
     * API resource key, so an in-flight predecessor can be retired in the same transaction as its
     * replacement without ever presenting two objects as the same generation.
     */
    public static Output create(long resourceId, ResourceVersion version, int byteSize) {
        if (resourceId < 0L || byteSize <= 0) {
            throw new IllegalArgumentException("invalid RT frame-data resource metadata");
        }
        Objects.requireNonNull(version, "version");
        BufferResource buffer = new BufferResource(new RenderResourceId(resourceId), version, byteSize,
                EnumSet.of(BufferUsage.COPY_DESTINATION, BufferUsage.UNIFORM, BufferUsage.STORAGE_READ,
                        BufferUsage.STORAGE_READ_WRITE));
        return new Output(buffer);
    }

    public record Output(BufferResource buffer) {
        public Output {
            buffer = Objects.requireNonNull(buffer, "buffer");
        }

        public WriteBufferCommand write(ByteBuffer source) {
            Objects.requireNonNull(source, "source");
            ByteBuffer bytes = source.slice();
            if (bytes.remaining() != buffer.byteSize()) {
                throw new IllegalArgumentException("frame-state payload byte size differs from its declared ABI");
            }
            return new WriteBufferCommand(new ResourceSlice.BufferSlice(buffer,
                    new ByteRange(0L, buffer.byteSize())), new ResourceData(bytes));
        }
    }
}
