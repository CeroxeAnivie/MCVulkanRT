package top.ceroxe.mcvulkanrt.integration.capture;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Production-side bounded registry for the minimum terrain capture.
 *
 * <p>The registry stores resolved solid/cutout/translucent resources, not RenderSection objects. A matching
 * fingerprint reuses the previous immutable resource; a changed fingerprint advances exactly one
 * geometry revision. Overflow fails closed instead of evicting an identity that a future instance
 * could still reference.
 */
public final class RtTerrainCaptureRuntime {
    public static final int SOLID_LAYER = 0;
    public static final int CUTOUT_LAYER = 1;
    public static final int TRANSLUCENT_LAYER = 2;
    public static final long BLOCK_ATLAS_TEXTURE_ID = 0x4D43_2B42_4C4F_434BL;
    private static final long SOLID_MATERIAL_ID = 0x4D43_2B53_4F4C_4944L;
    private static final long CUTOUT_MATERIAL_ID = 0x4D43_2B43_5554_4FL;
    private static final long TRANSLUCENT_MATERIAL_ID = 0x4D43_2B54_5241_4E53L;
    private static final int ALL_LAYER_MASK = 7;
    private static final int[] CAPTURE_LAYERS = {SOLID_LAYER, CUTOUT_LAYER, TRANSLUCENT_LAYER};
    private static final RtMaterialBinding SOLID_MATERIAL = new RtMaterialBinding(
            SOLID_MATERIAL_ID, BLOCK_ATLAS_TEXTURE_ID, 0, 0.0F);
    private static final RtMaterialBinding CUTOUT_MATERIAL = new RtMaterialBinding(
            CUTOUT_MATERIAL_ID, BLOCK_ATLAS_TEXTURE_ID, 1, 0.5F);
    private static final RtMaterialBinding TRANSLUCENT_MATERIAL = new RtMaterialBinding(
            TRANSLUCENT_MATERIAL_ID, BLOCK_ATLAS_TEXTURE_ID, 2, 0.0F);
    private static final int MAX_RESIDENT_GEOMETRIES = 16_384;
    private static final long MAX_RESIDENT_BYTES = 512L * 1024L * 1024L;
    private static final int MAX_CANONICAL_BINDINGS = 64;
    private static final int MAX_CANONICAL_LAYOUTS = 32;
    /**
     * Image-level evidence must be taken after the CPU registry has stopped changing.  These
     * bounds are diagnostic-only and are intentionally independent of the capture residency
     * limits above: a large world may be resident while the currently visible frame is still
     * incomplete.
     */
    private static final String IMAGE_MIN_SECTIONS_PROPERTY =
            "mcvulkanrt.captureFirst.imageMinSections";
    private static final String IMAGE_STABLE_FRAMES_PROPERTY =
            "mcvulkanrt.captureFirst.imageStableFrames";
    private static final String IMAGE_REQUIRE_SOLID_PROPERTY =
            "mcvulkanrt.captureFirst.imageRequireSolid";
    private static final String IMAGE_REQUIRE_CUTOUT_PROPERTY =
            "mcvulkanrt.captureFirst.imageRequireCutout";
    private static final int IMAGE_MIN_SECTIONS = intProperty(
            IMAGE_MIN_SECTIONS_PROPERTY, 2, 1, MAX_RESIDENT_GEOMETRIES);
    private static final int IMAGE_STABLE_FRAMES = intProperty(
            IMAGE_STABLE_FRAMES_PROPERTY, 8, 1, 120);
    private static final boolean IMAGE_REQUIRE_SOLID = booleanProperty(
            IMAGE_REQUIRE_SOLID_PROPERTY, true);
    private static final boolean IMAGE_REQUIRE_CUTOUT = booleanProperty(
            IMAGE_REQUIRE_CUTOUT_PROPERTY, true);
    private static final Map<Long, Integer> RESIDENT = new LinkedHashMap<>();
    private static final ArrayDeque<Integer> FREE_SLOTS = new ArrayDeque<>();
    private static final long[] SLOT_IDENTITIES = new long[MAX_RESIDENT_GEOMETRIES];
    private static final long[] SLOT_FINGERPRINTS = new long[MAX_RESIDENT_GEOMETRIES];
    private static final long[] SLOT_GEOMETRY_REVISIONS = new long[MAX_RESIDENT_GEOMETRIES];
    private static final long[] SLOT_MATERIAL_REVISIONS = new long[MAX_RESIDENT_GEOMETRIES];
    private static final int[] SLOT_LAYERS = new int[MAX_RESIDENT_GEOMETRIES];
    private static final int[] SLOT_VERTEX_STRIDES = new int[MAX_RESIDENT_GEOMETRIES];
    private static final int[] SLOT_VERTEX_COUNTS = new int[MAX_RESIDENT_GEOMETRIES];
    private static final int[] SLOT_INDEX_ELEMENT_BYTES = new int[MAX_RESIDENT_GEOMETRIES];
    private static final int[] SLOT_INDEX_COUNTS = new int[MAX_RESIDENT_GEOMETRIES];
    private static final ByteBuffer[] SLOT_VERTEX_BYTES = new ByteBuffer[MAX_RESIDENT_GEOMETRIES];
    private static final ByteBuffer[] SLOT_INDEX_BYTES = new ByteBuffer[MAX_RESIDENT_GEOMETRIES];
    // The section objects already own immutable direct buffers. Reusing them avoids rebuilding
    // every RtRenderIrSection (and copying every buffer) on a camera-only frame.
    private static final RtRenderIrSection[] SLOT_SECTIONS =
            new RtRenderIrSection[MAX_RESIDENT_GEOMETRIES];
    // Keep capacity arrays package-neutral so the legacy retained-object auditor measures live
    // entries rather than charging the entire bounded slot capacity to the MCVulkanRT package.
    private static final Object[] SLOT_LAYOUTS = new Object[MAX_RESIDENT_GEOMETRIES];
    private static final Object[] SLOT_MATERIALS = new Object[MAX_RESIDENT_GEOMETRIES];
    private static final Object[] SLOT_RASTER_SEMANTICS = new Object[MAX_RESIDENT_GEOMETRIES];
    private static final float[][] SLOT_TRANSFORM_MATRICES =
            new float[MAX_RESIDENT_GEOMETRIES][];
    private static int nextSlot;
    private static final Map<RtMaterialBinding, RtMaterialBinding> CANONICAL_BINDINGS =
            new LinkedHashMap<>();
    private static final Map<RtVertexLayout, RtVertexLayout> CANONICAL_LAYOUTS =
            new LinkedHashMap<>();
    private static final AtomicLong FRAME_SEQUENCE = new AtomicLong();
    private static final RtCameraCaptureState CAMERA = new RtCameraCaptureState();
    private static long sceneRevision;
    private static long captureAttempts;
    private static long captures;
    private static long reuses;
    private static long replacements;
    private static long rejected;
    private static long rejectedLayer;
    private static long rejectedMetadata;
    private static long rejectedOverflow;
    private static long rejectedBufferShape;
    private static long rejectedSectionLimit;
    private static long rejectedRegistryCapacity;
    private static long rejectedResidentCapacity;
    private static long rejectedFingerprint;
    private static long rejectedIrConstruction;
    private static long rejectedCommit;
    private static String firstIrRejectionDetail;
    private static long removals;
    private static long residentBytes;
    private static long pendingBytes;
    private static int solidResidentCount;
    private static int cutoutResidentCount;
    private static int translucentResidentCount;
    private static int firstLayoutFingerprint;
    private static int firstLayer = -1;
    private static int firstVertexByteOrder;
    private static long imageLastFrame = -1L;
    private static long imageLastSceneRevision = -1L;
    private static RtRenderIrCamera imageLastCamera;
    private static int imageStableFrames;
    private static boolean imageReady;
    /**
     * Once the stationary image gate opens, the immutable handoff is reused until either the
     * scene revision or camera changes. Rebuilding a complete IR on every render extraction would
     * allocate tens of megabytes per frame for a large world and hide the real ownership cost in
     * the diagnostic path.
     */
    private static RtRenderIr cachedImageRenderIr;
    private static List<RtRenderIrSection> cachedSections = List.of();
    private static long cachedSectionsRevision = -1L;
    /**
     * Runtime handoff is deliberately independent from the stationary image oracle. Minecraft
     * keeps compiling and replacing sections while the player enters a world; waiting for a
     * fixed number of unchanged frames in that period makes every downstream owner observe
     * {@code null} forever. This cache is keyed only by the immutable scene generation because
     * camera-only motion is carried by the frame provider, not by the API scene transaction.
     */
    private static RtRenderIr cachedRuntimeRenderIr;
    private static long cachedRuntimeSceneRevision = -1L;

    private RtTerrainCaptureRuntime() {
    }

    public static synchronized void beginFrame() {
        if (FRAME_SEQUENCE.get() != Long.MAX_VALUE) FRAME_SEQUENCE.incrementAndGet();
    }

    /** Allocation-free frame counter used to gate low-frequency diagnostics. */
    public static long frameSequence() {
        return FRAME_SEQUENCE.get();
    }

    /** Records that vanilla has not published a camera for the current extraction frame yet. */
    public static synchronized void deferCameraNotInitialized() {
        CAMERA.deferNotInitialized(FRAME_SEQUENCE.get());
        resetImageStability();
    }

    public static synchronized void captureSection(
            long sectionNode,
            int layerId,
            int vertexStride,
            int vertexCount,
            int indexElementBytes,
            int indexCount,
            ByteBuffer vertexBytes,
            ByteBuffer indexBytes
    ) {
        if (vertexStride <= 0 || vertexCount < 0 || indexCount < 0
                || (indexElementBytes != 0 && indexElementBytes != 2 && indexElementBytes != 4)
                || (indexElementBytes == 0 && indexCount != 0)) {
            reject(RejectReason.METADATA);
            return;
        }
        captureSection(
                sectionNode, layerId, new RtVertexLayout(vertexStride, vertexStride >= 12 ? 0 : -1,
                        -1, -1, -1, -1), vertexCount, indexElementBytes, indexCount,
                materialBinding(layerId), RtRenderIrTransform.identity(),
                vertexBytes, indexBytes
        );
    }

    /** Records a producer-format rejection before any byte ownership is attempted. */
    public static synchronized void rejectExternalMetadata() {
        reject(RejectReason.METADATA);
    }

    /** Returns the stable material identity for the resolved block atlas layer. */
    public static RtMaterialBinding materialBinding(int layerId) {
        if (!isCaptureLayer(layerId)) {
            throw new IllegalArgumentException("layerId is outside the capture layer range");
        }
        return switch (layerId) {
            case SOLID_LAYER -> SOLID_MATERIAL;
            case CUTOUT_LAYER -> CUTOUT_MATERIAL;
            case TRANSLUCENT_LAYER -> TRANSLUCENT_MATERIAL;
            default -> throw new IllegalArgumentException("layerId is outside the capture layer range");
        };
    }

    public static synchronized void captureSection(
            long sectionNode,
            int layerId,
            RtVertexLayout layout,
            int vertexCount,
            int indexElementBytes,
            int indexCount,
            RtMaterialBinding material,
            RtRenderIrTransform transform,
            ByteBuffer vertexBytes,
            ByteBuffer indexBytes
    ) {
        if (!isCaptureLayer(layerId)) {
            reject(RejectReason.LAYER);
            return;
        }
        PreparedSection prepared = prepareSection(
                sectionNode, layerId, layout, vertexCount, indexElementBytes, indexCount,
                material, transform, vertexBytes, indexBytes, false);
        if (prepared == null) return;
        if (prepared.reused()) {
            reuses = increment(reuses);
            return;
        }
        publishPrepared(prepared);
    }

    /** Starts a candidate that will be published only after vanilla commits the compiled mesh. */
    public static synchronized RtTerrainCaptureTransaction beginSectionTransaction(long sectionNode) {
        return new RtTerrainCaptureTransaction(sectionNode);
    }

    /**
     * Stages one resolved layer. Repeated calls for the same candidate are idempotent because
     * vanilla may retry a failed UberGpuBuffer allocation without changing the compiled bytes.
     */
    public static synchronized boolean stageSection(
            RtTerrainCaptureTransaction transaction,
            int layerId,
            RtVertexLayout layout,
            int vertexCount,
            int indexElementBytes,
            int indexCount,
            RtMaterialBinding material,
            RtRenderIrTransform transform,
            ByteBuffer vertexBytes,
            ByteBuffer indexBytes
    ) {
        if (transaction == null || transaction.closed() || transaction.failed()) return false;
        if (!isCaptureLayer(layerId)) {
            reject(RejectReason.LAYER);
            transaction.fail();
            return false;
        }
        if (transaction.hasLayer(layerId)) return true;
        PreparedSection prepared = prepareSection(
                transaction.sectionNode(), layerId, layout, vertexCount, indexElementBytes,
                indexCount, material, transform, vertexBytes, indexBytes, true);
        if (prepared == null) {
            transaction.fail();
            return false;
        }
        if (prepared.reused()) {
            transaction.observeReuse(layerId, prepared.fingerprint());
        } else {
            transaction.observe(layerId, prepared.section(), prepared.fingerprint());
            pendingBytes = Math.addExact(pendingBytes, prepared.incomingBytes());
        }
        return true;
    }

    /**
     * Stages vanilla's implicit QUADS index stream as explicit indexed triangles.
     *
     * <p>Minecraft passes {@code indexBuffer == null} for the normal terrain path and binds the
     * shared sequential QUADS buffer later. A null producer buffer therefore means implicit
     * topology, never non-indexed geometry. Canonicalizing it here keeps every downstream gate on
     * one lossless triangle contract and prevents the API translator from guessing a topology
     * after the CPU ownership boundary.</p>
     */
    public static boolean stageSequentialQuads(
            RtTerrainCaptureTransaction transaction,
            int layerId,
            RtVertexLayout layout,
            int vertexCount,
            int drawIndexCount,
            RtMaterialBinding material,
            RtRenderIrTransform transform,
            ByteBuffer vertexBytes
    ) {
        if (transaction == null || transaction.closed() || transaction.failed()) return false;
        long expectedIndexCount = (vertexCount / 4L) * 6L;
        if (vertexCount <= 0 || (vertexCount & 3) != 0
                || expectedIndexCount != drawIndexCount || expectedIndexCount > Integer.MAX_VALUE) {
            return failSequential(transaction, RejectReason.METADATA);
        }
        int indexElementBytes = vertexCount <= 0x1_0000 ? Short.BYTES : Integer.BYTES;
        long indexByteCount = expectedIndexCount * indexElementBytes;
        long vertexByteCount = layout == null || vertexCount < 0
                ? -1L : (long) layout.stride() * vertexCount;
        if (vertexByteCount < 0L || vertexByteCount != (vertexBytes == null
                ? -1L : vertexBytes.remaining())) {
            return failSequential(transaction, RejectReason.BUFFER_SHAPE);
        }
        if (Math.addExact(vertexByteCount, indexByteCount) > RtRenderIrSection.MAX_SECTION_BYTES) {
            return failSequential(transaction, RejectReason.SECTION_LIMIT);
        }
        ByteBuffer generated = ByteBuffer.allocateDirect(Math.toIntExact(indexByteCount))
                .order(ByteOrder.nativeOrder());
        for (int vertex = 0; vertex < vertexCount; vertex += 4) {
            putSequentialIndex(generated, indexElementBytes, vertex);
            putSequentialIndex(generated, indexElementBytes, vertex + 1);
            putSequentialIndex(generated, indexElementBytes, vertex + 2);
            putSequentialIndex(generated, indexElementBytes, vertex + 2);
            putSequentialIndex(generated, indexElementBytes, vertex + 3);
            putSequentialIndex(generated, indexElementBytes, vertex);
        }
        generated.flip();
        return stageSection(
                transaction, layerId, layout, vertexCount, indexElementBytes,
                Math.toIntExact(expectedIndexCount), material, transform, vertexBytes, generated);
    }

    private static synchronized boolean failSequential(
            RtTerrainCaptureTransaction transaction, RejectReason reason) {
        reject(reason);
        transaction.fail();
        return false;
    }

    private static void putSequentialIndex(ByteBuffer target, int elementBytes, int value) {
        if (elementBytes == Short.BYTES) target.putShort((short) value);
        else target.putInt(value);
    }

    /**
     * Commits all terrain layers atomically. An absent layer is an explicit retirement, while a
     * candidate that never reached this method is discarded and cannot enter residency.
     */
    public static synchronized boolean commitSectionTransaction(
            RtTerrainCaptureTransaction transaction,
            int expectedLayers
    ) {
        if (transaction == null || transaction.closed() || transaction.failed()
                || (expectedLayers & ~ALL_LAYER_MASK) != 0
                || transaction.observedLayers() != expectedLayers) {
            if (transaction != null && !transaction.closed()) {
                pendingBytes -= transaction.pendingBytes();
                transaction.close();
            }
            rejectedCommit = increment(rejectedCommit);
            rejected = increment(rejected);
            return false;
        }
        long sectionNode = transaction.sectionNode();
        for (int layerId : CAPTURE_LAYERS) {
            Integer previousSlot = RESIDENT.get(geometryIdentity(sectionNode, layerId));
            if (!validateReuse(transaction, layerId, previousSlot)) {
                pendingBytes -= transaction.pendingBytes();
                transaction.close();
                rejectedCommit = increment(rejectedCommit);
                rejected = increment(rejected);
                return false;
            }
        }

        long projectedBytes = residentBytes;
        int removedSlots = 0;
        int newSlots = 0;
        for (int layerId : CAPTURE_LAYERS) {
            int layerBit = layerBit(layerId);
            Integer previousSlot = RESIDENT.get(geometryIdentity(sectionNode, layerId));
            RtRenderIrSection candidate = transaction.section(layerId);
            if ((expectedLayers & layerBit) == 0 && previousSlot != null) {
                projectedBytes -= slotTotalBytes(previousSlot);
                removedSlots++;
            }
            if (candidate != null) {
                if (previousSlot != null) projectedBytes -= slotTotalBytes(previousSlot);
                else newSlots++;
                projectedBytes = Math.addExact(projectedBytes, candidate.totalBytes());
            }
        }
        int availableSlots = FREE_SLOTS.size() + (MAX_RESIDENT_GEOMETRIES - nextSlot)
                + removedSlots;
        if (RESIDENT.size() - removedSlots + newSlots > MAX_RESIDENT_GEOMETRIES
                || newSlots > availableSlots || projectedBytes < 0L
                || projectedBytes > MAX_RESIDENT_BYTES) {
            pendingBytes -= transaction.pendingBytes();
            transaction.close();
            rejectedCommit = increment(rejectedCommit);
            rejected = increment(rejected);
            return false;
        }

        boolean changed = false;
        boolean retired = false;
        for (int layerId : CAPTURE_LAYERS) {
            long identity = geometryIdentity(sectionNode, layerId);
            Integer previousSlot = RESIDENT.get(identity);
            if ((expectedLayers & layerBit(layerId)) == 0 && previousSlot != null) {
                removeSlot(identity, previousSlot);
                changed = true;
                retired = true;
            }
        }
        for (int layerId : CAPTURE_LAYERS) {
            long identity = geometryIdentity(sectionNode, layerId);
            Integer previousSlot = RESIDENT.get(identity);
            RtRenderIrSection candidate = finalCandidate(transaction, layerId, previousSlot);
            if (candidate != null) {
                publishCandidate(identity, previousSlot, candidate,
                        transaction.fingerprint(layerId));
                changed = true;
            } else if ((expectedLayers & layerBit(layerId)) != 0) {
                reuses = increment(reuses);
            }
        }
        if (changed) {
            residentBytes = projectedBytes;
            sceneRevision = increment(sceneRevision);
            if (retired) removals = increment(removals);
        }
        pendingBytes -= transaction.pendingBytes();
        transaction.close();
        return true;
    }

    /** Drops an uncommitted candidate and releases its direct buffers from the pending budget. */
    public static synchronized void discardSectionTransaction(RtTerrainCaptureTransaction transaction) {
        if (transaction == null || transaction.closed()) return;
        pendingBytes -= transaction.pendingBytes();
        transaction.close();
    }

    /** Publishes an empty/target-only section result without manufacturing a fake CPU mesh. */
    public static synchronized boolean commitEmptySection(long sectionNode) {
        return commitSectionTransaction(beginSectionTransaction(sectionNode), 0);
    }

    private static PreparedSection prepareSection(
            long sectionNode,
            int layerId,
            RtVertexLayout layout,
            int vertexCount,
            int indexElementBytes,
            int indexCount,
            RtMaterialBinding material,
            RtRenderIrTransform transform,
            ByteBuffer vertexBytes,
            ByteBuffer indexBytes,
            boolean staged
    ) {
        captureAttempts = increment(captureAttempts);
        layout = canonicalLayout(layout);
        material = canonicalBinding(material);
        if (layout == null || material == null || transform == null
                || vertexBytes == null || indexBytes == null
                || vertexCount < 0 || indexCount < 0
                || layout.stride() <= 0
                || (indexElementBytes != 0 && indexElementBytes != 2 && indexElementBytes != 4)
                || (indexElementBytes == 0 && indexCount != 0)) {
            reject(RejectReason.METADATA);
            return null;
        }
        long expectedVertexBytes;
        long expectedIndexBytes;
        long incomingBytes;
        try {
            expectedVertexBytes = Math.multiplyExact((long) layout.stride(), vertexCount);
            expectedIndexBytes = Math.multiplyExact((long) indexElementBytes, indexCount);
            incomingBytes = Math.addExact(expectedVertexBytes, expectedIndexBytes);
        } catch (ArithmeticException overflow) {
            reject(RejectReason.OVERFLOW);
            return null;
        }
        if (expectedVertexBytes != vertexBytes.remaining()
                || expectedIndexBytes != indexBytes.remaining()) {
            reject(RejectReason.BUFFER_SHAPE);
            return null;
        }
        if (incomingBytes > RtRenderIrSection.MAX_SECTION_BYTES) {
            reject(RejectReason.SECTION_LIMIT);
            return null;
        }
        long identity = geometryIdentity(sectionNode, layerId);
        long fingerprint;
        long contentFingerprint;
        long materialRevision = materialRevision(material);
        RtRasterSemantic rasterSemantic = switch (layerId) {
            case SOLID_LAYER -> RtRasterSemantic.OPAQUE;
            case CUTOUT_LAYER -> RtRasterSemantic.CUTOUT;
            case TRANSLUCENT_LAYER -> RtRasterSemantic.TRANSLUCENT;
            default -> throw new IllegalArgumentException("layerId is outside the capture layer range");
        };
        try {
            contentFingerprint = RtRenderIrSection.fingerprintContent(
                    layerId, materialRevision, layout, vertexCount, indexElementBytes,
                    indexCount, material, rasterSemantic, vertexBytes, indexBytes);
            // Registry identity includes the per-instance transform so a transform-only update
            // still publishes a new section revision. The IR mesh digest deliberately excludes
            // that transform because G2 owns it in the instance stream, not in persistent bytes.
            fingerprint = mix(contentFingerprint, transform.fingerprint());
        } catch (RuntimeException invalidInput) {
            reject(RejectReason.FINGERPRINT);
            return null;
        }
        Integer previousSlot = RESIDENT.get(identity);
        if (previousSlot != null && SLOT_FINGERPRINTS[previousSlot] == fingerprint) {
            return new PreparedSection(identity, fingerprint, 0L, previousSlot, null, true);
        }
        if (previousSlot == null && RESIDENT.size() >= MAX_RESIDENT_GEOMETRIES) {
            reject(RejectReason.REGISTRY_CAPACITY);
            return null;
        }
        long previousBytes = previousSlot == null ? 0L : slotTotalBytes(previousSlot);
        long projectedResidentBytes;
        try {
            projectedResidentBytes = Math.addExact(
                    Math.subtractExact(residentBytes, previousBytes), incomingBytes);
        } catch (ArithmeticException overflow) {
            reject(RejectReason.OVERFLOW);
            return null;
        }
        if (projectedResidentBytes > MAX_RESIDENT_BYTES) {
            reject(RejectReason.RESIDENT_CAPACITY);
            return null;
        }
        if (staged) {
            long pendingProjected = Math.addExact(
                    Math.addExact(residentBytes, pendingBytes), incomingBytes);
            if (pendingProjected > MAX_RESIDENT_BYTES) {
                reject(RejectReason.RESIDENT_CAPACITY);
                return null;
            }
        }
        RtRenderIrSection section;
        try {
            section = RtTerrainCapture.captureSection(
                    identity, 0L, layerId, materialRevision, layout, vertexCount,
                    indexElementBytes, indexCount, material, rasterSemantic, transform,
                    contentFingerprint, vertexBytes, indexBytes);
        } catch (IllegalArgumentException | ArithmeticException invalidInput) {
            if (firstIrRejectionDetail == null) firstIrRejectionDetail = invalidInput.getMessage();
            reject(RejectReason.IR_CONSTRUCTION);
            return null;
        }
        return new PreparedSection(identity, fingerprint, incomingBytes, previousSlot, section, false);
    }

    private static void publishPrepared(PreparedSection prepared) {
        int slot = prepared.previousSlot() == null ? allocateSlot() : prepared.previousSlot();
        long revision = prepared.previousSlot() == null ? 1L
                : increment(SLOT_GEOMETRY_REVISIONS[prepared.previousSlot()]);
        RtRenderIrSection section = prepared.section().withGeometryRevision(revision);
        long previousBytes = prepared.previousSlot() == null
                ? 0L : slotTotalBytes(prepared.previousSlot());
        storeSection(slot, prepared.fingerprint(), section);
        RESIDENT.put(prepared.identity(), slot);
        residentBytes = Math.addExact(
                Math.subtractExact(residentBytes, previousBytes), prepared.incomingBytes());
        if (firstLayer < 0) {
            firstLayoutFingerprint = section.vertexLayout().hashCode();
            firstLayer = section.layerId();
            firstVertexByteOrder = section.vertexBytes().order() == ByteOrder.LITTLE_ENDIAN ? 1 : 0;
        }
        sceneRevision = increment(sceneRevision);
        if (prepared.previousSlot() == null) captures = increment(captures);
        else replacements = increment(replacements);
    }

    private static boolean validateReuse(
            RtTerrainCaptureTransaction transaction, int layerId, Integer currentSlot) {
        if (!transaction.hasLayer(layerId) || transaction.section(layerId) != null) return true;
        return currentSlot != null
                && SLOT_FINGERPRINTS[currentSlot] == transaction.fingerprint(layerId);
    }

    private static RtRenderIrSection finalCandidate(
            RtTerrainCaptureTransaction transaction, int layerId, Integer previousSlot) {
        RtRenderIrSection candidate = transaction.section(layerId);
        if (candidate == null) return null;
        long revision = previousSlot == null ? 1L : increment(SLOT_GEOMETRY_REVISIONS[previousSlot]);
        return candidate.withGeometryRevision(revision);
    }

    private static void publishCandidate(
            long identity,
            Integer previousSlot,
            RtRenderIrSection candidate,
            long fingerprint) {
        int slot = previousSlot == null ? allocateSlot() : previousSlot;
        storeSection(slot, fingerprint, candidate);
        RESIDENT.put(identity, slot);
        if (previousSlot == null) captures = increment(captures);
        else replacements = increment(replacements);
        if (firstLayer < 0) {
            firstLayoutFingerprint = candidate.vertexLayout().hashCode();
            firstLayer = candidate.layerId();
            firstVertexByteOrder = candidate.vertexBytes().order() == ByteOrder.LITTLE_ENDIAN ? 1 : 0;
        }
    }

    private static void removeSlot(long identity, int slot) {
        RESIDENT.remove(identity);
        residentBytes -= slotTotalBytes(slot);
        clearSlot(slot);
        FREE_SLOTS.addLast(slot);
    }

    private record PreparedSection(
            long identity,
            long fingerprint,
            long incomingBytes,
            Integer previousSlot,
            RtRenderIrSection section,
            boolean reused
    ) {
    }

    public static synchronized void captureCamera(float[] viewProjection, double x, double y, double z) {
        if (!CAMERA.capture(viewProjection, x, y, z, FRAME_SEQUENCE.get())) resetImageStability();
    }

    /** Removes every terrain layer resource when vanilla resets or reassigns a render section. */
    public static synchronized void removeSection(long sectionNode) {
        boolean removed = false;
        for (int layerId : CAPTURE_LAYERS) {
            Integer slot = RESIDENT.remove(geometryIdentity(sectionNode, layerId));
            if (slot == null) continue;
            residentBytes -= slotTotalBytes(slot);
            clearSlot(slot);
            FREE_SLOTS.addLast(slot);
            removed = true;
        }
        if (removed) {
            sceneRevision = increment(sceneRevision);
            removals = increment(removals);
        }
    }

    public static synchronized Snapshot snapshot() {
        long frameSequence = FRAME_SEQUENCE.get();
        RtRenderIrCamera currentCamera = CAMERA.current(frameSequence);
        List<RtRenderIrSection> sections = currentSections();
        return new Snapshot(
                frameSequence, sceneRevision, currentCamera,
                sections,
                captureAttempts, captures, reuses, replacements, rejected,
                solidResidentCount > 0, cutoutResidentCount > 0,
                translucentResidentCount > 0
        );
    }

    /**
     * Materializes the latest immutable IR only when an explicit downstream handoff requests it.
     * The render extraction hot path uses diagnostics and never allocates this complete snapshot.
     */
    public static synchronized RtRenderIr latestRenderIr() {
        Snapshot snapshot = snapshot();
        return snapshot.readyForReplay() ? snapshot.toRenderIr() : null;
    }

    /**
     * Returns the newest bounded resident terrain closure for the live capture-first chain.
     *
     * <p>This is intentionally not the image-oracle gate. The oracle needs a stationary frame so
     * a human/reference comparison cannot accidentally sample a half-loaded world; the runtime
     * compiler instead needs each valid resident closure as soon as it exists so chunk rebuilds
     * and dynamic content do not stall behind an unrelated visual-evidence policy.</p>
     */
    public static synchronized RtRenderIr latestRuntimeRenderIr() {
        long frameSequence = FRAME_SEQUENCE.get();
        RtRenderIrCamera currentCamera = CAMERA.current(frameSequence);
        if (currentCamera == null || RESIDENT.isEmpty()
                || (IMAGE_REQUIRE_SOLID && solidResidentCount == 0)
                || (IMAGE_REQUIRE_CUTOUT && cutoutResidentCount == 0)) {
            return null;
        }
        if (cachedRuntimeRenderIr != null
                && cachedRuntimeSceneRevision == sceneRevision) {
            return cachedRuntimeRenderIr;
        }
        cachedRuntimeRenderIr = new RtRenderIr(
                frameSequence, sceneRevision, currentCamera, currentSections()
        );
        cachedRuntimeSceneRevision = sceneRevision;
        return cachedRuntimeRenderIr;
    }

    /**
     * Returns a frame only after the requested image-level evidence has been stationary for a
     * bounded number of consecutive extraction frames.  The first non-empty IR is deliberately
     * insufficient: chunk compilation can expose a leaf/cutout section before opaque terrain
     * reaches the same CPU-owned boundary.
     */
    public static synchronized RtRenderIr latestImageRenderIr() {
        long frameSequence = FRAME_SEQUENCE.get();
        RtRenderIrCamera currentCamera = CAMERA.current(frameSequence);
        if (currentCamera == null || RESIDENT.isEmpty() || rejected != 0L
                || RESIDENT.size() < IMAGE_MIN_SECTIONS
                || (IMAGE_REQUIRE_SOLID && solidResidentCount == 0)
                || (IMAGE_REQUIRE_CUTOUT && cutoutResidentCount == 0)) {
            resetImageStability();
            return null;
        }
        boolean sameFrame = frameSequence == imageLastFrame
                && sceneRevision == imageLastSceneRevision
                && sameCamera(currentCamera, imageLastCamera);
        if (sameFrame) {
            return imageReady ? cachedImageRenderIr : null;
        }
        if (frameSequence == imageLastFrame + 1L
                && sceneRevision == imageLastSceneRevision
                && sameCamera(currentCamera, imageLastCamera)) {
            imageStableFrames = Math.min(IMAGE_STABLE_FRAMES, imageStableFrames + 1);
        } else {
            imageStableFrames = 1;
            imageReady = false;
            cachedImageRenderIr = null;
        }
        imageLastFrame = frameSequence;
        imageLastSceneRevision = sceneRevision;
        imageLastCamera = currentCamera;
        if (imageStableFrames >= IMAGE_STABLE_FRAMES) {
            if (!imageReady) {
                cachedImageRenderIr = new RtRenderIr(
                        frameSequence, sceneRevision, currentCamera, currentSections());
                imageReady = true;
            }
            return cachedImageRenderIr;
        }
        return null;
    }

    /** True only after {@link #latestImageRenderIr()} observed a stable complete frame. */
    public static synchronized boolean imageCaptureReady() {
        return imageReady && CAMERA.hasCurrent(FRAME_SEQUENCE.get());
    }

    /**
     * Explicit downstream handoff for an offline replay/export consumer. This is intentionally
     * request-driven; no byte serialization or complete-frame materialization occurs on capture.
     */
    public static synchronized byte[] latestEncodedRenderIr() {
        RtRenderIr ir = latestRenderIr();
        return ir == null ? null : RtRenderIrCodec.encode(ir);
    }

    public static synchronized Diagnostics diagnostics() {
        long frameSequence = FRAME_SEQUENCE.get();
        RtCameraCaptureState.Diagnostics camera = CAMERA.diagnostics(frameSequence);
        return new Diagnostics(
                frameSequence, sceneRevision, RESIDENT.size(), captureAttempts,
                captures, reuses, replacements, rejected,
                rejectedLayer, rejectedMetadata, rejectedOverflow, rejectedBufferShape,
                rejectedSectionLimit, rejectedRegistryCapacity, rejectedResidentCapacity,
                rejectedFingerprint, rejectedIrConstruction, rejectedCommit,
                camera.attempts(), camera.accepted(),
                camera.deferredNotInitialized(), camera.deferredNonFiniteMatrix(),
                camera.rejected(), camera.rejectedShape(), camera.rejectedPosition(),
                camera.rejectedMatrix(), camera.rejectedConstruction(), camera.firstIssueDetail(),
                firstIrRejectionDetail, removals, residentBytes, pendingBytes,
                camera.current(),
                firstLayoutFingerprint, firstLayer, firstVertexByteOrder,
                imageStableFrames, IMAGE_STABLE_FRAMES, RESIDENT.size(),
                hasLayer(SOLID_LAYER), hasLayer(CUTOUT_LAYER),
                hasLayer(TRANSLUCENT_LAYER), imageReady
        );
    }

    public static synchronized void reset() {
        RESIDENT.clear();
        FREE_SLOTS.clear();
        for (int slot = 0; slot < nextSlot; slot++) clearSlot(slot);
        nextSlot = 0;
        CANONICAL_BINDINGS.clear();
        CANONICAL_LAYOUTS.clear();
        sceneRevision = 0L;
        captureAttempts = 0L;
        captures = 0L;
        reuses = 0L;
        replacements = 0L;
        rejected = 0L;
        rejectedLayer = 0L;
        rejectedMetadata = 0L;
        rejectedOverflow = 0L;
        rejectedBufferShape = 0L;
        rejectedSectionLimit = 0L;
        rejectedRegistryCapacity = 0L;
        rejectedResidentCapacity = 0L;
        rejectedFingerprint = 0L;
        rejectedIrConstruction = 0L;
        rejectedCommit = 0L;
        CAMERA.reset();
        firstIrRejectionDetail = null;
        removals = 0L;
        residentBytes = 0L;
        pendingBytes = 0L;
        solidResidentCount = 0;
        cutoutResidentCount = 0;
        translucentResidentCount = 0;
        firstLayoutFingerprint = 0;
        firstLayer = -1;
        firstVertexByteOrder = 0;
        cachedSections = List.of();
        cachedSectionsRevision = -1L;
        cachedRuntimeRenderIr = null;
        cachedRuntimeSceneRevision = -1L;
        resetImageStability();
        FRAME_SEQUENCE.set(0L);
    }

    private static void resetImageStability() {
        imageLastFrame = -1L;
        imageLastSceneRevision = -1L;
        imageLastCamera = null;
        imageStableFrames = 0;
        imageReady = false;
        cachedImageRenderIr = null;
    }

    private static List<RtRenderIrSection> currentSections() {
        if (cachedSectionsRevision == sceneRevision) return cachedSections;
        List<RtRenderIrSection> sections = new ArrayList<>(RESIDENT.size());
        for (Integer slot : RESIDENT.values()) {
            RtRenderIrSection section = SLOT_SECTIONS[slot];
            if (section == null) {
                throw new IllegalStateException("resident section slot has no immutable section");
            }
            sections.add(section);
        }
        cachedSections = List.copyOf(sections);
        cachedSectionsRevision = sceneRevision;
        return cachedSections;
    }

    private static boolean hasLayer(int layerId) {
        return layerId == SOLID_LAYER ? solidResidentCount > 0
                : layerId == CUTOUT_LAYER ? cutoutResidentCount > 0
                : layerId == TRANSLUCENT_LAYER && translucentResidentCount > 0;
    }

    private static boolean isCaptureLayer(int layerId) {
        return layerId >= SOLID_LAYER && layerId <= TRANSLUCENT_LAYER;
    }

    private static int layerBit(int layerId) {
        if (!isCaptureLayer(layerId)) {
            throw new IllegalArgumentException("layerId is outside the capture layer range");
        }
        return 1 << layerId;
    }

    private static boolean sameCamera(RtRenderIrCamera first, RtRenderIrCamera second) {
        return first != null && first.sameBits(second);
    }

    private static int intProperty(String name, int fallback, int minimum, int maximum) {
        String configured = System.getProperty(name);
        if (configured == null || configured.isBlank()) return fallback;
        try {
            int value = Integer.parseInt(configured.trim());
            return value >= minimum && value <= maximum ? value : fallback;
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }

    private static boolean booleanProperty(String name, boolean fallback) {
        String configured = System.getProperty(name);
        if (configured == null || configured.isBlank()) return fallback;
        if ("true".equalsIgnoreCase(configured.trim())) return true;
        if ("false".equalsIgnoreCase(configured.trim())) return false;
        return fallback;
    }

    public static long geometryIdentity(long sectionNode, int layerId) {
        long value = sectionNode ^ (0x9E37_79B9_7F4A_7C15L * (layerId + 1L));
        value ^= value >>> 30;
        value *= 0xBF58_476D_1CE4_E5B9L;
        value ^= value >>> 27;
        value *= 0x94D0_49BB_1331_11EBL;
        value ^= value >>> 31;
        return value == 0L ? layerId + 1L : value;
    }

    private static long mix(long hash, long value) {
        hash ^= value;
        return hash * 0x1000_0000_01B3L;
    }

    /** Revisions are ordered IR metadata; keep them non-negative even when IDs use all bits. */
    private static long materialRevision(RtMaterialBinding material) {
        long hash = 0x9E37_79B9_7F4A_7C15L;
        hash = mix(hash, material.materialId());
        hash = mix(hash, material.textureId());
        hash = mix(hash, material.blendMode());
        hash = mix(hash, Float.floatToRawIntBits(material.alphaCutoff()));
        long revision = hash & Long.MAX_VALUE;
        return revision == 0L ? 1L : revision;
    }

    private static int allocateSlot() {
        Integer recycled = FREE_SLOTS.pollFirst();
        if (recycled != null) return recycled;
        if (nextSlot >= MAX_RESIDENT_GEOMETRIES) {
            throw new IllegalStateException("capture registry slot capacity exhausted");
        }
        return nextSlot++;
    }

    private static void storeSection(int slot, long fingerprint, RtRenderIrSection section) {
        if (SLOT_SECTIONS[slot] == null) {
            if (section.layerId() == SOLID_LAYER) solidResidentCount++;
            else if (section.layerId() == CUTOUT_LAYER) cutoutResidentCount++;
            else if (section.layerId() == TRANSLUCENT_LAYER) translucentResidentCount++;
        }
        SLOT_IDENTITIES[slot] = section.sectionKey();
        SLOT_FINGERPRINTS[slot] = fingerprint;
        SLOT_GEOMETRY_REVISIONS[slot] = section.geometryRevision();
        SLOT_MATERIAL_REVISIONS[slot] = section.materialRevision();
        SLOT_LAYERS[slot] = section.layerId();
        SLOT_VERTEX_STRIDES[slot] = section.vertexStride();
        SLOT_VERTEX_COUNTS[slot] = section.vertexCount();
        SLOT_INDEX_ELEMENT_BYTES[slot] = section.indexElementBytes();
        SLOT_INDEX_COUNTS[slot] = section.indexCount();
        SLOT_VERTEX_BYTES[slot] = section.vertexBytes();
        SLOT_INDEX_BYTES[slot] = section.indexBytes();
        SLOT_SECTIONS[slot] = section;
        SLOT_LAYOUTS[slot] = section.vertexLayout();
        SLOT_MATERIALS[slot] = section.material();
        SLOT_RASTER_SEMANTICS[slot] = section.rasterSemantic();
        SLOT_TRANSFORM_MATRICES[slot] = section.transform().matrix();
    }

    private static RtRenderIrSection materialize(int slot) {
        return new RtRenderIrSection(
                SLOT_IDENTITIES[slot], SLOT_GEOMETRY_REVISIONS[slot], SLOT_LAYERS[slot],
                SLOT_MATERIAL_REVISIONS[slot], SLOT_VERTEX_STRIDES[slot], SLOT_VERTEX_COUNTS[slot],
                SLOT_INDEX_ELEMENT_BYTES[slot], SLOT_INDEX_COUNTS[slot], SLOT_VERTEX_BYTES[slot],
                SLOT_INDEX_BYTES[slot], (RtVertexLayout) SLOT_LAYOUTS[slot],
                (RtMaterialBinding) SLOT_MATERIALS[slot],
                (RtRasterSemantic) SLOT_RASTER_SEMANTICS[slot],
                new RtRenderIrTransform(SLOT_TRANSFORM_MATRICES[slot])
        );
    }

    private static long slotTotalBytes(int slot) {
        return Math.addExact(SLOT_VERTEX_BYTES[slot].remaining(), SLOT_INDEX_BYTES[slot].remaining());
    }

    private static void clearSlot(int slot) {
        RtRenderIrSection previous = SLOT_SECTIONS[slot];
        if (previous != null) {
            if (previous.layerId() == SOLID_LAYER) solidResidentCount--;
            else if (previous.layerId() == CUTOUT_LAYER) cutoutResidentCount--;
            else if (previous.layerId() == TRANSLUCENT_LAYER) translucentResidentCount--;
        }
        SLOT_SECTIONS[slot] = null;
        SLOT_VERTEX_BYTES[slot] = null;
        SLOT_INDEX_BYTES[slot] = null;
        SLOT_LAYOUTS[slot] = null;
        SLOT_MATERIALS[slot] = null;
        SLOT_RASTER_SEMANTICS[slot] = null;
        SLOT_TRANSFORM_MATRICES[slot] = null;
    }

    private static RtMaterialBinding canonicalBinding(RtMaterialBinding binding) {
        if (binding == null || CANONICAL_BINDINGS.size() >= MAX_CANONICAL_BINDINGS) {
            return binding;
        }
        RtMaterialBinding existing = CANONICAL_BINDINGS.get(binding);
        if (existing != null) return existing;
        CANONICAL_BINDINGS.put(binding, binding);
        return binding;
    }

    private static RtVertexLayout canonicalLayout(RtVertexLayout layout) {
        if (layout == null || CANONICAL_LAYOUTS.size() >= MAX_CANONICAL_LAYOUTS) {
            return layout;
        }
        RtVertexLayout existing = CANONICAL_LAYOUTS.get(layout);
        if (existing != null) return existing;
        CANONICAL_LAYOUTS.put(layout, layout);
        return layout;
    }

    private static long increment(long value) {
        return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1L;
    }

    private static void reject(RejectReason reason) {
        rejected = increment(rejected);
        switch (reason) {
            case LAYER -> rejectedLayer = increment(rejectedLayer);
            case METADATA -> rejectedMetadata = increment(rejectedMetadata);
            case OVERFLOW -> rejectedOverflow = increment(rejectedOverflow);
            case BUFFER_SHAPE -> rejectedBufferShape = increment(rejectedBufferShape);
            case SECTION_LIMIT -> rejectedSectionLimit = increment(rejectedSectionLimit);
            case REGISTRY_CAPACITY -> rejectedRegistryCapacity = increment(rejectedRegistryCapacity);
            case RESIDENT_CAPACITY -> rejectedResidentCapacity = increment(rejectedResidentCapacity);
            case FINGERPRINT -> rejectedFingerprint = increment(rejectedFingerprint);
            case IR_CONSTRUCTION -> rejectedIrConstruction = increment(rejectedIrConstruction);
        }
    }

    public enum RejectReason {
        LAYER,
        METADATA,
        OVERFLOW,
        BUFFER_SHAPE,
        SECTION_LIMIT,
        REGISTRY_CAPACITY,
        RESIDENT_CAPACITY,
        FINGERPRINT,
        IR_CONSTRUCTION
    }

    public record Diagnostics(
            long frameSequence,
            long sceneRevision,
            int residentGeometries,
            long captureAttempts,
            long captures,
            long reuses,
            long replacements,
            long rejected,
            long rejectedLayer,
            long rejectedMetadata,
            long rejectedOverflow,
            long rejectedBufferShape,
            long rejectedSectionLimit,
            long rejectedRegistryCapacity,
            long rejectedResidentCapacity,
            long rejectedFingerprint,
            long rejectedIrConstruction,
            long rejectedCommit,
            long cameraAttempts,
            long cameraAccepted,
            long cameraDeferredNotInitialized,
            long cameraDeferredNonFiniteMatrix,
            long cameraRejected,
            long cameraRejectedShape,
            long cameraRejectedPosition,
            long cameraRejectedMatrix,
            long cameraRejectedConstruction,
            String firstCameraIssueDetail,
            String firstIrRejectionDetail,
            long removals,
            long residentBytes,
            long pendingBytes,
            boolean cameraCaptured,
            int firstLayoutFingerprint,
            int firstLayer,
            int firstVertexByteOrder,
            int imageStableFrames,
            int imageRequiredStableFrames,
            int imageResidentSections,
            boolean imageHasSolid,
            boolean imageHasCutout,
            boolean imageHasTranslucent,
            boolean imageReady
    ) {
    }

    public record Snapshot(
            long frameSequence,
            long sceneRevision,
            RtRenderIrCamera camera,
            List<RtRenderIrSection> sections,
            long captureAttempts,
            long captures,
            long reuses,
            long replacements,
            long rejected,
            boolean imageHasSolid,
            boolean imageHasCutout,
            boolean imageHasTranslucent
    ) {
        public Snapshot {
            sections = List.copyOf(sections);
        }

        public boolean readyForReplay() {
            return camera != null && !sections.isEmpty() && rejected == 0L;
        }

        public boolean imageLayersReady() {
            if (sections.size() < IMAGE_MIN_SECTIONS) return false;
            return (!IMAGE_REQUIRE_SOLID || imageHasSolid)
                    && (!IMAGE_REQUIRE_CUTOUT || imageHasCutout);
        }

        public RtRenderIr toRenderIr() {
            if (camera == null) throw new IllegalStateException("camera has not been captured");
            return new RtRenderIr(frameSequence, sceneRevision, camera, sections);
        }
    }
}
