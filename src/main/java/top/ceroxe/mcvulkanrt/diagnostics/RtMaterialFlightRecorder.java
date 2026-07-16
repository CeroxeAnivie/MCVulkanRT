package top.ceroxe.mcvulkanrt.diagnostics;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded, structured JFR evidence for the complete renderer-owned material path.
 *
 * <p>The text diagnostics intentionally sample aggressively to avoid filesystem
 * pressure. JFR serves a different purpose: it preserves joinable primitive
 * fields for resource resolution, material packing, stable slots, uploads and
 * descriptor publication. The recorder therefore keeps full fidelity for a
 * bounded evidence window, samples overflow, and reports capture loss as its
 * own event instead of silently producing an incomplete trace.</p>
 */
final class RtMaterialFlightRecorder {
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    /**
     * Preserve enough unsampled evidence to cover bootstrap and the first
     * material generations without turning a long smoke into a JFR writer
     * benchmark.  High-cardinality observations continue at 1/64 after this
     * window, while lifecycle and failure events opt into unconditional
     * capture at their call sites.
     */
    private static final long DEFAULT_MAX_EVENTS = 4_096L;
    private static final long MAX_EVENTS = positiveLongProperty(
            "mcvulkanrt.takeoverFlightRecorder.materialMaxEvents",
            DEFAULT_MAX_EVENTS
    );
    private static final long OVERFLOW_SAMPLE_MASK = 63L;
    private static final AtomicLong ATTEMPTS = new AtomicLong();
    private static final AtomicLong COMMITTED = new AtomicLong();
    private static final AtomicLong DROPPED = new AtomicLong();
    private static final AtomicBoolean FAILED_CLOSED = new AtomicBoolean();
    private static final EventType TEXTURE_EVENT_TYPE = EventType.getEventType(TextureEvent.class);
    private static final EventType RESOLUTION_EVENT_TYPE = EventType.getEventType(ResolutionEvent.class);
    private static final EventType SLOT_EVENT_TYPE = EventType.getEventType(SlotEvent.class);
    private static final EventType DYNAMIC_EVENT_TYPE = EventType.getEventType(DynamicEvent.class);
    private static final EventType UPLOAD_EVENT_TYPE = EventType.getEventType(UploadEvent.class);
    private static final EventType BUFFER_EVENT_TYPE = EventType.getEventType(BufferEvent.class);
    private static final EventType CONTROL_EVENT_TYPE = EventType.getEventType(ControlEvent.class);
    private static final EventType CAPTURE_LOSS_EVENT_TYPE = EventType.getEventType(MaterialCaptureLossEvent.class);

    private RtMaterialFlightRecorder() {
    }

    static boolean enabled() {
        return ENABLED && !FAILED_CLOSED.get();
    }

    static TextureEvent beginTexture(String stage, long sequence, boolean critical) {
        try {
            long captureSequence = reserveCaptureSequence(TEXTURE_EVENT_TYPE, critical);
            if (captureSequence == 0L) {
                return null;
            }
            TextureEvent event = new TextureEvent();
            event.initialize(captureSequence, sequence, stage, DROPPED.get());
            return event;
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
            return null;
        }
    }

    static ResolutionEvent beginResolution(String stage, long sequence, boolean critical) {
        try {
            long captureSequence = reserveCaptureSequence(RESOLUTION_EVENT_TYPE, critical);
            if (captureSequence == 0L) {
                return null;
            }
            ResolutionEvent event = new ResolutionEvent();
            event.initialize(captureSequence, sequence, stage, DROPPED.get());
            return event;
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
            return null;
        }
    }

    static SlotEvent beginSlot(String stage, long sequence, boolean critical) {
        try {
            long captureSequence = reserveCaptureSequence(SLOT_EVENT_TYPE, critical);
            if (captureSequence == 0L) {
                return null;
            }
            SlotEvent event = new SlotEvent();
            event.initialize(captureSequence, sequence, stage, DROPPED.get());
            return event;
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
            return null;
        }
    }

    static DynamicEvent beginDynamic(String stage, long sequence, boolean critical) {
        try {
            long captureSequence = reserveCaptureSequence(DYNAMIC_EVENT_TYPE, critical);
            if (captureSequence == 0L) {
                return null;
            }
            DynamicEvent event = new DynamicEvent();
            event.initialize(captureSequence, sequence, stage, DROPPED.get());
            return event;
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
            return null;
        }
    }

    static UploadEvent beginUpload(String stage, long sequence, boolean critical) {
        try {
            long captureSequence = reserveCaptureSequence(UPLOAD_EVENT_TYPE, critical);
            if (captureSequence == 0L) {
                return null;
            }
            UploadEvent event = new UploadEvent();
            event.initialize(captureSequence, sequence, stage, DROPPED.get());
            return event;
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
            return null;
        }
    }

    static BufferEvent beginBuffer(String stage, long sequence, boolean critical) {
        try {
            long captureSequence = reserveCaptureSequence(BUFFER_EVENT_TYPE, critical);
            if (captureSequence == 0L) {
                return null;
            }
            BufferEvent event = new BufferEvent();
            event.initialize(captureSequence, sequence, stage, DROPPED.get());
            return event;
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
            return null;
        }
    }

    static ControlEvent beginControl(String stage, long sequence, boolean critical) {
        try {
            long captureSequence = reserveCaptureSequence(CONTROL_EVENT_TYPE, critical);
            if (captureSequence == 0L) {
                return null;
            }
            ControlEvent event = new ControlEvent();
            event.initialize(captureSequence, sequence, stage, DROPPED.get());
            return event;
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
            return null;
        }
    }

    static void commit(Event event) {
        if (event == null || FAILED_CLOSED.get()) {
            return;
        }
        try {
            event.commit();
            COMMITTED.incrementAndGet();
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
        }
    }

    static String summary() {
        return "materialJfr{attempts=" + ATTEMPTS.get()
                + ", committed=" + COMMITTED.get()
                + ", dropped=" + DROPPED.get()
                + ", fullFidelityEvents=" + MAX_EVENTS
                + ", overflowSampleStride=" + (OVERFLOW_SAMPLE_MASK + 1L)
                + ", failedClosed=" + FAILED_CLOSED.get() + '}';
    }

    private static long reserveCaptureSequence(
            EventType eventType,
            boolean critical
    ) {
        if (!enabled() || !eventType.isEnabled()) {
            return 0L;
        }
        long captureSequence = ATTEMPTS.incrementAndGet();
        if (!critical
                && captureSequence > MAX_EVENTS
                && ((captureSequence - MAX_EVENTS) & OVERFLOW_SAMPLE_MASK) != 0L) {
            recordCaptureLoss(captureSequence);
            return 0L;
        }
        return captureSequence;
    }

    private static void recordCaptureLoss(long attemptedEvents) {
        long droppedEvents = DROPPED.incrementAndGet();
        if (droppedEvents != 1L && (droppedEvents & (droppedEvents - 1L)) != 0L) {
            return;
        }
        if (!CAPTURE_LOSS_EVENT_TYPE.isEnabled()) {
            return;
        }
        MaterialCaptureLossEvent event = new MaterialCaptureLossEvent();
        event.maxEvents = MAX_EVENTS;
        event.attemptedEvents = attemptedEvents;
        event.droppedEventsLowerBound = droppedEvents;
        event.overflowSampleStride = OVERFLOW_SAMPLE_MASK + 1L;
        event.commit();
    }

    private static void failClosed() {
        FAILED_CLOSED.set(true);
    }

    private static long positiveLongProperty(String property, long defaultValue) {
        String configured = System.getProperty(property);
        if (configured == null || configured.isBlank()) {
            return defaultValue;
        }
        try {
            long value = Long.parseLong(configured);
            return value > 0L ? value : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private interface MaterialEvent {
        void initialize(long captureSequence, long sequence, String stage, long droppedBefore);
    }

    @Name("top.ceroxe.mcvulkanrt.MaterialTexture")
    @Label("MCVulkanRT Material Texture")
    @Category({"MCVulkanRT", "Material"})
    @StackTrace(false)
    static final class TextureEvent extends Event implements MaterialEvent {
        long captureSequence;
        long sequence;
        String stage;
        long droppedBefore;
        String sourceKind;
        String catalogName;
        String resourceName;
        String cacheKind;
        String reason;
        long catalogRevision;
        long animationTicks;
        int textureId;
        int catalogTextureCount;
        int width;
        int height;
        int imageWidth;
        int imageHeight;
        int frameWidth;
        int frameHeight;
        int pixelCount;
        int animationFrameCount;
        int animatedTextures;
        int changedTextures;
        int changedPixels;
        int primaryKey;
        int secondaryKey;
        int cacheEntries;
        int resolvedValue;
        int clearedEntries;
        int capacityLimit;
        int estimatedBytes;
        boolean transparent;
        boolean cacheHit;

        @Override
        public void initialize(long captureSequence, long sequence, String stage, long droppedBefore) {
            this.captureSequence = captureSequence;
            this.sequence = sequence;
            this.stage = stage;
            this.droppedBefore = droppedBefore;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.MaterialResolution")
    @Label("MCVulkanRT Material Resolution")
    @Category({"MCVulkanRT", "Material"})
    @StackTrace(false)
    static final class ResolutionEvent extends Event implements MaterialEvent {
        long captureSequence;
        long sequence;
        String stage;
        long droppedBefore;
        String source;
        String renderTypeName;
        String textureSourceKind;
        String textureSource;
        String reason;
        String blendMode;
        long fingerprint;
        int blockStateId;
        int direction;
        int fluidAmount;
        int textureId;
        int tintIndex;
        int tintRgba8;
        int lightEmission;
        int foilMode;
        int outlineRgba8;
        int overlayCoords;
        int signatureDisposition;
        int partCount;
        int directionalQuads;
        int unculledQuads;
        boolean flowingSurface;
        boolean overlaySide;
        boolean tinted;
        boolean alphaCutout;
        boolean shade;
        boolean simpleCube;
        boolean usesBakedGeometry;
        boolean outlineOnly;
        boolean alwaysOnTop;
        boolean overlayEnabled;
        boolean uvTransformWrapped;
        boolean uniqueSignature;

        @Override
        public void initialize(long captureSequence, long sequence, String stage, long droppedBefore) {
            this.captureSequence = captureSequence;
            this.sequence = sequence;
            this.stage = stage;
            this.droppedBefore = droppedBefore;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.MaterialSlot")
    @Label("MCVulkanRT Material Slot")
    @Category({"MCVulkanRT", "Material"})
    @StackTrace(false)
    static final class SlotEvent extends Event implements MaterialEvent {
        long captureSequence;
        long sequence;
        String stage;
        long droppedBefore;
        String rangeDecision;
        int slot;
        int requiredFaces;
        int previousFirstFace;
        int previousCapacity;
        int currentFirstFace;
        int currentCapacity;
        int activeSlots;
        int slotCount;
        int freeSlots;
        int faceCapacity;
        int freeRanges;
        int dirtySlots;
        int trimmedSlots;
        int retainedPreferredCapacity;
        boolean newSlot;
        boolean changed;
        boolean reusedSlot;
        boolean restoredRetiredCapacity;

        @Override
        public void initialize(long captureSequence, long sequence, String stage, long droppedBefore) {
            this.captureSequence = captureSequence;
            this.sequence = sequence;
            this.stage = stage;
            this.droppedBefore = droppedBefore;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.MaterialDynamicMesh")
    @Label("MCVulkanRT Dynamic Mesh Material")
    @Category({"MCVulkanRT", "Material"})
    @StackTrace(false)
    static final class DynamicEvent extends Event implements MaterialEvent {
        long captureSequence;
        long sequence;
        String stage;
        long droppedBefore;
        String meshKind;
        long assetId;
        long revision;
        long primitiveId;
        long estimatedBytes;
        long fingerprint;
        int primitiveCount;
        int vertexCount;
        int triangleCount;
        int faceCount;
        int texturedFaces;
        int tintedFaces;
        int alphaCutoutFaces;
        int translucentFaces;
        int emissiveFaces;
        int foilFaces;
        int minimumTextureId;
        int maximumTextureId;
        int textureSignature;
        int materialSignature;
        int signatureDisposition;
        boolean uniqueSignature;

        @Override
        public void initialize(long captureSequence, long sequence, String stage, long droppedBefore) {
            this.captureSequence = captureSequence;
            this.sequence = sequence;
            this.stage = stage;
            this.droppedBefore = droppedBefore;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.MaterialUpload")
    @Label("MCVulkanRT Material Upload")
    @Category({"MCVulkanRT", "Material"})
    @StackTrace(false)
    static final class UploadEvent extends Event implements MaterialEvent {
        long captureSequence;
        long sequence;
        String stage;
        long droppedBefore;
        String lifecycleStage;
        String reason;
        String failureType;
        long materialRevision;
        long textureRevision;
        long retiredDescriptorGeneration;
        long elapsedMillis;
        long stagedBytes;
        long dirtySectionRecords;
        long dirtyFaceRecords;
        long dirtyTextureRecords;
        long dirtyTexturePixels;
        long requiredSectionBytes;
        long requiredFaceBytes;
        long requiredTextureRecordBytes;
        long requiredTexturePixelBytes;
        long notReadyPolls;
        double cpuPrepareMillis;
        double recordAndSubmitMillis;
        double queueLockWaitMillis;
        double vkQueueSubmitMillis;
        double fenceResidencyUpperBoundMillis;
        double lastNotReadyToObservationMillis;
        int sectionCount;
        int faceCount;
        int fallbackColorFaces;
        int fluidFaces;
        int emissiveFaces;
        int textureRecords;
        int texturePixels;
        int instanceLayoutHash;
        int sectionRecordHash;
        int faceRecordHash;
        int allocatedBufferCount;
        boolean materialBuffersChanged;
        boolean fullUpload;
        boolean copiedPreviousBuffers;

        @Override
        public void initialize(long captureSequence, long sequence, String stage, long droppedBefore) {
            this.captureSequence = captureSequence;
            this.sequence = sequence;
            this.stage = stage;
            this.droppedBefore = droppedBefore;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.MaterialBuffer")
    @Label("MCVulkanRT Material Buffer")
    @Category({"MCVulkanRT", "Material"})
    @StackTrace(false)
    static final class BufferEvent extends Event implements MaterialEvent {
        long captureSequence;
        long sequence;
        String stage;
        long droppedBefore;
        String bindKind;
        long descriptorGeneration;
        long completedDescriptorGeneration;
        long previousGeneration;
        long nextGeneration;
        long descriptorSet;
        long topLevelAccelerationStructure;
        long dynamicTopLevelAccelerationStructure;
        long sectionBuffer;
        long faceBuffer;
        long textureRecordBuffer;
        long texturePixelBuffer;
        long sectionBufferBytes;
        long faceBufferBytes;
        long textureRecordBufferBytes;
        long texturePixelBufferBytes;
        long requiredSectionBytes;
        long requiredFaceBytes;
        long requiredTextureRecordBytes;
        long requiredTexturePixelBytes;
        long currentSectionBytes;
        long currentFaceBytes;
        long currentTextureRecordBytes;
        long currentTexturePixelBytes;
        long closedBatchBytes;
        int descriptorIndex;
        int reusablePoolSize;
        int pendingRetirements;
        int releasedBatches;
        int reusableBatches;
        boolean allowInPlaceUpdate;
        boolean currentBuffersPresent;
        boolean currentCapacitySufficient;
        boolean reusedBatch;
        boolean allocatedBatch;
        boolean materialBuffersChanged;

        @Override
        public void initialize(long captureSequence, long sequence, String stage, long droppedBefore) {
            this.captureSequence = captureSequence;
            this.sequence = sequence;
            this.stage = stage;
            this.droppedBefore = droppedBefore;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.MaterialControl")
    @Label("MCVulkanRT Material Control")
    @Category({"MCVulkanRT", "Material"})
    @StackTrace(false)
    static final class ControlEvent extends Event implements MaterialEvent {
        long captureSequence;
        long sequence;
        String stage;
        long droppedBefore;
        String decision;
        String bindKind;
        String reason;
        long boundMaterialRevision;
        long candidateMaterialRevision;
        long boundTextureRevision;
        long candidateTextureRevision;
        long materialRevision;
        long textureRevision;

        @Override
        public void initialize(long captureSequence, long sequence, String stage, long droppedBefore) {
            this.captureSequence = captureSequence;
            this.sequence = sequence;
            this.stage = stage;
            this.droppedBefore = droppedBefore;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.MaterialCaptureLoss")
    @Label("MCVulkanRT Material Capture Loss")
    @Category({"MCVulkanRT", "Material"})
    @StackTrace(false)
    static final class MaterialCaptureLossEvent extends Event {
        long maxEvents;
        long attemptedEvents;
        long droppedEventsLowerBound;
        long overflowSampleStride;
    }
}
