package top.ceroxe.mcvulkanrt.renderer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnosticAccess;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

import static org.junit.jupiter.api.Assertions.*;

class NativeSlowFrameCaptureTest {
    @TempDir Path output;

    @Test void lateSubmitsReplaceEarlyOnesAndOnlyWinningEventsAreExported() throws Exception {
        var active = new AtomicBoolean();
        var diagnostics = new Diagnostics();
        var capture = new NativeSlowFrameCapture(output, 1, 64, true, 0, active::get);
        Instant windowStart;
        Instant windowEnd;
        try (var owner = Executors.newSingleThreadExecutor()) {
            try {
                capture.initialize(diagnostics, owner);
                diagnostics.record(1, 300);
                capture.warmupComplete();
                submit(capture, diagnostics, 2, 1_000);
                windowStart = Instant.now();
                active.set(true);
                for (long sequence = 3; sequence <= 66; sequence++) {
                    submit(capture, diagnostics, sequence, sequence);
                }
                for (long sequence = 67; sequence <= 150; sequence++) {
                    submit(capture, diagnostics, sequence, 2);
                }
                assertEquals(64, diagnostics.javaPolls);
                assertEquals(64, diagnostics.nativePolls);
                assertEquals(85, diagnostics.nativeSkips);
                assertFalse(Files.exists(output.resolve("slow-frames.csv")));

                long lastBegin = capture.beginSubmit();
                diagnostics.record(151, 302);
                diagnostics.record(150, 300);
                diagnostics.record(151, 303);
                Thread.sleep(2);
                windowEnd = Instant.now();
                active.set(false);
                Thread.sleep(2);
                capture.submitted(submission(151, 302), lastBegin, lastBegin + 200);
                owner.submit(capture::finishWindow).get();
                submit(capture, diagnostics, 152, 10_000);
                assertEquals(65, diagnostics.javaPolls);
                assertEquals(65, diagnostics.nativePolls);
            } finally {
                capture.close();
            }
        }

        var frames = rows("slow-frames.csv");
        var javaEvents = rows("java-events.csv");
        var nativeEvents = rows("native-events.csv");
        var expected = LongStream.concat(LongStream.rangeClosed(4, 66), LongStream.of(151)).boxed().toList();
        assertEquals(expected, frames.stream().map(row -> Long.parseLong(row[0])).toList());
        assertEquals(expected.size(), javaEvents.size());
        assertEquals(expected.size(), nativeEvents.size());
        for (int i = 0; i < frames.size(); i++) {
            var frame = frames.get(i);
            var javaEvent = javaEvents.get(i);
            var nativeEvent = nativeEvents.get(i);
            assertEquals(frame[0], javaEvent[0]);
            assertEquals(frame[0], javaEvent[2]);
            assertEquals(frame[1], javaEvent[3]);
            assertEquals(frame[0], nativeEvent[0]);
            assertEquals(frame[0], nativeEvent[3]);
            assertEquals(frame[1], nativeEvent[4]);
            assertEquals("true", frame[6]);
            assertEquals("1", frame[11]);
            assertEquals("1", frame[12]);
        }
        assertEquals("200", frames.getLast()[4]);
        assertEquals("302", frames.getLast()[1]);
        var lastStamp = Instant.parse(frames.getLast()[5]);
        assertFalse(lastStamp.isBefore(windowStart));
        assertTrue(lastStamp.isBefore(windowEnd));
    }

    @Test void thresholdStrideAndTiesUseTheSameBoundedSelection() throws Exception {
        var diagnostics = new Diagnostics();
        var capture = new NativeSlowFrameCapture(output, 10, 3, true, 4, () -> true);
        try (var owner = Executors.newSingleThreadExecutor()) {
            try {
                capture.initialize(diagnostics, owner);
                capture.warmupComplete();
                submit(capture, diagnostics, 1, 9);
                submit(capture, diagnostics, 2, 10);
                submit(capture, diagnostics, 3, 10);
                submit(capture, diagnostics, 4, 7);
                submit(capture, diagnostics, 5, 10);
                submit(capture, diagnostics, 6, 10);
                submit(capture, diagnostics, 8, 6);
                assertEquals(4, diagnostics.javaPolls);
                assertEquals(4, diagnostics.nativePolls);
            } finally {
                capture.close();
            }
        }
        var frames = rows("slow-frames.csv");
        assertEquals(List.of("2", "3", "5"), frames.stream().map(row -> row[0]).toList());
        assertEquals(List.of("10", "10", "10"), frames.stream().map(row -> row[4]).toList());
    }

    @Test void adHocCaptureStillStopsAtItsFirstEligibleSample() throws Exception {
        var diagnostics = new Diagnostics();
        var capture = new NativeSlowFrameCapture(output, 10, 1, false, 0, () -> false);
        try (var owner = Executors.newSingleThreadExecutor()) {
            try {
                capture.initialize(diagnostics, owner);
                submit(capture, diagnostics, 1, 9);
                submit(capture, diagnostics, 2, 10);
                submit(capture, diagnostics, 3, 100);
                assertEquals(1, diagnostics.javaPolls);
                assertEquals(1, diagnostics.nativePolls);
            } finally {
                capture.close();
            }
        }
        assertEquals(List.of("2"), rows("slow-frames.csv").stream().map(row -> row[0]).toList());
    }

    private List<String[]> rows(String name) throws Exception {
        return Files.readAllLines(output.resolve(name)).stream().skip(1).map(line -> line.split(",", -1)).toList();
    }

    private static void submit(NativeSlowFrameCapture capture, Diagnostics diagnostics, long sequence, long duration) {
        long begin = capture.beginSubmit();
        diagnostics.record(sequence, 300);
        capture.submitted(submission(sequence, 300), begin, begin + duration);
    }

    private static Renderer.FrameSubmissionResult submission(long sequence, long revision) {
        return Renderer.FrameSubmissionResult.accepted(sequence, revision, Set.of());
    }

    private static final class Diagnostics implements RtxptDiagnosticAccess {
        private final List<RtxptDiagnostics.Event> javaEvents = new ArrayList<>();
        private final List<RtxptDiagnostics.NativeEvent> nativeEvents = new ArrayList<>();
        int javaPolls, nativePolls, nativeSkips;

        void record(long sequence, long revision) {
            long ordinal = javaEvents.size();
            javaEvents.add(new RtxptDiagnostics.Event(ordinal, sequence, revision, RtxptDiagnostics.Stage.RTXPT_FRAME,
                    0, 1, 0, 0, false));
            nativeEvents.add(new RtxptDiagnostics.NativeEvent(ordinal, sequence, revision, 1, "Frame",
                    0, 1, 1, 1, 1, ordinal, 0, 0, 0, 0, 0, 0));
        }

        @Override public void diagnosticLevel(RtxptDiagnostics.Level level) {
            assertEquals(RtxptDiagnostics.Level.DEEP, level);
        }

        @Override public RtxptDiagnostics.Snapshot diagnosticSnapshot(long afterOrdinal) {
            throw new AssertionError("Use the cursor-backed monitor");
        }

        @Override public RtxptDiagnostics.Monitor diagnosticMonitor() {
            return new RtxptDiagnostics.Monitor() {
                private int next = javaEvents.size();

                @Override public RtxptDiagnostics.Snapshot poll() {
                    javaPolls++;
                    var value = new RtxptDiagnostics.Snapshot(RtxptDiagnostics.Level.DEEP, javaEvents.size(), 0,
                            javaEvents.subList(next, javaEvents.size()), false);
                    next = javaEvents.size();
                    return value;
                }

                @Override public void skipToLatest() { next = javaEvents.size(); }
                @Override public boolean closed() { return false; }
            };
        }

        @Override public RtxptDiagnostics.NativeMonitor nativeDiagnosticMonitor() {
            return new RtxptDiagnostics.NativeMonitor() {
                private int next = nativeEvents.size();

                @Override public RtxptDiagnostics.NativeSnapshot poll() {
                    nativePolls++;
                    var value = new RtxptDiagnostics.NativeSnapshot(7, nativeEvents.size(), 0,
                            nativeEvents.subList(next, nativeEvents.size()));
                    next = nativeEvents.size();
                    return value;
                }

                @Override public void skipToLatest() {
                    nativeSkips++;
                    next = nativeEvents.size();
                }
            };
        }
    }
}
