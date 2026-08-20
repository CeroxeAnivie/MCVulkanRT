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
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Streams a smoke JFR without converting it to JSON or retaining full event payloads.
 *
 * <p>The active boundary is reverse-observed from the capture-first runtime: an RT-visible
 * frame is preferred, then an RT-accepted frame, semantic stream publication, and finally a
 * terminal capture aggregate. This makes profiler output independent of the production path
 * that was actually under test and avoids reviving old architecture-specific event contracts.</p>
 */
public final class AnalyzeSmokeJfr {
    private static final List<String> ACTIVE_MARKERS = List.of(
            "RendererAPI RT frame visible",
            "RendererAPI RT frame accepted",
            "semantic stream:",
            "terminal capture:"
    );
    private static final String PROJECT_EVENT_PREFIX = "top.ceroxe.mcvulkanrt.";
    private static final Pattern LOG_TIME = Pattern.compile("^\\[(\\d{2}:\\d{2}:\\d{2})]");
    private static final DateTimeFormatter LOG_TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final int STACK_FRAMES = 24;

    private AnalyzeSmokeJfr() {
    }

    public static void main(String[] arguments) throws Exception {
        Arguments args = Arguments.parse(arguments);
        RecordingBounds bounds = recordingBounds(args.jfr());
        Instant activeStart = args.activeStart() == null
                ? activeStartFromLog(args.log(), bounds, args.zone())
                : args.activeStart();
        Analysis analysis = analyze(args.jfr(), activeStart);
        printReport(args, bounds, activeStart, analysis);
    }

    private static RecordingBounds recordingBounds(Path jfr) throws IOException {
        Instant first = null;
        Instant last = null;
        try (RecordingFile recording = new RecordingFile(jfr)) {
            while (recording.hasMoreEvents()) {
                RecordedEvent event = recording.readEvent();
                first = first == null || event.getStartTime().isBefore(first) ? event.getStartTime() : first;
                last = last == null || event.getEndTime().isAfter(last) ? event.getEndTime() : last;
            }
        }
        if (first == null || last == null) {
            throw new IllegalArgumentException("recording contains no events: " + jfr);
        }
        return new RecordingBounds(first, last);
    }

    private static Instant activeStartFromLog(Path log, RecordingBounds bounds, ZoneId zone) throws IOException {
        LocalTime boundaryTime = null;
        try (var lines = Files.lines(log)) {
            for (var iterator = lines.iterator(); iterator.hasNext(); ) {
                String line = iterator.next();
                if (ACTIVE_MARKERS.stream().noneMatch(line::contains)) {
                    continue;
                }
                Matcher matcher = LOG_TIME.matcher(line);
                if (!matcher.find()) {
                    continue;
                }
                boundaryTime = LocalTime.parse(matcher.group(1), LOG_TIME_FORMAT);
                break;
            }
        }
        if (boundaryTime == null) {
            throw new IllegalArgumentException("no terminal capture, semantic, accepted, or visible RT boundary in log: " + log);
        }
        LocalDate recordingDate = LocalDateTime.ofInstant(bounds.start(), zone).toLocalDate();
        Instant closest = null;
        long closestDistance = Long.MAX_VALUE;
        for (long dayOffset = -1L; dayOffset <= 1L; dayOffset++) {
            Instant candidate = recordingDate.plusDays(dayOffset).atTime(boundaryTime).atZone(zone).toInstant();
            if (candidate.isBefore(bounds.start().minusSeconds(1L)) || candidate.isAfter(bounds.end().plusSeconds(1L))) {
                continue;
            }
            long distance = Math.abs(Duration.between(bounds.start(), candidate).toNanos());
            if (distance < closestDistance) {
                closest = candidate;
                closestDistance = distance;
            }
        }
        if (closest == null) {
            throw new IllegalArgumentException("derived active boundary falls outside recording: " + boundaryTime);
        }
        return closest;
    }

    private static Analysis analyze(Path jfr, Instant activeStart) throws IOException {
        PhaseStats before = new PhaseStats("pre-active");
        PhaseStats active = new PhaseStats("active");
        Map<String, ProjectEventCount> projectEvents = new LinkedHashMap<>();
        Map<String, Long> activeBlocks = new HashMap<>();
        Map<String, Long> activeFileWrites = new HashMap<>();
        long activeGcPauseNanos = 0L;
        long activeJfrDataLoss = 0L;
        try (RecordingFile recording = new RecordingFile(jfr)) {
            while (recording.hasMoreEvents()) {
                RecordedEvent event = recording.readEvent();
                boolean isActive = !event.getStartTime().isBefore(activeStart);
                PhaseStats phase = isActive ? active : before;
                String name = event.getEventType().getName();
                switch (name) {
                    case "jdk.ObjectAllocationSample" -> phase.recordAllocation(event);
                    case "jdk.ExecutionSample" -> phase.recordSample(event, "sampledThread", false);
                    case "jdk.NativeMethodSample" -> phase.recordSample(event, "sampledThread", true);
                    case "jdk.GarbageCollection" -> phase.recordGc(event);
                    case "jdk.GCPhasePause" -> {
                        if (isActive) activeGcPauseNanos += event.getDuration().toNanos();
                    }
                    case "jdk.JavaMonitorEnter", "jdk.JavaMonitorWait", "jdk.ThreadPark" -> {
                        if (isActive && "main".equals(threadName(event.getThread("eventThread")))) {
                            activeBlocks.merge(name + " @ " + leafFrame(event.getStackTrace()),
                                    event.getDuration().toNanos(), Long::sum);
                        }
                    }
                    case "jdk.FileWrite" -> {
                        if (isActive) activeFileWrites.merge(event.getString("path"), event.getDuration().toNanos(), Long::sum);
                    }
                    case "jdk.DataLoss" -> activeJfrDataLoss += event.getLong("amount");
                    default -> {
                    }
                }
                if (name.startsWith(PROJECT_EVENT_PREFIX)) {
                    projectEvents.computeIfAbsent(name, ignored -> new ProjectEventCount()).record(isActive);
                }
            }
        }
        return new Analysis(before, active, projectEvents, activeBlocks, activeFileWrites,
                activeGcPauseNanos, activeJfrDataLoss);
    }

    private static void printReport(Arguments args, RecordingBounds bounds, Instant activeStart, Analysis analysis) {
        System.out.println("smokeJfrAnalysis{version=2"
                + ", jfr=" + args.jfr()
                + ", recordingStart=" + bounds.start()
                + ", recordingEnd=" + bounds.end()
                + ", activeStart=" + activeStart
                + ", zone=" + args.zone() + "}");
        analysis.before().print(args.top());
        analysis.active().print(args.top());
        printDurationTotals("activeMainThreadBlocks", analysis.activeBlocks(), args.top());
        printDurationTotals("activeFileWrites", analysis.activeFileWrites(), args.top());
        System.out.println("activeGcPauseMs=" + nanosToMillis(analysis.activeGcPauseNanos()));
        System.out.println("jfrDataLossBytes=" + analysis.jfrDataLossBytes());
        System.out.println("projectJfrEvents{types=" + analysis.projectEvents().size() + "}");
        analysis.projectEvents().forEach((name, count) -> System.out.println("  " + name
                + "{total=" + count.total() + ",active=" + count.active() + "}"));
    }

    private static void printDurationTotals(String title, Map<String, Long> totals, int top) {
        System.out.println(title + "{");
        totals.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(top)
                .forEach(entry -> System.out.println("  durationMs=" + nanosToMillis(entry.getValue()) + " " + entry.getKey()));
        System.out.println("}");
    }

    private static final class PhaseStats {
        private final String name;
        private final Map<String, WeightedCount> allocationClasses = new HashMap<>();
        private final Map<String, WeightedCount> allocationStacks = new HashMap<>();
        private final Map<String, Long> executionStacks = new HashMap<>();
        private final Map<String, Long> nativeStacks = new HashMap<>();
        private final Map<String, GcStats> gcCauses = new HashMap<>();
        private long allocationSamples;
        private long allocationWeightBytes;
        private long executionSamples;
        private long nativeSamples;
        private long gcEvents;
        private long gcPauseNanos;

        private PhaseStats(String name) {
            this.name = name;
        }

        private void recordAllocation(RecordedEvent event) {
            long weight = event.getLong("weight");
            String type = className(event.getClass("objectClass"));
            allocationSamples++;
            allocationWeightBytes += weight;
            allocationClasses.computeIfAbsent(type, ignored -> new WeightedCount()).add(weight);
            allocationStacks.computeIfAbsent(type + " @ " + stackSignature(event.getStackTrace()),
                    ignored -> new WeightedCount()).add(weight);
        }

        private void recordSample(RecordedEvent event, String threadField, boolean nativeSample) {
            String stack = stackSignature(event.getStackTrace()) + " thread=" + threadName(event.getThread(threadField));
            if (nativeSample) {
                nativeSamples++;
                nativeStacks.merge(stack, 1L, Long::sum);
            } else {
                executionSamples++;
                executionStacks.merge(stack, 1L, Long::sum);
            }
        }

        private void recordGc(RecordedEvent event) {
            long pauses = event.getDuration("sumOfPauses").toNanos();
            gcEvents++;
            gcPauseNanos += pauses;
            gcCauses.computeIfAbsent(event.getString("cause"), ignored -> new GcStats()).add(pauses);
        }

        private void print(int top) {
            System.out.println("phase{" + name + ",allocationSamples=" + allocationSamples
                    + ",allocationWeightBytes=" + allocationWeightBytes
                    + ",executionSamples=" + executionSamples
                    + ",nativeSamples=" + nativeSamples
                    + ",gcEvents=" + gcEvents
                    + ",gcPauseMs=" + nanosToMillis(gcPauseNanos) + "}");
            printWeighted("  allocationClasses", allocationClasses, top);
            printWeighted("  allocationStacks", allocationStacks, top);
            printCounts("  executionStacks", executionStacks, top);
            printCounts("  nativeStacks", nativeStacks, top);
            System.out.println("  gcCauses{");
            gcCauses.entrySet().stream()
                    .sorted(Map.Entry.<String, GcStats>comparingByValue(Comparator.comparingLong(GcStats::pauseNanos)).reversed())
                    .limit(top)
                    .forEach(entry -> System.out.println("    events=" + entry.getValue().events()
                            + ",pauseMs=" + nanosToMillis(entry.getValue().pauseNanos()) + " " + entry.getKey()));
            System.out.println("  }");
        }
    }

    private static void printWeighted(String title, Map<String, WeightedCount> values, int top) {
        System.out.println(title + "{");
        values.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, WeightedCount>>comparingLong(entry -> entry.getValue().bytes()).reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(top)
                .forEach(entry -> System.out.println("    weightBytes=" + entry.getValue().bytes()
                        + ",samples=" + entry.getValue().samples() + " " + entry.getKey()));
        System.out.println("  }");
    }

    private static void printCounts(String title, Map<String, Long> values, int top) {
        System.out.println(title + "{");
        values.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(top)
                .forEach(entry -> System.out.println("    count=" + entry.getValue() + " " + entry.getKey()));
        System.out.println("  }");
    }

    private static String className(RecordedClass type) {
        return type == null ? "<unknown-class>" : type.getName();
    }

    private static String threadName(RecordedThread thread) {
        if (thread == null) return "<unknown-thread>";
        String name = thread.getJavaName();
        return name == null || name.isBlank() ? thread.getOSName() : name;
    }

    private static String leafFrame(RecordedStackTrace trace) {
        return trace == null || trace.getFrames().isEmpty() ? "<no-stack>" : frameName(trace.getFrames().get(0));
    }

    private static String stackSignature(RecordedStackTrace trace) {
        if (trace == null || trace.getFrames().isEmpty()) return "<no-stack>";
        StringBuilder result = new StringBuilder();
        int limit = Math.min(STACK_FRAMES, trace.getFrames().size());
        for (int index = 0; index < limit; index++) {
            if (index > 0) result.append(" <- ");
            result.append(frameName(trace.getFrames().get(index)));
        }
        if (trace.isTruncated()) result.append(" <- <truncated>");
        return result.toString();
    }

    private static String frameName(RecordedFrame frame) {
        RecordedMethod method = frame.getMethod();
        if (method == null) return "<unknown-frame>";
        String type = method.getType() == null ? "<unknown-type>" : method.getType().getName();
        return type + "." + method.getName() + (frame.getLineNumber() > 0 ? ":" + frame.getLineNumber() : "");
    }

    private static long nanosToMillis(long nanos) {
        return Duration.ofNanos(nanos).toMillis();
    }

    private static final class WeightedCount {
        private long bytes;
        private long samples;

        private void add(long weight) {
            bytes += weight;
            samples++;
        }

        private long bytes() {
            return bytes;
        }

        private long samples() {
            return samples;
        }
    }

    private static final class GcStats {
        private long events;
        private long pauseNanos;

        private void add(long pauses) {
            events++;
            pauseNanos += pauses;
        }

        private long events() {
            return events;
        }

        private long pauseNanos() {
            return pauseNanos;
        }
    }

    private static final class ProjectEventCount {
        private long total;
        private long active;

        private void record(boolean isActive) {
            total++;
            if (isActive) active++;
        }

        private long total() {
            return total;
        }

        private long active() {
            return active;
        }
    }

    private record Analysis(
            PhaseStats before,
            PhaseStats active,
            Map<String, ProjectEventCount> projectEvents,
            Map<String, Long> activeBlocks,
            Map<String, Long> activeFileWrites,
            long activeGcPauseNanos,
            long jfrDataLossBytes
    ) {
    }

    private record RecordingBounds(Instant start, Instant end) {
    }

    private record Arguments(Path jfr, Path log, Instant activeStart, ZoneId zone, int top) {
        private static Arguments parse(String[] values) {
            Path jfr = null;
            Path log = null;
            Instant activeStart = null;
            ZoneId zone = ZoneId.systemDefault();
            int top = 20;
            for (int index = 0; index < values.length; index++) {
                String option = values[index];
                if ("--jfr".equals(option) && index + 1 < values.length) {
                    jfr = Path.of(values[++index]);
                } else if ("--log".equals(option) && index + 1 < values.length) {
                    log = Path.of(values[++index]);
                } else if ("--active-start".equals(option) && index + 1 < values.length) {
                    activeStart = Instant.parse(values[++index]);
                } else if ("--zone".equals(option) && index + 1 < values.length) {
                    zone = ZoneId.of(values[++index]);
                } else if ("--top".equals(option) && index + 1 < values.length) {
                    top = Integer.parseInt(values[++index]);
                } else {
                    throw new IllegalArgumentException("usage: java tools/AnalyzeSmokeJfr.java --jfr <recording.jfr> "
                            + "(--log <latest.log> | --active-start <ISO-8601>) [--zone <zone>] [--top <1..200>]");
                }
            }
            if (jfr == null || (!Files.isRegularFile(jfr))) {
                throw new IllegalArgumentException("--jfr must name an existing recording");
            }
            if (activeStart == null && (log == null || !Files.isRegularFile(log))) {
                throw new IllegalArgumentException("--log is required unless --active-start is supplied");
            }
            if (top < 1 || top > 200) throw new IllegalArgumentException("--top must be within 1..200");
            return new Arguments(jfr, log, activeStart, zone, top);
        }
    }
}
