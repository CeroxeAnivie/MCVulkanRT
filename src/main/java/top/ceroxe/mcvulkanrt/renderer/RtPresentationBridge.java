package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.renderer.rt.RtFrameSnapshot;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Render-thread bridge from RTCore CPU readback to Minecraft's 26.2 GPU API.
 *
 * <p>This is intentionally conservative: the bridge is disabled by default and
 * only uses Mojang-owned texture upload and blit primitives. It does not share
 * native Vulkan handles with Minecraft yet, which avoids cross-device lifetime
 * hazards while the renderer replacement path is still being validated.</p>
 */
public final class RtPresentationBridge implements AutoCloseable {
    public static final String ENABLED_PROPERTY = "mcvulkanrt.presentation.enabled";

    private TextureTarget presentationTarget;
    private ByteBuffer uploadBuffer;
    private int uploadBufferBytes;
    private long lastUploadedSequence = -1L;
    private long calls;
    private long uploads;
    private long blits;
    private long skippedDisabled;
    private long skippedWrongThread;
    private long skippedMissingTarget;
    private long skippedMissingSnapshot;
    private long skippedStaleSnapshot;
    private long failures;
    private String lastFailure = "";

    public boolean present(RenderTarget mainTarget, RtFrameSnapshot snapshot) {
        calls++;
        if (!enabled()) {
            skippedDisabled++;
            return false;
        }
        if (!RenderSystem.isOnRenderThread()) {
            skippedWrongThread++;
            return false;
        }
        if (mainTarget == null || mainTarget.getColorTextureView() == null) {
            skippedMissingTarget++;
            return false;
        }
        if (snapshot == null) {
            skippedMissingSnapshot++;
            return false;
        }

        try {
            ensureTarget(snapshot.width(), snapshot.height());
            if (lastUploadedSequence != snapshot.frameStateSequence()) {
                uploadSnapshot(snapshot);
            } else {
                skippedStaleSnapshot++;
            }
            presentationTarget.blitAndBlendToTexture(mainTarget.getColorTextureView(), mainTarget.getDepthTextureView());
            blits++;
            return true;
        } catch (RuntimeException | LinkageError ex) {
            failures++;
            lastFailure = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            destroyRenderThreadResources();
            return false;
        }
    }

    public PresentationSummary summary() {
        return new PresentationSummary(
                enabled(),
                calls,
                uploads,
                blits,
                skippedDisabled,
                skippedWrongThread,
                skippedMissingTarget,
                skippedMissingSnapshot,
                skippedStaleSnapshot,
                failures,
                lastUploadedSequence,
                presentationTarget == null ? 0 : presentationTarget.width,
                presentationTarget == null ? 0 : presentationTarget.height,
                lastFailure
        );
    }

    @Override
    public void close() {
        if (RenderSystem.isOnRenderThread()) {
            destroyRenderThreadResources();
        }
        if (uploadBuffer != null) {
            MemoryUtil.memFree(uploadBuffer);
            uploadBuffer = null;
            uploadBufferBytes = 0;
        }
    }

    static boolean enabled() {
        return Boolean.getBoolean(ENABLED_PROPERTY);
    }

    static void copySnapshotToBuffer(RtFrameSnapshot snapshot, ByteBuffer destination) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(destination, "destination");
        int requiredBytes = requiredUploadBytes(snapshot.width(), snapshot.height());
        if (destination.capacity() < requiredBytes) {
            throw new IllegalArgumentException(
                    "destination buffer is too small: required=" + requiredBytes + ", capacity=" + destination.capacity()
            );
        }
        destination.clear();
        destination.put(snapshot.copyRgba8());
        destination.flip();
    }

    static int requiredUploadBytes(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("presentation dimensions must be positive");
        }
        long bytes = (long) width * height * Integer.BYTES;
        if (bytes > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("presentation frame is too large: " + width + "x" + height);
        }
        return (int) bytes;
    }

    private void ensureTarget(int width, int height) {
        if (presentationTarget != null && presentationTarget.width == width && presentationTarget.height == height) {
            return;
        }
        destroyRenderThreadResources();
        presentationTarget = new TextureTarget("MCVulkanRT presentation", width, height, false, GpuFormat.RGBA8_UNORM);
        lastUploadedSequence = -1L;
    }

    private void uploadSnapshot(RtFrameSnapshot snapshot) {
        ensureUploadBuffer(requiredUploadBytes(snapshot.width(), snapshot.height()));
        copySnapshotToBuffer(snapshot, uploadBuffer);
        RenderSystem.getDevice().createCommandEncoder().writeToTexture(
                presentationTarget.getColorTexture(),
                uploadBuffer,
                0,
                0,
                0,
                0,
                snapshot.width(),
                snapshot.height()
        );
        lastUploadedSequence = snapshot.frameStateSequence();
        uploads++;
    }

    private void ensureUploadBuffer(int requiredBytes) {
        if (uploadBuffer != null && uploadBufferBytes >= requiredBytes) {
            return;
        }
        if (uploadBuffer != null) {
            MemoryUtil.memFree(uploadBuffer);
        }
        uploadBuffer = MemoryUtil.memAlloc(requiredBytes);
        uploadBufferBytes = requiredBytes;
    }

    private void destroyRenderThreadResources() {
        if (presentationTarget != null) {
            presentationTarget.destroyBuffers();
            presentationTarget = null;
            lastUploadedSequence = -1L;
        }
    }

    public record PresentationSummary(
            boolean enabled,
            long calls,
            long uploads,
            long blits,
            long skippedDisabled,
            long skippedWrongThread,
            long skippedMissingTarget,
            long skippedMissingSnapshot,
            long skippedStaleSnapshot,
            long failures,
            long lastUploadedSequence,
            int targetWidth,
            int targetHeight,
            String lastFailure
    ) {
        public PresentationSummary {
            lastFailure = lastFailure == null ? "" : lastFailure;
        }

        public boolean hasPresentedFrame() {
            return uploads > 0L && blits > 0L && lastUploadedSequence >= 0L;
        }

        public String asLogFragment() {
            return "rtPresentation{enabled=" + enabled
                    + ", calls=" + calls
                    + ", uploads=" + uploads
                    + ", blits=" + blits
                    + ", skippedDisabled=" + skippedDisabled
                    + ", skippedWrongThread=" + skippedWrongThread
                    + ", skippedMissingTarget=" + skippedMissingTarget
                    + ", skippedMissingSnapshot=" + skippedMissingSnapshot
                    + ", skippedStaleSnapshot=" + skippedStaleSnapshot
                    + ", failures=" + failures
                    + ", lastUploadedSequence=" + lastUploadedSequence
                    + ", target=" + targetWidth + "x" + targetHeight
                    + (lastFailure.isBlank() ? "" : ", lastFailure=" + lastFailure)
                    + "}";
        }
    }
}
