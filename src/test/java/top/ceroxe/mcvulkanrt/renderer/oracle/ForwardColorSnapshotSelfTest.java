package top.ceroxe.mcvulkanrt.renderer.oracle;

import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;

public final class ForwardColorSnapshotSelfTest {
    private ForwardColorSnapshotSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        convertsRtByteOrderWithoutAliasing();
        comparesPerChannelWithTolerance();
        roundTripsAndRejectsTruncation();
    }

    private static void convertsRtByteOrderWithoutAliasing() {
        byte[] bytes = {(byte) 0x11, (byte) 0x22, (byte) 0x33, (byte) 0x44};
        ForwardColorSnapshot snapshot = ForwardColorSnapshot.fromRtFrame(RtFrameSnapshot.capture(bytes, 1, 1, 7L));
        bytes[0] = 0;
        require(snapshot.rgba8()[0] == 0x44332211, "RT byte order must become packed little-endian RGBA8");
        int[] exposed = snapshot.rgba8();
        exposed[0] = 0;
        require(snapshot.rgba8()[0] == 0x44332211, "snapshot must deeply own its pixels");
    }

    private static void comparesPerChannelWithTolerance() {
        ForwardColorSnapshot expected = new ForwardColorSnapshot(1L, 1, 1, new int[]{0xff302010});
        ForwardColorSnapshot close = new ForwardColorSnapshot(2L, 1, 1, new int[]{0xff322111});
        require(ForwardColorComparator.compare(expected, close, 2).matches(), "two-LSB drift must fit tolerance");
        ForwardColorComparator.Result mismatch = ForwardColorComparator.compare(expected, close, 1);
        require(!mismatch.matches() && "blue".equals(mismatch.firstDifference().field()),
                "first excessive channel drift must identify channel and pixel");
    }

    private static void roundTripsAndRejectsTruncation() throws Exception {
        ForwardColorSnapshot expected = new ForwardColorSnapshot(9L, 2, 1, new int[]{0x04030201, 0x80706050});
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ForwardColorSnapshotCodec.write(expected, output);
        byte[] bytes = output.toByteArray();
        ForwardColorSnapshot actual = ForwardColorSnapshotCodec.read(new ByteArrayInputStream(bytes));
        require(actual.frameSequence() == 9L && ForwardColorComparator.compare(expected, actual, 0).matches(),
                "forward color codec must round-trip exactly");
        try {
            ForwardColorSnapshotCodec.read(new ByteArrayInputStream(java.util.Arrays.copyOf(bytes, bytes.length - 1)));
            throw new AssertionError("truncated artifact must fail");
        } catch (EOFException expectedFailure) {
            // Expected: DataInputStream provides the precise truncation signal.
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
