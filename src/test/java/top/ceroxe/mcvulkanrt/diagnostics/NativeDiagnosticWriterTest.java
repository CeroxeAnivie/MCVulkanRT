package top.ceroxe.mcvulkanrt.diagnostics;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;
import static org.junit.jupiter.api.Assertions.*;

@ResourceLock("system-properties")
final class NativeDiagnosticWriterTest {
    @TempDir Path directory;

    @Test void schemaPreservesLossFailureAndWallBoundaryMeaning() throws Exception {
        var event = new RtxptDiagnostics.Event(14, 78, 10, RtxptDiagnostics.Stage.RTXPT_FRAME,
                1_000, 987, 5, 8192, true);
        try (var writer = new NativeDiagnosticWriter(directory)) {
            writer.write(sample(RtxptDiagnostics.Level.DEEP, 15, 7, List.of(event)));
        }
        var events = Files.readAllLines(directory.resolve("rtxpt-api-events.csv"));
        assertEquals(2, events.size());
        var row = fields(events.getFirst(), events.get(1));
        assertEquals("3", row.get("schema"));
        assertEquals("14", row.get("ordinal"));
        assertEquals("78", row.get("sequence"));
        assertEquals("10", row.get("scene_revision"));
        assertEquals("true", row.get("failed"));
        assertEquals("987", row.get("duration_wall_ns"));
        assertEquals("wall_boundary", row.get("measurement"));
        assertEquals("false", row.get("upstream_internals_expanded"));
        var statuses = Files.readAllLines(directory.resolve("rtxpt-api-status.csv"));
        var status = fields(statuses.getFirst(), statuses.get(1));
        assertEquals("7", status.get("lost_events"));
        assertEquals("15", status.get("next_ordinal"));
        assertEquals("JNI_boundary_wall_including_waits_not_GPU_busy", status.get("frame_measurement"));
        assertFalse(Files.exists(directory.resolve("rtxpt-flight-gpu.csv")));
    }

    @Test void offDoesNotWriteRetainedHistoryOrStatus() throws Exception {
        var event = new RtxptDiagnostics.Event(0, 1, 1, RtxptDiagnostics.Stage.RESOURCES,
                10, 20, 1, 0, false);
        try (var writer = new NativeDiagnosticWriter(directory)) {
            writer.write(sample(RtxptDiagnostics.Level.SUMMARY, 1, 0, List.of(event)));
            writer.flush();
            var events = Files.readString(directory.resolve("rtxpt-api-events.csv"));
            var status = Files.readString(directory.resolve("rtxpt-api-status.csv"));
            // A disabled recorder may still retain old events; OFF must not resume file output.
            writer.write(sample(RtxptDiagnostics.Level.OFF, 1, 0, List.of(event)));
            writer.flush();
            assertEquals(events, Files.readString(directory.resolve("rtxpt-api-events.csv")));
            assertEquals(status, Files.readString(directory.resolve("rtxpt-api-status.csv")));
        }
    }

    @Test void nativeBoundaryPreservesClockCpuHierarchyAndOffStopsWriting() throws Exception {
        var event = new RtxptDiagnostics.NativeEvent(41, 78, 10, 320, "BlasBuild",
                1000, 987, 700, 250, 200, 14, 9, 5, 8192, 1);
        var boundary = new RtxptDiagnostics.NativeSnapshot(3, 42, 4, List.of(event));
        try (var writer = new NativeDiagnosticWriter(directory)) {
            writer.write(new RenderCosts.NativeSnapshot(2, 90, 11,
                    new RtxptDiagnostics.Snapshot(RtxptDiagnostics.Level.DEEP, 0, 0, List.of(), false), boundary));
            writer.flush();
            var path = directory.resolve("rtxpt-boundary-events.csv");
            var statusPath = directory.resolve("rtxpt-boundary-status.csv");
            var lines = Files.readAllLines(path);
            assertEquals(2, lines.size());
            var row = fields(lines.getFirst(), lines.getLast());
            assertEquals("41", row.get("ordinal"));
            assertEquals("320", row.get("thread"));
            assertEquals("BlasBuild", row.get("stage"));
            assertEquals("1000", row.get("begin_native_ns"));
            assertEquals("987", row.get("inclusive_wall_ns"));
            assertEquals("700", row.get("self_wall_ns"));
            assertEquals("250", row.get("thread_cpu_ns"));
            assertEquals("200", row.get("thread_cpu_self_ns"));
            assertEquals("14", row.get("scope_id"));
            assertEquals("9", row.get("parent_scope_id"));
            assertEquals("1", row.get("flags"));
            assertEquals("adapter_boundary_wall_including_waits_not_GPU_busy", row.get("measurement"));
            assertEquals("false", row.get("upstream_internals_expanded"));
            var statuses = Files.readAllLines(statusPath);
            var status = fields(statuses.getFirst(), statuses.getLast());
            assertEquals("3", status.get("generation"));
            assertEquals("4", status.get("lost_events"));
            assertEquals("42", status.get("next_ordinal"));
            var before = Files.readString(path);
            var beforeStatus = Files.readString(statusPath);
            writer.write(new RenderCosts.NativeSnapshot(2, 90, 11,
                    new RtxptDiagnostics.Snapshot(RtxptDiagnostics.Level.OFF, 0, 0, List.of(), false), boundary));
            writer.flush();
            assertEquals(before, Files.readString(path));
            assertEquals(beforeStatus, Files.readString(statusPath));
        }
    }

    @Test void longRecordingKeepsBoundedSegmentsWithLatestEvidence() throws Exception {
        String oldMiB = System.getProperty("mcvulkanrt.costCsvMiB");
        String oldSegments = System.getProperty("mcvulkanrt.costCsvSegments");
        try {
            System.setProperty("mcvulkanrt.costCsvMiB", "1");
            System.setProperty("mcvulkanrt.costCsvSegments", "2");
            try (var writer = new NativeDiagnosticWriter(directory)) {
                for (int poll = 0; poll < 24; poll++) {
                    var events = new ArrayList<RtxptDiagnostics.Event>(1024);
                    for (int offset = 0; offset < 1024; offset++) {
                        long ordinal = poll * 1024L + offset;
                        events.add(new RtxptDiagnostics.Event(ordinal, ordinal + 1, 10,
                                RtxptDiagnostics.Stage.RTXPT_FRAME, 1_000, 987, 1, 0, false));
                    }
                    writer.write(sample(RtxptDiagnostics.Level.DEEP, (poll + 1L) * 1024, 0, events));
                }
            }
            var current = directory.resolve("rtxpt-api-events.csv");
            var previous = directory.resolve("rtxpt-api-events.csv.1");
            assertTrue(Files.exists(previous));
            assertFalse(Files.exists(directory.resolve("rtxpt-api-events.csv.2")));
            assertTrue(Files.size(current) <= 1024 * 1024);
            assertTrue(Files.size(previous) <= 1024 * 1024);
            var rows = Files.readAllLines(current);
            assertEquals(Files.readAllLines(previous).getFirst(), rows.getFirst());
            assertEquals("24575", fields(rows.getFirst(), rows.getLast()).get("ordinal"));
        } finally {
            restore("mcvulkanrt.costCsvMiB", oldMiB);
            restore("mcvulkanrt.costCsvSegments", oldSegments);
        }
    }

    private static RenderCosts.NativeSnapshot sample(RtxptDiagnostics.Level level, long next,
            long lost, List<RtxptDiagnostics.Event> events) {
        return new RenderCosts.NativeSnapshot(2, 90, 11,
                new RtxptDiagnostics.Snapshot(level, next, lost, events, false));
    }

    private static Map<String, String> fields(String header, String row) {
        var keys = header.split(",", -1);
        var values = row.split(",", -1);
        assertEquals(keys.length, values.length);
        var result = new HashMap<String, String>();
        for (int i = 0; i < keys.length; i++) result.put(keys[i], values[i]);
        return result;
    }

    private static void restore(String key, String value) {
        if (value == null) System.clearProperty(key); else System.setProperty(key, value);
    }
}
