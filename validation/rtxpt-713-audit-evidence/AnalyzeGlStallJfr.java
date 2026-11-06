import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** Offline, streaming extraction. Does not launch or attach to Minecraft. */
class AnalyzeGlStallJfr {
    record Sample(Instant time, String type, String state, long osThread, String stack) {}

    static String json(Object value) {
        if (value == null) return "null";
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        return "\"" + value.toString().replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
    }

    public static void main(String[] args) throws Exception {
        Path input = Path.of(args[0]), output = Path.of(args[1]);
        Instant begin = Instant.parse(args[2]), end = Instant.parse(args[3]);
        var samples = new ArrayList<Sample>();
        var events = new ArrayList<RecordedEvent>();
        var dumps = new ArrayList<RecordedEvent>();
        try (var file = new RecordingFile(input)) {
            while (file.hasMoreEvents()) {
                var event = file.readEvent();
                String type = event.getEventType().getName();
                if (type.equals("jdk.ThreadDump")) dumps.add(event);
                if (type.equals("jdk.CPUInformation")) {
                    events.add(event);
                    continue;
                }
                if (event.getEndTime().isBefore(begin) || event.getStartTime().isAfter(end)) continue;
                if (type.equals("jdk.ExecutionSample") || type.equals("jdk.NativeMethodSample")) {
                    var thread = event.getThread("sampledThread");
                    if (thread == null || !thread.getJavaName().equals("Render thread")) continue;
                    StringBuilder stack = new StringBuilder();
                    if (event.getStackTrace() != null) {
                        for (var frame : event.getStackTrace().getFrames()) {
                            var method = frame.getMethod();
                            if (!stack.isEmpty()) stack.append(" <- ");
                            stack.append(method.getType().getName()).append('.').append(method.getName())
                                    .append(':').append(frame.getLineNumber());
                        }
                    }
                    samples.add(new Sample(event.getStartTime(), type, event.getString("state"),
                            thread.getOSThreadId(), stack.toString()));
                } else if (type.startsWith("mcvulkanrt.") || type.equals("jdk.GCPhasePause")
                        || type.equals("jdk.JavaErrorThrow") || type.equals("jdk.Shutdown")
                        || type.equals("jdk.ThreadCPULoad") && event.getThread() != null
                        && event.getThread().getJavaName().equals("Render thread")
                        || List.of("jdk.ThreadPark", "jdk.JavaMonitorEnter", "jdk.JavaMonitorWait").contains(type)
                        && event.getThread() != null && event.getThread().getJavaName().equals("Render thread")
                        || type.equals("jdk.JavaExceptionThrow") && event.getThread() != null
                        && (event.getThread().getJavaName().equals("Render thread")
                            || event.getThread().getJavaName().equals("Test thread"))) {
                    events.add(event);
                }
            }
        }
        samples.sort(Comparator.comparing(Sample::time));
        events.sort(Comparator.comparing(RecordedEvent::getStartTime));
        var ranks = new TreeMap<String, List<Sample>>();
        var seconds = new TreeMap<Instant, Map<String, Integer>>();
        for (var sample : samples) {
            ranks.computeIfAbsent(sample.stack(), key -> new ArrayList<>()).add(sample);
            String label = sample.stack().contains("GuiRenderer.executeDraw")
                    && sample.stack().contains("nglDrawElementsInstancedBaseVertex") ? "GUI_INDEXED_DRAW"
                    : sample.stack().split(" <- ", 2)[0];
            seconds.computeIfAbsent(sample.time().truncatedTo(java.time.temporal.ChronoUnit.SECONDS),
                    key -> new TreeMap<>()).merge(label, 1, Integer::sum);
        }
        try (var report = new PrintWriter(Files.newBufferedWriter(output, StandardCharsets.UTF_8))) {
            report.println("Offline JFR extraction. UTC timestamps. Sample occupancy is not invocation identity or exact duration.");
            report.println("Input: " + input + "\nWindow: " + begin + " .. " + end + "\nSamples: " + samples.size());
            ranks.entrySet().stream().sorted(Comparator.<Map.Entry<String, List<Sample>>>comparingInt(
                    entry -> entry.getValue().size()).reversed()).limit(12).forEach(entry -> {
                var group = entry.getValue();
                report.println("STACK count=" + group.size() + " first=" + group.getFirst().time()
                        + " last=" + group.getLast().time() + " osThread=" + group.getFirst().osThread());
                report.println(entry.getKey());
            });
            report.println("\nPER_SECOND_RENDER_SAMPLES");
            seconds.forEach((second, values) -> report.println(second + " " + values));
            report.println("\nORDERED_EVENTS (original JFR fields; SlowFrame.frame is benchmark-local)");
            for (var event : events) {
                report.println("EVENT_UTC " + event.getStartTime() + " .. " + event.getEndTime());
                report.println(event);
            }
            report.println("\nTHREAD_DUMPS_RENDER_THREAD");
            for (var dump : dumps) {
                report.println("DUMP_TIME " + dump.getStartTime());
                String text = dump.getString("result");
                int start = text.indexOf("\"Render thread\"");
                int stop = start < 0 ? -1 : text.indexOf("\n\n", start);
                if (start >= 0) report.println(text.substring(start, stop < 0 ? text.length() : stop));
            }
        }
        try (var csv = new PrintWriter(Files.newBufferedWriter(output.resolveSibling("gl-stall-samples.csv"), StandardCharsets.UTF_8))) {
            csv.println("utc,event,state,os_thread,stack");
            for (var sample : samples) csv.println(sample.time() + "," + sample.type() + "," + sample.state()
                    + "," + sample.osThread() + ",\"" + sample.stack().replace("\"", "\"\"") + "\"");
        }
        try (var jsonl = new PrintWriter(Files.newBufferedWriter(output.resolveSibling("gl-stall-events.jsonl"), StandardCharsets.UTF_8))) {
            for (var event : events) {
                var row = new StringBuilder("{\"type\":").append(json(event.getEventType().getName()))
                        .append(",\"begin_utc\":").append(json(event.getStartTime()))
                        .append(",\"end_utc\":").append(json(event.getEndTime()))
                        .append(",\"duration_ns\":").append(event.getDuration().toNanos())
                        .append(",\"thread\":").append(json(event.getThread() == null ? null : event.getThread().getJavaName()));
                for (var field : event.getFields()) {
                    String name = field.getName();
                    if (List.of("startTime", "duration", "eventThread", "stackTrace").contains(name)) continue;
                    row.append(',').append(json(name)).append(':').append(json(event.getValue(name)));
                }
                jsonl.println(row.append('}'));
            }
        }
        System.out.println("Extracted " + samples.size() + " render samples, " + events.size() + " events to " + output);
    }
}
