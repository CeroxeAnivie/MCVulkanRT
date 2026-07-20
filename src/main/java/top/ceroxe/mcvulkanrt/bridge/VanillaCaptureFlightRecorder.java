package top.ceroxe.mcvulkanrt.bridge;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderLane;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Structured smoke evidence for vanilla owner capture and first-person spatial reconstruction. */
final class VanillaCaptureFlightRecorder {
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final long MAX_EVENTS = positiveLongProperty(
            "mcvulkanrt.takeoverFlightRecorder.vanillaCaptureMaxEvents",
            131_072L
    );
    private static final long OVERFLOW_SAMPLE_MASK = 63L;
    private static final int WORLD_VISIBILITY_MASK = 0x7F;
    private static final int OVERLAY_VISIBILITY_MASK = 0x80;
    private static final AtomicLong ATTEMPTS = new AtomicLong();
    private static final AtomicLong DROPPED = new AtomicLong();
    private static final AtomicBoolean FAILED_CLOSED = new AtomicBoolean();
    private static final EventType OWNER_FRAME_EVENT_TYPE = EventType.getEventType(OwnerFrameEvent.class);
    private static final EventType OWNER_LIFECYCLE_EVENT_TYPE = EventType.getEventType(OwnerLifecycleEvent.class);
    private static final EventType FIRST_PERSON_SESSION_EVENT_TYPE = EventType.getEventType(FirstPersonSessionEvent.class);
    private static final EventType FIRST_PERSON_INSTANCE_EVENT_TYPE = EventType.getEventType(FirstPersonInstanceEvent.class);
    private static final EventType OWNER_INSTANCE_EVENT_TYPE = EventType.getEventType(OwnerInstanceEvent.class);
    private static final EventType CAPTURE_LOSS_EVENT_TYPE = EventType.getEventType(CaptureLossEvent.class);

    private VanillaCaptureFlightRecorder() {
    }

    static boolean enabled() {
        return ENABLED && !FAILED_CLOSED.get();
    }

    static void ownerFrame(
            long frameEpoch,
            long registered,
            long opened,
            long committed,
            long modelOwners,
            long fallbackOwners,
            int activeOwners,
            int previousActiveOwners
    ) {
        if (!enabled()) {
            return;
        }
        try {
            if (!admit(OWNER_FRAME_EVENT_TYPE)) {
                return;
            }
            OwnerFrameEvent event = new OwnerFrameEvent();
            event.frameEpoch = frameEpoch;
            event.registeredOwners = registered;
            event.openedOwners = opened;
            event.committedOwners = committed;
            event.modelOwners = modelOwners;
            event.fallbackOwners = fallbackOwners;
            event.activeOwners = activeOwners;
            event.previousActiveOwners = previousActiveOwners;
            event.unopenedRegisteredOwners = Math.max(0L, registered - opened);
            event.uncommittedOpenedOwners = Math.max(0L, opened - committed);
            event.droppedBefore = DROPPED.get();
            event.commit();
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
        }
    }

    static void ownerTransition(
            String stage,
            long frameEpoch,
            VanillaCaptureSession.Owner owner,
            boolean modelGeometry,
            int primitiveCount,
            long topologyFingerprint,
            long transformFingerprint,
            int previousPrimitiveCount,
            long previousTopologyFingerprint,
            long previousTransformFingerprint
    ) {
        if (!enabled()) {
            return;
        }
        try {
            if (!admit(OWNER_LIFECYCLE_EVENT_TYPE)) {
                return;
            }
            OwnerLifecycleEvent event = new OwnerLifecycleEvent();
            event.stage = stage;
            event.frameEpoch = frameEpoch;
            event.ownerKind = owner.kind().name();
            event.ownerStableId = owner.stableId();
            event.ownerDebugName = owner.debugName();
            event.modelGeometry = modelGeometry;
            event.primitiveCount = primitiveCount;
            event.topologyFingerprint = topologyFingerprint;
            event.transformFingerprint = transformFingerprint;
            event.previousPrimitiveCount = previousPrimitiveCount;
            event.previousTopologyFingerprint = previousTopologyFingerprint;
            event.previousTransformFingerprint = previousTransformFingerprint;
            event.droppedBefore = DROPPED.get();
            event.commit();
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
        }
    }

    static void ownerObserved(String stage, long frameEpoch, VanillaCaptureSession.Owner owner) {
        if (!enabled() || (frameEpoch > 4L && (frameEpoch & 63L) != 0L)) {
            return;
        }
        ownerTransition(stage, frameEpoch, owner, false, 0, 0L, 0L, 0, 0L, 0L);
    }

    static void firstPersonSession(
            String stage,
            long frameEpoch,
            CameraRenderState camera,
            Matrix4fc submitPrefix,
            int modelInstances,
            int primitives,
            int particles,
            int beams
    ) {
        if (!enabled()) {
            return;
        }
        try {
            if (!admit(FIRST_PERSON_SESSION_EVENT_TYPE)) {
                return;
            }
            FirstPersonSessionEvent event = new FirstPersonSessionEvent();
            Vec3 cameraPosition = camera.pos;
            event.stage = stage;
            event.frameEpoch = frameEpoch;
            event.cameraX = cameraPosition.x;
            event.cameraY = cameraPosition.y;
            event.cameraZ = cameraPosition.z;
            copyMatrix(camera.viewRotationMatrix, event, true);
            copyMatrix(submitPrefix, event, false);
            event.viewDeterminant = camera.viewRotationMatrix.determinant();
            event.submitPrefixDeterminant = submitPrefix.determinant();
            event.modelInstances = modelInstances;
            event.primitives = primitives;
            event.particles = particles;
            event.beams = beams;
            event.droppedBefore = DROPPED.get();
            event.commit();
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
        }
    }

    static void firstPersonInstance(long frameEpoch, DynamicRenderScene.DynamicModelObservation instance) {
        if (!enabled()) {
            return;
        }
        try {
            if (!admit(FIRST_PERSON_INSTANCE_EVENT_TYPE)) {
                return;
            }
            FirstPersonInstanceEvent event = new FirstPersonInstanceEvent();
            event.frameEpoch = frameEpoch;
            event.primitiveId = instance.id();
            event.modelOrdinal = (int) ((instance.id() >>> 16) & 0xFFL);
            event.cubeOrdinal = (int) (instance.id() & 0xFFFFL);
            event.assetId = instance.asset().id();
            event.assetRevision = instance.asset().revision();
            event.faceCount = instance.asset().faceCount();
            event.renderLane = instance.renderLane().name();
            event.visibilityMask = instance.renderLane() == DynamicRenderLane.ALWAYS_ON_TOP
                    ? OVERLAY_VISIBILITY_MASK
                    : WORLD_VISIBILITY_MASK;
            event.packedLight = instance.packedLight();
            event.debugName = instance.debugName();
            copyTransform(instance, event);
            event.determinant = determinant(instance);
            event.droppedBefore = DROPPED.get();
            event.commit();
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
        }
    }

    static void ownerInstances(
            long frameEpoch,
            VanillaCaptureSession.Owner owner,
            List<? extends DynamicRenderScene.DynamicModelObservation> instances
    ) {
        if (!enabled() || (frameEpoch > 4L && (frameEpoch & 63L) != 0L)) {
            return;
        }
        for (DynamicRenderScene.DynamicModelObservation instance : instances) {
            ownerInstance(frameEpoch, owner, instance);
        }
    }

    private static void ownerInstance(
            long frameEpoch,
            VanillaCaptureSession.Owner owner,
            DynamicRenderScene.DynamicModelObservation instance
    ) {
        try {
            if (!admit(OWNER_INSTANCE_EVENT_TYPE)) {
                return;
            }
            OwnerInstanceEvent event = new OwnerInstanceEvent();
            event.frameEpoch = frameEpoch;
            event.ownerKind = owner.kind().name();
            event.ownerStableId = owner.stableId();
            event.ownerDebugName = owner.debugName();
            event.primitiveId = instance.id();
            event.assetId = instance.asset().id();
            event.assetRevision = instance.asset().revision();
            event.faceCount = instance.asset().faceCount();
            event.renderLane = instance.renderLane().name();
            event.visibilityMask = instance.renderLane() == DynamicRenderLane.ALWAYS_ON_TOP
                    ? OVERLAY_VISIBILITY_MASK
                    : WORLD_VISIBILITY_MASK;
            event.packedLight = instance.packedLight();
            event.instanceDebugName = instance.debugName();
            copyTransform(instance, event);
            event.determinant = determinant(instance);
            event.droppedBefore = DROPPED.get();
            event.commit();
        } catch (RuntimeException | LinkageError failure) {
            failClosed();
        }
    }

    private static boolean admit(EventType eventType) {
        if (!enabled() || !eventType.isEnabled()) {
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
        CaptureLossEvent event = new CaptureLossEvent();
        event.maxEvents = MAX_EVENTS;
        event.attemptedEvents = attemptedEvents;
        event.droppedEventsLowerBound = droppedEvents;
        event.overflowSampleStride = OVERFLOW_SAMPLE_MASK + 1L;
        event.commit();
    }

    private static void copyMatrix(Matrix4fc matrix, FirstPersonSessionEvent event, boolean view) {
        if (view) {
            event.viewM00 = matrix.m00(); event.viewM01 = matrix.m01();
            event.viewM02 = matrix.m02(); event.viewM03 = matrix.m03();
            event.viewM10 = matrix.m10(); event.viewM11 = matrix.m11();
            event.viewM12 = matrix.m12(); event.viewM13 = matrix.m13();
            event.viewM20 = matrix.m20(); event.viewM21 = matrix.m21();
            event.viewM22 = matrix.m22(); event.viewM23 = matrix.m23();
            event.viewM30 = matrix.m30(); event.viewM31 = matrix.m31();
            event.viewM32 = matrix.m32(); event.viewM33 = matrix.m33();
            return;
        }
        event.prefixM00 = matrix.m00(); event.prefixM01 = matrix.m01();
        event.prefixM02 = matrix.m02(); event.prefixM03 = matrix.m03();
        event.prefixM10 = matrix.m10(); event.prefixM11 = matrix.m11();
        event.prefixM12 = matrix.m12(); event.prefixM13 = matrix.m13();
        event.prefixM20 = matrix.m20(); event.prefixM21 = matrix.m21();
        event.prefixM22 = matrix.m22(); event.prefixM23 = matrix.m23();
        event.prefixM30 = matrix.m30(); event.prefixM31 = matrix.m31();
        event.prefixM32 = matrix.m32(); event.prefixM33 = matrix.m33();
    }

    private static float determinant(DynamicMeshInstance.AffineTransform transform) {
        return transform.m00() * (transform.m11() * transform.m22() - transform.m12() * transform.m21())
                - transform.m01() * (transform.m10() * transform.m22() - transform.m12() * transform.m20())
                + transform.m02() * (transform.m10() * transform.m21() - transform.m11() * transform.m20());
    }

    private static float determinant(DynamicRenderScene.DynamicModelObservation observation) {
        float m00 = observation.transformValue(0);
        float m01 = observation.transformValue(1);
        float m02 = observation.transformValue(2);
        float m10 = observation.transformValue(4);
        float m11 = observation.transformValue(5);
        float m12 = observation.transformValue(6);
        float m20 = observation.transformValue(8);
        float m21 = observation.transformValue(9);
        float m22 = observation.transformValue(10);
        return m00 * (m11 * m22 - m12 * m21)
                - m01 * (m10 * m22 - m12 * m20)
                + m02 * (m10 * m21 - m11 * m20);
    }

    private static void copyTransform(
            DynamicRenderScene.DynamicModelObservation observation,
            FirstPersonInstanceEvent event
    ) {
        event.m00 = observation.transformValue(0);
        event.m01 = observation.transformValue(1);
        event.m02 = observation.transformValue(2);
        event.m03 = observation.transformValue(3);
        event.m10 = observation.transformValue(4);
        event.m11 = observation.transformValue(5);
        event.m12 = observation.transformValue(6);
        event.m13 = observation.transformValue(7);
        event.m20 = observation.transformValue(8);
        event.m21 = observation.transformValue(9);
        event.m22 = observation.transformValue(10);
        event.m23 = observation.transformValue(11);
    }

    private static void copyTransform(
            DynamicRenderScene.DynamicModelObservation observation,
            OwnerInstanceEvent event
    ) {
        event.m00 = observation.transformValue(0);
        event.m01 = observation.transformValue(1);
        event.m02 = observation.transformValue(2);
        event.m03 = observation.transformValue(3);
        event.m10 = observation.transformValue(4);
        event.m11 = observation.transformValue(5);
        event.m12 = observation.transformValue(6);
        event.m13 = observation.transformValue(7);
        event.m20 = observation.transformValue(8);
        event.m21 = observation.transformValue(9);
        event.m22 = observation.transformValue(10);
        event.m23 = observation.transformValue(11);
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

    private static void failClosed() {
        FAILED_CLOSED.set(true);
    }

    @Name("top.ceroxe.mcvulkanrt.VanillaOwnerFrame")
    @Label("MCVulkanRT Vanilla Owner Frame")
    @Category({"MCVulkanRT", "Vanilla Capture"})
    @StackTrace(false)
    static final class OwnerFrameEvent extends Event {
        long frameEpoch;
        long registeredOwners;
        long openedOwners;
        long committedOwners;
        long modelOwners;
        long fallbackOwners;
        long unopenedRegisteredOwners;
        long uncommittedOpenedOwners;
        int activeOwners;
        int previousActiveOwners;
        long droppedBefore;
    }

    @Name("top.ceroxe.mcvulkanrt.VanillaOwnerLifecycle")
    @Label("MCVulkanRT Vanilla Owner Lifecycle")
    @Category({"MCVulkanRT", "Vanilla Capture"})
    @StackTrace(false)
    static final class OwnerLifecycleEvent extends Event {
        String stage;
        long frameEpoch;
        String ownerKind;
        long ownerStableId;
        String ownerDebugName;
        boolean modelGeometry;
        int primitiveCount;
        long topologyFingerprint;
        long transformFingerprint;
        int previousPrimitiveCount;
        long previousTopologyFingerprint;
        long previousTransformFingerprint;
        long droppedBefore;
    }

    @Name("top.ceroxe.mcvulkanrt.FirstPersonCaptureSession")
    @Label("MCVulkanRT First-Person Capture Session")
    @Category({"MCVulkanRT", "Vanilla Capture"})
    @StackTrace(false)
    static final class FirstPersonSessionEvent extends Event {
        String stage;
        long frameEpoch;
        double cameraX;
        double cameraY;
        double cameraZ;
        float viewM00, viewM01, viewM02, viewM03;
        float viewM10, viewM11, viewM12, viewM13;
        float viewM20, viewM21, viewM22, viewM23;
        float viewM30, viewM31, viewM32, viewM33;
        float prefixM00, prefixM01, prefixM02, prefixM03;
        float prefixM10, prefixM11, prefixM12, prefixM13;
        float prefixM20, prefixM21, prefixM22, prefixM23;
        float prefixM30, prefixM31, prefixM32, prefixM33;
        float viewDeterminant;
        float submitPrefixDeterminant;
        int modelInstances;
        int primitives;
        int particles;
        int beams;
        long droppedBefore;
    }

    @Name("top.ceroxe.mcvulkanrt.FirstPersonModelInstance")
    @Label("MCVulkanRT First-Person Model Instance")
    @Category({"MCVulkanRT", "Vanilla Capture"})
    @StackTrace(false)
    static final class FirstPersonInstanceEvent extends Event {
        long frameEpoch;
        long primitiveId;
        int modelOrdinal;
        int cubeOrdinal;
        long assetId;
        long assetRevision;
        int faceCount;
        String renderLane;
        int visibilityMask;
        int packedLight;
        String debugName;
        float m00, m01, m02, m03;
        float m10, m11, m12, m13;
        float m20, m21, m22, m23;
        float determinant;
        long droppedBefore;
    }

    @Name("top.ceroxe.mcvulkanrt.VanillaOwnerModelInstance")
    @Label("MCVulkanRT Vanilla Owner Model Instance")
    @Category({"MCVulkanRT", "Vanilla Capture"})
    @StackTrace(false)
    static final class OwnerInstanceEvent extends Event {
        long frameEpoch;
        String ownerKind;
        long ownerStableId;
        String ownerDebugName;
        long primitiveId;
        long assetId;
        long assetRevision;
        int faceCount;
        String renderLane;
        int visibilityMask;
        int packedLight;
        String instanceDebugName;
        float m00, m01, m02, m03;
        float m10, m11, m12, m13;
        float m20, m21, m22, m23;
        float determinant;
        long droppedBefore;
    }

    @Name("top.ceroxe.mcvulkanrt.VanillaCaptureLoss")
    @Label("MCVulkanRT Vanilla Capture Loss")
    @Category({"MCVulkanRT", "Vanilla Capture"})
    @StackTrace(false)
    static final class CaptureLossEvent extends Event {
        long maxEvents;
        long attemptedEvents;
        long droppedEventsLowerBound;
        long overflowSampleStride;
    }
}
