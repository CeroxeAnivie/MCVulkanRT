package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded evidence for one captured model instance entering the dynamic TLAS slot table. */
final class RtDynamicInstanceFlightRecorder {
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final long MAX_EVENTS = positiveLongProperty(
            "mcvulkanrt.takeoverFlightRecorder.dynamicInstanceMaxEvents",
            131_072L
    );
    private static final long OVERFLOW_SAMPLE_MASK = 63L;
    private static final AtomicLong ATTEMPTS = new AtomicLong();
    private static final AtomicLong DROPPED = new AtomicLong();
    private static final AtomicBoolean FAILED_CLOSED = new AtomicBoolean();
    private static final EventType DYNAMIC_TLAS_EVENT_TYPE = EventType.getEventType(DynamicTlasInstanceEvent.class);
    private static final EventType CAPTURE_LOSS_EVENT_TYPE = EventType.getEventType(DynamicTlasCaptureLossEvent.class);

    private RtDynamicInstanceFlightRecorder() {
    }

    static void record(
            String stage,
            long revision,
            long topologyRevision,
            long transformRevision,
            long geometryRevision,
            long materialRevision,
            long sceneRevision,
            int physicalSlot,
            int customIndex,
            int visibilityMask,
            long blasDeviceAddress,
            DynamicRenderScene.DynamicModelInstance instance,
            DynamicMeshAsset residentAsset,
            boolean critical
    ) {
        if (!ENABLED || FAILED_CLOSED.get()
                || (!critical && revision > 4L && (revision & 63L) != 0L)) {
            return;
        }
        try {
            if (!admit(DYNAMIC_TLAS_EVENT_TYPE)) {
                return;
            }
            DynamicTlasInstanceEvent event = new DynamicTlasInstanceEvent();
            DynamicMeshInstance.AffineTransform transform = instance.transform();
            event.stage = stage;
            event.revision = revision;
            event.topologyRevision = topologyRevision;
            event.transformRevision = transformRevision;
            event.geometryRevision = geometryRevision;
            event.materialRevision = materialRevision;
            event.sceneRevision = sceneRevision;
            event.physicalSlot = physicalSlot;
            event.customIndex = customIndex;
            event.visibilityMask = visibilityMask;
            event.blasDeviceAddress = blasDeviceAddress;
            event.primitiveId = instance.id();
            event.primitiveKind = instance.kind().name();
            event.debugName = instance.debugName();
            event.assetId = instance.asset().id();
            event.assetRevision = instance.asset().revision();
            event.residentAssetRevision = residentAsset == null ? -1L : residentAsset.revision();
            event.faceCount = instance.asset().faceCount();
            event.renderLane = instance.renderLane().name();
            event.m00 = transform.m00();
            event.m01 = transform.m01();
            event.m02 = transform.m02();
            event.m03 = transform.m03();
            event.m10 = transform.m10();
            event.m11 = transform.m11();
            event.m12 = transform.m12();
            event.m13 = transform.m13();
            event.m20 = transform.m20();
            event.m21 = transform.m21();
            event.m22 = transform.m22();
            event.m23 = transform.m23();
            event.determinant = determinant(transform);
            event.droppedBefore = DROPPED.get();
            event.commit();
        } catch (RuntimeException | LinkageError failure) {
            FAILED_CLOSED.set(true);
        }
    }

    private static boolean admit(EventType eventType) {
        if (!ENABLED || FAILED_CLOSED.get() || !eventType.isEnabled()) {
            return false;
        }
        long sequence = ATTEMPTS.incrementAndGet();
        if (sequence <= MAX_EVENTS || ((sequence - MAX_EVENTS) & OVERFLOW_SAMPLE_MASK) == 0L) {
            return true;
        }
        long dropped = DROPPED.incrementAndGet();
        if (dropped == 1L || (dropped & (dropped - 1L)) == 0L) {
            recordCaptureLoss(sequence, dropped);
        }
        return false;
    }

    private static void recordCaptureLoss(long attemptedEvents, long droppedEvents) {
        if (!CAPTURE_LOSS_EVENT_TYPE.isEnabled()) {
            return;
        }
        DynamicTlasCaptureLossEvent event = new DynamicTlasCaptureLossEvent();
        event.maxEvents = MAX_EVENTS;
        event.attemptedEvents = attemptedEvents;
        event.droppedEventsLowerBound = droppedEvents;
        event.overflowSampleStride = OVERFLOW_SAMPLE_MASK + 1L;
        event.commit();
    }

    private static float determinant(DynamicMeshInstance.AffineTransform transform) {
        return transform.m00() * (transform.m11() * transform.m22() - transform.m12() * transform.m21())
                - transform.m01() * (transform.m10() * transform.m22() - transform.m12() * transform.m20())
                + transform.m02() * (transform.m10() * transform.m21() - transform.m11() * transform.m20());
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

    @Name("top.ceroxe.mcvulkanrt.DynamicTlasInstance")
    @Label("MCVulkanRT Dynamic TLAS Instance")
    @Category({"MCVulkanRT", "Dynamic Acceleration"})
    @StackTrace(false)
    static final class DynamicTlasInstanceEvent extends Event {
        String stage;
        long revision;
        long topologyRevision;
        long transformRevision;
        long geometryRevision;
        long materialRevision;
        long sceneRevision;
        int physicalSlot;
        int customIndex;
        int visibilityMask;
        long blasDeviceAddress;
        long primitiveId;
        String primitiveKind;
        String debugName;
        long assetId;
        long assetRevision;
        long residentAssetRevision;
        int faceCount;
        String renderLane;
        float m00, m01, m02, m03;
        float m10, m11, m12, m13;
        float m20, m21, m22, m23;
        float determinant;
        long droppedBefore;
    }

    @Name("top.ceroxe.mcvulkanrt.DynamicTlasCaptureLoss")
    @Label("MCVulkanRT Dynamic TLAS Capture Loss")
    @Category({"MCVulkanRT", "Dynamic Acceleration"})
    @StackTrace(false)
    static final class DynamicTlasCaptureLossEvent extends Event {
        long maxEvents;
        long attemptedEvents;
        long droppedEventsLowerBound;
        long overflowSampleStride;
    }
}
