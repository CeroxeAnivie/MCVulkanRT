import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedObject;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

/** Stream the event fields used by the frame report and hotspot inspection. */
class ExportManualProfile {
    private static final Set<String> JDK_EVENTS = Set.of("jdk.GCPhasePause", "jdk.ExecutionSample",
            "jdk.NativeMethodSample", "jdk.JavaMonitorEnter", "jdk.ThreadPark");

    public static void main(String[] args) throws IOException {
        if (args.length != 2) throw new IllegalArgumentException("Usage: Export-ManualProfile.java <manual.jfr> <events.tsv>");
        try (var recording = new RecordingFile(Path.of(args[0]));
             var output = Files.newBufferedWriter(Path.of(args[1]))) {
            while (recording.hasMoreEvents()) {
                var event = recording.readEvent();
                String name = event.getEventType().getName();
                if (!name.startsWith("mcvulkanrt.") && !JDK_EVENTS.contains(name)
                        && !name.equals("top.ceroxe.rt.renderer.rtxpt.ResourcePacketMemory")) continue;
                var start = event.getStartTime();
                long utcNanos = start.getEpochSecond() * 1_000_000_000L + start.getNano();
                var row = new StringBuilder(name).append('\t').append(utcNanos).append('\t').append(event.getDuration().toNanos());
                for (var field : event.getFields()) {
                    String key = field.getName();
                    if (key.equals("startTime") || key.equals("duration")) continue;
                    row.append('\t').append(key).append('=').append(text(event.getValue(key)));
                }
                output.write(row.toString());
                output.newLine();
            }
        }
    }

    private static String text(Object value) {
        return switch (value) {
            case null -> "";
            case RecordedThread thread -> safe(thread.getJavaName());
            case RecordedClass type -> type.getName();
            case RecordedStackTrace stack -> stack.getFrames().stream().limit(18)
                    .map(frame -> frame.getMethod().getType().getName() + "." + frame.getMethod().getName())
                    .collect(Collectors.joining(";"));
            case RecordedObject ignored -> "-";
            default -> safe(value.toString());
        };
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }
}
