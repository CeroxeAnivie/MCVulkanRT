package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

import jdk.jfr.EventType;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCausality;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Optional, bounded evidence sink for section-BLAS ownership.
 *
 * <p>This owner mirrors only diagnostic identity. The cache and retirement queue
 * remain the correctness owners, so a disabled recorder has no clock reads,
 * identity map, or lifecycle callback side effects. A recorder failure closes
 * the sink permanently and never changes native resource lifetime.</p>
 */
final class RtSectionBlasLifecycleFlightRecorder {
    static final String EVENT_NAME = "top.ceroxe.mcvulkanrt.SectionBlasLifecycle";
    static final String CAPTURE_LOSS_EVENT_NAME = "top.ceroxe.mcvulkanrt.SectionBlasCaptureLoss";
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final long DEFAULT_MAX_EVENTS = positiveLongProperty(
            "mcvulkanrt.takeoverFlightRecorder.sectionBlasMaxEvents", 65_536L
    );
    private static final long OVERFLOW_SAMPLE_MASK = 63L;

    private final boolean enabled;
    private final long maxEvents;
    private final EventType lifecycleEventType;
    private final EventType captureLossEventType;
    private final IdentityHashMap<Object, Resource> retired = new IdentityHashMap<>();
    private long attempts;
    private long committed;
    private long dropped;
    private long nextCaptureSequence;
    private boolean failedClosed;
    private final long[] stageAttempts = new long[Stage.values().length];
    private final long[] stageCommitted = new long[Stage.values().length];

    RtSectionBlasLifecycleFlightRecorder() {
        this(ENABLED, DEFAULT_MAX_EVENTS);
    }

    RtSectionBlasLifecycleFlightRecorder(boolean enabled, long maxEvents) {
        if (maxEvents <= 0L) {
            throw new IllegalArgumentException("section BLAS lifecycle maxEvents must be positive");
        }
        this.enabled = enabled;
        this.maxEvents = maxEvents;
        this.lifecycleEventType = EventType.getEventType(RtSectionBlasLifecycleEvent.class);
        this.captureLossEventType = EventType.getEventType(RtSectionBlasCaptureLossEvent.class);
    }

    void record(
            String stage,
            SectionKey key,
            long contentRevision,
            long buildSequence,
            long resourceRevision,
            long safeAfterRevision,
            String outcome,
            RendererFrameCausality causality
    ) {
        if (!enabled || failedClosed) {
            return;
        }
        try {
            Stage lifecycleStage = Stage.valueOf(Objects.requireNonNull(stage, "stage"));
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(causality, "causality");
            stageAttempts[lifecycleStage.ordinal()]++;
            if (!admit()) {
                return;
            }
            RtSectionBlasLifecycleEvent event = new RtSectionBlasLifecycleEvent();
            event.stage = lifecycleStage.name();
            event.sectionX = key.x();
            event.sectionY = key.y();
            event.sectionZ = key.z();
            event.contentRevision = contentRevision;
            event.buildSequence = buildSequence;
            event.resourceRevision = resourceRevision;
            event.safeAfterRevision = safeAfterRevision;
            event.outcome = outcome;
            event.traceId = causality.traceId();
            event.causalitySource = causality.source().name();
            event.frameSequence = causality.frameSequence();
            event.captureSequence = nextCaptureSequence;
            event.droppedBefore = dropped;
            event.commit();
            committed++;
            stageCommitted[lifecycleStage.ordinal()]++;
        } catch (RuntimeException | LinkageError failure) {
            failedClosed = true;
        }
    }

    void applied(
            Object resource,
            SectionKey key,
            long contentRevision,
            long buildSequence,
            long resourceRevision,
            RendererFrameCausality causality,
            String outcome
    ) {
        if (!enabled || failedClosed) {
            return;
        }
        Objects.requireNonNull(resource, "resource");
        try {
            retired.remove(resource);
        } catch (RuntimeException | LinkageError failure) {
            failedClosed = true;
            return;
        }
        record("APPLIED", key, contentRevision, buildSequence, resourceRevision, -1L, outcome, causality);
        if (!failedClosed) {
            retired.put(resource, new Resource(key, contentRevision, buildSequence, resourceRevision, causality));
        }
    }

    void retireQueued(
            Object resource,
            SectionKey key,
            long safeAfterRevision,
            long resourceRevision,
            long contentRevision,
            long buildSequence,
            RendererFrameCausality causality
    ) {
        if (!enabled || failedClosed) {
            return;
        }
        Resource identity = retired.remove(resource);
        Resource metadata = identity == null
                ? new Resource(key, contentRevision, buildSequence, resourceRevision, causality)
                : identity;
        retired.put(resource, metadata.withSafeAfter(safeAfterRevision));
        record("RETIRE_QUEUED", metadata.key(), metadata.contentRevision(), metadata.buildSequence(),
                metadata.resourceRevision(), safeAfterRevision, "queued", metadata.causality());
    }

    void releaseThrough(long protectedRevision, boolean batchSucceeded) {
        if (!enabled || failedClosed) {
            return;
        }
        List<Map.Entry<Object, Resource>> releasable = new ArrayList<>();
        for (Map.Entry<Object, Resource> entry : retired.entrySet()) {
            if (entry.getValue().safeAfterRevision() <= protectedRevision) {
                releasable.add(entry);
            }
        }
        for (Map.Entry<Object, Resource> entry : releasable) {
            Resource resource = entry.getValue();
            record("RELEASED", resource.key(), resource.contentRevision(), resource.buildSequence(),
                    resource.resourceRevision(), resource.safeAfterRevision(),
                    batchSucceeded ? "released" : "releaseBatchFailed", resource.causality());
            retired.remove(entry.getKey());
        }
    }

    void releaseAll(boolean batchSucceeded) {
        if (!enabled || failedClosed) {
            return;
        }
        for (Resource resource : List.copyOf(retired.values())) {
            record("RELEASED", resource.key(), resource.contentRevision(), resource.buildSequence(),
                    resource.resourceRevision(), resource.safeAfterRevision(),
                    batchSucceeded ? "releasedOnClose" : "releaseBatchFailedOnClose", resource.causality());
        }
        retired.clear();
    }

    Snapshot snapshot() {
        return new Snapshot(enabled, failedClosed, attempts, committed, dropped, retired.size(),
                stageAttempts.clone(), stageCommitted.clone());
    }

    private boolean admit() {
        if (!lifecycleEventType.isEnabled()) {
            return false;
        }
        attempts++;
        long sequence = attempts;
        if (sequence <= maxEvents || ((sequence - maxEvents) & OVERFLOW_SAMPLE_MASK) == 0L) {
            nextCaptureSequence = sequence;
            return true;
        }
        dropped++;
        if (dropped == 1L || (dropped & (dropped - 1L)) == 0L) {
            recordCaptureLoss(sequence);
        }
        return false;
    }

    private void recordCaptureLoss(long attemptedEvents) {
        if (!captureLossEventType.isEnabled()) {
            return;
        }
        try {
            RtSectionBlasCaptureLossEvent event = new RtSectionBlasCaptureLossEvent();
            event.maxEvents = maxEvents;
            event.attemptedEvents = attemptedEvents;
            event.droppedEventsLowerBound = dropped;
            event.overflowSampleStride = OVERFLOW_SAMPLE_MASK + 1L;
            event.commit();
        } catch (RuntimeException | LinkageError failure) {
            failedClosed = true;
        }
    }

    private static long positiveLongProperty(String property, long defaultValue) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(value);
            return parsed > 0L ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    enum Stage {
        BLAS_RECORD_SUBMIT,
        GPU_COMPLETE,
        APPLIED,
        RETIRE_QUEUED,
        RELEASED
    }

    record Snapshot(
            boolean enabled,
            boolean failedClosed,
            long attempts,
            long committed,
            long dropped,
            int trackedRetirements,
            long[] stageAttempts,
            long[] stageCommitted
    ) {
        Snapshot {
            stageAttempts = stageAttempts.clone();
            stageCommitted = stageCommitted.clone();
        }
    }

    private record Resource(
            SectionKey key,
            long contentRevision,
            long buildSequence,
            long resourceRevision,
            RendererFrameCausality causality,
            long safeAfterRevision
    ) {
        private Resource(SectionKey key, long contentRevision, long buildSequence,
                         long resourceRevision, RendererFrameCausality causality) {
            this(key, contentRevision, buildSequence, resourceRevision, causality, Long.MAX_VALUE);
        }

        private Resource withSafeAfter(long safeAfterRevision) {
            return new Resource(key, contentRevision, buildSequence, resourceRevision, causality, safeAfterRevision);
        }
    }
}
