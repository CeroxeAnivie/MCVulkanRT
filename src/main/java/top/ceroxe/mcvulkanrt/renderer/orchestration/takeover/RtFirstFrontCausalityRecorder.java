package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Fixed-memory, cross-layer first-front causality recorder used only by smoke.
 *
 * <p>The existing CPU, BLAS and presentation traces are intentionally local to
 * their owners. This recorder adds the shared correlation keys needed to prove
 * where a first-front generation waits as it crosses the Minecraft bridge,
 * CPU workers, Vulkan AS scheduler, frame pipeline and OpenGL presentation.
 * It never writes from a hot path; the complete trace is emitted once after the
 * first successfully presented RT frame.</p>
 */
public final class RtFirstFrontCausalityRecorder {
    private static final int CAPACITY = 8_192;
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final Entry[] ENTRIES = ENABLED ? entries() : new Entry[0];

    private static long nextSequence;
    private static int nextSlot;
    private static boolean dumped;

    private RtFirstFrontCausalityRecorder() {
    }

    public static void reset() {
        if (!ENABLED) {
            return;
        }
        synchronized (ENTRIES) {
            nextSequence = 0L;
            nextSlot = 0;
            dumped = false;
            for (Entry entry : ENTRIES) {
                entry.clear();
            }
        }
    }

    public static void recordSection(String stage, SectionKey key, long contentRevision, String details) {
        Objects.requireNonNull(key, "key");
        recordPrimitiveSection(stage, key, contentRevision);
        record(stage, "section:" + key + "#" + contentRevision, details);
        recordSectionKey(stage, key, "revision=" + contentRevision + ", " + details);
    }

    /**
     * Records a bridge-side section edge before a renderer content revision exists.
     *
     * <p>Every revision-bearing section event also writes this key-only subject. That is
     * what makes the Minecraft frustum publication and extraction path causally joinable
     * to the later renderer-owned revision without treating either timestamp as a proxy
     * for the other.</p>
     */
    public static void recordSectionKey(String stage, SectionKey key, String details) {
        Objects.requireNonNull(key, "key");
        recordPrimitiveSection(stage, key, -1L);
        record(stage, "sectionKey:" + key, details);
    }

    public static void recordWorld(String stage, long worldRevision, String details) {
        if (stageCode(stage) == RtSceneCausalityRecorder.WORLD_TLAS_BOUND) {
            RtSceneCausalityRecorder.recordWorld(worldRevision, 0L, -1L, 0);
        }
        record(stage, "world:" + worldRevision, details);
    }

    public static void recordFrame(String stage, long frameSequence, String details) {
        int stageCode = stageCode(stage);
        if (stageCode != 0) {
            RtSceneCausalityRecorder.recordFrame(stageCode, frameSequence, -1L, 0L, 0);
        }
        record(stage, "frame:" + frameSequence, details);
    }

    public static void recordLifecycle(String stage, String details) {
        record(stage, "lifecycle", details);
    }

    public static void dumpOnce(String trigger, long presentedFrameSequence) {
        if (!ENABLED) {
            return;
        }
        synchronized (ENTRIES) {
            if (dumped) {
                return;
            }
            dumped = true;
            long first = Math.max(1L, nextSequence - ENTRIES.length + 1L);
            StringBuilder trace = new StringBuilder(32_768);
            Map<String, Long> latestBySubject = new HashMap<>();
            long largestGapMillis = -1L;
            String largestGap = "none";
            int retained = 0;
            for (long sequence = first; sequence <= nextSequence; sequence++) {
                Entry entry = ENTRIES[(int) ((sequence - 1L) % ENTRIES.length)];
                if (entry.sequence != sequence) {
                    continue;
                }
                Long previous = latestBySubject.put(entry.subject, entry.elapsedMillis);
                if (previous != null && entry.elapsedMillis >= previous) {
                    long gap = entry.elapsedMillis - previous;
                    if (gap > largestGapMillis) {
                        largestGapMillis = gap;
                        largestGap = entry.subject + ':' + gap + "ms->" + entry.stage;
                    }
                }
                if (retained++ > 0) {
                    trace.append(';');
                }
                entry.appendTo(trace);
            }
            /* This is an explicitly requested flight-recorder dump, not an error. */
            MCVulkanRT.LOGGER.info(
                    "rt first-front cross-layer recorder: trigger={}, presentedFrame={}, events={}, retained={}, overwritten={}, largestCorrelatedGap={}, trace={}",
                    trigger,
                    presentedFrameSequence,
                    nextSequence,
                    retained,
                    Math.max(0L, nextSequence - ENTRIES.length),
                    largestGap,
                    trace
            );
        }
    }

    /* Package-private so the self-test can lock the one-shot I/O contract
       without needing to capture or parse logger output. */
    static boolean dumpedForTesting() {
        if (!ENABLED) {
            return false;
        }
        synchronized (ENTRIES) {
            return dumped;
        }
    }

    private static int stageCode(String stage) {
        if ("mcLoadingHidden".equals(stage)) return RtSceneCausalityRecorder.MC_HIDDEN;
        if ("cpuTicket".equals(stage)) return RtSceneCausalityRecorder.CPU_TICKET;
        if ("blasActiveInstalled".equals(stage)) return RtSceneCausalityRecorder.BLAS_ACTIVE;
        if ("worldTlasBound".equals(stage)) return RtSceneCausalityRecorder.WORLD_TLAS_BOUND;
        if ("gpuFrameCompleted".equals(stage)) return RtSceneCausalityRecorder.GPU_COMPLETED;
        if ("sharedFramePresented".equals(stage)) return RtSceneCausalityRecorder.SHARED_PRESENTED;
        return 0;
    }

    private static void recordPrimitiveSection(String stage, SectionKey key, long revision) {
        int stageCode = stageCode(stage);
        if (stageCode != 0) {
            RtSceneCausalityRecorder.recordSection(stageCode, key, revision, -1L, 0L, 0);
        }
    }

    private static void record(String stage, String subject, String details) {
        if (!ENABLED || stage == null || stage.isBlank()) {
            return;
        }
        synchronized (ENTRIES) {
            if (dumped) {
                return;
            }
            long sequence = ++nextSequence;
            Entry entry = ENTRIES[nextSlot];
            nextSlot = (nextSlot + 1) % ENTRIES.length;
            entry.set(
                    sequence,
                    RtTakeoverTimeline.elapsedMillis(),
                    stage,
                    Objects.requireNonNull(subject, "subject"),
                    details == null || details.isBlank() ? "none" : details
            );
        }
    }

    private static Entry[] entries() {
        Entry[] entries = new Entry[CAPACITY];
        for (int index = 0; index < entries.length; index++) {
            entries[index] = new Entry();
        }
        return entries;
    }

    private static final class Entry {
        private long sequence;
        private long elapsedMillis;
        private String stage = "";
        private String subject = "";
        private String details = "";

        private void set(long sequence, long elapsedMillis, String stage, String subject, String details) {
            this.sequence = sequence;
            this.elapsedMillis = elapsedMillis;
            this.stage = stage;
            this.subject = subject;
            this.details = details;
        }

        private void clear() {
            sequence = 0L;
            elapsedMillis = 0L;
            stage = "";
            subject = "";
            details = "";
        }

        private void appendTo(StringBuilder result) {
            result.append('#').append(sequence)
                    .append('@').append(elapsedMillis).append("ms")
                    .append("[stage=").append(stage)
                    .append(", subject=").append(subject)
                    .append(", ").append(details).append(']');
        }
    }
}
