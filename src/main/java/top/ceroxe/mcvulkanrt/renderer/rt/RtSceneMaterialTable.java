package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRRayTracingPipeline;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkMemoryBarrier;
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
    private static final int INTS_PER_FACE_RECORD = 2;
    private static final int MAX_UPDATE_BUFFER_BYTES = 65_536;
    private static final int BOOTSTRAP_SENTINEL_DIRECTION = 255;
    private static final int BOOTSTRAP_SENTINEL_BLOCK_STATE_ID = 0;
    private static final int BOOTSTRAP_SENTINEL_FLUID_AMOUNT = 0;

    private final VkDevice device;
    private final long allocator;
    private RtGpuBuffer sectionRecordBuffer;
    private RtGpuBuffer faceRecordBuffer;
    private Snapshot uploadedSnapshot = Snapshot.empty();
    private long uploads;
    private long reallocations;
    private long uploadedSectionRecords;
    private long uploadedFaceRecords;
    private long peakSectionRecords;
    private long peakFaceRecords;
    private boolean closed;

    RtSceneMaterialTable(VkDevice device, long allocator) {
        this.device = Objects.requireNonNull(device, "device");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        this.allocator = allocator;
    }

    synchronized boolean upload(RtCommandContext commandContext, Snapshot snapshot) {
        Objects.requireNonNull(commandContext, "commandContext");
        Objects.requireNonNull(snapshot, "snapshot");
        if (closed) {
            throw new IllegalStateException("RT scene material table is already closed");
        }
        if (snapshot.sectionCount() <= 0 || snapshot.faceCount() <= 0) {
            throw new IllegalArgumentException("uploaded RT material table must not be empty");
        }
        if (snapshot.equals(uploadedSnapshot)) {
            return false;
        }

        long requiredSectionBytes = checkedMultiply(snapshot.sectionRecords().length, Integer.BYTES);
        long requiredFaceBytes = checkedMultiply(snapshot.faceRecords().length, Integer.BYTES);
        RtGpuBuffer nextSectionBuffer = sectionRecordBuffer;
        RtGpuBuffer nextFaceBuffer = faceRecordBuffer;
        boolean replaceSectionBuffer = nextSectionBuffer == null || nextSectionBuffer.sizeBytes() < requiredSectionBytes;
        boolean replaceFaceBuffer = nextFaceBuffer == null || nextFaceBuffer.sizeBytes() < requiredFaceBytes;

        if (replaceSectionBuffer) {
            nextSectionBuffer = createStorageUploadBuffer(requiredSectionBytes);
        }
        if (replaceFaceBuffer) {
            nextFaceBuffer = createStorageUploadBuffer(requiredFaceBytes);
        }

        try {
            RtGpuBuffer targetSectionBuffer = nextSectionBuffer;
            RtGpuBuffer targetFaceBuffer = nextFaceBuffer;
            commandContext.submitOneTime((commandBuffer, stack) -> {
                recordIntBufferUpload(commandBuffer, targetSectionBuffer.buffer(), snapshot.sectionRecords());
                recordIntBufferUpload(commandBuffer, targetFaceBuffer.buffer(), snapshot.faceRecords());
                recordShaderReadBarrier(commandBuffer, stack);
            });

            if (replaceSectionBuffer) {
                close(sectionRecordBuffer);
                sectionRecordBuffer = nextSectionBuffer;
                reallocations++;
            }
            if (replaceFaceBuffer) {
                close(faceRecordBuffer);
                faceRecordBuffer = nextFaceBuffer;
                reallocations++;
            }
            uploadedSnapshot = snapshot;
            uploads++;
            uploadedSectionRecords = snapshot.sectionCount();
            uploadedFaceRecords = snapshot.faceCount();
            peakSectionRecords = Math.max(peakSectionRecords, uploadedSectionRecords);
            peakFaceRecords = Math.max(peakFaceRecords, uploadedFaceRecords);
            return replaceSectionBuffer || replaceFaceBuffer;
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            if (replaceFaceBuffer) {
                closeSuppressing(ex, nextFaceBuffer);
            }
            if (replaceSectionBuffer) {
                closeSuppressing(ex, nextSectionBuffer);
            }
            throw ex;
        }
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

    synchronized String summary(String name) {
        return name
                + "{sections=" + uploadedSectionRecords
                + ", faces=" + uploadedFaceRecords
                + ", uploads=" + uploads
                + ", reallocations=" + reallocations
                + ", peakSections=" + peakSectionRecords
                + ", peakFaces=" + peakFaceRecords
                + ", sectionBufferBytes=" + (sectionRecordBuffer == null ? 0L : sectionRecordBuffer.sizeBytes())
                + ", faceBufferBytes=" + (faceRecordBuffer == null ? 0L : faceRecordBuffer.sizeBytes())
                + "}";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        RuntimeException failure = null;
        failure = closeCollecting(failure, faceRecordBuffer);
        failure = closeCollecting(failure, sectionRecordBuffer);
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

    private void requireUploaded() {
        if (sectionRecordBuffer == null || faceRecordBuffer == null) {
            throw new IllegalStateException("RT scene material table has not been uploaded");
        }
    }

    static Snapshot bootstrapSnapshot() {
        return Snapshot.fromSectionMaterials(List.of(new SectionMaterial(new int[]{
                BOOTSTRAP_SENTINEL_BLOCK_STATE_ID,
                packFaceMetadata(BOOTSTRAP_SENTINEL_FLUID_AMOUNT, BOOTSTRAP_SENTINEL_DIRECTION)
        })));
    }

    static int bootstrapHitRgba8() {
        return rgba8(32, 128, 255, 255);
    }

    static int missRgba8() {
        return rgba8(8, 14, 28, 255);
    }

    private static int rgba8(int red, int green, int blue, int alpha) {
        return red | (green << 8) | (blue << 16) | (alpha << 24);
    }

    private static void recordIntBufferUpload(VkCommandBuffer commandBuffer, long buffer, int[] values) {
        int maxValues = MAX_UPDATE_BUFFER_BYTES / Integer.BYTES;
        for (int offset = 0; offset < values.length; offset += maxValues) {
            int count = Math.min(maxValues, values.length - offset);
            int[] chunk = Arrays.copyOfRange(values, offset, offset + count);
            VK10.vkCmdUpdateBuffer(commandBuffer, buffer, (long) offset * Integer.BYTES, chunk);
        }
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

    private static void closeSuppressing(Throwable failure, RtGpuBuffer buffer) {
        if (buffer == null) {
            return;
        }
        try {
            buffer.close();
        } catch (RuntimeException ex) {
            failure.addSuppressed(ex);
        }
    }

    private static int packFaceMetadata(int fluidAmount, int faceDirection) {
        if (fluidAmount < 0 || fluidAmount > 255) {
            throw new IllegalArgumentException("fluidAmount must be unsigned byte compatible: " + fluidAmount);
        }
        if (faceDirection < 0 || faceDirection > 255) {
            throw new IllegalArgumentException("faceDirection must be unsigned byte compatible: " + faceDirection);
        }
        return fluidAmount | (faceDirection << 8);
    }

    private static long checkedMultiply(long left, long right) {
        long result = left * right;
        if (left != 0L && result / left != right) {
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
            int[] faceRecords = new int[checkedIntMultiply(faceCount, INTS_PER_FACE_RECORD)];
            for (int face = 0; face < faceCount; face++) {
                int direction = Byte.toUnsignedInt(faceDirections[face]);
                if (direction > 5) {
                    throw new IllegalArgumentException("section face direction outside enum ordinal range: " + direction);
                }
                int recordOffset = face * INTS_PER_FACE_RECORD;
                faceRecords[recordOffset] = blockStateIds[face];
                faceRecords[recordOffset + 1] = packFaceMetadata(Byte.toUnsignedInt(fluidAmounts[face]), direction);
            }
            return new SectionMaterial(faceRecords);
        }

        int faceCount() {
            return faceRecords.length / INTS_PER_FACE_RECORD;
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

    record Snapshot(int[] sectionRecords, int[] faceRecords) {
        Snapshot {
            sectionRecords = copyRecords(sectionRecords, "sectionRecords", INTS_PER_SECTION_RECORD);
            faceRecords = copyRecords(faceRecords, "faceRecords", INTS_PER_FACE_RECORD);
            validateSectionRanges(sectionRecords, faceRecords.length / INTS_PER_FACE_RECORD);
        }

        static Snapshot empty() {
            return new Snapshot(new int[0], new int[0]);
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

                int[] materialRecords = material.faceRecords();
                System.arraycopy(materialRecords, 0, faceRecords, faceCursor * INTS_PER_FACE_RECORD, materialRecords.length);
                faceCursor = checkedIntAdd(faceCursor, material.faceCount());
            }
            return new Snapshot(sectionRecords, faceRecords);
        }

        int sectionCount() {
            return sectionRecords.length / INTS_PER_SECTION_RECORD;
        }

        int faceCount() {
            return faceRecords.length / INTS_PER_FACE_RECORD;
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
                    && Arrays.equals(faceRecords, that.faceRecords);
        }

        @Override
        public int hashCode() {
            int result = Arrays.hashCode(sectionRecords);
            result = 31 * result + Arrays.hashCode(faceRecords);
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
