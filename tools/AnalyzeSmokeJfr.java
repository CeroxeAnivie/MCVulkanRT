import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Streams a Minecraft smoke JFR without materializing the recording as JSON.
 *
 * <p>The active boundary is derived from the first accepted RT replacement log
 * marker. Every aggregation is split at that boundary so startup compilation,
 * RT warmup, and stable RT ownership cannot be conflated. The tool is read-only
 * and intentionally uses only JDK APIs so it can run beside the exact JVM that
 * produced the recording.</p>
 */
public final class AnalyzeSmokeJfr {
    private static final String ACCEPTED_MARKER = "rt render replacement frame accepted:";
    private static final String G10_SAMPLE_MARKER = "MCVULKANRT_G10_VULKAN_PRESENTATION sample ";
    private static final String PROJECT_EVENT_PREFIX = "top.ceroxe.mcvulkanrt.";
    private static final String SCENE_INGRESS_EVENT = PROJECT_EVENT_PREFIX + "SceneIngress";
    private static final String SECTION_MESHER_EVENT = PROJECT_EVENT_PREFIX + "SectionMesherPhase";
    private static final String SECTION_MESHER_LOSS_EVENT = PROJECT_EVENT_PREFIX + "SectionMesherCaptureLoss";
    private static final String FRAME_TRANSACTION_EVENT = PROJECT_EVENT_PREFIX + "RendererFrameTransaction";
    private static final String SCENE_PUBLICATION_EVENT = PROJECT_EVENT_PREFIX + "ScenePublication";
    private static final String G7_ASSET_PIPELINE_EVENT = PROJECT_EVENT_PREFIX + "G7AssetPipeline";
    private static final String G8_SCENE_PIPELINE_EVENT = PROJECT_EVENT_PREFIX + "G8ScenePipeline";
    private static final String G11_FRAME_ENVIRONMENT_EVENT =
            PROJECT_EVENT_PREFIX + "G11FrameEnvironment";
    private static final String G11_ACTOR_STATE_EVENT =
            PROJECT_EVENT_PREFIX + "G11ActorState";
    private static final String G11_TRANSIENT_STATE_EVENT =
            PROJECT_EVENT_PREFIX + "G11TransientState";
    private static final Pattern LOG_TIME = Pattern.compile("^\\[(\\d{2}:\\d{2}:\\d{2})]");
    private static final DateTimeFormatter LOG_TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Duration HUMONGOUS_LOOKBACK = Duration.ofMillis(50L);
    private static final int STACK_FRAMES = 32;

    private static final List<String> TARGET_SYMBOLS = List.of(
            "UberGpuBuffer",
            "SectionRenderDispatcher",
            "compileSections",
            "uploadTerrainBuffersToGpu",
            "SectionOcclusionGraph",
            "glDrawElementsInstancedBaseVertex",
            "glBindFramebuffer",
            "glBlitNamedFramebuffer",
            "JNI.invokePV",
            "DirectMethodHandle",
            "ImmutableCollections$SetN.probe",
            "RtPresentationBridge"
    );

    private AnalyzeSmokeJfr() {
    }

    public static void main(String[] arguments) throws Exception {
        Arguments args = Arguments.parse(arguments);
        RecordingBounds bounds = recordingBounds(args.jfr());
        Instant activeStart = args.activeStart() != null
                ? args.activeStart()
                : activeStartFromLog(args.log(), bounds, args.zone());

        Analysis analysis = analyze(args.jfr(), activeStart);
        printReport(args, bounds, activeStart, analysis);
    }

    private static RecordingBounds recordingBounds(Path jfr) throws IOException {
        Instant first = null;
        Instant last = null;
        try (RecordingFile recording = new RecordingFile(jfr)) {
            while (recording.hasMoreEvents()) {
                RecordedEvent event = recording.readEvent();
                Instant start = event.getStartTime();
                Instant end = event.getEndTime();
                first = first == null || start.isBefore(first) ? start : first;
                last = last == null || end.isAfter(last) ? end : last;
            }
        }
        if (first == null || last == null) {
            throw new IllegalArgumentException("recording contains no events: " + jfr);
        }
        return new RecordingBounds(first, last);
    }

    private static Instant activeStartFromLog(Path log, RecordingBounds bounds, ZoneId zone) throws IOException {
        LocalTime acceptedTime = null;
        LocalTime g10SampleTime = null;
        try (var lines = Files.lines(log)) {
            for (var iterator = lines.iterator(); iterator.hasNext(); ) {
                String line = iterator.next();
                boolean accepted = line.contains(ACCEPTED_MARKER);
                boolean g10Sample = g10SampleTime == null && line.contains(G10_SAMPLE_MARKER);
                if (!accepted && !g10Sample) {
                    continue;
                }
                Matcher matcher = LOG_TIME.matcher(line);
                if (!matcher.find()) {
                    throw new IllegalArgumentException("analysis boundary has no [HH:mm:ss] prefix: " + line);
                }
                LocalTime markerTime = LocalTime.parse(matcher.group(1), LOG_TIME_FORMAT);
                if (accepted) {
                    acceptedTime = markerTime;
                    break;
                }
                g10SampleTime = markerTime;
            }
        }
        LocalTime boundaryTime = acceptedTime != null ? acceptedTime : g10SampleTime;
        if (boundaryTime == null) {
            throw new IllegalArgumentException(
                    "neither accepted RT replacement nor G10 presentation sample is present in log: " + log
            );
        }

        LocalDate recordingDate = LocalDateTime.ofInstant(bounds.start(), zone).toLocalDate();
        Instant best = null;
        long bestDistanceNanos = Long.MAX_VALUE;
        for (long dayOffset = -1L; dayOffset <= 1L; dayOffset++) {
            Instant candidate = recordingDate.plusDays(dayOffset).atTime(boundaryTime).atZone(zone).toInstant();
            if (candidate.isBefore(bounds.start().minusSeconds(1L))
                    || candidate.isAfter(bounds.end().plusSeconds(1L))) {
                continue;
            }
            long distance = Math.abs(Duration.between(bounds.start(), candidate).toNanos());
            if (distance < bestDistanceNanos) {
                best = candidate;
                bestDistanceNanos = distance;
            }
        }
        if (best == null) {
            throw new IllegalArgumentException(
                    "analysis boundary does not fall inside recording: time=" + boundaryTime
                            + ", recording=" + bounds
                            + ", zone=" + zone
            );
        }
        return best;
    }

    private static Analysis analyze(Path jfr, Instant activeStart) throws IOException {
        PhaseStats before = new PhaseStats("pre-active");
        PhaseStats active = new PhaseStats("active");
        List<Instant> activeHumongousGcStarts = new ArrayList<>();
        List<VisibleStall> visibleStalls = new ArrayList<>();
        List<GcWindowEvent> activeGcEvents = new ArrayList<>();
        List<SlowFrameCandidate> slowFrameCandidates = new ArrayList<>();
        List<TimelineSpan> gcPauses = new ArrayList<>();
        List<TimelineSpan> fileWrites = new ArrayList<>();
        List<TimelineSpan> mainThreadBlocks = new ArrayList<>();
        List<SamplePoint> mainThreadSamples = new ArrayList<>();
        ProjectEventStats projectEvents = new ProjectEventStats();

        try (RecordingFile recording = new RecordingFile(jfr)) {
            while (recording.hasMoreEvents()) {
                RecordedEvent event = recording.readEvent();
                PhaseStats phase = event.getStartTime().isBefore(activeStart) ? before : active;
                String eventName = event.getEventType().getName();
                if (eventName.startsWith(PROJECT_EVENT_PREFIX)) {
                    projectEvents.record(event, !event.getStartTime().isBefore(activeStart));
                } else if ("jdk.DataLoss".equals(eventName)) {
                    projectEvents.recordJfrDataLoss(event);
                }
                switch (eventName) {
                    case "jdk.ObjectAllocationSample" -> phase.recordAllocation(event);
                    case "jdk.ExecutionSample" -> {
                        phase.recordSample(event, "sampledThread", false);
                        recordMainThreadSample(event, "sampledThread", "execution", activeStart, mainThreadSamples);
                    }
                    case "jdk.NativeMethodSample" -> {
                        phase.recordSample(event, "sampledThread", true);
                        recordMainThreadSample(event, "sampledThread", "native", activeStart, mainThreadSamples);
                    }
                    case "jdk.GarbageCollection" -> {
                        phase.recordGc(event);
                        if (phase == active) {
                            activeGcEvents.add(new GcWindowEvent(
                                    event.getStartTime(),
                                    event.getDuration(),
                                    event.getString("cause")
                            ));
                        }
                        if (phase == active && "G1 Humongous Allocation".equals(event.getString("cause"))) {
                            activeHumongousGcStarts.add(event.getStartTime());
                        }
                    }
                    case "jdk.GCPhasePause" -> recordActiveSpan(
                            event,
                            activeStart,
                            "gcPause",
                            "stop-the-world",
                            gcPauses
                    );
                    case "jdk.FileWrite" -> recordActiveSpan(
                            event,
                            activeStart,
                            "fileWrite",
                            event.getString("path"),
                            fileWrites
                    );
                    case "jdk.JavaMonitorEnter", "jdk.JavaMonitorWait", "jdk.ThreadPark" -> {
                        if ("main".equals(threadName(event.getThread("eventThread")))) {
                            recordActiveSpan(
                                    event,
                                    activeStart,
                                    eventName,
                                    leafFrame(event.getStackTrace()),
                                    mainThreadBlocks
                            );
                        }
                    }
                    case "top.ceroxe.mcvulkanrt.SlowFrameCandidate" -> {
                        if (!event.getStartTime().isBefore(activeStart)) {
                            slowFrameCandidates.add(SlowFrameCandidate.from(event));
                        }
                    }
                    case "top.ceroxe.mcvulkanrt.VisibleStall" -> visibleStalls.add(VisibleStall.from(event));
                    default -> {
                    }
                }
            }
        }

        Map<String, WeightedCount> humongousPrecursors = new HashMap<>();
        if (!activeHumongousGcStarts.isEmpty()) {
            try (RecordingFile recording = new RecordingFile(jfr)) {
                while (recording.hasMoreEvents()) {
                    RecordedEvent event = recording.readEvent();
                    if (!"jdk.ObjectAllocationSample".equals(event.getEventType().getName())
                            || event.getStartTime().isBefore(activeStart)
                            || !precedesAny(event.getStartTime(), activeHumongousGcStarts, HUMONGOUS_LOOKBACK)) {
                        continue;
                    }
                    String key = className(event.getClass("objectClass"))
                            + " @ " + stackSignature(event.getStackTrace())
                            + " thread=" + threadName(event.getThread("eventThread"));
                    humongousPrecursors.computeIfAbsent(key, ignored -> new WeightedCount())
                            .add(event.getLong("weight"));
                }
            }
        }
        return new Analysis(
                before,
                active,
                humongousPrecursors,
                activeHumongousGcStarts.size(),
                visibleStalls,
                activeGcEvents,
                slowFrameCandidates,
                gcPauses,
                fileWrites,
                mainThreadBlocks,
                mainThreadSamples,
                projectEvents
        );
    }

    private static void recordMainThreadSample(
            RecordedEvent event,
            String threadField,
            String kind,
            Instant activeStart,
            List<SamplePoint> destination
    ) {
        if (event.getStartTime().isBefore(activeStart)
                || !"main".equals(threadName(event.getThread(threadField)))) {
            return;
        }
        destination.add(new SamplePoint(
                event.getStartTime(),
                kind,
                leafFrame(event.getStackTrace()),
                stackSignature(event.getStackTrace())
        ));
    }

    private static void recordActiveSpan(
            RecordedEvent event,
            Instant activeStart,
            String kind,
            String detail,
            List<TimelineSpan> destination
    ) {
        Instant end = event.getEndTime();
        if (end.isBefore(activeStart)) {
            return;
        }
        destination.add(new TimelineSpan(
                event.getStartTime(),
                end,
                kind,
                detail == null ? "unknown" : detail,
                threadName(event.getThread("eventThread"))
        ));
    }

    private static boolean precedesAny(Instant sample, List<Instant> gcStarts, Duration lookback) {
        for (Instant gcStart : gcStarts) {
            if (!sample.isAfter(gcStart) && !sample.isBefore(gcStart.minus(lookback))) {
                return true;
            }
        }
        return false;
    }

    private static void printReport(
            Arguments args,
            RecordingBounds bounds,
            Instant activeStart,
            Analysis analysis
    ) {
        System.out.println("smokeJfrAnalysis{version=1"
                + ", jfr=" + args.jfr()
                + ", recordingStart=" + bounds.start()
                + ", recordingEnd=" + bounds.end()
                + ", activeStart=" + activeStart
                + ", zone=" + args.zone()
                + "}");
        analysis.before().print(args.top());
        analysis.active().print(args.top());
        analysis.projectEvents().print();

        System.out.println("activeHumongousGc{events=" + analysis.activeHumongousGcCount()
                + ", allocationLookbackMs=" + HUMONGOUS_LOOKBACK.toMillis() + "}");
        printWeighted("activeHumongousPrecursors", analysis.humongousPrecursors(), args.top());
        printSlowFrameCandidates(analysis, args.top());
        System.out.println("activeVisibleStalls{count=" + analysis.visibleStalls().size() + "}");
        for (VisibleStall stall : analysis.visibleStalls()) {
            long nearbyGcEvents = analysis.activeGcEvents().stream()
                    .filter(gc -> !gc.time().isBefore(stall.time().minusMillis(50))
                            && !gc.time().isAfter(stall.time().plusMillis(50)))
                    .count();
            long nearbyGcPauseNanos = analysis.activeGcEvents().stream()
                    .filter(gc -> !gc.time().isBefore(stall.time().minusMillis(50))
                            && !gc.time().isAfter(stall.time().plusMillis(50)))
                    .mapToLong(gc -> gc.duration().toNanos())
                    .sum();
            System.out.println("  " + stall.asLogFragment()
                    + ", nearbyGcEvents=" + nearbyGcEvents
                    + ", nearbyGcPauseMs=" + nanosToMillis(nearbyGcPauseNanos));
        }
    }

    private static void printSlowFrameCandidates(Analysis analysis, int top) {
        System.out.println("activeSlowFrameCandidates{count=" + analysis.slowFrameCandidates().size() + "}");
        analysis.slowFrameCandidates().stream()
                .sorted(Comparator.comparingLong(SlowFrameCandidate::intervalNanos).reversed())
                .limit(top)
                .forEach(candidate -> {
                    Instant intervalEnd = candidate.time().minusNanos(candidate.boundaryCommitDelayNanos());
                    Instant intervalStart = intervalEnd.minusNanos(candidate.intervalNanos());
                    OverlapSummary gc = overlapSummary(intervalStart, intervalEnd, analysis.gcPauses(), false);
                    OverlapSummary writes = overlapSummary(intervalStart, intervalEnd, analysis.fileWrites(), false);
                    OverlapSummary mainWrites = overlapSummary(intervalStart, intervalEnd, analysis.fileWrites(), true);
                    OverlapSummary blocks = overlapSummary(intervalStart, intervalEnd, analysis.mainThreadBlocks(), true);
                    Map<String, Long> samples = new HashMap<>();
                    analysis.mainThreadSamples().stream()
                            .filter(sample -> !sample.time().isBefore(intervalStart)
                                    && !sample.time().isAfter(intervalEnd))
                            .forEach(sample -> samples.merge(
                                    sample.kind() + ":" + sample.leaf() + " stack=" + sample.stack(),
                                    1L,
                                    Long::sum
                            ));
                    String sampleSummary = samples.entrySet().stream()
                            .sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                                    .thenComparing(Map.Entry.comparingByKey()))
                            .limit(3L)
                            .map(entry -> entry.getValue() + "x " + entry.getKey())
                            .reduce((left, right) -> left + " | " + right)
                            .orElse("none");
                    System.out.println("  slowFrame{time=" + candidate.time()
                            + ", frame=" + candidate.previousFrameSequence()
                            + ", intervalUs=" + nanosToMicros(candidate.intervalNanos())
                            + ", anchorDelayUs=" + nanosToMicros(candidate.boundaryCommitDelayNanos())
                            + ", bodyUs=" + nanosToMicros(candidate.previousFrameTotalNanos())
                            + ", cpuUs=" + optionalMicros(candidate.previousFrameThreadCpuNanos())
                            + ", offCpuUs=" + optionalMicros(candidate.previousFrameOffCpuNanos())
                            + ", outsideUs=" + nanosToMicros(candidate.outsideFrameNanos())
                            + ", dominant=" + candidate.dominantStage()
                            + ", gc=" + gc.asLogFragment()
                            + ", fileWrites=" + writes.asLogFragment()
                            + ", mainFileWrites=" + mainWrites.asLogFragment()
                            + ", mainBlocks=" + blocks.asLogFragment()
                            + ", mainSamples=" + sampleSummary
                            + "}");
                });
    }

    private static OverlapSummary overlapSummary(
            Instant windowStart,
            Instant windowEnd,
            List<TimelineSpan> spans,
            boolean mainThreadOnly
    ) {
        List<TimeRange> overlaps = spans.stream()
                .filter(span -> !mainThreadOnly || "main".equals(span.thread()))
                .map(span -> span.intersection(windowStart, windowEnd))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(TimeRange::start))
                .toList();
        if (overlaps.isEmpty()) {
            return new OverlapSummary(0L, 0L);
        }
        long count = overlaps.size();
        long nanos = 0L;
        Instant mergedStart = overlaps.get(0).start();
        Instant mergedEnd = overlaps.get(0).end();
        for (int index = 1; index < overlaps.size(); index++) {
            TimeRange next = overlaps.get(index);
            if (!next.start().isAfter(mergedEnd)) {
                if (next.end().isAfter(mergedEnd)) {
                    mergedEnd = next.end();
                }
                continue;
            }
            nanos += Duration.between(mergedStart, mergedEnd).toNanos();
            mergedStart = next.start();
            mergedEnd = next.end();
        }
        nanos += Duration.between(mergedStart, mergedEnd).toNanos();
        return new OverlapSummary(count, nanos);
    }

    private static String className(RecordedClass type) {
        return type == null ? "<unknown-class>" : type.getName();
    }

    private static String leafFrame(RecordedStackTrace trace) {
        if (trace == null || trace.getFrames().isEmpty()) {
            return "<no-stack>";
        }
        return frameName(trace.getFrames().get(0));
    }

    private static String stackSignature(RecordedStackTrace trace) {
        if (trace == null || trace.getFrames().isEmpty()) {
            return "<no-stack>";
        }
        StringBuilder result = new StringBuilder();
        int limit = Math.min(STACK_FRAMES, trace.getFrames().size());
        for (int index = 0; index < limit; index++) {
            if (index > 0) {
                result.append(" <- ");
            }
            result.append(frameName(trace.getFrames().get(index)));
        }
        if (trace.isTruncated()) {
            result.append(" <- <truncated>");
        }
        return result.toString();
    }

    private static String frameName(RecordedFrame frame) {
        RecordedMethod method = frame.getMethod();
        if (method == null) {
            return "<unknown-frame>";
        }
        String type = method.getType() == null ? "<unknown-type>" : method.getType().getName();
        int line = frame.getLineNumber();
        return type + "." + method.getName() + (line > 0 ? ":" + line : "");
    }

    private static String threadName(RecordedThread thread) {
        if (thread == null) {
            return "<unknown-thread>";
        }
        String javaName = thread.getJavaName();
        return javaName == null || javaName.isBlank() ? thread.getOSName() : javaName;
    }

    private static void printCounts(String title, Map<String, Long> values, int top) {
        System.out.println(title + "{");
        values.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(top)
                .forEach(entry -> System.out.println("  count=" + entry.getValue() + " " + entry.getKey()));
        System.out.println("}");
    }

    private static void printWeighted(String title, Map<String, WeightedCount> values, int top) {
        System.out.println(title + "{");
        values.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, WeightedCount>>comparingLong(
                                entry -> entry.getValue().weightBytes())
                        .reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(top)
                .forEach(entry -> System.out.println("  weightBytes=" + entry.getValue().weightBytes()
                        + " samples=" + entry.getValue().samples()
                        + " " + entry.getKey()));
        System.out.println("}");
    }

    private static final class PhaseStats {
        private final String name;
        private final Map<String, WeightedCount> allocationClasses = new HashMap<>();
        private final Map<String, WeightedCount> allocationSites = new HashMap<>();
        private final Map<String, WeightedCount> allocationStacks = new HashMap<>();
        private final Map<String, Long> executionLeaves = new HashMap<>();
        private final Map<String, Long> executionStacks = new HashMap<>();
        private final Map<String, Long> nativeLeaves = new HashMap<>();
        private final Map<String, Long> nativeStacks = new HashMap<>();
        private final Map<String, Long> targetStacks = new LinkedHashMap<>();
        private final Map<String, GcStats> gcCauses = new HashMap<>();
        private long allocationSamples;
        private long allocationWeightBytes;
        private long executionSamples;
        private long nativeSamples;
        private long gcEvents;
        private long gcPauseNanos;
        private long gcLongestPauseNanos;

        private PhaseStats(String name) {
            this.name = name;
        }

        private void recordAllocation(RecordedEvent event) {
            long weight = event.getLong("weight");
            String type = className(event.getClass("objectClass"));
            String thread = threadName(event.getThread("eventThread"));
            String leaf = leafFrame(event.getStackTrace());
            allocationSamples++;
            allocationWeightBytes += weight;
            allocationClasses.computeIfAbsent(type, ignored -> new WeightedCount()).add(weight);
            allocationSites.computeIfAbsent(type + " @ " + leaf + " thread=" + thread, ignored -> new WeightedCount())
                    .add(weight);
            allocationStacks.computeIfAbsent(
                            type + " @ " + stackSignature(event.getStackTrace()) + " thread=" + thread,
                            ignored -> new WeightedCount())
                    .add(weight);
            recordTargets(event.getStackTrace(), thread, "allocation", targetStacks);
        }

        private void recordSample(RecordedEvent event, String threadField, boolean nativeSample) {
            String thread = threadName(event.getThread(threadField));
            RecordedStackTrace trace = event.getStackTrace();
            String leaf = leafFrame(trace) + " thread=" + thread;
            String stack = stackSignature(trace) + " thread=" + thread;
            if (nativeSample) {
                nativeSamples++;
                nativeLeaves.merge(leaf, 1L, Long::sum);
                nativeStacks.merge(stack, 1L, Long::sum);
            } else {
                executionSamples++;
                executionLeaves.merge(leaf, 1L, Long::sum);
                executionStacks.merge(stack, 1L, Long::sum);
            }
            recordTargets(trace, thread, nativeSample ? "native" : "execution", targetStacks);
        }

        private void recordGc(RecordedEvent event) {
            long pauses = event.getDuration("sumOfPauses").toNanos();
            long longest = event.getDuration("longestPause").toNanos();
            String cause = event.getString("cause");
            gcEvents++;
            gcPauseNanos += pauses;
            gcLongestPauseNanos = Math.max(gcLongestPauseNanos, longest);
            gcCauses.computeIfAbsent(cause, ignored -> new GcStats()).add(pauses, longest);
        }

        private void print(int top) {
            System.out.println("phase{" + name
                    + ", allocationSamples=" + allocationSamples
                    + ", allocationWeightBytes=" + allocationWeightBytes
                    + ", executionSamples=" + executionSamples
                    + ", nativeSamples=" + nativeSamples
                    + ", gcEvents=" + gcEvents
                    + ", gcPauseMs=" + nanosToMillis(gcPauseNanos)
                    + ", gcLongestPauseMs=" + nanosToMillis(gcLongestPauseNanos)
                    + "}");
            printGc(name + "GcCauses", gcCauses);
            printWeighted(name + "AllocationClasses", allocationClasses, top);
            printWeighted(name + "AllocationSites", allocationSites, top);
            printWeighted(name + "AllocationStacks", allocationStacks, top);
            printCounts(name + "ExecutionLeaves", executionLeaves, top);
            printCounts(name + "ExecutionStacks", executionStacks, top);
            printCounts(name + "NativeLeaves", nativeLeaves, top);
            printCounts(name + "NativeStacks", nativeStacks, top);
            printCounts(name + "TargetStacks", targetStacks, Math.max(top, TARGET_SYMBOLS.size()));
        }
    }

    private static void recordTargets(
            RecordedStackTrace trace,
            String thread,
            String eventKind,
            Map<String, Long> targetStacks
    ) {
        String stack = stackSignature(trace);
        for (String symbol : TARGET_SYMBOLS) {
            if (stack.contains(symbol)) {
                targetStacks.merge(symbol + " event=" + eventKind + " thread=" + thread + " stack=" + stack,
                        1L,
                        Long::sum);
            }
        }
    }

    private static void printGc(String title, Map<String, GcStats> values) {
        System.out.println(title + "{");
        values.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, GcStats>>comparingLong(entry -> entry.getValue().pauseNanos())
                        .reversed()
                        .thenComparing(Map.Entry::getKey))
                .forEach(entry -> System.out.println("  cause=" + entry.getKey()
                        + " events=" + entry.getValue().events()
                        + " pauseMs=" + nanosToMillis(entry.getValue().pauseNanos())
                        + " longestMs=" + nanosToMillis(entry.getValue().longestPauseNanos())));
        System.out.println("}");
    }

    private static String nanosToMillis(long nanos) {
        return String.format(Locale.ROOT, "%.3f", nanos / 1_000_000.0D);
    }

    private static long nanosToMicros(long nanos) {
        return nanos / 1_000L;
    }

    private static String optionalMicros(long nanos) {
        return nanos < 0L || nanos == 0L ? "unavailable" : Long.toString(nanosToMicros(nanos));
    }

    private static final class WeightedCount {
        private long samples;
        private long weightBytes;

        private void add(long weight) {
            samples++;
            weightBytes += weight;
        }

        private long samples() {
            return samples;
        }

        private long weightBytes() {
            return weightBytes;
        }
    }

    private static final class GcStats {
        private long events;
        private long pauseNanos;
        private long longestPauseNanos;

        private void add(long pauses, long longest) {
            events++;
            pauseNanos += pauses;
            longestPauseNanos = Math.max(longestPauseNanos, longest);
        }

        private long events() {
            return events;
        }

        private long pauseNanos() {
            return pauseNanos;
        }

        private long longestPauseNanos() {
            return longestPauseNanos;
        }
    }

    private record Analysis(
            PhaseStats before,
            PhaseStats active,
            Map<String, WeightedCount> humongousPrecursors,
            int activeHumongousGcCount,
            List<VisibleStall> visibleStalls,
            List<GcWindowEvent> activeGcEvents,
            List<SlowFrameCandidate> slowFrameCandidates,
            List<TimelineSpan> gcPauses,
            List<TimelineSpan> fileWrites,
            List<TimelineSpan> mainThreadBlocks,
            List<SamplePoint> mainThreadSamples,
            ProjectEventStats projectEvents
    ) {
        private Analysis {
            visibleStalls = List.copyOf(visibleStalls);
            activeGcEvents = List.copyOf(activeGcEvents);
            slowFrameCandidates = List.copyOf(slowFrameCandidates);
            gcPauses = List.copyOf(gcPauses);
            fileWrites = List.copyOf(fileWrites);
            mainThreadBlocks = List.copyOf(mainThreadBlocks);
            mainThreadSamples = List.copyOf(mainThreadSamples);
        }
    }

    /**
     * Keeps custom-event evidence in the primary smoke report. A count alone
     * is insufficient: ingress sequence gaps and explicit capture-cap reports
     * distinguish missing evidence from a legitimately quiet scene.
     */
    private static final class ProjectEventStats {
        private final Map<String, EventCount> eventCounts = new LinkedHashMap<>();
        private final Map<Long, SequenceStats> ingressSequencesBySession = new HashMap<>();
        private long mesherEvents;
        private long longestMesherNanos;
        private long mesherCaptureLossLowerBound;
        private final SequenceStats frameTransactionSequences = new SequenceStats();
        private final java.util.Set<Long> acceptedTransactionTraceIds = new java.util.HashSet<>();
        private final java.util.Set<Long> publicationTransactionTraceIds = new java.util.HashSet<>();
        private long acceptedFrameTransactions;
        private long rejectedFrameTransactions;
        private long jfrDataLossBytes;
        private String latestG7;
        private String latestG8;
        private String latestG11Environment;
        private String latestG11ActorState;
        private String latestG11TransientState;

        private void record(RecordedEvent event, boolean active) {
            eventCounts.computeIfAbsent(event.getEventType().getName(), ignored -> new EventCount()).record(active);
            String eventName = event.getEventType().getName();
            if (SCENE_INGRESS_EVENT.equals(eventName)) {
                long sessionId = event.getLong("sessionId");
                long sequence = event.getLong("ingressSequence");
                ingressSequencesBySession.computeIfAbsent(sessionId, ignored -> new SequenceStats()).record(sequence);
            } else if (SECTION_MESHER_EVENT.equals(eventName)) {
                mesherEvents++;
                longestMesherNanos = Math.max(longestMesherNanos, event.getLong("totalNanos"));
            } else if (SECTION_MESHER_LOSS_EVENT.equals(eventName)) {
                mesherCaptureLossLowerBound = Math.max(
                        mesherCaptureLossLowerBound,
                        event.getLong("droppedEventsLowerBound")
                );
            } else if (FRAME_TRANSACTION_EVENT.equals(eventName)) {
                frameTransactionSequences.record(event.getLong("traceId"));
                if (event.getBoolean("accepted")) {
                    acceptedFrameTransactions++;
                    acceptedTransactionTraceIds.add(event.getLong("traceId"));
                } else {
                    rejectedFrameTransactions++;
                }
            } else if (SCENE_PUBLICATION_EVENT.equals(eventName)) {
                long traceId = event.getLong("frameTransactionTraceId");
                if (traceId > 0L) {
                    publicationTransactionTraceIds.add(traceId);
                }
            } else if (G7_ASSET_PIPELINE_EVENT.equals(eventName)) {
                latestG7 = formatG7(event, active);
            } else if (G8_SCENE_PIPELINE_EVENT.equals(eventName)) {
                latestG8 = formatG8(event, active);
            } else if (G11_FRAME_ENVIRONMENT_EVENT.equals(eventName)) {
                latestG11Environment = formatG11Environment(event, active);
            } else if (G11_ACTOR_STATE_EVENT.equals(eventName)) {
                latestG11ActorState = formatG11ActorState(event, active);
            } else if (G11_TRANSIENT_STATE_EVENT.equals(eventName)) {
                latestG11TransientState = formatG11TransientState(event, active);
            }
        }

        private void recordJfrDataLoss(RecordedEvent event) {
            jfrDataLossBytes += event.getLong("amount");
        }

        private void print() {
            System.out.println("projectJfrEvents{types=" + eventCounts.size()
                    + ", ingressSequenceGaps=" + ingressSequenceGaps()
                    + ", sectionMesherEvents=" + mesherEvents
                    + ", longestSectionMesherMs=" + nanosToMillis(longestMesherNanos)
                    + ", sectionMesherCaptureLossLowerBound=" + mesherCaptureLossLowerBound
                    + ", frameTransactionSequenceGaps=" + frameTransactionSequences.missing()
                    + ", acceptedFrameTransactions=" + acceptedFrameTransactions
                    + ", rejectedFrameTransactions=" + rejectedFrameTransactions
                    + ", acceptedTransactionPublicationLinks=" + linkedTransactionCount()
                    + ", acceptedTransactionsWithoutPublicationLink=" + unlinkedAcceptedTransactionCount()
                    + ", jfrDataLossBytes=" + jfrDataLossBytes
                    + "}");
            eventCounts.forEach((name, count) -> System.out.println("  " + name
                    + "{total=" + count.total + ", active=" + count.active + "}"));
            System.out.println(latestG7 == null
                    ? "g7AssetPipeline{present=false}"
                    : latestG7);
            System.out.println(latestG8 == null
                    ? "g8ScenePipeline{present=false}"
                    : latestG8);
            System.out.println(latestG11Environment == null
                    ? "g11FrameEnvironment{present=false}"
                    : latestG11Environment);
            System.out.println(latestG11ActorState == null
                    ? "g11ActorState{present=false}"
                    : latestG11ActorState);
            System.out.println(latestG11TransientState == null
                    ? "g11TransientState{present=false}"
                    : latestG11TransientState);
        }

        private long ingressSequenceGaps() {
            return ingressSequencesBySession.values().stream().mapToLong(SequenceStats::missing).sum();
        }

        private long linkedTransactionCount() {
            return acceptedTransactionTraceIds.stream().filter(publicationTransactionTraceIds::contains).count();
        }

        private long unlinkedAcceptedTransactionCount() {
            return acceptedTransactionTraceIds.size() - linkedTransactionCount();
        }

        private static String formatG7(RecordedEvent event, boolean active) {
            return "g7AssetPipeline{present=true, active=" + active
                    + ", phase=" + event.getString("phase")
                    + ", preflightAttempts=" + event.getLong("preflightAttempts")
                    + ", preflightAwaitingAuthority=" + event.getLong("preflightAwaitingAuthority")
                    + ", empty=" + event.getLong("emptySections") + "/"
                    + event.getLong("emptyLocalNoOps") + "/" + event.getLong("emptyRemovalCaptures")
                    + ", captureAttempts=" + event.getLong("captureAttempts")
                    + ", submitted=" + event.getLong("submitted")
                    + ", backpressure=" + event.getLong("submissionBackpressure") + "/"
                    + event.getLong("completionBackpressure")
                    + ", compiler=" + event.getLong("compilerStarted") + "/"
                    + event.getLong("compilerBuilt") + "/" + event.getLong("compilerEmpty")
                    + ", queueDebt=" + event.getLong("readyDebt") + "/"
                    + event.getLong("deferredDebt") + "/" + event.getLong("blockedDebt")
                    + ", compilerDebt=" + event.getLong("compilerPending") + "/"
                    + event.getLong("compilerBuilding") + "/" + event.getLong("compilerCompleted")
                    + ", resultDebt=" + event.getLong("activeResultLeases") + "/"
                    + event.getLong("reservedResultBytes")
                    + ", residency=" + event.getInt("residentMeshes") + "/"
                    + event.getInt("maximumResidentMeshes") + "/"
                    + event.getLong("retainedMeshBytes") + "/"
                    + event.getLong("maximumRetainedMeshBytes")
                    + ", residencyEvictions=" + event.getLong("evictionRequests") + "/"
                    + event.getLong("evictionCompletions") + "/"
                    + event.getLong("distanceSwaps")
                    + ", residencyCancelled="
                    + event.getLong("evictionsCancelledByReset") + "/"
                    + event.getLong("heldCandidatesCancelledByReset") + "/"
                    + event.getLong("evictionsDiscardedOnClose") + "/"
                    + event.getLong("heldCandidatesDiscardedOnClose")
                    + ", residencyAdmission=" + event.getLong("deferredCandidates") + "/"
                    + event.getLong("heldCandidateAdmissions") + "/"
                    + event.getInt("generalVacancyPermits") + "/"
                    + event.getInt("heldVacancyPermits") + "/"
                    + event.getInt("pendingEvictions") + "/"
                    + event.getInt("heldCandidateDebt")
                    + ", residencyState=" + event.getBoolean("cameraReady") + "/"
                    + event.getBoolean("saturated") + "/"
                    + event.getBoolean("evictionPending") + "/"
                    + event.getBoolean("candidateHeld") + "/"
                    + event.getBoolean("residencyGateFailed")
                    + ", traceOverwritten=" + event.getLong("admissionTraceOverwritten") + "/"
                    + event.getLong("buildTraceOverwritten")
                    + ", gateFailed=" + event.getBoolean("gateFailed") + "}";
        }

        private static String formatG8(RecordedEvent event, boolean active) {
            return "g8ScenePipeline{present=true, active=" + active
                    + ", phase=" + event.getString("phase")
                    + ", acceptedRevision=" + event.getLong("acceptedRevision")
                    + ", sectionClosureGeneration="
                    + event.getLong("acceptedSectionResourceClosureGeneration")
                    + ", transactions=" + event.getLong("transactionsBuilt") + "/"
                    + event.getLong("transactionsAdmitted") + "/"
                    + event.getLong("transactionsAccepted")
                    + ", admissionBackpressure=" + event.getLong("admissionBackpressure")
                    + ", retry=" + event.getLong("retryDeferredTicks") + "/"
                    + event.getLong("currentRetryBackoffNanos") + "/"
                    + event.getLong("maximumRetryBackoffNanos")
                    + ", applyFailures=" + event.getLong("applyFailures")
                    + ", ownershipDebt=" + event.getLong("pendingResults") + "/"
                    + event.getLong("pendingRetirements") + "/" + event.getLong("openResultLeases")
                    + ", results=" + event.getLong("resultsAccepted") + "/"
                    + event.getLong("resultsReleased")
                    + ", upserts=" + event.getLong("upsertedTextures") + "/"
                    + event.getLong("upsertedMaterials") + "/" + event.getLong("upsertedMeshes")
                    + "/" + event.getLong("upsertedInstances")
                    + ", removals=" + event.getLong("removedMeshes") + "/"
                    + event.getLong("removedInstances")
                    + ", sectionMeshResidency=" + event.getInt("residentSectionMeshes") + "/"
                    + event.getInt("maximumResidentSectionMeshes") + "/"
                    + event.getLong("retainedSectionMeshBytes") + "/"
                    + event.getLong("maximumRetainedSectionMeshBytes")
                    + ", residencyLifecycle=" + event.getLong("residentMeshUpserts") + "/"
                    + event.getLong("residentMeshReplacements") + "/"
                    + event.getLong("residentMeshRemovals") + "/"
                    + event.getLong("residentMeshRemovalMisses") + "/"
                    + event.getLong("residentMeshResets")
                    + ", apply=" + event.getLong("applyP95Nanos") + "/"
                    + event.getLong("applyMaximumNanos") + "/"
                    + event.getLong("applySecondMaximumNanos")
                    + ", queueObservationWallMax=" + event.getLong("applyQueueMaximumNanos") + "/"
                    + event.getLong("applyObservationMaximumNanos") + "/"
                    + event.getLong("applyWallMaximumNanos")
                    + ", lastFailure=" + event.getString("lastFailureCode") + "/"
                    + event.getString("lastFailureType") + "/"
                    + event.getString("lastFailureDetail")
                    + ", inFlight=" + event.getBoolean("inFlight")
                    + ", gateFailed=" + event.getBoolean("gateFailed") + "}";
        }

        private static String formatG11Environment(RecordedEvent event, boolean active) {
            return "g11FrameEnvironment{present=true, active=" + active
                    + ", phase=" + event.getString("phase")
                    + ", captures=" + event.getLong("captureAttempts")
                    + ", published=" + event.getLong("framesPublished")
                    + ", skips=" + event.getLong("transitionPendingSkips") + "/"
                    + event.getLong("inactiveLevelSkips") + "/"
                    + event.getLong("staleCommitSkips")
                    + ", rejected=" + event.getLong("invalidCaptures") + "/"
                    + event.getLong("incompleteCaptures") + "/"
                    + event.getLong("duplicateComponents") + "/"
                    + event.getLong("wrongThreadCaptures") + "/"
                    + event.getLong("reentrantCaptures") + "/"
                    + event.getLong("abortedCaptures")
                    + ", snapshotRetries=" + event.getLong("snapshotRetries")
                    + ", transition=" + event.getLong("observedTransitionToken") + "/"
                    + event.getLong("appliedTransitionToken")
                    + ", levelEpoch=" + event.getLong("levelEpoch")
                    + ", levelActive=" + event.getBoolean("levelActive")
                    + ", revision=" + event.getLong("publishedRevision")
                    + ", componentMask=0x"
                    + Integer.toUnsignedString(event.getInt("latestComponentMask"), 16)
                    + ", captureOpen=" + event.getBoolean("captureOpen")
                    + ", closed=" + event.getBoolean("closed")
                    + ", failure=" + event.getString("firstFailureCode") + "/"
                    + event.getString("firstFailureType")
                    + ", gateFailed=" + event.getBoolean("gateFailed") + "}";
        }

        private static String formatG11ActorState(RecordedEvent event, boolean active) {
            return "g11ActorState{present=true, active=" + active
                    + ", phase=" + event.getString("phase")
                    + ", frames=" + event.getLong("framesStarted") + "/"
                    + event.getLong("framesPublished")
                    + ", updates=" + event.getLong("entityTickUpdates") + "/"
                    + event.getLong("entityVisibleUpdates") + "/"
                    + event.getLong("blockEntityVisibleUpdates")
                    + ", membership=" + event.getLong("membershipActivations") + "/"
                    + event.getLong("membershipRetirements") + "/"
                    + event.getLong("membershipPendingSkips") + "/"
                    + event.getLong("staleGenerationSkips")
                    + ", records=" + event.getInt("activeEntityRecords") + "/"
                    + event.getInt("activeBlockEntityRecords")
                    + ", visible=" + event.getInt("visibleEntitiesThisFrame") + "/"
                    + event.getInt("visibleBlockEntitiesThisFrame")
                    + ", rejected=" + event.getLong("invalidInputs") + "/"
                    + event.getLong("wrongThreadAccesses") + "/"
                    + event.getLong("reentrantFrames") + "/"
                    + event.getLong("abortedFrames")
                    + ", transition=" + event.getLong("observedTransitionToken") + "/"
                    + event.getLong("appliedTransitionToken")
                    + ", levelEpoch=" + event.getLong("levelEpoch")
                    + ", frameSequence=" + event.getLong("frameSequence")
                    + ", stateRevision=" + event.getLong("stateRevision")
                    + ", frameOpen=" + event.getBoolean("frameOpen")
                    + ", closed=" + event.getBoolean("closed")
                    + ", failure=" + event.getString("firstFailureCode") + "/"
                    + event.getString("firstFailureType")
                    + ", gateFailed=" + event.getBoolean("gateFailed") + "}";
        }

        private static String formatG11TransientState(RecordedEvent event, boolean active) {
            return "g11TransientState{present=true, active=" + active
                    + ", phase=" + event.getString("phase")
                    + ", frames=" + event.getLong("framesStarted") + "/"
                    + event.getLong("framesPublished") + "/"
                    + event.getLong("framesAborted")
                    + ", skips=" + event.getLong("transitionPendingSkips") + "/"
                    + event.getLong("inactiveLevelSkips")
                    + ", recorded=" + event.getLong("totalRecorded")
                    + ", overflow=" + event.getLong("totalOverflow")
                    + ", observedKindMask=0x"
                    + Long.toUnsignedString(event.getLong("observedKindMask"), 16)
                    + ", wrongThread=" + event.getLong("wrongThreadAccesses")
                    + ", levelEpoch=" + event.getLong("levelEpoch")
                    + ", frameSequence=" + event.getLong("frameSequence")
                    + ", frameOpen=" + event.getBoolean("frameOpen")
                    + ", closed=" + event.getBoolean("closed")
                    + ", failure=" + event.getString("firstFailureCode") + "/"
                    + event.getString("firstFailureSite")
                    + ", gateFailed=" + event.getBoolean("gateFailed") + "}";
        }
    }

    private static final class EventCount {
        private long total;
        private long active;

        private void record(boolean inActiveWindow) {
            total++;
            if (inActiveWindow) {
                active++;
            }
        }
    }

    /** Recording files are time ordered, while producers can be concurrent. */
    private static final class SequenceStats {
        private long events;
        private long highestSequence;

        private void record(long sequence) {
            events++;
            highestSequence = Math.max(highestSequence, sequence);
        }

        private long missing() {
            return Math.max(0L, highestSequence - events);
        }
    }

    private record SlowFrameCandidate(
            Instant time,
            long intervalNanos,
            long boundaryCommitDelayNanos,
            long outsideFrameNanos,
            long previousFrameSequence,
            long previousFrameTotalNanos,
            long previousFrameThreadCpuNanos,
            long previousFrameOffCpuNanos,
            long gameExtractNanos,
            long executePendingTasksNanos,
            long gameRenderNanos,
            long gameLevelWorldNanos,
            long surfaceBlitNanos,
            long submitNanos,
            long surfacePresentNanos,
            long frameEndFlushNanos,
            long frameEndRtCoreNanos,
            long frameEndSmokeNanos
    ) {
        private static SlowFrameCandidate from(RecordedEvent event) {
            return new SlowFrameCandidate(
                    event.getStartTime(),
                    event.getLong("intervalNanos"),
                    event.getLong("boundaryCommitDelayNanos"),
                    event.getLong("outsideFrameNanos"),
                    event.getLong("previousFrameSequence"),
                    event.getLong("previousFrameTotalNanos"),
                    event.getLong("previousFrameThreadCpuNanos"),
                    event.getLong("previousFrameOffCpuNanos"),
                    event.getLong("gameExtractNanos"),
                    event.getLong("executePendingTasksNanos"),
                    event.getLong("gameRenderNanos"),
                    event.getLong("gameLevelWorldNanos"),
                    event.getLong("surfaceBlitNanos"),
                    event.getLong("submitNanos"),
                    event.getLong("surfacePresentNanos"),
                    event.getLong("frameEndFlushNanos"),
                    event.getLong("frameEndRtCoreNanos"),
                    event.getLong("frameEndSmokeNanos")
            );
        }

        private String dominantStage() {
            Map<String, Long> stages = Map.ofEntries(
                    Map.entry("gameExtract", gameExtractNanos),
                    Map.entry("executePendingTasks", executePendingTasksNanos),
                    Map.entry("gameRender", gameRenderNanos),
                    Map.entry("gameLevelWorld", gameLevelWorldNanos),
                    Map.entry("surfaceBlit", surfaceBlitNanos),
                    Map.entry("submit", submitNanos),
                    Map.entry("surfacePresent", surfacePresentNanos),
                    Map.entry("frameEndFlush", frameEndFlushNanos),
                    Map.entry("frameEndRtCore", frameEndRtCoreNanos),
                    Map.entry("frameEndSmoke", frameEndSmokeNanos)
            );
            Map.Entry<String, Long> dominant = stages.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .orElse(Map.entry("none", 0L));
            return dominant.getKey() + ":" + nanosToMicros(dominant.getValue()) + "us";
        }
    }

    private record TimelineSpan(Instant start, Instant end, String kind, String detail, String thread) {
        private TimelineSpan {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(end, "end");
            if (end.isBefore(start)) {
                throw new IllegalArgumentException("timeline span end precedes start");
            }
        }

        private TimeRange intersection(Instant windowStart, Instant windowEnd) {
            Instant overlapStart = start.isAfter(windowStart) ? start : windowStart;
            Instant overlapEnd = end.isBefore(windowEnd) ? end : windowEnd;
            return overlapEnd.isAfter(overlapStart) ? new TimeRange(overlapStart, overlapEnd) : null;
        }
    }

    private record TimeRange(Instant start, Instant end) {
    }

    private record OverlapSummary(long events, long nanos) {
        private String asLogFragment() {
            return events + "/" + nanosToMicros(nanos) + "us";
        }
    }

    private record SamplePoint(Instant time, String kind, String leaf, String stack) {
    }

    private record GcWindowEvent(Instant time, Duration duration, String cause) {
        private GcWindowEvent {
            Objects.requireNonNull(time, "time");
            Objects.requireNonNull(duration, "duration");
            cause = cause == null ? "unknown" : cause;
        }
    }

    private record VisibleStall(
            Instant time,
            long intervalMicros,
            long previousFrameMicros,
            long recoveryFrameMicros,
            long heapUsedBytes,
            String previousFrameStages,
            String recoveryFrameStages,
            String runtimeState,
            String presentationState
    ) {
        private static VisibleStall from(RecordedEvent event) {
            return new VisibleStall(
                    event.getStartTime(),
                    event.getLong("intervalMicros"),
                    event.getLong("previousFrameTotalMicros"),
                    event.getLong("recoveryFrameTotalMicros"),
                    event.getLong("heapUsedBytes"),
                    event.getString("previousFrameStages"),
                    event.getString("recoveryFrameStages"),
                    event.getString("runtimeState"),
                    event.getString("presentationState")
            );
        }

        private String asLogFragment() {
            return "visibleStall{time=" + time
                    + ", intervalMicros=" + intervalMicros
                    + ", previousFrameMicros=" + previousFrameMicros
                    + ", recoveryFrameMicros=" + recoveryFrameMicros
                    + ", heapUsedMiB=" + heapUsedBytes / (1024L * 1024L)
                    + ", previous=" + previousFrameStages
                    + ", recovery=" + recoveryFrameStages
                    + ", runtime=" + runtimeState
                    + ", presentation=" + presentationState
                    + "}";
        }
    }

    private record RecordingBounds(Instant start, Instant end) {
        private RecordingBounds {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(end, "end");
            if (end.isBefore(start)) {
                throw new IllegalArgumentException("recording end precedes start");
            }
        }
    }

    private record Arguments(Path jfr, Path log, Instant activeStart, ZoneId zone, int top) {
        private static Arguments parse(String[] arguments) {
            Map<String, String> values = new HashMap<>();
            for (int index = 0; index < arguments.length; index++) {
                String key = arguments[index];
                if (!key.startsWith("--") || index + 1 >= arguments.length) {
                    throw usage("expected --key value pairs, found: " + key);
                }
                values.put(key, arguments[++index]);
            }

            Path jfr = requiredPath(values, "--jfr");
            String activeValue = values.get("--active-start");
            Path log = values.containsKey("--log") ? Path.of(values.get("--log")) : null;
            if (activeValue == null && log == null) {
                throw usage("either --log or --active-start is required");
            }
            Instant activeStart = activeValue == null ? null : Instant.parse(activeValue);
            ZoneId zone = ZoneId.of(values.getOrDefault("--zone", ZoneId.systemDefault().getId()));
            int top = Integer.parseInt(values.getOrDefault("--top", "20"));
            if (top <= 0 || top > 200) {
                throw usage("--top must be within 1..200");
            }
            return new Arguments(jfr, log, activeStart, zone, top);
        }

        private static Path requiredPath(Map<String, String> values, String key) {
            String value = values.get(key);
            if (value == null || value.isBlank()) {
                throw usage(key + " is required");
            }
            Path path = Path.of(value);
            if (!Files.isRegularFile(path)) {
                throw usage(key + " is not a regular file: " + path);
            }
            return path;
        }

        private static IllegalArgumentException usage(String reason) {
            return new IllegalArgumentException(reason
                    + System.lineSeparator()
                    + "usage: java tools/AnalyzeSmokeJfr.java --jfr <recording.jfr> "
                    + "(--log <latest.log> | --active-start <ISO-8601 instant>) "
                    + "[--zone <zone>] [--top <1..200>]");
        }
    }
}
