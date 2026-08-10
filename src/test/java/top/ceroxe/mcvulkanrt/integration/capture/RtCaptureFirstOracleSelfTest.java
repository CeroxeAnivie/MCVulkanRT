package top.ceroxe.mcvulkanrt.integration.capture;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/** Host-only minimum verification for the capture-first IR boundary. */
public final class RtCaptureFirstOracleSelfTest {
    private RtCaptureFirstOracleSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        ByteBuffer vertices = ByteBuffer.allocate(12);
        vertices.putInt(0x01020304).putInt(0x05060708).putInt(0x090a0b0c).flip();
        ByteBuffer indices = ByteBuffer.allocate(2);
        indices.putShort((short) 0).flip();
        RtRenderIrCamera camera = new RtRenderIrCamera(
                new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1},
                4.0, 5.0, 6.0
        );
        RtRenderIrSection section = RtTerrainCapture.captureSection(
                0x10001L, 7L, 0, 11L, 12, 1, 2, 1, vertices, indices
        );
        RtRenderIr captured = new RtRenderIr(9L, 7L, camera, List.of(section));
        vertices.put(0, (byte) 0x7f);
        check(captured.sections().get(0).vertexBytes().get(0) == 0x01,
                "capture retained mutable source bytes");

        RtOpenGlReplayOracle oracle = new RtOpenGlReplayOracle();
        check(oracle.compare(captured, captured).status() == RtOpenGlReplayOracle.Result.Status.PASS,
                "byte-exact replay did not pass");
        RtRenderIrSection changed = RtTerrainCapture.captureSection(
                0x10001L, 7L, 0, 11L, 12, 1, 2, 1,
                ByteBuffer.wrap(new byte[]{127, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12}),
                ByteBuffer.wrap(new byte[]{0, 0})
        );
        RtOpenGlReplayOracle.Result mismatch = oracle.compare(
                captured, new RtRenderIr(9L, 7L, camera, List.of(changed))
        );
        check(mismatch.status() == RtOpenGlReplayOracle.Result.Status.MISMATCH,
                "changed replay was accepted");
        check(oracle.compare(captured, null).status() == RtOpenGlReplayOracle.Result.Status.BLOCKED,
                "missing replay was not fail-closed");
        ByteBuffer littleEndianSource = ByteBuffer.allocateDirect(4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x10203040);
        littleEndianSource.flip();
        RtRenderIrSection endianSection = RtTerrainCapture.captureSection(
                9L, 1L, 0, 1L, 4, 1, 0, 0,
                littleEndianSource, ByteBuffer.allocate(0));
        ByteBuffer exposed = endianSection.vertexBytes();
        check(exposed.order() == ByteOrder.LITTLE_ENDIAN
                        && exposed.getInt(0) == 0x10203040,
                "IR ownership changed the producer byte order");
        check(exposed.isReadOnly(), "IR exposed a writable vertex view");
        byte[] encodedCapture = RtRenderIrCodec.encode(captured);
        ByteArrayOutputStream streamed = new ByteArrayOutputStream();
        long streamedBytes = RtRenderIrCodec.write(captured, streamed);
        check(streamedBytes == RtRenderIrCodec.encodedSize(captured)
                        && streamedBytes == encodedCapture.length
                        && java.util.Arrays.equals(encodedCapture, streamed.toByteArray()),
                "streaming IR codec diverged from the versioned byte-array format");
        RtRenderIr decoded = RtRenderIrCodec.decode(encodedCapture);
        check(oracle.compare(captured, decoded).status() == RtOpenGlReplayOracle.Result.Status.PASS,
                "versioned IR codec did not preserve the replay contract");
        RtRenderIrSection negativeKeySection = RtTerrainCapture.captureSection(
                Long.MIN_VALUE + 7L, 1L, 0, 1L, 4, 1, 0, 0,
                ByteBuffer.wrap(new byte[]{1, 2, 3, 4}), ByteBuffer.allocate(0));
        RtRenderIr negativeKeyFrame = new RtRenderIr(9L, 7L, camera, List.of(negativeKeySection));
        check(oracle.compare(negativeKeyFrame,
                        RtRenderIrCodec.decode(RtRenderIrCodec.encode(negativeKeyFrame))).status()
                        == RtOpenGlReplayOracle.Result.Status.PASS,
                "codec rejected a valid negative section identity");
        byte[] encoded = encodedCapture.clone();
        encoded[0] ^= 1;
        boolean rejectedEncoded = false;
        try {
            RtRenderIrCodec.decode(encoded);
        } catch (IllegalArgumentException expected) {
            rejectedEncoded = true;
        }
        check(rejectedEncoded, "corrupt IR stream was not rejected");
        invalidInputsFailClosed(camera);
        System.out.println("CAPTURE_FIRST_ORACLE_PASS sections=1 bytes=" + captured.totalBytes());
    }

    private static void invalidInputsFailClosed(RtRenderIrCamera camera) {
        boolean rejected = false;
        try {
            RtTerrainCapture.captureSection(
                    1L, 0L, 0, 0L, 12, 2, 2, 1,
                    ByteBuffer.allocate(12), ByteBuffer.allocate(2)
            );
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "inconsistent draw metadata was accepted");
        rejected = false;
        try {
            new RtRenderIrCamera(new float[15], 0, 0, 0);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "invalid camera matrix was accepted");
        check(camera.sameBits(camera), "camera identity comparison failed");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
