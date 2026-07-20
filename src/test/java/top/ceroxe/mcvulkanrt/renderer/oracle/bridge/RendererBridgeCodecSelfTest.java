package top.ceroxe.mcvulkanrt.renderer.oracle.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Adversarial transport checks kept separate from manifest and routing policy. */
public final class RendererBridgeCodecSelfTest {
    private static final String BASELINE_SHA = RendererBridgeBaseline.TARGET_JAR_SHA256;

    private RendererBridgeCodecSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        rejectsCorruptTruncatedAndExtendedTransport();
        rejectsMalformedUtf8WithoutReplacement();
        enforcesContiguousSequencesOnlyForCompleteCaptures();
        System.out.println("RendererBridgeCodecSelfTest passed");
    }

    private static void rejectsCorruptTruncatedAndExtendedTransport() throws IOException {
        byte[] valid = encode(singleEventTimeline(0L, 1L));

        byte[] corruptMagic = valid.clone();
        corruptMagic[0] ^= 0x7f;
        requireIOException(corruptMagic, "codec must reject a corrupt magic header");

        requireIOException(Arrays.copyOf(valid, valid.length - 1),
                "codec must reject a truncated timeline");

        byte[] extended = Arrays.copyOf(valid, valid.length + 1);
        extended[extended.length - 1] = 0x5a;
        requireIOException(extended, "codec must reject trailing bytes");
    }

    private static void rejectsMalformedUtf8WithoutReplacement() throws IOException {
        byte[] malformed = encode(singleEventTimeline(0L, 1L));
        // Header layout starts with magic, version, then the session UTF-8 byte length.
        malformed[12] = (byte) 0xc3;
        malformed[13] = 0x28;
        requireIOException(malformed,
                "codec must reject malformed UTF-8 instead of inserting a replacement character");
    }

    private static void enforcesContiguousSequencesOnlyForCompleteCaptures() {
        RendererBridgeTimeline.Event first = event(1L);
        RendererBridgeTimeline.Event third = event(3L);
        require(expectFailure(() -> new RendererBridgeTimeline(
                        RendererBridgeTimeline.FORMAT_VERSION,
                        "complete-gap", BASELINE_SHA, 0L, List.of(first, third)))
                        instanceof IllegalArgumentException,
                "complete captures must not conceal a missing sequence");

        RendererBridgeTimeline incomplete = new RendererBridgeTimeline(
                RendererBridgeTimeline.FORMAT_VERSION,
                "known-drop", BASELINE_SHA, 1L, List.of(first, third));
        require(!incomplete.captureComplete() && incomplete.events().size() == 2,
                "an explicitly incomplete capture may retain ordered evidence around a dropped event");
    }

    private static RendererBridgeTimeline singleEventTimeline(long droppedEvents, long sequence) {
        return new RendererBridgeTimeline(
                RendererBridgeTimeline.FORMAT_VERSION,
                "codec-adversarial", BASELINE_SHA, droppedEvents, List.of(event(sequence)));
    }

    private static RendererBridgeTimeline.Event event(long sequence) {
        RendererBridgeManifest.Capability capability =
                RendererBridgeManifest.full().capabilities().getFirst();
        return new RendererBridgeTimeline.Event(
                sequence, 0L, 0L, 0L,
                capability.domain(), capability.scenarioIds().getFirst(),
                RendererBridgeManifest.Stage.SOURCE_CAPTURE,
                "owner", Map.of(), List.of());
    }

    private static byte[] encode(RendererBridgeTimeline timeline) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        RendererBridgeTimelineCodec.write(timeline, output);
        return output.toByteArray();
    }

    private static void requireIOException(byte[] bytes, String message) {
        require(expectFailure(() -> RendererBridgeTimelineCodec.read(
                        new ByteArrayInputStream(bytes))) instanceof IOException,
                message);
    }

    private static Exception expectFailure(ThrowingRunnable action) {
        try {
            action.run();
        } catch (Exception failure) {
            return failure;
        }
        throw new AssertionError("expected operation to fail");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
