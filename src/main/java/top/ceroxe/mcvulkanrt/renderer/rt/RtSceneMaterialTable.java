package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRRayTracingPipeline;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkMemoryBarrier;
import top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * GPU storage for the material facts a closest-hit shader needs after triangle
 * traversal has already resolved the section instance and primitive id.
 *
 * <p>The table deliberately stores compact, renderer-owned ids instead of
 * Minecraft objects. That keeps the Vulkan backend independent from client
 * object lifetimes and gives the later texture/atlas path a stable place to
 * replace this first non-textured material model.</p>
 */
final class RtSceneMaterialTable implements AutoCloseable {
    private static final int INTS_PER_SECTION_RECORD = 2;
    private static final int INTS_PER_FACE_RECORD = 8;
    private static final int MAX_UPDATE_BUFFER_BYTES = 65_536;
    private static final long MAX_OVERALLOCATED_BUFFER_BYTES = 256L * 1024L * 1024L;
    private static final int BOOTSTRAP_SENTINEL_DIRECTION = 255;
    private static final int BOOTSTRAP_SENTINEL_BLOCK_STATE_ID = 0;
    private static final int BOOTSTRAP_SENTINEL_FLUID_AMOUNT = 0;
    private static final int BOOTSTRAP_SENTINEL_LIGHT_EMISSION = 0;
    private static final int BOOTSTRAP_SENTINEL_FLAGS = 0;

    private final VkDevice device;
    private final long allocator;
    private RtGpuBuffer sectionRecordBuffer;
    private RtGpuBuffer faceRecordBuffer;
    private RtGpuBuffer textureRecordBuffer;
    private RtGpuBuffer texturePixelBuffer;
    private Snapshot uploadedSnapshot = Snapshot.empty();
    private long uploads;
    private long asyncUploadSubmissions;
    private long asyncUploadCompletions;
    private long asyncUploadPollsNotReady;
    private long asyncUploadCloseWaits;
    private long reallocations;
    private long uploadedSectionRecords;
    private long uploadedFaceRecords;
    private long peakSectionRecords;
    private long peakFaceRecords;
    private long uploadedFallbackColorFaces;
    private long uploadedTextureRecords;
    private long uploadedTexturePixels;
    private long peakFallbackColorFaces;
    private long peakTextureRecords;
    private long peakTexturePixels;
    private long uploadedFluidFaces;
    private long uploadedEmissiveFaces;
    private long lastAsyncUploadLatencyMillis;
    private long maxAsyncUploadLatencyMillis;
    private long totalAsyncUploadLatencyMillis;
    private boolean closed;

    RtSceneMaterialTable(VkDevice device, long allocator) {
        this.device = Objects.requireNonNull(device, "device");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        this.allocator = allocator;
    }

    synchronized boolean upload(RtCommandContext commandContext, Snapshot snapshot) {
        PendingUpload pendingUpload = submitUploadAsync(commandContext, snapshot);
        if (pendingUpload == null) {
            return false;
        }
        try {
            pendingUpload.waitUntilComplete();
            ActivatedUpload activatedUpload = activateCompletedUpload(pendingUpload);
            activatedUpload.commit();
            return activatedUpload.materialBuffersChanged();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            closeSuppressing(ex, pendingUpload);
            throw ex;
        }
    }

    synchronized PendingUpload submitUploadAsync(RtCommandContext commandContext, Snapshot snapshot) {
        Objects.requireNonNull(commandContext, "commandContext");
        Objects.requireNonNull(snapshot, "snapshot");
        if (closed) {
            throw new IllegalStateException("RT scene material table is already closed");
        }
        if (snapshot.sectionCount() <= 0 || snapshot.faceCount() <= 0) {
            throw new IllegalArgumentException("uploaded RT material table must not be empty");
        }
        if (snapshot.equals(uploadedSnapshot)) {
            return null;
        }

        long requiredSectionBytes = checkedMultiply(snapshot.sectionRecords.length, Integer.BYTES);
        long requiredFaceBytes = checkedMultiply(snapshot.faceRecords.length, Integer.BYTES);
        RtTextureCatalog.Snapshot textureSnapshot = snapshot.textureSnapshot();
        int[] textureRecords = textureSnapshot.textureRecords();
        int[] texturePixels = textureSnapshot.texturePixels();
        long requiredTextureRecordBytes = checkedMultiply(textureRecords.length, Integer.BYTES);
        long requiredTexturePixelBytes = checkedMultiply(texturePixels.length, Integer.BYTES);
        RtGpuBuffer nextSectionBuffer = null;
        RtGpuBuffer nextFaceBuffer = null;
        RtGpuBuffer nextTextureRecordBuffer = null;
        RtGpuBuffer nextTexturePixelBuffer = null;
        RtGpuBuffer sectionStagingBuffer = null;
        RtGpuBuffer faceStagingBuffer = null;
        RtGpuBuffer textureRecordStagingBuffer = null;
        RtGpuBuffer texturePixelStagingBuffer = null;
        RtCommandContext.AsyncSubmission submission = null;
        try {
            nextSectionBuffer = createStorageUploadBuffer(allocationBytes(requiredSectionBytes));
            nextFaceBuffer = createStorageUploadBuffer(allocationBytes(requiredFaceBytes));
            nextTextureRecordBuffer = createStorageUploadBuffer(allocationBytes(requiredTextureRecordBytes));
            nextTexturePixelBuffer = createStorageUploadBuffer(allocationBytes(requiredTexturePixelBytes));
            sectionStagingBuffer = createStagingUploadBuffer(requiredSectionBytes);
            faceStagingBuffer = createStagingUploadBuffer(requiredFaceBytes);
            textureRecordStagingBuffer = createStagingUploadBuffer(requiredTextureRecordBytes);
            texturePixelStagingBuffer = createStagingUploadBuffer(requiredTexturePixelBytes);
            sectionStagingBuffer.writeInts(snapshot.sectionRecords);
            faceStagingBuffer.writeInts(snapshot.faceRecords);
            textureRecordStagingBuffer.writeInts(textureRecords);
            texturePixelStagingBuffer.writeInts(texturePixels);

            RtGpuBuffer targetSectionBuffer = nextSectionBuffer;
            RtGpuBuffer targetFaceBuffer = nextFaceBuffer;
            RtGpuBuffer targetTextureRecordBuffer = nextTextureRecordBuffer;
            RtGpuBuffer targetTexturePixelBuffer = nextTexturePixelBuffer;
            RtGpuBuffer sourceSectionBuffer = sectionStagingBuffer;
            RtGpuBuffer sourceFaceBuffer = faceStagingBuffer;
            RtGpuBuffer sourceTextureRecordBuffer = textureRecordStagingBuffer;
            RtGpuBuffer sourceTexturePixelBuffer = texturePixelStagingBuffer;
            long sectionBytes = requiredSectionBytes;
            long faceBytes = requiredFaceBytes;
            long textureRecordBytes = requiredTextureRecordBytes;
            long texturePixelBytes = requiredTexturePixelBytes;
            long uploadStartNanos = System.nanoTime();
            submission = commandContext.submitOneTimeAsync((commandBuffer, stack) -> {
                recordBufferCopy(commandBuffer, sourceSectionBuffer.buffer(), targetSectionBuffer.buffer(), sectionBytes, stack);
                recordBufferCopy(commandBuffer, sourceFaceBuffer.buffer(), targetFaceBuffer.buffer(), faceBytes, stack);
                recordBufferCopy(
                        commandBuffer,
                        sourceTextureRecordBuffer.buffer(),
                        targetTextureRecordBuffer.buffer(),
                        textureRecordBytes,
                        stack
                );
                recordBufferCopy(
                        commandBuffer,
                        sourceTexturePixelBuffer.buffer(),
                        targetTexturePixelBuffer.buffer(),
                        texturePixelBytes,
                        stack
                );
                recordShaderReadBarrier(commandBuffer, stack);
            });

            PendingUpload pendingUpload = new PendingUpload(
                    submission,
                    nextSectionBuffer,
                    nextFaceBuffer,
                    nextTextureRecordBuffer,
                    nextTexturePixelBuffer,
                    sectionStagingBuffer,
                    faceStagingBuffer,
                    textureRecordStagingBuffer,
                    texturePixelStagingBuffer,
                    snapshot,
                    uploadStartNanos
            );
            submission = null;
            nextSectionBuffer = null;
            nextFaceBuffer = null;
            nextTextureRecordBuffer = null;
            nextTexturePixelBuffer = null;
            sectionStagingBuffer = null;
            faceStagingBuffer = null;
            textureRecordStagingBuffer = null;
            texturePixelStagingBuffer = null;
            asyncUploadSubmissions++;
            return pendingUpload;
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            if (submission != null) {
                closeSuppressing(ex, submission);
            }
            closeSuppressing(ex, texturePixelStagingBuffer);
            closeSuppressing(ex, textureRecordStagingBuffer);
            closeSuppressing(ex, faceStagingBuffer);
            closeSuppressing(ex, sectionStagingBuffer);
            closeSuppressing(ex, nextTexturePixelBuffer);
            closeSuppressing(ex, nextTextureRecordBuffer);
            closeSuppressing(ex, nextFaceBuffer);
            closeSuppressing(ex, nextSectionBuffer);
            throw ex;
        }
    }

    synchronized ActivatedUpload activateUploadIfReady(PendingUpload pendingUpload) {
        Objects.requireNonNull(pendingUpload, "pendingUpload");
        if (closed) {
            throw new IllegalStateException("RT scene material table is already closed");
        }
        if (!pendingUpload.completeIfReady()) {
            asyncUploadPollsNotReady++;
            return null;
        }
        return activateCompletedUpload(pendingUpload);
    }

    synchronized long sectionRecordBuffer() {
        requireUploaded();
        return sectionRecordBuffer.buffer();
    }

    synchronized long sectionRecordBufferBytes() {
        requireUploaded();
        return sectionRecordBuffer.sizeBytes();
    }

    synchronized long faceRecordBuffer() {
        requireUploaded();
        return faceRecordBuffer.buffer();
    }

    synchronized long faceRecordBufferBytes() {
        requireUploaded();
        return faceRecordBuffer.sizeBytes();
    }

    synchronized long textureRecordBuffer() {
        requireUploaded();
        return textureRecordBuffer.buffer();
    }

    synchronized long textureRecordBufferBytes() {
        requireUploaded();
        return textureRecordBuffer.sizeBytes();
    }

    synchronized long texturePixelBuffer() {
        requireUploaded();
        return texturePixelBuffer.buffer();
    }

    synchronized long texturePixelBufferBytes() {
        requireUploaded();
        return texturePixelBuffer.sizeBytes();
    }

    synchronized String summary(String name) {
        return name
                + "{sections=" + uploadedSectionRecords
                + ", faces=" + uploadedFaceRecords
                + ", uploads=" + uploads
                + ", asyncUploadSubmissions=" + asyncUploadSubmissions
                + ", asyncUploadCompletions=" + asyncUploadCompletions
                + ", asyncUploadPollsNotReady=" + asyncUploadPollsNotReady
                + ", asyncUploadCloseWaits=" + asyncUploadCloseWaits
                + ", reallocations=" + reallocations
                + ", peakSections=" + peakSectionRecords
                + ", peakFaces=" + peakFaceRecords
                + ", fallbackColorFaces=" + uploadedFallbackColorFaces
                + ", textureRecords=" + uploadedTextureRecords
                + ", texturePixels=" + uploadedTexturePixels
                + ", fluidFaces=" + uploadedFluidFaces
                + ", emissiveFaces=" + uploadedEmissiveFaces
                + ", peakFallbackColorFaces=" + peakFallbackColorFaces
                + ", peakTextureRecords=" + peakTextureRecords
                + ", peakTexturePixels=" + peakTexturePixels
                + ", lastAsyncUploadLatencyMillis=" + lastAsyncUploadLatencyMillis
                + ", maxAsyncUploadLatencyMillis=" + maxAsyncUploadLatencyMillis
                + ", totalAsyncUploadLatencyMillis=" + totalAsyncUploadLatencyMillis
                + ", sectionBufferBytes=" + (sectionRecordBuffer == null ? 0L : sectionRecordBuffer.sizeBytes())
                + ", faceBufferBytes=" + (faceRecordBuffer == null ? 0L : faceRecordBuffer.sizeBytes())
                + ", textureRecordBufferBytes=" + (textureRecordBuffer == null ? 0L : textureRecordBuffer.sizeBytes())
                + ", texturePixelBufferBytes=" + (texturePixelBuffer == null ? 0L : texturePixelBuffer.sizeBytes())
                + "}";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        RuntimeException failure = null;
        failure = closeCollecting(failure, texturePixelBuffer);
        failure = closeCollecting(failure, textureRecordBuffer);
        failure = closeCollecting(failure, faceRecordBuffer);
        failure = closeCollecting(failure, sectionRecordBuffer);
        texturePixelBuffer = null;
        textureRecordBuffer = null;
        faceRecordBuffer = null;
        sectionRecordBuffer = null;
        if (failure != null) {
            throw failure;
        }
    }

    private RtGpuBuffer createStorageUploadBuffer(long requiredBytes) {
        return RtGpuBuffer.createDeviceAddressBuffer(
                device,
                allocator,
                requiredBytes,
                VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
        );
    }

    private RtGpuBuffer createStagingUploadBuffer(long requiredBytes) {
        return RtGpuBuffer.createHostVisibleUploadBuffer(
                device,
                allocator,
                requiredBytes,
                VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT
        );
    }

    private ActivatedUpload activateCompletedUpload(PendingUpload pendingUpload) {
        if (!pendingUpload.completed()) {
            throw new IllegalStateException("cannot activate an incomplete RT material upload");
        }
        pendingUpload.releaseStagingBuffers();
        RtGpuBuffer previousSectionBuffer = sectionRecordBuffer;
        RtGpuBuffer previousFaceBuffer = faceRecordBuffer;
        RtGpuBuffer previousTextureRecordBuffer = textureRecordBuffer;
        RtGpuBuffer previousTexturePixelBuffer = texturePixelBuffer;
        Snapshot previousSnapshot = uploadedSnapshot;
        sectionRecordBuffer = pendingUpload.sectionRecordBuffer();
        faceRecordBuffer = pendingUpload.faceRecordBuffer();
        textureRecordBuffer = pendingUpload.textureRecordBuffer();
        texturePixelBuffer = pendingUpload.texturePixelBuffer();
        pendingUpload.markActivated();
        return new ActivatedUpload(
                pendingUpload.snapshot(),
                previousSnapshot,
                previousSectionBuffer,
                previousFaceBuffer,
                previousTextureRecordBuffer,
                previousTexturePixelBuffer,
                pendingUpload.sectionRecordBuffer(),
                pendingUpload.faceRecordBuffer(),
                pendingUpload.textureRecordBuffer(),
                pendingUpload.texturePixelBuffer()
        );
    }

    private void commitActivatedUpload(
            Snapshot snapshot,
            RtGpuBuffer previousSectionBuffer,
            RtGpuBuffer previousFaceBuffer,
            RtGpuBuffer previousTextureRecordBuffer,
            RtGpuBuffer previousTexturePixelBuffer
    ) {
        uploadedSnapshot = snapshot;
        uploads++;
        reallocations += 4L;
        uploadedSectionRecords = snapshot.sectionCount();
        uploadedFaceRecords = snapshot.faceCount();
        uploadedFallbackColorFaces = snapshot.fallbackColorFaceCount();
        uploadedTextureRecords = snapshot.textureSnapshot().textureCount();
        uploadedTexturePixels = snapshot.textureSnapshot().texturePixelCount();
        uploadedFluidFaces = snapshot.fluidFaceCount();
        uploadedEmissiveFaces = snapshot.emissiveFaceCount();
        peakSectionRecords = Math.max(peakSectionRecords, uploadedSectionRecords);
        peakFaceRecords = Math.max(peakFaceRecords, uploadedFaceRecords);
        peakFallbackColorFaces = Math.max(peakFallbackColorFaces, uploadedFallbackColorFaces);
        peakTextureRecords = Math.max(peakTextureRecords, uploadedTextureRecords);
        peakTexturePixels = Math.max(peakTexturePixels, uploadedTexturePixels);
        RuntimeException failure = null;
        failure = closeCollecting(failure, previousTexturePixelBuffer);
        failure = closeCollecting(failure, previousTextureRecordBuffer);
        failure = closeCollecting(failure, previousFaceBuffer);
        failure = closeCollecting(failure, previousSectionBuffer);
        if (failure != null) {
            throw failure;
        }
    }

    private void rollbackActivatedUpload(
            Snapshot previousSnapshot,
            RtGpuBuffer previousSectionBuffer,
            RtGpuBuffer previousFaceBuffer,
            RtGpuBuffer previousTextureRecordBuffer,
            RtGpuBuffer previousTexturePixelBuffer,
            RtGpuBuffer activatedSectionBuffer,
            RtGpuBuffer activatedFaceBuffer,
            RtGpuBuffer activatedTextureRecordBuffer,
            RtGpuBuffer activatedTexturePixelBuffer
    ) {
        if (sectionRecordBuffer == activatedSectionBuffer) {
            sectionRecordBuffer = previousSectionBuffer;
        }
        if (faceRecordBuffer == activatedFaceBuffer) {
            faceRecordBuffer = previousFaceBuffer;
        }
        if (textureRecordBuffer == activatedTextureRecordBuffer) {
            textureRecordBuffer = previousTextureRecordBuffer;
        }
        if (texturePixelBuffer == activatedTexturePixelBuffer) {
            texturePixelBuffer = previousTexturePixelBuffer;
        }
        uploadedSnapshot = previousSnapshot;
        RuntimeException failure = null;
        failure = closeCollecting(failure, activatedTexturePixelBuffer);
        failure = closeCollecting(failure, activatedTextureRecordBuffer);
        failure = closeCollecting(failure, activatedFaceBuffer);
        failure = closeCollecting(failure, activatedSectionBuffer);
        if (failure != null) {
            throw failure;
        }
    }

    private static long allocationBytes(long requiredBytes) {
        if (requiredBytes <= 0L) {
            throw new IllegalArgumentException("requiredBytes must be positive");
        }
        long doubled = checkedMultiply(requiredBytes, 2L);
        long padded = Math.max(requiredBytes, Math.min(doubled, MAX_OVERALLOCATED_BUFFER_BYTES));
        return alignUp(padded, MAX_UPDATE_BUFFER_BYTES);
    }

    private void requireUploaded() {
        if (sectionRecordBuffer == null
                || faceRecordBuffer == null
                || textureRecordBuffer == null
                || texturePixelBuffer == null) {
            throw new IllegalStateException("RT scene material table has not been uploaded");
        }
    }

    static Snapshot bootstrapSnapshot() {
        return Snapshot.fromSectionMaterials(List.of(new SectionMaterial(new int[]{
                BOOTSTRAP_SENTINEL_BLOCK_STATE_ID,
                packFaceMetadata(
                        BOOTSTRAP_SENTINEL_FLUID_AMOUNT,
                        BOOTSTRAP_SENTINEL_DIRECTION,
                        BOOTSTRAP_SENTINEL_LIGHT_EMISSION,
                        BOOTSTRAP_SENTINEL_FLAGS
                ),
                0,
                packTextureInfo(0, false),
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F)
        })));
    }

    static int bootstrapHitRgba8() {
        return rgba8(32, 128, 255, 255);
    }

    static int missRgba8() {
        return rgba8(92, 148, 224, 255);
    }

    private static int rgba8(int red, int green, int blue, int alpha) {
        return red | (green << 8) | (blue << 16) | (alpha << 24);
    }

    private static void recordBufferCopy(
            VkCommandBuffer commandBuffer,
            long sourceBuffer,
            long targetBuffer,
            long bytes,
            MemoryStack stack
    ) {
        VkBufferCopy.Buffer copyRegion = VkBufferCopy.calloc(1, stack);
        copyRegion.get(0)
                .srcOffset(0L)
                .dstOffset(0L)
                .size(bytes);
        VK10.vkCmdCopyBuffer(commandBuffer, sourceBuffer, targetBuffer, copyRegion);
    }

    private static void recordShaderReadBarrier(VkCommandBuffer commandBuffer, MemoryStack stack) {
        VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack);
        barrier.get(0)
                .sType$Default()
                .srcAccessMask(VK10.VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(VK10.VK_ACCESS_SHADER_READ_BIT);
        VK10.vkCmdPipelineBarrier(
                commandBuffer,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                0,
                barrier,
                null,
                null
        );
    }

    private static void close(RtGpuBuffer buffer) {
        if (buffer != null) {
            buffer.close();
        }
    }

    private static RuntimeException closeCollecting(RuntimeException failure, RtGpuBuffer buffer) {
        if (buffer == null) {
            return failure;
        }
        try {
            buffer.close();
            return failure;
        } catch (RuntimeException ex) {
            if (failure == null) {
                return ex;
            }
            failure.addSuppressed(ex);
            return failure;
        }
    }

    private static void closeSuppressing(Throwable failure, AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception ex) {
            failure.addSuppressed(ex);
        }
    }

    final class PendingUpload implements AutoCloseable {
        private final RtCommandContext.AsyncSubmission submission;
        private final RtGpuBuffer sectionRecordBuffer;
        private final RtGpuBuffer faceRecordBuffer;
        private final RtGpuBuffer textureRecordBuffer;
        private final RtGpuBuffer texturePixelBuffer;
        private RtGpuBuffer sectionStagingBuffer;
        private RtGpuBuffer faceStagingBuffer;
        private RtGpuBuffer textureRecordStagingBuffer;
        private RtGpuBuffer texturePixelStagingBuffer;
        private final Snapshot snapshot;
        private final long uploadStartNanos;
        private boolean completed;
        private boolean activated;
        private boolean closed;

        private PendingUpload(
                RtCommandContext.AsyncSubmission submission,
                RtGpuBuffer sectionRecordBuffer,
                RtGpuBuffer faceRecordBuffer,
                RtGpuBuffer textureRecordBuffer,
                RtGpuBuffer texturePixelBuffer,
                RtGpuBuffer sectionStagingBuffer,
                RtGpuBuffer faceStagingBuffer,
                RtGpuBuffer textureRecordStagingBuffer,
                RtGpuBuffer texturePixelStagingBuffer,
                Snapshot snapshot,
                long uploadStartNanos
        ) {
            this.submission = Objects.requireNonNull(submission, "submission");
            this.sectionRecordBuffer = Objects.requireNonNull(sectionRecordBuffer, "sectionRecordBuffer");
            this.faceRecordBuffer = Objects.requireNonNull(faceRecordBuffer, "faceRecordBuffer");
            this.textureRecordBuffer = Objects.requireNonNull(textureRecordBuffer, "textureRecordBuffer");
            this.texturePixelBuffer = Objects.requireNonNull(texturePixelBuffer, "texturePixelBuffer");
            this.sectionStagingBuffer = Objects.requireNonNull(sectionStagingBuffer, "sectionStagingBuffer");
            this.faceStagingBuffer = Objects.requireNonNull(faceStagingBuffer, "faceStagingBuffer");
            this.textureRecordStagingBuffer = Objects.requireNonNull(textureRecordStagingBuffer, "textureRecordStagingBuffer");
            this.texturePixelStagingBuffer = Objects.requireNonNull(texturePixelStagingBuffer, "texturePixelStagingBuffer");
            this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
            this.uploadStartNanos = uploadStartNanos;
        }

        private boolean completeIfReady() {
            if (completed) {
                return true;
            }
            if (!submission.pollComplete()) {
                return false;
            }
            recordCompletedUpload();
            return true;
        }

        private void waitUntilComplete() {
            if (completed) {
                return;
            }
            asyncUploadCloseWaits++;
            submission.close();
            recordCompletedUpload();
        }

        private void recordCompletedUpload() {
            if (completed) {
                return;
            }
            completed = true;
            asyncUploadCompletions++;
            long elapsedMillis = (System.nanoTime() - uploadStartNanos) / 1_000_000L;
            lastAsyncUploadLatencyMillis = elapsedMillis;
            maxAsyncUploadLatencyMillis = Math.max(maxAsyncUploadLatencyMillis, elapsedMillis);
            totalAsyncUploadLatencyMillis += elapsedMillis;
        }

        private boolean completed() {
            return completed;
        }

        private RtGpuBuffer sectionRecordBuffer() {
            return sectionRecordBuffer;
        }

        private RtGpuBuffer faceRecordBuffer() {
            return faceRecordBuffer;
        }

        private RtGpuBuffer textureRecordBuffer() {
            return textureRecordBuffer;
        }

        private RtGpuBuffer texturePixelBuffer() {
            return texturePixelBuffer;
        }

        private Snapshot snapshot() {
            return snapshot;
        }

        private void releaseStagingBuffers() {
            RuntimeException failure = null;
            failure = closeCollecting(failure, texturePixelStagingBuffer);
            failure = closeCollecting(failure, textureRecordStagingBuffer);
            failure = closeCollecting(failure, faceStagingBuffer);
            failure = closeCollecting(failure, sectionStagingBuffer);
            texturePixelStagingBuffer = null;
            textureRecordStagingBuffer = null;
            faceStagingBuffer = null;
            sectionStagingBuffer = null;
            if (failure != null) {
                throw failure;
            }
        }

        private void markActivated() {
            activated = true;
            closed = true;
        }

        @Override
        public synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            RuntimeException failure = null;
            try {
                if (!completed) {
                    asyncUploadCloseWaits++;
                    submission.close();
                    recordCompletedUpload();
                }
            } catch (RuntimeException ex) {
                failure = ex;
            }
            failure = closeCollecting(failure, texturePixelStagingBuffer);
            failure = closeCollecting(failure, textureRecordStagingBuffer);
            failure = closeCollecting(failure, faceStagingBuffer);
            failure = closeCollecting(failure, sectionStagingBuffer);
            if (!activated) {
                failure = closeCollecting(failure, texturePixelBuffer);
                failure = closeCollecting(failure, textureRecordBuffer);
                failure = closeCollecting(failure, faceRecordBuffer);
                failure = closeCollecting(failure, sectionRecordBuffer);
            }
            texturePixelStagingBuffer = null;
            textureRecordStagingBuffer = null;
            faceStagingBuffer = null;
            sectionStagingBuffer = null;
            if (failure != null) {
                throw failure;
            }
        }
    }

    final class ActivatedUpload {
        private final Snapshot snapshot;
        private final Snapshot previousSnapshot;
        private final RtGpuBuffer previousSectionBuffer;
        private final RtGpuBuffer previousFaceBuffer;
        private final RtGpuBuffer previousTextureRecordBuffer;
        private final RtGpuBuffer previousTexturePixelBuffer;
        private final RtGpuBuffer activatedSectionBuffer;
        private final RtGpuBuffer activatedFaceBuffer;
        private final RtGpuBuffer activatedTextureRecordBuffer;
        private final RtGpuBuffer activatedTexturePixelBuffer;
        private boolean resolved;

        private ActivatedUpload(
                Snapshot snapshot,
                Snapshot previousSnapshot,
                RtGpuBuffer previousSectionBuffer,
                RtGpuBuffer previousFaceBuffer,
                RtGpuBuffer previousTextureRecordBuffer,
                RtGpuBuffer previousTexturePixelBuffer,
                RtGpuBuffer activatedSectionBuffer,
                RtGpuBuffer activatedFaceBuffer,
                RtGpuBuffer activatedTextureRecordBuffer,
                RtGpuBuffer activatedTexturePixelBuffer
        ) {
            this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
            this.previousSnapshot = Objects.requireNonNull(previousSnapshot, "previousSnapshot");
            this.previousSectionBuffer = previousSectionBuffer;
            this.previousFaceBuffer = previousFaceBuffer;
            this.previousTextureRecordBuffer = previousTextureRecordBuffer;
            this.previousTexturePixelBuffer = previousTexturePixelBuffer;
            this.activatedSectionBuffer = Objects.requireNonNull(activatedSectionBuffer, "activatedSectionBuffer");
            this.activatedFaceBuffer = Objects.requireNonNull(activatedFaceBuffer, "activatedFaceBuffer");
            this.activatedTextureRecordBuffer = Objects.requireNonNull(activatedTextureRecordBuffer, "activatedTextureRecordBuffer");
            this.activatedTexturePixelBuffer = Objects.requireNonNull(activatedTexturePixelBuffer, "activatedTexturePixelBuffer");
        }

        boolean materialBuffersChanged() {
            return true;
        }

        synchronized void commit() {
            if (resolved) {
                return;
            }
            resolved = true;
            commitActivatedUpload(
                    snapshot,
                    previousSectionBuffer,
                    previousFaceBuffer,
                    previousTextureRecordBuffer,
                    previousTexturePixelBuffer
            );
        }

        synchronized void rollback() {
            if (resolved) {
                return;
            }
            resolved = true;
            rollbackActivatedUpload(
                    previousSnapshot,
                    previousSectionBuffer,
                    previousFaceBuffer,
                    previousTextureRecordBuffer,
                    previousTexturePixelBuffer,
                    activatedSectionBuffer,
                    activatedFaceBuffer,
                    activatedTextureRecordBuffer,
                    activatedTexturePixelBuffer
            );
        }
    }

    private static int packFaceMetadata(int fluidAmount, int faceDirection, int lightEmission, int materialFlags) {
        if (fluidAmount < 0 || fluidAmount > 255) {
            throw new IllegalArgumentException("fluidAmount must be unsigned byte compatible: " + fluidAmount);
        }
        if (faceDirection < 0 || faceDirection > 255) {
            throw new IllegalArgumentException("faceDirection must be unsigned byte compatible: " + faceDirection);
        }
        if (lightEmission < 0 || lightEmission > 255) {
            throw new IllegalArgumentException("lightEmission must be unsigned byte compatible: " + lightEmission);
        }
        if (materialFlags < 0 || materialFlags > 255) {
            throw new IllegalArgumentException("materialFlags must be unsigned byte compatible: " + materialFlags);
        }
        return fluidAmount | (faceDirection << 8) | (lightEmission << 16) | (materialFlags << 24);
    }

    private static int packTextureInfo(int textureId, boolean tinted) {
        if (textureId < 0) {
            throw new IllegalArgumentException("textureId must not be negative: " + textureId);
        }
        if ((textureId & 0x8000_0000) != 0) {
            throw new IllegalArgumentException("textureId is too large to reserve tint bit: " + textureId);
        }
        return textureId | (tinted ? 0x8000_0000 : 0);
    }

    private static long checkedMultiply(long left, long right) {
        long result = left * right;
        if (left != 0L && result / left != right) {
            throw new IllegalArgumentException("size overflow");
        }
        return result;
    }

    private static long alignUp(long value, long alignment) {
        if (alignment <= 0L) {
            throw new IllegalArgumentException("alignment must be positive");
        }
        long remainder = value % alignment;
        if (remainder == 0L) {
            return value;
        }
        long delta = alignment - remainder;
        long result = value + delta;
        if (result < value) {
            throw new IllegalArgumentException("size overflow");
        }
        return result;
    }

    record SectionMaterial(int[] faceRecords) {
        SectionMaterial {
            faceRecords = copyRecords(faceRecords, "faceRecords", INTS_PER_FACE_RECORD);
            if (faceRecords.length == 0) {
                throw new IllegalArgumentException("section material must contain at least one face record");
            }
        }

        static SectionMaterial fromMesh(SectionTriangleMesh mesh) {
            Objects.requireNonNull(mesh, "mesh");
            int faceCount = mesh.faceCount();
            int[] blockStateIds = mesh.faceBlockStateIds();
            byte[] fluidAmounts = mesh.faceFluidAmounts();
            byte[] faceDirections = mesh.faceDirections();
            int[] mapColors = mesh.faceMapColors();
            byte[] lightEmissions = mesh.faceLightEmissions();
            byte[] materialFlags = mesh.faceMaterialFlags();
            int[] textureIds = mesh.faceTextureIds();
            int[] uv0 = mesh.faceUv0();
            int[] uv1 = mesh.faceUv1();
            int[] uv2 = mesh.faceUv2();
            int[] uv3 = mesh.faceUv3();
            byte[] tintFlags = mesh.faceTintFlags();
            int[] faceRecords = new int[checkedIntMultiply(faceCount, INTS_PER_FACE_RECORD)];
            for (int face = 0; face < faceCount; face++) {
                int direction = Byte.toUnsignedInt(faceDirections[face]);
                if (direction > 5) {
                    throw new IllegalArgumentException("section face direction outside enum ordinal range: " + direction);
                }
                int recordOffset = face * INTS_PER_FACE_RECORD;
                faceRecords[recordOffset] = blockStateIds[face];
                faceRecords[recordOffset + 1] = packFaceMetadata(
                        Byte.toUnsignedInt(fluidAmounts[face]),
                        direction,
                        Byte.toUnsignedInt(lightEmissions[face]),
                        Byte.toUnsignedInt(materialFlags[face])
                );
                faceRecords[recordOffset + 2] = mapColors[face] & 0x00FF_FFFF;
                faceRecords[recordOffset + 3] = packTextureInfo(textureIds[face], Byte.toUnsignedInt(tintFlags[face]) != 0);
                faceRecords[recordOffset + 4] = uv0[face];
                faceRecords[recordOffset + 5] = uv1[face];
                faceRecords[recordOffset + 6] = uv2[face];
                faceRecords[recordOffset + 7] = uv3[face];
            }
            return new SectionMaterial(faceRecords);
        }

        int faceCount() {
            return faceRecords.length / INTS_PER_FACE_RECORD;
        }

        int fallbackColorFaceCount() {
            int count = 0;
            for (int offset = 0; offset < faceRecords.length; offset += INTS_PER_FACE_RECORD) {
                if ((faceRecords[offset + 3] & 0x7FFF_FFFF) == 0) {
                    count++;
                }
            }
            return count;
        }

        int fluidFaceCount() {
            int count = 0;
            for (int offset = 0; offset < faceRecords.length; offset += INTS_PER_FACE_RECORD) {
                if ((faceRecords[offset + 1] & 0xFF) > 0) {
                    count++;
                }
            }
            return count;
        }

        int emissiveFaceCount() {
            int count = 0;
            for (int offset = 0; offset < faceRecords.length; offset += INTS_PER_FACE_RECORD) {
                if (((faceRecords[offset + 1] >>> 16) & 0xFF) > 0) {
                    count++;
                }
            }
            return count;
        }

        int estimatedBytes() {
            return faceRecords.length * Integer.BYTES;
        }

        @Override
        public int[] faceRecords() {
            return Arrays.copyOf(faceRecords, faceRecords.length);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof SectionMaterial that && Arrays.equals(faceRecords, that.faceRecords);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(faceRecords);
        }
    }

    record Snapshot(int[] sectionRecords, int[] faceRecords, RtTextureCatalog.Snapshot textureSnapshot) {
        Snapshot {
            sectionRecords = copyRecords(sectionRecords, "sectionRecords", INTS_PER_SECTION_RECORD);
            faceRecords = copyRecords(faceRecords, "faceRecords", INTS_PER_FACE_RECORD);
            textureSnapshot = Objects.requireNonNull(textureSnapshot, "textureSnapshot");
            validateSectionRanges(sectionRecords, faceRecords.length / INTS_PER_FACE_RECORD);
        }

        static Snapshot empty() {
            return new Snapshot(new int[0], new int[0], RtTextureCatalog.snapshot());
        }

        static Snapshot fromSectionMaterials(List<SectionMaterial> sectionMaterials) {
            Objects.requireNonNull(sectionMaterials, "sectionMaterials");
            if (sectionMaterials.isEmpty()) {
                return empty();
            }

            List<SectionMaterial> materials = new ArrayList<>(sectionMaterials.size());
            int totalFaces = 0;
            for (SectionMaterial material : sectionMaterials) {
                SectionMaterial checked = Objects.requireNonNull(material, "section material");
                materials.add(checked);
                totalFaces = checkedIntAdd(totalFaces, checked.faceCount());
            }

            int[] sectionRecords = new int[checkedIntMultiply(materials.size(), INTS_PER_SECTION_RECORD)];
            int[] faceRecords = new int[checkedIntMultiply(totalFaces, INTS_PER_FACE_RECORD)];
            int faceCursor = 0;
            for (int section = 0; section < materials.size(); section++) {
                SectionMaterial material = materials.get(section);
                int sectionOffset = section * INTS_PER_SECTION_RECORD;
                sectionRecords[sectionOffset] = faceCursor;
                sectionRecords[sectionOffset + 1] = material.faceCount();

                System.arraycopy(
                        material.faceRecords,
                        0,
                        faceRecords,
                        faceCursor * INTS_PER_FACE_RECORD,
                        material.faceRecords.length
                );
                faceCursor = checkedIntAdd(faceCursor, material.faceCount());
            }
            return new Snapshot(sectionRecords, faceRecords, RtTextureCatalog.snapshot());
        }

        int sectionCount() {
            return sectionRecords.length / INTS_PER_SECTION_RECORD;
        }

        int faceCount() {
            return faceRecords.length / INTS_PER_FACE_RECORD;
        }

        int fallbackColorFaceCount() {
            int count = 0;
            for (int offset = 0; offset < faceRecords.length; offset += INTS_PER_FACE_RECORD) {
                if ((faceRecords[offset + 3] & 0x7FFF_FFFF) == 0) {
                    count++;
                }
            }
            return count;
        }

        int fluidFaceCount() {
            int count = 0;
            for (int offset = 0; offset < faceRecords.length; offset += INTS_PER_FACE_RECORD) {
                if ((faceRecords[offset + 1] & 0xFF) > 0) {
                    count++;
                }
            }
            return count;
        }

        int emissiveFaceCount() {
            int count = 0;
            for (int offset = 0; offset < faceRecords.length; offset += INTS_PER_FACE_RECORD) {
                if (((faceRecords[offset + 1] >>> 16) & 0xFF) > 0) {
                    count++;
                }
            }
            return count;
        }

        @Override
        public int[] sectionRecords() {
            return Arrays.copyOf(sectionRecords, sectionRecords.length);
        }

        @Override
        public int[] faceRecords() {
            return Arrays.copyOf(faceRecords, faceRecords.length);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Snapshot that
                    && Arrays.equals(sectionRecords, that.sectionRecords)
                    && Arrays.equals(faceRecords, that.faceRecords)
                    && textureSnapshot.equals(that.textureSnapshot);
        }

        @Override
        public int hashCode() {
            int result = Arrays.hashCode(sectionRecords);
            result = 31 * result + Arrays.hashCode(faceRecords);
            result = 31 * result + textureSnapshot.hashCode();
            return result;
        }
    }

    private static int[] copyRecords(int[] source, String name, int intsPerRecord) {
        Objects.requireNonNull(source, name);
        if (intsPerRecord <= 0) {
            throw new IllegalArgumentException("intsPerRecord must be positive");
        }
        if (source.length % intsPerRecord != 0) {
            throw new IllegalArgumentException(name + " length must be divisible by " + intsPerRecord);
        }
        return Arrays.copyOf(source, source.length);
    }

    private static void validateSectionRanges(int[] sectionRecords, int faceCount) {
        for (int offset = 0; offset < sectionRecords.length; offset += INTS_PER_SECTION_RECORD) {
            int faceOffset = sectionRecords[offset];
            int sectionFaceCount = sectionRecords[offset + 1];
            if (faceOffset < 0 || sectionFaceCount <= 0) {
                throw new IllegalArgumentException("section material range must be non-empty");
            }
            if (faceOffset > faceCount || faceOffset + sectionFaceCount > faceCount) {
                throw new IllegalArgumentException("section material range exceeds face table");
            }
        }
    }

    private static int checkedIntAdd(int left, int right) {
        int result = left + right;
        if (((left ^ result) & (right ^ result)) < 0) {
            throw new IllegalArgumentException("size overflow");
        }
        return result;
    }

    private static int checkedIntMultiply(int left, int right) {
        int result = left * right;
        if (left != 0 && result / left != right) {
            throw new IllegalArgumentException("size overflow");
        }
        return result;
    }
}
