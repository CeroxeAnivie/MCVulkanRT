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
    private static final int INTS_PER_SECTION_RECORD = 4;
    private static final int INTS_PER_FACE_RECORD = 12;
    private static final int MAX_UPDATE_BUFFER_BYTES = 65_536;
    private static final long MAX_OVERALLOCATED_BUFFER_BYTES = 256L * 1024L * 1024L;
    private static final int MAX_REUSABLE_MATERIAL_BUFFER_BATCHES = 3;
    private static final int BOOTSTRAP_SENTINEL_DIRECTION = 255;
    private static final int BOOTSTRAP_SENTINEL_BLOCK_STATE_ID = 0;
    private static final int BOOTSTRAP_SENTINEL_FLUID_AMOUNT = 0;
    private static final int BOOTSTRAP_SENTINEL_LIGHT_EMISSION = 0;
    private static final int BOOTSTRAP_SENTINEL_FLAGS = 0;
    private static final int TEXTURE_INFO_TEXTURE_ID_MASK = 0x3FFF_FFFF;
    private static final int TEXTURE_INFO_ALPHA_CUTOUT_BIT = 0x4000_0000;
    private static final int TEXTURE_INFO_TINT_BIT = 0x8000_0000;

    private final VkDevice device;
    private final long allocator;
    private RtGpuBuffer sectionRecordBuffer;
    private RtGpuBuffer faceRecordBuffer;
    private RtGpuBuffer textureRecordBuffer;
    private RtGpuBuffer texturePixelBuffer;
    private final List<MaterialBuffers> retiredMaterialBuffers = new ArrayList<>();
    private final List<MaterialBuffers> reusableMaterialBuffers = new ArrayList<>();
    private SnapshotSignature uploadedSnapshot = SnapshotSignature.empty();
    private Snapshot uploadedMaterialSnapshot = Snapshot.empty();
    private long uploads;
    private long asyncUploadSubmissions;
    private long asyncUploadCompletions;
    private long asyncUploadPollsNotReady;
    private long asyncUploadCloseWaits;
    private long reallocations;
    private long fullMaterialUploads;
    private long incrementalMaterialUploads;
    private long inPlaceMaterialUploads;
    private long copiedPreviousMaterialBufferBatches;
    private long dirtySectionRecordUploads;
    private long dirtyFaceRecordUploads;
    private long dirtyTextureRecordUploads;
    private long dirtyTexturePixelUploads;
    private long stagedMaterialUploadBytes;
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
    private long retiredMaterialBufferBatches;
    private long releasedRetiredMaterialBufferBatches;
    private long pooledMaterialBufferBatches;
    private long reusedMaterialBufferBatches;
    private long closedReusableMaterialBufferBatches;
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
        SnapshotSignature snapshotSignature = snapshot.signature();
        if (snapshotSignature.equals(uploadedSnapshot)) {
            return null;
        }

        long requiredSectionBytes = checkedMultiply(
                checkedMultiply(snapshot.sectionCount(), INTS_PER_SECTION_RECORD),
                Integer.BYTES
        );
        long requiredFaceBytes = checkedMultiply(
                checkedMultiply(snapshot.faceCount(), INTS_PER_FACE_RECORD),
                Integer.BYTES
        );
        Snapshot previousSnapshot = uploadedMaterialSnapshot;
        MaterialBuffers previousBuffers = currentMaterialBuffers();
        boolean canCopyPreviousBuffers = previousBuffers != null && uploadedSnapshot.sectionCount() > 0;
        RtTextureCatalog.Snapshot textureSnapshot = snapshot.textureSnapshot();
        int[] textureRecords = textureSnapshot.textureRecords();
        int[] texturePixels = textureSnapshot.texturePixels();
        long requiredTextureRecordBytes = checkedMultiply(textureRecords.length, Integer.BYTES);
        long requiredTexturePixelBytes = checkedMultiply(texturePixels.length, Integer.BYTES);
        MaterialBuffers nextBuffers = null;
        MaterialBuffers targetBuffers = null;
        RtGpuBuffer sectionStagingBuffer = null;
        RtGpuBuffer faceStagingBuffer = null;
        RtGpuBuffer textureRecordStagingBuffer = null;
        RtGpuBuffer texturePixelStagingBuffer = null;
        RtCommandContext.AsyncSubmission submission = null;
        int allocatedBufferCount = 0;
        DirtyUploadPlan sectionUploadPlan = null;
        DirtyUploadPlan faceUploadPlan = null;
        DirtyUploadPlan textureRecordUploadPlan = null;
        DirtyUploadPlan texturePixelUploadPlan = null;
        try {
            boolean canUpdateInPlace = previousBuffers != null
                    && previousBuffers.canStore(
                            requiredSectionBytes,
                            requiredFaceBytes,
                            requiredTextureRecordBytes,
                            requiredTexturePixelBytes
                    );
            if (canUpdateInPlace) {
                targetBuffers = previousBuffers;
            } else {
                nextBuffers = acquireReusableMaterialBuffers(
                        requiredSectionBytes,
                        requiredFaceBytes,
                        requiredTextureRecordBytes,
                        requiredTexturePixelBytes
                );
                if (nextBuffers == null) {
                    nextBuffers = createMaterialBuffers(
                            allocationBytes(requiredSectionBytes),
                            allocationBytes(requiredFaceBytes),
                            allocationBytes(requiredTextureRecordBytes),
                            allocationBytes(requiredTexturePixelBytes)
                    );
                    allocatedBufferCount = 4;
                } else {
                    reusedMaterialBufferBatches++;
                }
                targetBuffers = nextBuffers;
            }
            boolean materialBuffersChanged = !canUpdateInPlace;
            boolean copyPreviousBuffers = materialBuffersChanged && canCopyPreviousBuffers;
            boolean forceFullUpload = materialBuffersChanged && !copyPreviousBuffers;
            sectionUploadPlan = snapshot.sectionUploadPlan(previousSnapshot, forceFullUpload);
            faceUploadPlan = snapshot.faceUploadPlan(previousSnapshot, forceFullUpload);
            textureRecordUploadPlan = textureUploadPlan(
                    textureRecords,
                    previousSnapshot.textureSnapshot().textureRecords(),
                    RtTextureCatalog.INTS_PER_TEXTURE_RECORD,
                    forceFullUpload
            );
            texturePixelUploadPlan = textureUploadPlan(
                    texturePixels,
                    previousSnapshot.textureSnapshot().texturePixels(),
                    1,
                    forceFullUpload
            );

            sectionStagingBuffer = createStagingUploadBuffer(sectionUploadPlan);
            faceStagingBuffer = createStagingUploadBuffer(faceUploadPlan);
            textureRecordStagingBuffer = createStagingUploadBuffer(textureRecordUploadPlan);
            texturePixelStagingBuffer = createStagingUploadBuffer(texturePixelUploadPlan);

            MaterialBuffers sourceBuffers = previousBuffers;
            RtGpuBuffer sourceSectionBuffer = sectionStagingBuffer;
            RtGpuBuffer sourceFaceBuffer = faceStagingBuffer;
            RtGpuBuffer sourceTextureRecordBuffer = textureRecordStagingBuffer;
            RtGpuBuffer sourceTexturePixelBuffer = texturePixelStagingBuffer;
            MaterialBuffers uploadTargetBuffers = targetBuffers;
            List<BufferCopyRange> sectionCopyRanges = sectionUploadPlan.copyRanges();
            List<BufferCopyRange> faceCopyRanges = faceUploadPlan.copyRanges();
            List<BufferCopyRange> textureRecordCopyRanges = textureRecordUploadPlan.copyRanges();
            List<BufferCopyRange> texturePixelCopyRanges = texturePixelUploadPlan.copyRanges();
            long previousSectionBytes = requiredSectionBytes(previousSnapshot.sectionCount());
            long previousFaceBytes = requiredFaceBytes(previousSnapshot.faceCount());
            long previousTextureRecordBytes = checkedMultiply(
                    previousSnapshot.textureSnapshot().textureRecords().length,
                    Integer.BYTES
            );
            long previousTexturePixelBytes = checkedMultiply(
                    previousSnapshot.textureSnapshot().texturePixels().length,
                    Integer.BYTES
            );
            long uploadStartNanos = System.nanoTime();
            submission = commandContext.submitOneTimeAsync((commandBuffer, stack) -> {
                if (copyPreviousBuffers) {
                    recordBufferCopy(
                            commandBuffer,
                            sourceBuffers.sectionRecordBuffer().buffer(),
                            uploadTargetBuffers.sectionRecordBuffer().buffer(),
                            0L,
                            0L,
                            Math.min(previousSectionBytes, requiredSectionBytes),
                            stack
                    );
                    recordBufferCopy(
                            commandBuffer,
                            sourceBuffers.faceRecordBuffer().buffer(),
                            uploadTargetBuffers.faceRecordBuffer().buffer(),
                            0L,
                            0L,
                            Math.min(previousFaceBytes, requiredFaceBytes),
                            stack
                    );
                    recordBufferCopy(
                            commandBuffer,
                            sourceBuffers.textureRecordBuffer().buffer(),
                            uploadTargetBuffers.textureRecordBuffer().buffer(),
                            0L,
                            0L,
                            Math.min(previousTextureRecordBytes, requiredTextureRecordBytes),
                            stack
                    );
                    recordBufferCopy(
                            commandBuffer,
                            sourceBuffers.texturePixelBuffer().buffer(),
                            uploadTargetBuffers.texturePixelBuffer().buffer(),
                            0L,
                            0L,
                            Math.min(previousTexturePixelBytes, requiredTexturePixelBytes),
                            stack
                    );
                }
                recordBufferCopies(
                        commandBuffer,
                        sourceSectionBuffer,
                        uploadTargetBuffers.sectionRecordBuffer().buffer(),
                        sectionCopyRanges,
                        stack
                );
                recordBufferCopies(
                        commandBuffer,
                        sourceFaceBuffer,
                        uploadTargetBuffers.faceRecordBuffer().buffer(),
                        faceCopyRanges,
                        stack
                );
                recordBufferCopies(
                        commandBuffer,
                        sourceTextureRecordBuffer,
                        uploadTargetBuffers.textureRecordBuffer().buffer(),
                        textureRecordCopyRanges,
                        stack
                );
                recordBufferCopies(
                        commandBuffer,
                        sourceTexturePixelBuffer,
                        uploadTargetBuffers.texturePixelBuffer().buffer(),
                        texturePixelCopyRanges,
                        stack
                );
                recordShaderReadBarrier(commandBuffer, stack);
            });

            PendingUpload pendingUpload = new PendingUpload(
                    submission,
                    targetBuffers,
                    sectionStagingBuffer,
                    faceStagingBuffer,
                    textureRecordStagingBuffer,
                    texturePixelStagingBuffer,
                    snapshot,
                    uploadStartNanos,
                    allocatedBufferCount,
                    materialBuffersChanged,
                    forceFullUpload,
                    sectionUploadPlan.recordCount(),
                    faceUploadPlan.recordCount(),
                    textureRecordUploadPlan.recordCount(),
                    texturePixelUploadPlan.recordCount(),
                    sectionUploadPlan.byteCount()
                            + faceUploadPlan.byteCount()
                            + textureRecordUploadPlan.byteCount()
                            + texturePixelUploadPlan.byteCount(),
                    copyPreviousBuffers
            );
            submission = null;
            nextBuffers = null;
            targetBuffers = null;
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
            closeSuppressing(ex, nextBuffers);
            throw ex;
        }
    }

    static MaterialBufferUploadPlan materialBufferUploadPlan(
            Snapshot previousSnapshot,
            Snapshot snapshot,
            long currentSectionBufferBytes,
            long currentFaceBufferBytes,
            long currentTextureRecordBufferBytes,
            long currentTexturePixelBufferBytes
    ) {
        Objects.requireNonNull(previousSnapshot, "previousSnapshot");
        Objects.requireNonNull(snapshot, "snapshot");
        if (currentSectionBufferBytes < 0L
                || currentFaceBufferBytes < 0L
                || currentTextureRecordBufferBytes < 0L
                || currentTexturePixelBufferBytes < 0L) {
            throw new IllegalArgumentException("current material buffer byte counts must not be negative");
        }
        long requiredSectionBytes = requiredSectionBytes(snapshot.sectionCount());
        long requiredFaceBytes = requiredFaceBytes(snapshot.faceCount());
        long requiredTextureRecordBytes = checkedMultiply(snapshot.textureSnapshot().textureRecords().length, Integer.BYTES);
        long requiredTexturePixelBytes = checkedMultiply(snapshot.textureSnapshot().texturePixels().length, Integer.BYTES);
        boolean hasPreviousUpload = previousSnapshot.sectionCount() > 0;
        boolean inPlace = hasPreviousUpload
                && currentSectionBufferBytes >= requiredSectionBytes
                && currentFaceBufferBytes >= requiredFaceBytes
                && currentTextureRecordBufferBytes >= requiredTextureRecordBytes
                && currentTexturePixelBufferBytes >= requiredTexturePixelBytes;
        long copiedPreviousBytes = 0L;
        if (!inPlace && hasPreviousUpload) {
            copiedPreviousBytes = checkedAdd(copiedPreviousBytes, Math.min(
                    requiredSectionBytes(previousSnapshot.sectionCount()),
                    requiredSectionBytes
            ));
            copiedPreviousBytes = checkedAdd(copiedPreviousBytes, Math.min(
                    requiredFaceBytes(previousSnapshot.faceCount()),
                    requiredFaceBytes
            ));
            copiedPreviousBytes = checkedAdd(copiedPreviousBytes, Math.min(
                    checkedMultiply(previousSnapshot.textureSnapshot().textureRecords().length, Integer.BYTES),
                    requiredTextureRecordBytes
            ));
            copiedPreviousBytes = checkedAdd(copiedPreviousBytes, Math.min(
                    checkedMultiply(previousSnapshot.textureSnapshot().texturePixels().length, Integer.BYTES),
                    requiredTexturePixelBytes
            ));
        }
        return new MaterialBufferUploadPlan(
                inPlace,
                !inPlace,
                !inPlace && !hasPreviousUpload,
                copiedPreviousBytes,
                requiredSectionBytes,
                requiredFaceBytes,
                requiredTextureRecordBytes,
                requiredTexturePixelBytes
        );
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

    synchronized void releaseRetiredMaterialBuffers() {
        RuntimeException failure = closeRetiredMaterialBuffers(null);
        if (failure != null) {
            throw failure;
        }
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
                + ", fullMaterialUploads=" + fullMaterialUploads
                + ", incrementalMaterialUploads=" + incrementalMaterialUploads
                + ", inPlaceMaterialUploads=" + inPlaceMaterialUploads
                + ", copiedPreviousMaterialBufferBatches=" + copiedPreviousMaterialBufferBatches
                + ", dirtySectionRecordUploads=" + dirtySectionRecordUploads
                + ", dirtyFaceRecordUploads=" + dirtyFaceRecordUploads
                + ", dirtyTextureRecordUploads=" + dirtyTextureRecordUploads
                + ", dirtyTexturePixelUploads=" + dirtyTexturePixelUploads
                + ", stagedMaterialUploadBytes=" + stagedMaterialUploadBytes
                + ", peakSections=" + peakSectionRecords
                + ", peakFaces=" + peakFaceRecords
                + ", fallbackColorFaces=" + uploadedFallbackColorFaces
                + ", textureRecords=" + uploadedTextureRecords
                + ", texturePixels=" + uploadedTexturePixels
                + ", fluidFaces=" + uploadedFluidFaces
                + ", emissiveFaces=" + uploadedEmissiveFaces
                + ", retiredMaterialBufferBatches=" + retiredMaterialBufferBatches
                + ", releasedRetiredMaterialBufferBatches=" + releasedRetiredMaterialBufferBatches
                + ", pendingRetiredMaterialBufferBatches=" + retiredMaterialBuffers.size()
                + ", reusableMaterialBufferBatches=" + reusableMaterialBuffers.size()
                + ", pooledMaterialBufferBatches=" + pooledMaterialBufferBatches
                + ", reusedMaterialBufferBatches=" + reusedMaterialBufferBatches
                + ", closedReusableMaterialBufferBatches=" + closedReusableMaterialBufferBatches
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
        failure = closeRetiredMaterialBuffers(failure);
        failure = closeReusableMaterialBuffers(failure);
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

    private MaterialBuffers createMaterialBuffers(
            long sectionBytes,
            long faceBytes,
            long textureRecordBytes,
            long texturePixelBytes
    ) {
        RtGpuBuffer nextSectionBuffer = null;
        RtGpuBuffer nextFaceBuffer = null;
        RtGpuBuffer nextTextureRecordBuffer = null;
        RtGpuBuffer nextTexturePixelBuffer = null;
        try {
            nextSectionBuffer = createStorageUploadBuffer(sectionBytes);
            nextFaceBuffer = createStorageUploadBuffer(faceBytes);
            nextTextureRecordBuffer = createStorageUploadBuffer(textureRecordBytes);
            nextTexturePixelBuffer = createStorageUploadBuffer(texturePixelBytes);
            MaterialBuffers buffers = new MaterialBuffers(
                    nextSectionBuffer,
                    nextFaceBuffer,
                    nextTextureRecordBuffer,
                    nextTexturePixelBuffer
            );
            nextSectionBuffer = null;
            nextFaceBuffer = null;
            nextTextureRecordBuffer = null;
            nextTexturePixelBuffer = null;
            return buffers;
        } finally {
            RuntimeException failure = null;
            failure = closeCollecting(failure, nextTexturePixelBuffer);
            failure = closeCollecting(failure, nextTextureRecordBuffer);
            failure = closeCollecting(failure, nextFaceBuffer);
            failure = closeCollecting(failure, nextSectionBuffer);
            if (failure != null) {
                throw failure;
            }
        }
    }

    private MaterialBuffers acquireReusableMaterialBuffers(
            long requiredSectionBytes,
            long requiredFaceBytes,
            long requiredTextureRecordBytes,
            long requiredTexturePixelBytes
    ) {
        for (int index = 0; index < reusableMaterialBuffers.size(); index++) {
            MaterialBuffers candidate = reusableMaterialBuffers.get(index);
            if (candidate.canStore(
                    requiredSectionBytes,
                    requiredFaceBytes,
                    requiredTextureRecordBytes,
                    requiredTexturePixelBytes
            )) {
                reusableMaterialBuffers.remove(index);
                return candidate;
            }
        }
        return null;
    }

    private RtGpuBuffer createStagingUploadBuffer(long requiredBytes) {
        return RtGpuBuffer.createHostVisibleUploadBuffer(
                device,
                allocator,
                requiredBytes,
                VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT
        );
    }

    private RtGpuBuffer createStagingUploadBuffer(DirtyUploadPlan uploadPlan) {
        Objects.requireNonNull(uploadPlan, "uploadPlan");
        if (uploadPlan.isEmpty()) {
            return null;
        }
        RtGpuBuffer stagingBuffer = createStagingUploadBuffer(uploadPlan.byteCount());
        try {
            stagingBuffer.writeIntChunks(uploadPlan.chunks());
            return stagingBuffer;
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            closeSuppressing(ex, stagingBuffer);
            throw ex;
        }
    }

    private static DirtyUploadPlan textureUploadPlan(
            int[] records,
            int[] previousRecords,
            int intsPerRecord,
            boolean forceFullUpload
    ) {
        Objects.requireNonNull(records, "records");
        Objects.requireNonNull(previousRecords, "previousRecords");
        if (intsPerRecord <= 0) {
            throw new IllegalArgumentException("intsPerRecord must be positive");
        }
        if (records.length % intsPerRecord != 0 || previousRecords.length % intsPerRecord != 0) {
            throw new IllegalArgumentException("texture upload arrays must be aligned to logical records");
        }
        if (!forceFullUpload && Arrays.equals(records, previousRecords)) {
            return DirtyUploadPlan.empty();
        }
        int recordCount = records.length / intsPerRecord;
        if (forceFullUpload || records.length != previousRecords.length) {
            return DirtyUploadPlan.single(records, 0L, recordCount);
        }

        DirtyUploadPlan.Builder builder = DirtyUploadPlan.builder();
        int record = 0;
        while (record < recordCount) {
            int recordOffset = record * intsPerRecord;
            if (recordEquals(records, previousRecords, recordOffset, intsPerRecord)) {
                record++;
                continue;
            }
            int firstDirtyRecord = record;
            record++;
            while (record < recordCount) {
                recordOffset = record * intsPerRecord;
                if (recordEquals(records, previousRecords, recordOffset, intsPerRecord)) {
                    break;
                }
                record++;
            }
            int firstDirtyInt = firstDirtyRecord * intsPerRecord;
            int dirtyIntCount = (record - firstDirtyRecord) * intsPerRecord;
            builder.add(
                    Arrays.copyOfRange(records, firstDirtyInt, firstDirtyInt + dirtyIntCount),
                    checkedMultiply(firstDirtyInt, Integer.BYTES),
                    record - firstDirtyRecord
            );
        }
        return builder.build();
    }

    private static boolean recordEquals(int[] left, int[] right, int offset, int intsPerRecord) {
        for (int index = 0; index < intsPerRecord; index++) {
            if (left[offset + index] != right[offset + index]) {
                return false;
            }
        }
        return true;
    }

    private ActivatedUpload activateCompletedUpload(PendingUpload pendingUpload) {
        if (!pendingUpload.completed()) {
            throw new IllegalStateException("cannot activate an incomplete RT material upload");
        }
        pendingUpload.releaseStagingBuffers();
        MaterialBuffers previousBuffers = currentMaterialBuffers();
        SnapshotSignature previousSnapshot = uploadedSnapshot;
        Snapshot previousMaterialSnapshot = uploadedMaterialSnapshot;
        sectionRecordBuffer = pendingUpload.materialBuffers().sectionRecordBuffer();
        faceRecordBuffer = pendingUpload.materialBuffers().faceRecordBuffer();
        textureRecordBuffer = pendingUpload.materialBuffers().textureRecordBuffer();
        texturePixelBuffer = pendingUpload.materialBuffers().texturePixelBuffer();
        pendingUpload.markActivated();
        return new ActivatedUpload(
                pendingUpload.snapshot().signature(),
                pendingUpload.snapshot(),
                previousSnapshot,
                previousMaterialSnapshot,
                previousBuffers,
                pendingUpload.materialBuffers(),
                pendingUpload.allocatedBufferCount(),
                pendingUpload.materialBuffersChanged(),
                pendingUpload.fullUpload(),
                pendingUpload.dirtySectionRecords(),
                pendingUpload.dirtyFaceRecords(),
                pendingUpload.dirtyTextureRecords(),
                pendingUpload.dirtyTexturePixels(),
                pendingUpload.stagedBytes(),
                pendingUpload.copiedPreviousBuffers()
        );
    }

    private void commitActivatedUpload(
            SnapshotSignature snapshot,
            Snapshot materialSnapshot,
            MaterialBuffers previousBuffers,
            int allocatedBufferCount,
            boolean materialBuffersChanged,
            boolean fullUpload,
            long dirtySectionRecords,
            long dirtyFaceRecords,
            long dirtyTextureRecords,
            long dirtyTexturePixels,
            long stagedBytes,
            boolean copiedPreviousBuffers
    ) {
        uploadedSnapshot = snapshot;
        uploadedMaterialSnapshot = materialSnapshot;
        uploads++;
        reallocations += allocatedBufferCount;
        if (fullUpload) {
            fullMaterialUploads++;
        } else {
            incrementalMaterialUploads++;
        }
        if (!materialBuffersChanged) {
            inPlaceMaterialUploads++;
        }
        if (copiedPreviousBuffers) {
            copiedPreviousMaterialBufferBatches++;
        }
        dirtySectionRecordUploads += dirtySectionRecords;
        dirtyFaceRecordUploads += dirtyFaceRecords;
        dirtyTextureRecordUploads += dirtyTextureRecords;
        dirtyTexturePixelUploads += dirtyTexturePixels;
        stagedMaterialUploadBytes += stagedBytes;
        uploadedSectionRecords = snapshot.sectionCount();
        uploadedFaceRecords = snapshot.faceCount();
        uploadedFallbackColorFaces = snapshot.fallbackColorFaceCount();
        uploadedTextureRecords = snapshot.textureRecords();
        uploadedTexturePixels = snapshot.texturePixels();
        uploadedFluidFaces = snapshot.fluidFaceCount();
        uploadedEmissiveFaces = snapshot.emissiveFaceCount();
        peakSectionRecords = Math.max(peakSectionRecords, uploadedSectionRecords);
        peakFaceRecords = Math.max(peakFaceRecords, uploadedFaceRecords);
        peakFallbackColorFaces = Math.max(peakFallbackColorFaces, uploadedFallbackColorFaces);
        peakTextureRecords = Math.max(peakTextureRecords, uploadedTextureRecords);
        peakTexturePixels = Math.max(peakTexturePixels, uploadedTexturePixels);
        if (materialBuffersChanged) {
            retireMaterialBuffers(previousBuffers);
        }
    }

    private void rollbackActivatedUpload(
            SnapshotSignature previousSnapshot,
            Snapshot previousMaterialSnapshot,
            MaterialBuffers previousBuffers,
            MaterialBuffers activatedBuffers,
            boolean materialBuffersChanged
    ) {
        if (sectionRecordBuffer == activatedBuffers.sectionRecordBuffer()) {
            sectionRecordBuffer = previousBuffers == null ? null : previousBuffers.sectionRecordBuffer();
        }
        if (faceRecordBuffer == activatedBuffers.faceRecordBuffer()) {
            faceRecordBuffer = previousBuffers == null ? null : previousBuffers.faceRecordBuffer();
        }
        if (textureRecordBuffer == activatedBuffers.textureRecordBuffer()) {
            textureRecordBuffer = previousBuffers == null ? null : previousBuffers.textureRecordBuffer();
        }
        if (texturePixelBuffer == activatedBuffers.texturePixelBuffer()) {
            texturePixelBuffer = previousBuffers == null ? null : previousBuffers.texturePixelBuffer();
        }
        uploadedSnapshot = previousSnapshot;
        uploadedMaterialSnapshot = previousMaterialSnapshot;
        if (materialBuffersChanged) {
            recycleOrCloseReusableMaterialBuffers(activatedBuffers);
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
        return Snapshot.fromSectionMaterials(List.of(tombstoneSectionMaterial()), 0L);
    }

    static SectionMaterial tombstoneSectionMaterial() {
        return new SectionMaterial(new int[]{
                BOOTSTRAP_SENTINEL_BLOCK_STATE_ID,
                packFaceMetadata(
                        BOOTSTRAP_SENTINEL_FLUID_AMOUNT,
                        BOOTSTRAP_SENTINEL_DIRECTION,
                        BOOTSTRAP_SENTINEL_LIGHT_EMISSION,
                        BOOTSTRAP_SENTINEL_FLAGS
                ),
                0,
                packTextureInfo(0, false, false),
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                0x00FF_F0F0,
                0x00FF_F0F0,
                0x00FF_F0F0,
                0x00FF_F0F0
        });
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

    private MaterialBuffers currentMaterialBuffers() {
        if (sectionRecordBuffer == null
                && faceRecordBuffer == null
                && textureRecordBuffer == null
                && texturePixelBuffer == null) {
            return null;
        }
        return new MaterialBuffers(sectionRecordBuffer, faceRecordBuffer, textureRecordBuffer, texturePixelBuffer);
    }

    private void retireMaterialBuffers(MaterialBuffers previousBuffers) {
        if (previousBuffers == null) {
            return;
        }
        retiredMaterialBuffers.add(previousBuffers);
        retiredMaterialBufferBatches++;
    }

    private RuntimeException closeRetiredMaterialBuffers(RuntimeException failure) {
        for (MaterialBuffers retired : retiredMaterialBuffers) {
            if (!closed && reusableMaterialBuffers.size() < MAX_REUSABLE_MATERIAL_BUFFER_BATCHES) {
                reusableMaterialBuffers.add(retired);
                pooledMaterialBufferBatches++;
            } else {
                failure = retired.closeCollecting(failure);
                closedReusableMaterialBufferBatches++;
            }
            releasedRetiredMaterialBufferBatches++;
        }
        retiredMaterialBuffers.clear();
        return failure;
    }

    private RuntimeException closeReusableMaterialBuffers(RuntimeException failure) {
        for (MaterialBuffers reusable : reusableMaterialBuffers) {
            failure = reusable.closeCollecting(failure);
            closedReusableMaterialBufferBatches++;
        }
        reusableMaterialBuffers.clear();
        return failure;
    }

    private void recycleOrCloseReusableMaterialBuffers(MaterialBuffers buffers) {
        RuntimeException failure = recycleOrCloseReusableMaterialBuffers(null, buffers);
        if (failure != null) {
            throw failure;
        }
    }

    private RuntimeException recycleOrCloseReusableMaterialBuffers(RuntimeException failure, MaterialBuffers buffers) {
        if (buffers == null) {
            return failure;
        }
        if (!closed && reusableMaterialBuffers.size() < MAX_REUSABLE_MATERIAL_BUFFER_BATCHES) {
            reusableMaterialBuffers.add(buffers);
            pooledMaterialBufferBatches++;
            return failure;
        }
        failure = buffers.closeCollecting(failure);
        closedReusableMaterialBufferBatches++;
        return failure;
    }

    private static void recordBufferCopy(
            VkCommandBuffer commandBuffer,
            long sourceBuffer,
            long targetBuffer,
            long sourceOffset,
            long targetOffset,
            long bytes,
            MemoryStack stack
    ) {
        if (bytes <= 0L) {
            return;
        }
        VkBufferCopy.Buffer copyRegion = VkBufferCopy.calloc(1, stack);
        copyRegion.get(0)
                .srcOffset(sourceOffset)
                .dstOffset(targetOffset)
                .size(bytes);
        VK10.vkCmdCopyBuffer(commandBuffer, sourceBuffer, targetBuffer, copyRegion);
    }

    private static void recordBufferCopies(
            VkCommandBuffer commandBuffer,
            RtGpuBuffer sourceBuffer,
            long targetBuffer,
            List<BufferCopyRange> ranges,
            MemoryStack stack
    ) {
        Objects.requireNonNull(ranges, "ranges");
        if (sourceBuffer == null || ranges.isEmpty()) {
            return;
        }
        VkBufferCopy.Buffer copyRegions = VkBufferCopy.calloc(ranges.size(), stack);
        for (int index = 0; index < ranges.size(); index++) {
            BufferCopyRange range = ranges.get(index);
            copyRegions.get(index)
                    .srcOffset(range.sourceOffsetBytes())
                    .dstOffset(range.targetOffsetBytes())
                    .size(range.byteCount());
        }
        VK10.vkCmdCopyBuffer(commandBuffer, sourceBuffer.buffer(), targetBuffer, copyRegions);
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

    private record MaterialBuffers(
            RtGpuBuffer sectionRecordBuffer,
            RtGpuBuffer faceRecordBuffer,
            RtGpuBuffer textureRecordBuffer,
            RtGpuBuffer texturePixelBuffer
    ) implements AutoCloseable {
        private MaterialBuffers {
            sectionRecordBuffer = Objects.requireNonNull(sectionRecordBuffer, "sectionRecordBuffer");
            faceRecordBuffer = Objects.requireNonNull(faceRecordBuffer, "faceRecordBuffer");
            textureRecordBuffer = Objects.requireNonNull(textureRecordBuffer, "textureRecordBuffer");
            texturePixelBuffer = Objects.requireNonNull(texturePixelBuffer, "texturePixelBuffer");
        }

        private boolean canStore(
                long requiredSectionBytes,
                long requiredFaceBytes,
                long requiredTextureRecordBytes,
                long requiredTexturePixelBytes
        ) {
            return sectionRecordBuffer.sizeBytes() >= requiredSectionBytes
                    && faceRecordBuffer.sizeBytes() >= requiredFaceBytes
                    && textureRecordBuffer.sizeBytes() >= requiredTextureRecordBytes
                    && texturePixelBuffer.sizeBytes() >= requiredTexturePixelBytes;
        }

        private RuntimeException closeCollecting(RuntimeException failure) {
            failure = RtSceneMaterialTable.closeCollecting(failure, texturePixelBuffer);
            failure = RtSceneMaterialTable.closeCollecting(failure, textureRecordBuffer);
            failure = RtSceneMaterialTable.closeCollecting(failure, faceRecordBuffer);
            failure = RtSceneMaterialTable.closeCollecting(failure, sectionRecordBuffer);
            return failure;
        }

        @Override
        public void close() {
            RuntimeException failure = closeCollecting(null);
            if (failure != null) {
                throw failure;
            }
        }
    }

    private record BufferCopyRange(long sourceOffsetBytes, long targetOffsetBytes, long byteCount) {
        private BufferCopyRange {
            if (sourceOffsetBytes < 0L || targetOffsetBytes < 0L || byteCount <= 0L) {
                throw new IllegalArgumentException("buffer copy range offsets must be non-negative and size positive");
            }
            if (sourceOffsetBytes % Integer.BYTES != 0L || targetOffsetBytes % Integer.BYTES != 0L) {
                throw new IllegalArgumentException("buffer copy range offsets must be int-aligned");
            }
        }
    }

    private static final class DirtyUploadPlan {
        private static final DirtyUploadPlan EMPTY = new DirtyUploadPlan(List.of(), List.of(), 0L, 0L);

        private final List<int[]> chunks;
        private final List<BufferCopyRange> copyRanges;
        private final long byteCount;
        private final long recordCount;

        private DirtyUploadPlan(
                List<int[]> chunks,
                List<BufferCopyRange> copyRanges,
                long byteCount,
                long recordCount
        ) {
            this.chunks = List.copyOf(chunks);
            this.copyRanges = List.copyOf(copyRanges);
            if (this.chunks.size() != this.copyRanges.size()) {
                throw new IllegalArgumentException("dirty upload chunks and copy ranges must match");
            }
            if (byteCount < 0L || recordCount < 0L) {
                throw new IllegalArgumentException("dirty upload counts must not be negative");
            }
            this.byteCount = byteCount;
            this.recordCount = recordCount;
        }

        private static DirtyUploadPlan empty() {
            return EMPTY;
        }

        private static DirtyUploadPlan single(int[] records, long targetOffsetBytes, long recordCount) {
            Objects.requireNonNull(records, "records");
            if (records.length == 0) {
                return empty();
            }
            long byteCount = checkedMultiply(records.length, Integer.BYTES);
            return new DirtyUploadPlan(
                    List.of(records),
                    List.of(new BufferCopyRange(0L, targetOffsetBytes, byteCount)),
                    byteCount,
                    recordCount
            );
        }

        private static Builder builder() {
            return new Builder();
        }

        private boolean isEmpty() {
            return chunks.isEmpty();
        }

        private List<int[]> chunks() {
            return chunks;
        }

        private List<BufferCopyRange> copyRanges() {
            return copyRanges;
        }

        private long byteCount() {
            return byteCount;
        }

        private long recordCount() {
            return recordCount;
        }

        private static final class Builder {
            private final List<int[]> chunks = new ArrayList<>();
            private final List<BufferCopyRange> copyRanges = new ArrayList<>();
            private long byteCount;
            private long recordCount;

            private void add(int[] records, long targetOffsetBytes, long recordsAdded) {
                Objects.requireNonNull(records, "records");
                if (records.length == 0) {
                    return;
                }
                if (recordsAdded < 0L) {
                    throw new IllegalArgumentException("recordsAdded must not be negative");
                }
                long chunkBytes = checkedMultiply(records.length, Integer.BYTES);
                chunks.add(records);
                copyRanges.add(new BufferCopyRange(byteCount, targetOffsetBytes, chunkBytes));
                byteCount = checkedAdd(byteCount, chunkBytes);
                recordCount = checkedAdd(recordCount, recordsAdded);
            }

            private DirtyUploadPlan build() {
                if (chunks.isEmpty()) {
                    return EMPTY;
                }
                return new DirtyUploadPlan(chunks, copyRanges, byteCount, recordCount);
            }
        }
    }

    final class PendingUpload implements AutoCloseable {
        private final RtCommandContext.AsyncSubmission submission;
        private final MaterialBuffers materialBuffers;
        private RtGpuBuffer sectionStagingBuffer;
        private RtGpuBuffer faceStagingBuffer;
        private RtGpuBuffer textureRecordStagingBuffer;
        private RtGpuBuffer texturePixelStagingBuffer;
        private final Snapshot snapshot;
        private final long uploadStartNanos;
        private final int allocatedBufferCount;
        private final boolean materialBuffersChanged;
        private final boolean fullUpload;
        private final long dirtySectionRecords;
        private final long dirtyFaceRecords;
        private final long dirtyTextureRecords;
        private final long dirtyTexturePixels;
        private final long stagedBytes;
        private final boolean copiedPreviousBuffers;
        private boolean completed;
        private boolean activated;
        private boolean closed;

        private PendingUpload(
                RtCommandContext.AsyncSubmission submission,
                MaterialBuffers materialBuffers,
                RtGpuBuffer sectionStagingBuffer,
                RtGpuBuffer faceStagingBuffer,
                RtGpuBuffer textureRecordStagingBuffer,
                RtGpuBuffer texturePixelStagingBuffer,
                Snapshot snapshot,
                long uploadStartNanos,
                int allocatedBufferCount,
                boolean materialBuffersChanged,
                boolean fullUpload,
                long dirtySectionRecords,
                long dirtyFaceRecords,
                long dirtyTextureRecords,
                long dirtyTexturePixels,
                long stagedBytes,
                boolean copiedPreviousBuffers
        ) {
            this.submission = Objects.requireNonNull(submission, "submission");
            this.materialBuffers = Objects.requireNonNull(materialBuffers, "materialBuffers");
            this.sectionStagingBuffer = sectionStagingBuffer;
            this.faceStagingBuffer = faceStagingBuffer;
            this.textureRecordStagingBuffer = textureRecordStagingBuffer;
            this.texturePixelStagingBuffer = texturePixelStagingBuffer;
            this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
            this.uploadStartNanos = uploadStartNanos;
            if (allocatedBufferCount < 0) {
                throw new IllegalArgumentException("allocatedBufferCount must not be negative");
            }
            if (dirtySectionRecords < 0L
                    || dirtyFaceRecords < 0L
                    || dirtyTextureRecords < 0L
                    || dirtyTexturePixels < 0L
                    || stagedBytes < 0L) {
                throw new IllegalArgumentException("upload dirty counts must not be negative");
            }
            this.allocatedBufferCount = allocatedBufferCount;
            this.materialBuffersChanged = materialBuffersChanged;
            this.fullUpload = fullUpload;
            this.dirtySectionRecords = dirtySectionRecords;
            this.dirtyFaceRecords = dirtyFaceRecords;
            this.dirtyTextureRecords = dirtyTextureRecords;
            this.dirtyTexturePixels = dirtyTexturePixels;
            this.stagedBytes = stagedBytes;
            this.copiedPreviousBuffers = copiedPreviousBuffers;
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

        private MaterialBuffers materialBuffers() {
            return materialBuffers;
        }

        private Snapshot snapshot() {
            return snapshot;
        }

        private int allocatedBufferCount() {
            return allocatedBufferCount;
        }

        private boolean materialBuffersChanged() {
            return materialBuffersChanged;
        }

        private boolean fullUpload() {
            return fullUpload;
        }

        private long dirtySectionRecords() {
            return dirtySectionRecords;
        }

        private long dirtyFaceRecords() {
            return dirtyFaceRecords;
        }

        private long dirtyTextureRecords() {
            return dirtyTextureRecords;
        }

        private long dirtyTexturePixels() {
            return dirtyTexturePixels;
        }

        private long stagedBytes() {
            return stagedBytes;
        }

        private boolean copiedPreviousBuffers() {
            return copiedPreviousBuffers;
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
            if (!activated && materialBuffersChanged) {
                failure = recycleOrCloseReusableMaterialBuffers(failure, materialBuffers);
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
        private final SnapshotSignature snapshot;
        private final Snapshot materialSnapshot;
        private final SnapshotSignature previousSnapshot;
        private final Snapshot previousMaterialSnapshot;
        private final MaterialBuffers previousBuffers;
        private final MaterialBuffers activatedBuffers;
        private final int allocatedBufferCount;
        private final boolean materialBuffersChanged;
        private final boolean fullUpload;
        private final long dirtySectionRecords;
        private final long dirtyFaceRecords;
        private final long dirtyTextureRecords;
        private final long dirtyTexturePixels;
        private final long stagedBytes;
        private final boolean copiedPreviousBuffers;
        private boolean resolved;

        private ActivatedUpload(
                SnapshotSignature snapshot,
                Snapshot materialSnapshot,
                SnapshotSignature previousSnapshot,
                Snapshot previousMaterialSnapshot,
                MaterialBuffers previousBuffers,
                MaterialBuffers activatedBuffers,
                int allocatedBufferCount,
                boolean materialBuffersChanged,
                boolean fullUpload,
                long dirtySectionRecords,
                long dirtyFaceRecords,
                long dirtyTextureRecords,
                long dirtyTexturePixels,
                long stagedBytes,
                boolean copiedPreviousBuffers
        ) {
            this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
            this.materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            this.previousSnapshot = Objects.requireNonNull(previousSnapshot, "previousSnapshot");
            this.previousMaterialSnapshot = Objects.requireNonNull(previousMaterialSnapshot, "previousMaterialSnapshot");
            this.previousBuffers = previousBuffers;
            this.activatedBuffers = Objects.requireNonNull(activatedBuffers, "activatedBuffers");
            if (allocatedBufferCount < 0) {
                throw new IllegalArgumentException("allocatedBufferCount must not be negative");
            }
            if (dirtySectionRecords < 0L
                    || dirtyFaceRecords < 0L
                    || dirtyTextureRecords < 0L
                    || dirtyTexturePixels < 0L
                    || stagedBytes < 0L) {
                throw new IllegalArgumentException("upload dirty counts must not be negative");
            }
            this.allocatedBufferCount = allocatedBufferCount;
            this.materialBuffersChanged = materialBuffersChanged;
            this.fullUpload = fullUpload;
            this.dirtySectionRecords = dirtySectionRecords;
            this.dirtyFaceRecords = dirtyFaceRecords;
            this.dirtyTextureRecords = dirtyTextureRecords;
            this.dirtyTexturePixels = dirtyTexturePixels;
            this.stagedBytes = stagedBytes;
            this.copiedPreviousBuffers = copiedPreviousBuffers;
        }

        boolean materialBuffersChanged() {
            return materialBuffersChanged;
        }

        synchronized void commit() {
            if (resolved) {
                return;
            }
            resolved = true;
            commitActivatedUpload(
                    snapshot,
                    materialSnapshot,
                    previousBuffers,
                    allocatedBufferCount,
                    materialBuffersChanged,
                    fullUpload,
                    dirtySectionRecords,
                    dirtyFaceRecords,
                    dirtyTextureRecords,
                    dirtyTexturePixels,
                    stagedBytes,
                    copiedPreviousBuffers
            );
        }

        synchronized void rollback() {
            if (resolved) {
                return;
            }
            resolved = true;
            rollbackActivatedUpload(
                    previousSnapshot,
                    previousMaterialSnapshot,
                    previousBuffers,
                    activatedBuffers,
                    materialBuffersChanged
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

    private static int packTextureInfo(int textureId, boolean tinted, boolean alphaCutout) {
        if (textureId < 0) {
            throw new IllegalArgumentException("textureId must not be negative: " + textureId);
        }
        if ((textureId & ~TEXTURE_INFO_TEXTURE_ID_MASK) != 0) {
            throw new IllegalArgumentException("textureId is too large to reserve material bits: " + textureId);
        }
        int flags = 0;
        if (alphaCutout) {
            flags |= TEXTURE_INFO_ALPHA_CUTOUT_BIT;
        }
        if (tinted) {
            flags |= TEXTURE_INFO_TINT_BIT;
        }
        return textureId | flags;
    }

    private static long checkedMultiply(long left, long right) {
        long result = left * right;
        if (left != 0L && result / left != right) {
            throw new IllegalArgumentException("size overflow");
        }
        return result;
    }

    private static long checkedAdd(long left, long right) {
        long result = left + right;
        if (((left ^ result) & (right ^ result)) < 0L) {
            throw new IllegalArgumentException("size overflow");
        }
        return result;
    }

    private static long requiredSectionBytes(int sectionCount) {
        return checkedMultiply(checkedMultiply(sectionCount, INTS_PER_SECTION_RECORD), Integer.BYTES);
    }

    private static long requiredFaceBytes(int faceCount) {
        return checkedMultiply(checkedMultiply(faceCount, INTS_PER_FACE_RECORD), Integer.BYTES);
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

    static final class SectionMaterial {
        private final int[] faceRecords;
        private final int secondGeometryFaceOffset;
        private final int faceCount;
        private final int fallbackColorFaceCount;
        private final int fluidFaceCount;
        private final int emissiveFaceCount;
        private final int hashCode;

        SectionMaterial(int[] faceRecords) {
            this(faceRecords, 0);
        }

        SectionMaterial(int[] faceRecords, int secondGeometryFaceOffset) {
            int[] records = copyRecords(faceRecords, "faceRecords", INTS_PER_FACE_RECORD);
            if (records.length == 0) {
                throw new IllegalArgumentException("section material must contain at least one face record");
            }
            int faceCount = records.length / INTS_PER_FACE_RECORD;
            if (secondGeometryFaceOffset < 0 || secondGeometryFaceOffset > faceCount) {
                throw new IllegalArgumentException("secondGeometryFaceOffset outside section face range");
            }
            this.faceRecords = records;
            this.secondGeometryFaceOffset = secondGeometryFaceOffset;
            this.faceCount = faceCount;
            this.fallbackColorFaceCount = countFallbackColorFaces(records);
            this.fluidFaceCount = countFluidFaces(records);
            this.emissiveFaceCount = countEmissiveFaces(records);
            this.hashCode = 31 * Arrays.hashCode(records) + secondGeometryFaceOffset;
        }

        static SectionMaterial fromMesh(SectionTriangleMesh mesh) {
            Objects.requireNonNull(mesh, "mesh");
            List<SectionTriangleMesh> geometryParts = mesh.splitByAlphaCutout();
            int faceCount = 0;
            for (SectionTriangleMesh geometryPart : geometryParts) {
                faceCount = checkedIntAdd(faceCount, geometryPart.faceCount());
            }
            int secondGeometryFaceOffset = geometryParts.size() > 1 ? geometryParts.get(0).faceCount() : 0;
            int[] faceRecords = new int[checkedIntMultiply(faceCount, INTS_PER_FACE_RECORD)];
            int faceCursor = 0;
            for (SectionTriangleMesh geometryPart : geometryParts) {
                copyMeshFaceRecords(geometryPart, faceRecords, faceCursor);
                faceCursor = checkedIntAdd(faceCursor, geometryPart.faceCount());
            }
            return new SectionMaterial(faceRecords, secondGeometryFaceOffset);
        }

        private static void copyMeshFaceRecords(
                SectionTriangleMesh mesh,
                int[] faceRecords,
                int firstFace
        ) {
            int faceCount = mesh.faceCount();
            int[] blockStateIds = mesh.faceBlockStateIds();
            byte[] fluidAmounts = mesh.faceFluidAmounts();
            byte[] faceDirections = mesh.faceDirections();
            int[] mapColors = mesh.faceMapColors();
            int[] vertexLighting0 = mesh.faceVertexLighting0();
            int[] vertexLighting1 = mesh.faceVertexLighting1();
            int[] vertexLighting2 = mesh.faceVertexLighting2();
            int[] vertexLighting3 = mesh.faceVertexLighting3();
            byte[] lightEmissions = mesh.faceLightEmissions();
            byte[] materialFlags = mesh.faceMaterialFlags();
            int[] textureIds = mesh.faceTextureIds();
            int[] uv0 = mesh.faceUv0();
            int[] uv1 = mesh.faceUv1();
            int[] uv2 = mesh.faceUv2();
            int[] uv3 = mesh.faceUv3();
            byte[] tintFlags = mesh.faceTintFlags();
            byte[] alphaCutoutFlags = mesh.faceAlphaCutoutFlags();
            for (int face = 0; face < faceCount; face++) {
                int direction = Byte.toUnsignedInt(faceDirections[face]);
                if (direction > 5) {
                    throw new IllegalArgumentException("section face direction outside enum ordinal range: " + direction);
                }
                int recordOffset = checkedIntMultiply(checkedIntAdd(firstFace, face), INTS_PER_FACE_RECORD);
                faceRecords[recordOffset] = blockStateIds[face];
                faceRecords[recordOffset + 1] = packFaceMetadata(
                        Byte.toUnsignedInt(fluidAmounts[face]),
                        direction,
                        Byte.toUnsignedInt(lightEmissions[face]),
                        Byte.toUnsignedInt(materialFlags[face])
                );
                /*
                 * Low 24 bits are the vanilla tint/map color; the high byte is a
                 * compact sky/block light pair from the Minecraft light engine.
                 * Keeping both in one word avoids descriptor-layout churn while
                 * still making the lighting contract explicit in the face table.
                 */
                faceRecords[recordOffset + 2] = mapColors[face];
                faceRecords[recordOffset + 3] = packTextureInfo(
                        textureIds[face],
                        Byte.toUnsignedInt(tintFlags[face]) != 0,
                        Byte.toUnsignedInt(alphaCutoutFlags[face]) != 0
                );
                faceRecords[recordOffset + 4] = uv0[face];
                faceRecords[recordOffset + 5] = uv1[face];
                faceRecords[recordOffset + 6] = uv2[face];
                faceRecords[recordOffset + 7] = uv3[face];
                faceRecords[recordOffset + 8] = vertexLighting0[face];
                faceRecords[recordOffset + 9] = vertexLighting1[face];
                faceRecords[recordOffset + 10] = vertexLighting2[face];
                faceRecords[recordOffset + 11] = vertexLighting3[face];
            }
        }

        int faceCount() {
            return faceCount;
        }

        int secondGeometryFaceOffset() {
            return secondGeometryFaceOffset;
        }

        int fallbackColorFaceCount() {
            return fallbackColorFaceCount;
        }

        int fluidFaceCount() {
            return fluidFaceCount;
        }

        int emissiveFaceCount() {
            return emissiveFaceCount;
        }

        int estimatedBytes() {
            return faceRecords.length * Integer.BYTES;
        }

        int faceRecordHash() {
            return hashCode;
        }

        int[] faceRecords() {
            return Arrays.copyOf(faceRecords, faceRecords.length);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            return other instanceof SectionMaterial that
                    && hashCode == that.hashCode
                    && secondGeometryFaceOffset == that.secondGeometryFaceOffset
                    && Arrays.equals(faceRecords, that.faceRecords);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }

        private static int countFallbackColorFaces(int[] faceRecords) {
            int count = 0;
            for (int offset = 0; offset < faceRecords.length; offset += INTS_PER_FACE_RECORD) {
                if ((faceRecords[offset + 3] & TEXTURE_INFO_TEXTURE_ID_MASK) == 0) {
                    count++;
                }
            }
            return count;
        }

        private static int countFluidFaces(int[] faceRecords) {
            int count = 0;
            for (int offset = 0; offset < faceRecords.length; offset += INTS_PER_FACE_RECORD) {
                if ((faceRecords[offset + 1] & 0xFF) > 0) {
                    count++;
                }
            }
            return count;
        }

        private static int countEmissiveFaces(int[] faceRecords) {
            int count = 0;
            for (int offset = 0; offset < faceRecords.length; offset += INTS_PER_FACE_RECORD) {
                if (((faceRecords[offset + 1] >>> 16) & 0xFF) > 0) {
                    count++;
                }
            }
            return count;
        }
    }

    static final class Snapshot {
        private final int[] sectionRecords;
        private final int[] faceRecords;
        private final List<SectionMaterial> sectionMaterials;
        private final int[] sectionFirstFaces;
        private final RtTextureCatalog.Snapshot textureSnapshot;
        private final long revision;
        private final int sectionCount;
        private final int faceCount;
        private final int instanceLayoutHash;
        private final SnapshotSignature signature;

        private Snapshot(
                int[] sectionRecords,
                int[] faceRecords,
                RtTextureCatalog.Snapshot textureSnapshot,
                long revision
        ) {
            this.sectionRecords = validateRecords(sectionRecords, "sectionRecords", INTS_PER_SECTION_RECORD);
            this.faceRecords = validateRecords(faceRecords, "faceRecords", INTS_PER_FACE_RECORD);
            this.sectionMaterials = List.of();
            this.sectionFirstFaces = sectionFirstFacesFromRecords(this.sectionRecords);
            this.textureSnapshot = Objects.requireNonNull(textureSnapshot, "textureSnapshot");
            if (revision < 0L) {
                throw new IllegalArgumentException("revision must not be negative");
            }
            validateSectionRanges(this.sectionRecords, this.faceRecords.length / INTS_PER_FACE_RECORD);
            this.revision = revision;
            this.sectionCount = this.sectionRecords.length / INTS_PER_SECTION_RECORD;
            this.faceCount = this.faceRecords.length / INTS_PER_FACE_RECORD;
            this.instanceLayoutHash = Arrays.hashCode(this.sectionRecords);
            this.signature = signatureFromFaceRecords(
                    this.sectionRecords,
                    this.faceRecords,
                    this.sectionCount,
                    this.faceCount,
                    this.textureSnapshot
            );
        }

        private Snapshot(
                List<SectionMaterial> sectionMaterials,
                int[] sectionFirstFaces,
                int faceCapacity,
                RtTextureCatalog.Snapshot textureSnapshot,
                long revision,
                int instanceLayoutHash
        ) {
            Objects.requireNonNull(sectionMaterials, "sectionMaterials");
            Objects.requireNonNull(sectionFirstFaces, "sectionFirstFaces");
            this.sectionRecords = null;
            this.faceRecords = null;
            this.sectionMaterials = List.copyOf(sectionMaterials);
            this.sectionFirstFaces = Arrays.copyOf(sectionFirstFaces, sectionFirstFaces.length);
            this.textureSnapshot = Objects.requireNonNull(textureSnapshot, "textureSnapshot");
            if (revision < 0L) {
                throw new IllegalArgumentException("revision must not be negative");
            }
            if (this.sectionMaterials.isEmpty()) {
                throw new IllegalArgumentException("streaming material snapshot must contain at least one section");
            }
            if (this.sectionFirstFaces.length != this.sectionMaterials.size()) {
                throw new IllegalArgumentException("section first-face table must match section material count");
            }
            if (faceCapacity <= 0) {
                throw new IllegalArgumentException("faceCapacity must be positive");
            }
            int totalFaces = 0;
            int fallbackColorFaces = 0;
            int fluidFaces = 0;
            int emissiveFaces = 0;
            for (int index = 0; index < this.sectionMaterials.size(); index++) {
                int firstFace = this.sectionFirstFaces[index];
                SectionMaterial checked = Objects.requireNonNull(this.sectionMaterials.get(index), "section material");
                if (firstFace < 0 || firstFace > faceCapacity || firstFace + checked.faceCount() > faceCapacity) {
                    throw new IllegalArgumentException("section material face range exceeds sparse face table");
                }
                totalFaces = Math.max(totalFaces, firstFace + checked.faceCount());
                fallbackColorFaces = checkedIntAdd(fallbackColorFaces, checked.fallbackColorFaceCount());
                fluidFaces = checkedIntAdd(fluidFaces, checked.fluidFaceCount());
                emissiveFaces = checkedIntAdd(emissiveFaces, checked.emissiveFaceCount());
            }
            if (totalFaces > faceCapacity) {
                throw new IllegalArgumentException("faceCapacity is smaller than material ranges");
            }
            this.revision = revision;
            this.sectionCount = this.sectionMaterials.size();
            this.faceCount = faceCapacity;
            this.instanceLayoutHash = instanceLayoutHash;
            /*
             * This signature describes only bytes uploaded to the material buffers.
             * TLAS instance order/identity is tracked separately by instanceLayoutHash;
             * folding it into upload dedupe makes harmless TLAS churn look like a
             * 256 MiB material-buffer change during chunk streaming.
             */
            this.signature = new SnapshotSignature(
                    this.sectionCount,
                    this.faceCount,
                    fallbackColorFaces,
                    fluidFaces,
                    emissiveFaces,
                    this.textureSnapshot.textureCount(),
                    this.textureSnapshot.texturePixelCount(),
                    this.textureSnapshot.revision(),
                    sectionRecordHash(this.sectionMaterials, this.sectionFirstFaces),
                    faceRecordHash(this.sectionMaterials, this.sectionFirstFaces)
            );
        }

        static Snapshot empty() {
            return new Snapshot(new int[0], new int[0], RtTextureCatalog.snapshot(), 0L);
        }

        static Snapshot fromSectionMaterials(List<SectionMaterial> sectionMaterials) {
            return fromSectionMaterials(sectionMaterials, 0L);
        }

        static Snapshot fromSectionMaterials(List<SectionMaterial> sectionMaterials, long revision) {
            return fromSectionMaterials(
                    sectionMaterials,
                    revision,
                    implicitInstanceLayoutHash(sectionMaterials)
            );
        }

        static Snapshot fromSectionMaterials(
                List<SectionMaterial> sectionMaterials,
                long revision,
                int instanceLayoutHash
        ) {
            Objects.requireNonNull(sectionMaterials, "sectionMaterials");
            if (revision < 0L) {
                throw new IllegalArgumentException("revision must not be negative");
            }
            if (sectionMaterials.isEmpty()) {
                return empty();
            }

            List<SectionMaterial> materials = new ArrayList<>(sectionMaterials.size());
            for (SectionMaterial material : sectionMaterials) {
                SectionMaterial checked = Objects.requireNonNull(material, "section material");
                materials.add(checked);
            }
            int[] firstFaces = sequentialFirstFaces(materials);
            return new Snapshot(
                    materials,
                    firstFaces,
                    faceCapacity(materials, firstFaces),
                    RtTextureCatalog.snapshot(),
                    revision,
                    instanceLayoutHash
            );
        }

        static Snapshot fromMaterialSlots(
                List<SectionMaterial> sectionMaterials,
                int[] sectionFirstFaces,
                int faceCapacity,
                long revision,
                int instanceLayoutHash
        ) {
            Objects.requireNonNull(sectionMaterials, "sectionMaterials");
            Objects.requireNonNull(sectionFirstFaces, "sectionFirstFaces");
            if (revision < 0L) {
                throw new IllegalArgumentException("revision must not be negative");
            }
            if (sectionMaterials.isEmpty()) {
                return empty();
            }
            List<SectionMaterial> materials = new ArrayList<>(sectionMaterials.size());
            for (SectionMaterial material : sectionMaterials) {
                materials.add(Objects.requireNonNull(material, "section material"));
            }
            return new Snapshot(
                    materials,
                    sectionFirstFaces,
                    faceCapacity,
                    RtTextureCatalog.snapshot(),
                    revision,
                    instanceLayoutHash
            );
        }

        static Snapshot compose(
                Snapshot base,
                List<SectionMaterial> appendedMaterials,
                long revision,
                int instanceLayoutHash
        ) {
            Objects.requireNonNull(base, "base");
            Objects.requireNonNull(appendedMaterials, "appendedMaterials");
            if (appendedMaterials.isEmpty()) {
                return fromMaterialSlots(
                        base.sectionMaterials(),
                        base.sectionFirstFaces(),
                        base.faceCount(),
                        revision,
                        instanceLayoutHash
                );
            }
            List<SectionMaterial> materials = new ArrayList<>(base.sectionCount() + appendedMaterials.size());
            materials.addAll(base.sectionMaterials());
            int[] firstFaces = Arrays.copyOf(base.sectionFirstFaces(), materials.size() + appendedMaterials.size());
            int faceCursor = base.faceCount();
            for (SectionMaterial material : appendedMaterials) {
                SectionMaterial checked = Objects.requireNonNull(material, "appended material");
                firstFaces[materials.size()] = faceCursor;
                materials.add(checked);
                faceCursor = checkedIntAdd(faceCursor, checked.faceCount());
            }
            return new Snapshot(
                    materials,
                    firstFaces,
                    faceCursor,
                    RtTextureCatalog.snapshot(),
                    revision,
                    instanceLayoutHash
            );
        }

        int sectionCount() {
            return sectionCount;
        }

        int faceCount() {
            return faceCount;
        }

        RtTextureCatalog.Snapshot textureSnapshot() {
            return textureSnapshot;
        }

        Snapshot withTextureSnapshot(RtTextureCatalog.Snapshot replacementTextureSnapshot) {
            Objects.requireNonNull(replacementTextureSnapshot, "replacementTextureSnapshot");
            if (textureSnapshot.equals(replacementTextureSnapshot)) {
                return this;
            }
            if (sectionRecords != null) {
                return new Snapshot(sectionRecords(), faceRecords(), replacementTextureSnapshot, revision);
            }
            return new Snapshot(
                    sectionMaterials,
                    sectionFirstFaces,
                    faceCount,
                    replacementTextureSnapshot,
                    revision,
                    instanceLayoutHash
            );
        }

        Snapshot withCurrentTextureSnapshot() {
            return withTextureSnapshot(RtTextureCatalog.snapshot());
        }

        long revision() {
            return revision;
        }

        int fallbackColorFaceCount() {
            return signature.fallbackColorFaceCount();
        }

        int fluidFaceCount() {
            return signature.fluidFaceCount();
        }

        int emissiveFaceCount() {
            return signature.emissiveFaceCount();
        }

        SnapshotSignature signature() {
            return signature;
        }

        int instanceLayoutHash() {
            return instanceLayoutHash;
        }

        MaterialUploadDiff uploadDiffFrom(Snapshot previousSnapshot, boolean forceFullUpload) {
            Objects.requireNonNull(previousSnapshot, "previousSnapshot");
            DirtyUploadPlan sectionPlan = sectionUploadPlan(previousSnapshot, forceFullUpload);
            DirtyUploadPlan facePlan = faceUploadPlan(previousSnapshot, forceFullUpload);
            int[] textureRecords = textureSnapshot.textureRecords();
            int[] texturePixels = textureSnapshot.texturePixels();
            DirtyUploadPlan textureRecordPlan = textureUploadPlan(
                    textureRecords,
                    previousSnapshot.textureSnapshot().textureRecords(),
                    RtTextureCatalog.INTS_PER_TEXTURE_RECORD,
                    forceFullUpload
            );
            DirtyUploadPlan texturePixelPlan = textureUploadPlan(
                    texturePixels,
                    previousSnapshot.textureSnapshot().texturePixels(),
                    1,
                    forceFullUpload
            );
            return new MaterialUploadDiff(
                    sectionPlan.recordCount(),
                    facePlan.recordCount(),
                    textureRecordPlan.recordCount(),
                    texturePixelPlan.recordCount(),
                    sectionPlan.byteCount(),
                    facePlan.byteCount(),
                    textureRecordPlan.byteCount(),
                    texturePixelPlan.byteCount(),
                    sectionPlan.byteCount()
                            + facePlan.byteCount()
                            + textureRecordPlan.byteCount()
                            + texturePixelPlan.byteCount(),
                    forceFullUpload
            );
        }

        List<SectionMaterial> sectionMaterials() {
            if (sectionRecords == null) {
                return sectionMaterials;
            }

            List<SectionMaterial> materials = new ArrayList<>(sectionCount);
            for (int section = 0; section < sectionCount; section++) {
                int sectionOffset = section * INTS_PER_SECTION_RECORD;
                int firstFace = sectionRecords[sectionOffset];
                int faceCount = sectionRecords[sectionOffset + 1];
                int firstInt = checkedIntMultiply(firstFace, INTS_PER_FACE_RECORD);
                int intCount = checkedIntMultiply(faceCount, INTS_PER_FACE_RECORD);
                int[] sectionFaceRecords = new int[intCount];
                System.arraycopy(faceRecords, firstInt, sectionFaceRecords, 0, intCount);
                materials.add(new SectionMaterial(sectionFaceRecords, sectionRecords[sectionOffset + 2]));
            }
            return List.copyOf(materials);
        }

        int[] sectionRecords() {
            if (sectionRecords != null) {
                return Arrays.copyOf(sectionRecords, sectionRecords.length);
            }
            return buildSectionRecords();
        }

        int[] faceRecords() {
            if (faceRecords != null) {
                return Arrays.copyOf(faceRecords, faceRecords.length);
            }
            int[] materializedFaceRecords = new int[checkedIntMultiply(faceCount, INTS_PER_FACE_RECORD)];
            for (int section = 0; section < sectionMaterials.size(); section++) {
                SectionMaterial material = sectionMaterials.get(section);
                System.arraycopy(
                        material.faceRecords,
                        0,
                        materializedFaceRecords,
                        sectionFirstFaces[section] * INTS_PER_FACE_RECORD,
                        material.faceRecords.length
                );
            }
            return materializedFaceRecords;
        }

        int[] sectionFirstFaces() {
            return Arrays.copyOf(sectionFirstFaces, sectionFirstFaces.length);
        }

        void writeSectionRecordsTo(RtGpuBuffer target) {
            Objects.requireNonNull(target, "target").writeInts(
                    sectionRecords == null ? buildSectionRecords() : sectionRecords
            );
        }

        void writeFaceRecordsTo(RtGpuBuffer target) {
            Objects.requireNonNull(target, "target");
            if (faceRecords != null) {
                target.writeInts(faceRecords);
                return;
            }
            List<int[]> chunks = new ArrayList<>(sectionMaterials.size());
            for (SectionMaterial material : sectionMaterials) {
                chunks.add(material.faceRecords);
            }
            target.writeIntChunks(chunks);
        }

        private int[] buildSectionRecords() {
            int[] materializedSectionRecords = new int[checkedIntMultiply(sectionCount, INTS_PER_SECTION_RECORD)];
            for (int section = 0; section < sectionMaterials.size(); section++) {
                SectionMaterial material = sectionMaterials.get(section);
                int sectionOffset = section * INTS_PER_SECTION_RECORD;
                materializedSectionRecords[sectionOffset] = sectionFirstFaces[section];
                materializedSectionRecords[sectionOffset + 1] = material.faceCount();
                materializedSectionRecords[sectionOffset + 2] = material.secondGeometryFaceOffset();
                materializedSectionRecords[sectionOffset + 3] = 0;
            }
            return materializedSectionRecords;
        }

        DirtyUploadPlan sectionUploadPlan(Snapshot previousSnapshot, boolean forceFullUpload) {
            Objects.requireNonNull(previousSnapshot, "previousSnapshot");
            DirtyUploadPlan.Builder builder = DirtyUploadPlan.builder();
            for (int section = 0; section < sectionCount; section++) {
                if (forceFullUpload || section >= previousSnapshot.sectionCount()
                        || !sectionRecordEquals(previousSnapshot, section)) {
                    builder.add(
                            sectionRecord(section),
                            checkedMultiply(checkedMultiply(section, INTS_PER_SECTION_RECORD), Integer.BYTES),
                            1L
                    );
                }
            }
            return builder.build();
        }

        DirtyUploadPlan faceUploadPlan(Snapshot previousSnapshot, boolean forceFullUpload) {
            Objects.requireNonNull(previousSnapshot, "previousSnapshot");
            DirtyUploadPlan.Builder builder = DirtyUploadPlan.builder();
            for (int section = 0; section < sectionCount; section++) {
                SectionMaterial material = sectionMaterial(section);
                if (forceFullUpload || section >= previousSnapshot.sectionCount()
                        || sectionFirstFaces[section] != previousSnapshot.firstFace(section)
                        || !material.equals(previousSnapshot.sectionMaterial(section))) {
                    builder.add(
                            material.faceRecords,
                            checkedMultiply(
                                    checkedMultiply(sectionFirstFaces[section], INTS_PER_FACE_RECORD),
                                    Integer.BYTES
                            ),
                            material.faceCount()
                    );
                }
            }
            return builder.build();
        }

        private int[] sectionRecord(int section) {
            SectionMaterial material = sectionMaterial(section);
            return new int[]{
                    firstFace(section),
                    material.faceCount(),
                    material.secondGeometryFaceOffset(),
                    0
            };
        }

        private boolean sectionRecordEquals(Snapshot previousSnapshot, int section) {
            SectionMaterial material = sectionMaterial(section);
            SectionMaterial previousMaterial = previousSnapshot.sectionMaterial(section);
            return firstFace(section) == previousSnapshot.firstFace(section)
                    && material.faceCount() == previousMaterial.faceCount()
                    && material.secondGeometryFaceOffset() == previousMaterial.secondGeometryFaceOffset();
        }

        private SectionMaterial sectionMaterial(int section) {
            if (section < 0 || section >= sectionCount) {
                throw new IllegalArgumentException("section index outside material snapshot: " + section);
            }
            if (sectionRecords == null) {
                return sectionMaterials.get(section);
            }

            int sectionOffset = section * INTS_PER_SECTION_RECORD;
            int firstFace = sectionRecords[sectionOffset];
            int sectionFaceCount = sectionRecords[sectionOffset + 1];
            int firstInt = checkedIntMultiply(firstFace, INTS_PER_FACE_RECORD);
            int intCount = checkedIntMultiply(sectionFaceCount, INTS_PER_FACE_RECORD);
            int[] sectionFaceRecords = new int[intCount];
            System.arraycopy(faceRecords, firstInt, sectionFaceRecords, 0, intCount);
            return new SectionMaterial(sectionFaceRecords, sectionRecords[sectionOffset + 2]);
        }

        private int firstFace(int section) {
            if (section < 0 || section >= sectionCount) {
                throw new IllegalArgumentException("section index outside material snapshot: " + section);
            }
            return sectionFirstFaces[section];
        }

        private static SnapshotSignature signatureFromFaceRecords(
                int[] sectionRecords,
                int[] faceRecords,
                int sectionCount,
                int faceCount,
                RtTextureCatalog.Snapshot textureSnapshot
        ) {
            int fallbackColorFaces = 0;
            int fluidFaces = 0;
            int emissiveFaces = 0;
            for (int offset = 0; offset < faceRecords.length; offset += INTS_PER_FACE_RECORD) {
                if ((faceRecords[offset + 3] & TEXTURE_INFO_TEXTURE_ID_MASK) == 0) {
                    fallbackColorFaces++;
                }
                if ((faceRecords[offset + 1] & 0xFF) > 0) {
                    fluidFaces++;
                }
                if (((faceRecords[offset + 1] >>> 16) & 0xFF) > 0) {
                    emissiveFaces++;
                }
            }
            return new SnapshotSignature(
                    sectionCount,
                    faceCount,
                    fallbackColorFaces,
                    fluidFaces,
                    emissiveFaces,
                    textureSnapshot.textureCount(),
                    textureSnapshot.texturePixelCount(),
                    textureSnapshot.revision(),
                    Arrays.hashCode(sectionRecords),
                    Arrays.hashCode(faceRecords)
            );
        }

        private static int implicitInstanceLayoutHash(List<SectionMaterial> sectionMaterials) {
            int result = 1;
            for (int index = 0; index < sectionMaterials.size(); index++) {
                SectionMaterial material = Objects.requireNonNull(sectionMaterials.get(index), "section material");
                result = 31 * result + index;
                result = 31 * result + material.faceCount();
                result = 31 * result + material.secondGeometryFaceOffset();
                result = 31 * result + material.faceRecordHash();
            }
            return result;
        }

        private static int sectionRecordHash(List<SectionMaterial> sectionMaterials, int[] sectionFirstFaces) {
            int result = 1;
            for (int index = 0; index < sectionMaterials.size(); index++) {
                SectionMaterial material = sectionMaterials.get(index);
                result = 31 * result + sectionFirstFaces[index];
                result = 31 * result + material.faceCount();
                result = 31 * result + material.secondGeometryFaceOffset();
                result = 31 * result;
            }
            return result;
        }

        private static int faceRecordHash(List<SectionMaterial> sectionMaterials, int[] sectionFirstFaces) {
            int result = 1;
            for (int index = 0; index < sectionMaterials.size(); index++) {
                SectionMaterial material = sectionMaterials.get(index);
                result = 31 * result + sectionFirstFaces[index];
                result = 31 * result + material.faceRecordHash();
            }
            return result;
        }

        private static int[] sequentialFirstFaces(List<SectionMaterial> sectionMaterials) {
            int[] firstFaces = new int[sectionMaterials.size()];
            int faceCursor = 0;
            for (int index = 0; index < sectionMaterials.size(); index++) {
                firstFaces[index] = faceCursor;
                faceCursor = checkedIntAdd(faceCursor, sectionMaterials.get(index).faceCount());
            }
            return firstFaces;
        }

        private static int faceCapacity(List<SectionMaterial> sectionMaterials, int[] sectionFirstFaces) {
            if (sectionMaterials.size() != sectionFirstFaces.length) {
                throw new IllegalArgumentException("section face layout must match material count");
            }
            int capacity = 0;
            for (int index = 0; index < sectionMaterials.size(); index++) {
                int firstFace = sectionFirstFaces[index];
                if (firstFace < 0) {
                    throw new IllegalArgumentException("section first face must not be negative");
                }
                capacity = Math.max(capacity, checkedIntAdd(firstFace, sectionMaterials.get(index).faceCount()));
            }
            return capacity;
        }

        private static int[] sectionFirstFacesFromRecords(int[] sectionRecords) {
            int sectionCount = sectionRecords.length / INTS_PER_SECTION_RECORD;
            int[] firstFaces = new int[sectionCount];
            for (int section = 0; section < sectionCount; section++) {
                firstFaces[section] = sectionRecords[section * INTS_PER_SECTION_RECORD];
            }
            return firstFaces;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Snapshot that
                    && Arrays.equals(sectionRecords(), that.sectionRecords())
                    && Arrays.equals(faceRecords(), that.faceRecords())
                    && textureSnapshot.equals(that.textureSnapshot);
        }

        @Override
        public int hashCode() {
            int result = Arrays.hashCode(sectionRecords());
            result = 31 * result + Arrays.hashCode(faceRecords());
            result = 31 * result + textureSnapshot.hashCode();
            return result;
        }
    }

    record SnapshotSignature(
            int sectionCount,
            int faceCount,
            int fallbackColorFaceCount,
            int fluidFaceCount,
            int emissiveFaceCount,
            int textureRecords,
            int texturePixels,
            long textureRevision,
            int sectionRecordHash,
            int faceRecordHash
    ) {
        SnapshotSignature {
            if (sectionCount < 0 || faceCount < 0 || fallbackColorFaceCount < 0 || fluidFaceCount < 0
                    || emissiveFaceCount < 0 || textureRecords < 0 || texturePixels < 0) {
                throw new IllegalArgumentException("snapshot signature counts must not be negative");
            }
            if (fallbackColorFaceCount > faceCount || fluidFaceCount > faceCount || emissiveFaceCount > faceCount) {
                throw new IllegalArgumentException("snapshot signature face counts must not exceed total faces");
            }
            if (textureRevision < 0L) {
                throw new IllegalArgumentException("textureRevision must not be negative");
            }
        }

        static SnapshotSignature empty() {
            return new SnapshotSignature(0, 0, 0, 0, 0, 0, 0, 0L, 1, 1);
        }
    }

    record MaterialUploadDiff(
            long dirtySectionRecords,
            long dirtyFaceRecords,
            long dirtyTextureRecords,
            long dirtyTexturePixels,
            long dirtySectionBytes,
            long dirtyFaceBytes,
            long dirtyTextureRecordBytes,
            long dirtyTexturePixelBytes,
            long stagedBytes,
            boolean fullUpload
    ) {
        MaterialUploadDiff {
            if (dirtySectionRecords < 0L
                    || dirtyFaceRecords < 0L
                    || dirtyTextureRecords < 0L
                    || dirtyTexturePixels < 0L
                    || dirtySectionBytes < 0L
                    || dirtyFaceBytes < 0L
                    || dirtyTextureRecordBytes < 0L
                    || dirtyTexturePixelBytes < 0L
                    || stagedBytes < 0L) {
                throw new IllegalArgumentException("material upload diff counts must not be negative");
            }
        }
    }

    record MaterialBufferUploadPlan(
            boolean inPlace,
            boolean materialBuffersChanged,
            boolean fullUpload,
            long copiedPreviousBytes,
            long requiredSectionBytes,
            long requiredFaceBytes,
            long requiredTextureRecordBytes,
            long requiredTexturePixelBytes
    ) {
        MaterialBufferUploadPlan {
            if (copiedPreviousBytes < 0L
                    || requiredSectionBytes < 0L
                    || requiredFaceBytes < 0L
                    || requiredTextureRecordBytes < 0L
                    || requiredTexturePixelBytes < 0L) {
                throw new IllegalArgumentException("material upload plan byte counts must not be negative");
            }
            if (inPlace == materialBuffersChanged) {
                throw new IllegalArgumentException("in-place material upload must not change descriptor buffers");
            }
        }
    }

    private static int[] copyRecords(int[] source, String name, int intsPerRecord) {
        validateRecords(source, name, intsPerRecord);
        return Arrays.copyOf(source, source.length);
    }

    private static int[] validateRecords(int[] source, String name, int intsPerRecord) {
        Objects.requireNonNull(source, name);
        if (intsPerRecord <= 0) {
            throw new IllegalArgumentException("intsPerRecord must be positive");
        }
        if (source.length % intsPerRecord != 0) {
            throw new IllegalArgumentException(name + " length must be divisible by " + intsPerRecord);
        }
        return source;
    }

    private static void validateSectionRanges(int[] sectionRecords, int faceCount) {
        for (int offset = 0; offset < sectionRecords.length; offset += INTS_PER_SECTION_RECORD) {
            int faceOffset = sectionRecords[offset];
            int sectionFaceCount = sectionRecords[offset + 1];
            int secondGeometryFaceOffset = sectionRecords[offset + 2];
            if (faceOffset < 0 || sectionFaceCount <= 0) {
                throw new IllegalArgumentException("section material range must be non-empty");
            }
            if (secondGeometryFaceOffset < 0 || secondGeometryFaceOffset > sectionFaceCount) {
                throw new IllegalArgumentException("section second geometry offset exceeds face range");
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
