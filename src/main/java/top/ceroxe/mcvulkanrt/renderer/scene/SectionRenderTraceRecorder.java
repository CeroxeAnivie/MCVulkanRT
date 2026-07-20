package top.ceroxe.mcvulkanrt.renderer.scene;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferCaptureRequests;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded bridge between vanilla MeshData evidence and RT pre-upload evidence.
 *
 * <p>A trace is associated with the immutable voxel payload that produced it,
 * not merely with a section key. A key can be rebuilt many times while workers
 * are in flight; pairing by key alone would turn normal streaming into false
 * geometry regressions.</p>
 */
public final class SectionRenderTraceRecorder {
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.oracleTrace.enabled")
            || SectionOracleRuntimeRecorder.enabled();
    private static final int MAX_PENDING = positiveIntProperty("mcvulkanrt.oracleTrace.maxPending", 128);
    private static final String FAILURE_DIRECTORY_PROPERTY = "mcvulkanrt.oracleTrace.failureDirectory";
    private static final String FAILURE_DIRECTORY = System.getProperty(FAILURE_DIRECTORY_PROPERTY, "").trim();
    private static final boolean FAILURE_SNAPSHOT_ENABLED = Boolean.getBoolean("mcvulkanrt.oracleTrace.failureSnapshot.enabled");
    private static final SectionRenderTraceCorrelation CORRELATION = new SectionRenderTraceCorrelation(MAX_PENDING);
    private static final Set<SectionRenderTraceCorrelation.Key> PERSISTED_FAILURES = ConcurrentHashMap.newKeySet();
    private static final AtomicLong ATTACHED = new AtomicLong();
    private static final AtomicLong PAIRED = new AtomicLong();
    private static final AtomicLong MISMATCHED = new AtomicLong();
    private static final AtomicLong EVICTED = new AtomicLong();
    private static final EventType EVENT_TYPE = EventType.getEventType(SectionTraceEvent.class);

    private SectionRenderTraceRecorder() {
    }

    public static boolean enabled() {
        return ENABLED;
    }

    public static void attachVanilla(SectionVoxelSnapshot snapshot, SectionRenderTrace trace) {
        if (!ENABLED || snapshot == null || trace == null || !snapshot.key().equals(trace.key())) {
            return;
        }
        SectionRenderTraceCorrelation.AttachResult attached = CORRELATION.attach(snapshot, trace);
        if (!attached.accepted()) {
            EVICTED.incrementAndGet();
            event("vanillaDroppedCapacity", attached.key(), -1L, trace.quads().size(), 0, null);
            return;
        }
        ATTACHED.incrementAndGet();
        event(attached.replaced() ? "vanillaReplaced" : "vanillaAttached", attached.key(), -1L, trace.quads().size(), 0, null);
    }

    public static void compareRt(SectionVoxelSnapshot snapshot, long contentRevision, SectionTriangleMesh mesh) {
        if (!ENABLED || snapshot == null || mesh == null || !snapshot.key().equals(mesh.key())) {
            return;
        }
        SectionRenderTraceCorrelation.Match match = CORRELATION.take(snapshot);
        if (!match.matched()) {
            event("rtWithoutVanilla", match.key(), contentRevision, 0, mesh.faceCount(), null);
            return;
        }
        SectionRenderTrace vanilla = match.vanillaTrace();
        SectionRenderTrace rt = SectionRenderTrace.rt(mesh, contentRevision);
        SectionRenderTraceComparator.Result result = SectionRenderTraceComparator.compare(
                vanilla,
                rt,
                SectionRenderTraceComparator.Policy.geometryOnly()
        );
        SectionOracleRuntimeRecorder.recordTracePair(snapshot, contentRevision, vanilla, rt, result.matches());
        PAIRED.incrementAndGet();
        if (!result.matches()) {
            MISMATCHED.incrementAndGet();
            persistFailureIfConfigured(snapshot, match.key(), vanilla, rt, result.firstDifference());
            RtGBufferCaptureRequests.request("sectionTrace:" + result.firstDifference().field());
        }
        event(result.matches() ? "geometryMatch" : "geometryMismatch", match.key(), contentRevision,
                vanilla.quads().size(), rt.quads().size(), result.firstDifference());
    }

    public static String summary() {
        return "sectionOracle{attached=" + ATTACHED.get()
                + ", paired=" + PAIRED.get()
                + ", mismatched=" + MISMATCHED.get()
                + ", evicted=" + EVICTED.get()
                + ", pending=" + CORRELATION.pendingCount()
                + ", enabled=" + ENABLED + '}';
    }

    private static void persistFailureIfConfigured(
            SectionVoxelSnapshot snapshot,
            SectionRenderTraceCorrelation.Key key,
            SectionRenderTrace vanilla,
            SectionRenderTrace rt,
            SectionRenderTraceComparator.Difference difference
    ) {
        if (FAILURE_DIRECTORY.isEmpty() || !PERSISTED_FAILURES.add(key)) {
            return;
        }
        try {
            SectionTraceFailureArtifactWriter.Artifact artifact = FAILURE_SNAPSHOT_ENABLED
                    ? SectionTraceFailureArtifactWriter.write(Path.of(FAILURE_DIRECTORY), snapshot, vanilla, rt, difference)
                    : SectionTraceFailureArtifactWriter.write(Path.of(FAILURE_DIRECTORY), vanilla, rt, difference);
            top.ceroxe.mcvulkanrt.renderer.RendererLog.warn(
                    "RT section oracle mismatch artifact written: vanilla={}, rt={}, snapshot={}, difference={}",
                    artifact.vanillaTrace(), artifact.rtTrace(), artifact.snapshot(), artifact.differenceReport()
            );
        } catch (IOException | RuntimeException failure) {
            top.ceroxe.mcvulkanrt.renderer.RendererLog.warn("RT section oracle mismatch artifact write failed", failure);
        }
    }

    private static void event(
            String outcome,
            SectionRenderTraceCorrelation.Key key,
            long contentRevision,
            int vanillaQuads,
            int rtQuads,
            SectionRenderTraceComparator.Difference difference
    ) {
        if (!ENABLED || !EVENT_TYPE.isEnabled()) {
            return;
        }
        SectionTraceEvent event = new SectionTraceEvent();
        event.outcome = outcome;
        event.sectionX = key.key().x();
        event.sectionY = key.key().y();
        event.sectionZ = key.key().z();
        event.snapshotFingerprint = key.snapshotFingerprint();
        event.contentRevision = contentRevision;
        event.vanillaQuads = vanillaQuads;
        event.rtQuads = rtQuads;
        if (difference != null) {
            event.firstDifferenceField = difference.field();
            event.firstDifferenceQuad = difference.quadIndex();
            event.expected = difference.expected();
            event.actual = difference.actual();
            event.sourceBlockIndex = difference.sourceBlockIndex();
            event.faceDirection = difference.faceDirection();
            event.vertexIndex = difference.vertexIndex();
        }
        event.commit();
    }

    private static int positiveIntProperty(String name, int defaultValue) {
        try {
            int value = Integer.getInteger(name, defaultValue);
            return value > 0 ? value : defaultValue;
        } catch (RuntimeException ignored) {
            return defaultValue;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.SectionTrace")
    @Label("MCVulkanRT Section Trace")
    @Category({"MCVulkanRT", "Oracle"})
    @StackTrace(false)
    static final class SectionTraceEvent extends Event {
        String outcome;
        int sectionX;
        int sectionY;
        int sectionZ;
        long snapshotFingerprint;
        long contentRevision;
        int vanillaQuads;
        int rtQuads;
        String firstDifferenceField;
        int firstDifferenceQuad;
        String expected;
        String actual;
        int sourceBlockIndex;
        int faceDirection;
        int vertexIndex;
    }
}
