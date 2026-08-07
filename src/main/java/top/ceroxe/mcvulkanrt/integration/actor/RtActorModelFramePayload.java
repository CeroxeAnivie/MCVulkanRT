package top.ceroxe.mcvulkanrt.integration.actor;

import org.joml.Matrix4fc;

/**
 * Paged, bounded actor model-submit payload.
 *
 * <p>Pages are allocated only when a real scene reaches a new high-water mark, then retained and
 * reused. Ordinary frames reset primitive cursors only. This avoids both a tens-of-megabytes
 * unconditional reservation and per-frame collections/records.</p>
 */
final class RtActorModelFramePayload {
    private static final int SUBMISSION_PAGE_SHIFT = 10;
    private static final int SUBMISSION_PAGE_SIZE = 1 << SUBMISSION_PAGE_SHIFT;
    private static final int SUBMISSION_PAGE_MASK = SUBMISSION_PAGE_SIZE - 1;
    private static final int MAX_SUBMISSIONS = 1 << 16;
    private static final int PART_PAGE_SHIFT = 12;
    private static final int PART_PAGE_SIZE = 1 << PART_PAGE_SHIFT;
    private static final int PART_PAGE_MASK = PART_PAGE_SIZE - 1;
    private static final int MAX_PARTS = 1 << 18;

    private final SubmissionPage[] submissionPages =
            new SubmissionPage[MAX_SUBMISSIONS / SUBMISSION_PAGE_SIZE];
    private final PartPage[] partPages = new PartPage[MAX_PARTS / PART_PAGE_SIZE];
    private int submissionCount;
    private int partCount;
    private int submissionPageAllocations;
    private int partPageAllocations;

    void beginFrame() {
        submissionCount = 0;
        partCount = 0;
    }

    void abortFrame() {
        submissionCount = 0;
        partCount = 0;
    }

    int beginSubmission(
            RtActorModelOwnerKind kind,
            long ownerKey,
            long ownerGeneration,
            long resourceGeneration,
            int modelId,
            int renderTypeId,
            int spriteId,
            int occurrence,
            int packedLight,
            int overlay,
            int tint,
            int outlineColor,
            int flags,
            Matrix4fc rootTransform,
            Matrix4fc textureTransform,
            Matrix4fc decalTransform
    ) {
        if (submissionCount == MAX_SUBMISSIONS) return -1;
        if (kind == null || ownerGeneration <= 0L || resourceGeneration <= 0L
                || modelId < 0 || renderTypeId < 0 || spriteId < -1 || occurrence < 0
                || !validPackedLight(packedLight) || rootTransform == null
                || !rootTransform.isFinite()) {
            throw new IllegalArgumentException("invalid actor model submission");
        }
        int index = submissionCount++;
        SubmissionPage page = submissionPage(index);
        int slot = index & SUBMISSION_PAGE_MASK;
        page.ownerKinds[slot] = (byte) kind.ordinal();
        page.ownerKeys[slot] = ownerKey;
        page.ownerGenerations[slot] = ownerGeneration;
        page.resourceGenerations[slot] = resourceGeneration;
        page.modelIds[slot] = modelId;
        page.renderTypeIds[slot] = renderTypeId;
        page.spriteIds[slot] = spriteId;
        page.occurrences[slot] = occurrence;
        page.packedLights[slot] = packedLight;
        page.overlays[slot] = overlay;
        page.tints[slot] = tint;
        page.outlineColors[slot] = outlineColor;
        page.flags[slot] = flags;
        page.firstParts[slot] = partCount;
        page.partCounts[slot] = 0;
        page.rootTransforms.write(slot, rootTransform);
        page.textureTransformPresent[slot] = 0;
        page.writeIdentityTextureTransform(slot);
        if (textureTransform != null) {
            page.textureTransformPresent[slot] = 1;
            page.writeTextureTransform(slot, textureTransform);
        }
        page.decalPresent[slot] = 0;
        if (decalTransform != null) {
            page.decalPresent[slot] = 1;
            page.writeDecal(slot, decalTransform);
        }
        return index;
    }

    boolean addPart(int submissionIndex, int assetId, Matrix4fc transform) {
        if (partCount == MAX_PARTS) return false;
        if (submissionIndex < 0 || submissionIndex >= submissionCount || assetId < 0
                || transform == null || !transform.isFinite()) {
            throw new IllegalArgumentException("invalid actor model part");
        }
        SubmissionPage submissionPage = submissionPages[submissionIndex >>> SUBMISSION_PAGE_SHIFT];
        int submissionSlot = submissionIndex & SUBMISSION_PAGE_MASK;
        if (submissionIndex != submissionCount - 1
                || submissionPage.firstParts[submissionSlot]
                + submissionPage.partCounts[submissionSlot] != partCount) {
            throw new IllegalStateException("actor model parts must remain submission-contiguous");
        }
        int index = partCount++;
        PartPage page = partPage(index);
        int slot = index & PART_PAGE_MASK;
        page.submissionIds[slot] = submissionIndex;
        page.assetIds[slot] = assetId;
        page.transforms.write(slot, transform);
        submissionPage.partCounts[submissionSlot]++;
        return true;
    }

    boolean submissionUsesGeneration(int submissionIndex, long resourceGeneration) {
        if (submissionIndex < 0 || submissionIndex >= submissionCount) return false;
        SubmissionPage page = submissionPages[submissionIndex >>> SUBMISSION_PAGE_SHIFT];
        return page.resourceGenerations[submissionIndex & SUBMISSION_PAGE_MASK]
                == resourceGeneration;
    }

    int submissionCount() { return submissionCount; }
    int partCount() { return partCount; }
    int submissionPageAllocations() { return submissionPageAllocations; }
    int partPageAllocations() { return partPageAllocations; }

    RtActorModelOwnerKind ownerKind(int submission) {
        SubmissionPage page = submission(submission);
        return switch (page.ownerKinds[submission & SUBMISSION_PAGE_MASK]) {
            case 0 -> RtActorModelOwnerKind.ENTITY;
            case 1 -> RtActorModelOwnerKind.BLOCK_ENTITY;
            default -> throw new IllegalStateException("actor payload contains an invalid owner kind");
        };
    }

    long ownerKey(int submission) {
        return submission(submission).ownerKeys[submission & SUBMISSION_PAGE_MASK];
    }

    long ownerGeneration(int submission) {
        return submission(submission).ownerGenerations[submission & SUBMISSION_PAGE_MASK];
    }

    long resourceGeneration(int submission) {
        return submission(submission).resourceGenerations[submission & SUBMISSION_PAGE_MASK];
    }

    int modelId(int submission) {
        return submission(submission).modelIds[submission & SUBMISSION_PAGE_MASK];
    }

    int renderTypeId(int submission) {
        return submission(submission).renderTypeIds[submission & SUBMISSION_PAGE_MASK];
    }

    int spriteId(int submission) {
        return submission(submission).spriteIds[submission & SUBMISSION_PAGE_MASK];
    }

    int occurrence(int submission) {
        return submission(submission).occurrences[submission & SUBMISSION_PAGE_MASK];
    }

    int packedLight(int submission) {
        return submission(submission).packedLights[submission & SUBMISSION_PAGE_MASK];
    }

    int overlay(int submission) {
        return submission(submission).overlays[submission & SUBMISSION_PAGE_MASK];
    }

    int tint(int submission) {
        return submission(submission).tints[submission & SUBMISSION_PAGE_MASK];
    }

    int outlineColor(int submission) {
        return submission(submission).outlineColors[submission & SUBMISSION_PAGE_MASK];
    }

    int flags(int submission) {
        return submission(submission).flags[submission & SUBMISSION_PAGE_MASK];
    }

    int firstPart(int submission) {
        return submission(submission).firstParts[submission & SUBMISSION_PAGE_MASK];
    }

    int submissionPartCount(int submission) {
        return submission(submission).partCounts[submission & SUBMISSION_PAGE_MASK];
    }

    boolean hasDecal(int submission) {
        return submission(submission).decalPresent[submission & SUBMISSION_PAGE_MASK] != 0;
    }

    boolean hasTextureTransform(int submission) {
        SubmissionPage page = submission(submission);
        return page.textureTransformPresent[submission & SUBMISSION_PAGE_MASK] != 0;
    }

    float textureTransformElement(int submission, int element) {
        if (element < 0 || element >= 6) throw new IndexOutOfBoundsException("texture element");
        SubmissionPage page = submission(submission);
        return page.textureTransforms[(submission & SUBMISSION_PAGE_MASK) * 6 + element];
    }

    float decalElement(int submission, int element) {
        if (element < 0 || element >= 16 || !hasDecal(submission)) {
            throw new IndexOutOfBoundsException("actor decal element is unavailable");
        }
        SubmissionPage page = submission(submission);
        return page.decalTransforms[(submission & SUBMISSION_PAGE_MASK) * 16 + element];
    }

    float rootTransformElement(int submission, int element) {
        if (element < 0 || element >= 16) throw new IndexOutOfBoundsException("matrix element");
        SubmissionPage page = submission(submission);
        return page.rootTransforms.element(submission & SUBMISSION_PAGE_MASK, element);
    }

    int partSubmission(int part) {
        return part(part).submissionIds[part & PART_PAGE_MASK];
    }

    int partAssetId(int part) {
        return part(part).assetIds[part & PART_PAGE_MASK];
    }

    float partTransformElement(int part, int element) {
        if (element < 0 || element >= 16) throw new IndexOutOfBoundsException("matrix element");
        PartPage page = part(part);
        return page.transforms.element(part & PART_PAGE_MASK, element);
    }

    long retainedPrimitiveBytes() {
        long bytes = 0L;
        for (SubmissionPage page : submissionPages) if (page != null) bytes += page.primitiveBytes();
        for (PartPage page : partPages) if (page != null) bytes += page.primitiveBytes();
        return bytes;
    }

    private SubmissionPage submissionPage(int index) {
        int pageIndex = index >>> SUBMISSION_PAGE_SHIFT;
        SubmissionPage page = submissionPages[pageIndex];
        if (page != null) return page;
        page = new SubmissionPage();
        submissionPages[pageIndex] = page;
        submissionPageAllocations++;
        return page;
    }

    private SubmissionPage submission(int index) {
        if (index < 0 || index >= submissionCount) throw new IndexOutOfBoundsException("submission");
        return submissionPages[index >>> SUBMISSION_PAGE_SHIFT];
    }

    private PartPage part(int index) {
        if (index < 0 || index >= partCount) throw new IndexOutOfBoundsException("part");
        return partPages[index >>> PART_PAGE_SHIFT];
    }

    private PartPage partPage(int index) {
        int pageIndex = index >>> PART_PAGE_SHIFT;
        PartPage page = partPages[pageIndex];
        if (page != null) return page;
        page = new PartPage();
        partPages[pageIndex] = page;
        partPageAllocations++;
        return page;
    }

    private static boolean validPackedLight(int value) {
        int block = value >>> 4 & 0x0f;
        int sky = value >>> 20 & 0x0f;
        return value == (block << 4 | sky << 20);
    }

    private static final class SubmissionPage {
        final byte[] ownerKinds = new byte[SUBMISSION_PAGE_SIZE];
        final long[] ownerKeys = new long[SUBMISSION_PAGE_SIZE];
        final long[] ownerGenerations = new long[SUBMISSION_PAGE_SIZE];
        final long[] resourceGenerations = new long[SUBMISSION_PAGE_SIZE];
        final int[] modelIds = new int[SUBMISSION_PAGE_SIZE];
        final int[] renderTypeIds = new int[SUBMISSION_PAGE_SIZE];
        final int[] spriteIds = new int[SUBMISSION_PAGE_SIZE];
        final int[] occurrences = new int[SUBMISSION_PAGE_SIZE];
        final int[] packedLights = new int[SUBMISSION_PAGE_SIZE];
        final int[] overlays = new int[SUBMISSION_PAGE_SIZE];
        final int[] tints = new int[SUBMISSION_PAGE_SIZE];
        final int[] outlineColors = new int[SUBMISSION_PAGE_SIZE];
        final int[] flags = new int[SUBMISSION_PAGE_SIZE];
        final int[] firstParts = new int[SUBMISSION_PAGE_SIZE];
        final int[] partCounts = new int[SUBMISSION_PAGE_SIZE];
        final byte[] textureTransformPresent = new byte[SUBMISSION_PAGE_SIZE];
        final float[] textureTransforms = new float[SUBMISSION_PAGE_SIZE * 6];
        final byte[] decalPresent = new byte[SUBMISSION_PAGE_SIZE];
        final RtActorMatrixStore rootTransforms = new RtActorMatrixStore(SUBMISSION_PAGE_SIZE);
        float[] decalTransforms;

        void writeIdentityTextureTransform(int slot) {
            int offset = slot * 6;
            textureTransforms[offset] = 1.0F;
            textureTransforms[offset + 1] = 0.0F;
            textureTransforms[offset + 2] = 0.0F;
            textureTransforms[offset + 3] = 0.0F;
            textureTransforms[offset + 4] = 1.0F;
            textureTransforms[offset + 5] = 0.0F;
        }

        void writeTextureTransform(int slot, Matrix4fc matrix) {
            if (!matrix.isFinite()) {
                throw new IllegalArgumentException("texture transform must be finite");
            }
            int offset = slot * 6;
            // Vanilla computes (TextureMat * vec4(u, v, 0, 1)).xy.
            textureTransforms[offset] = matrix.m00();
            textureTransforms[offset + 1] = matrix.m10();
            textureTransforms[offset + 2] = matrix.m30();
            textureTransforms[offset + 3] = matrix.m01();
            textureTransforms[offset + 4] = matrix.m11();
            textureTransforms[offset + 5] = matrix.m31();
        }

        void writeDecal(int slot, Matrix4fc matrix) {
            if (!matrix.isFinite()) throw new IllegalArgumentException("decal transform must be finite");
            if (decalTransforms == null) decalTransforms = new float[SUBMISSION_PAGE_SIZE * 16];
            int offset = slot * 16;
            decalTransforms[offset] = matrix.m00();
            decalTransforms[offset + 1] = matrix.m01();
            decalTransforms[offset + 2] = matrix.m02();
            decalTransforms[offset + 3] = matrix.m03();
            decalTransforms[offset + 4] = matrix.m10();
            decalTransforms[offset + 5] = matrix.m11();
            decalTransforms[offset + 6] = matrix.m12();
            decalTransforms[offset + 7] = matrix.m13();
            decalTransforms[offset + 8] = matrix.m20();
            decalTransforms[offset + 9] = matrix.m21();
            decalTransforms[offset + 10] = matrix.m22();
            decalTransforms[offset + 11] = matrix.m23();
            decalTransforms[offset + 12] = matrix.m30();
            decalTransforms[offset + 13] = matrix.m31();
            decalTransforms[offset + 14] = matrix.m32();
            decalTransforms[offset + 15] = matrix.m33();
        }

        long primitiveBytes() {
            return SUBMISSION_PAGE_SIZE * (3L * Byte.BYTES + 3L * Long.BYTES
                    + 11L * Integer.BYTES + 22L * Float.BYTES)
                    + (decalTransforms == null ? 0L : (long) decalTransforms.length * Float.BYTES);
        }
    }

    private static final class PartPage {
        final int[] submissionIds = new int[PART_PAGE_SIZE];
        final int[] assetIds = new int[PART_PAGE_SIZE];
        final RtActorMatrixStore transforms = new RtActorMatrixStore(PART_PAGE_SIZE);

        long primitiveBytes() {
            return PART_PAGE_SIZE * (2L * Integer.BYTES + 16L * Float.BYTES);
        }
    }
}
