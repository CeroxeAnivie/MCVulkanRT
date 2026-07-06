package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.rt.RtFrameSnapshot;

import java.nio.ByteBuffer;

public final class RtPresentationBridgeSelfTest {
    private RtPresentationBridgeSelfTest() {
    }

    public static void main(String[] args) {
        validatesUploadByteCount();
        copiesSnapshotBytesIntoDirectUploadBuffer();
        snapshotsDoNotExposeMutableByteArrays();
        disabledPresentationDoesNotRequireMinecraftRenderState();
        System.out.println("RtPresentationBridgeSelfTest passed");
    }

    private static void validatesUploadByteCount() {
        require(RtPresentationBridge.requiredUploadBytes(2, 3) == 24, "RGBA8 upload byte count mismatch");
        RuntimeException zeroWidth = expectFailure(() -> RtPresentationBridge.requiredUploadBytes(0, 3));
        require(zeroWidth instanceof IllegalArgumentException, "zero width should be rejected");
        RuntimeException overflow = expectFailure(() -> RtPresentationBridge.requiredUploadBytes(Integer.MAX_VALUE, 2));
        require(overflow instanceof IllegalArgumentException, "overflow dimensions should be rejected");
    }

    private static void copiesSnapshotBytesIntoDirectUploadBuffer() {
        RtFrameSnapshot snapshot = snapshot(7L, 2, 2);
        ByteBuffer buffer = ByteBuffer.allocateDirect(RtPresentationBridge.requiredUploadBytes(2, 2));
        RtPresentationBridge.copySnapshotToBuffer(snapshot, buffer);

        require(buffer.position() == 0, "upload buffer should be flipped for reading");
        require(buffer.remaining() == 16, "upload buffer remaining byte count mismatch");
        byte[] copied = new byte[16];
        buffer.get(copied);
        require(java.util.Arrays.equals(copied, snapshot.copyRgba8()), "upload buffer contents mismatch");
    }

    private static void snapshotsDoNotExposeMutableByteArrays() {
        byte[] bytes = rgbaBytes(2, 1);
        RtFrameSnapshot snapshot = RtFrameSnapshot.capture(bytes, 2, 1, 9L);

        bytes[0] = 99;
        require(Byte.toUnsignedInt(snapshot.copyRgba8()[0]) == 0, "constructor must defensively copy input bytes");

        byte[] exposed = snapshot.copyRgba8();
        exposed[1] = 88;
        require(Byte.toUnsignedInt(snapshot.copyRgba8()[1]) == 1, "accessor must defensively copy output bytes");
    }

    private static void disabledPresentationDoesNotRequireMinecraftRenderState() {
        RtPresentationBridge bridge = new RtPresentationBridge();
        boolean presented = bridge.present(null, snapshot(3L, 1, 1));
        RtPresentationBridge.PresentationSummary summary = bridge.summary();
        require(!presented, "disabled presentation should report no presented frame");
        require(!summary.enabled(), "presentation should be disabled by default");
        require(summary.calls() == 1L, "presentation call count mismatch");
        require(summary.skippedDisabled() == 1L, "disabled presentation should skip before touching render state");
        require(summary.uploads() == 0L, "disabled presentation must not upload");
        require(summary.blits() == 0L, "disabled presentation must not blit");
        require(!summary.hasPresentedFrame(), "disabled presentation must not report a presented frame");
    }

    private static RtFrameSnapshot snapshot(long sequence, int width, int height) {
        return RtFrameSnapshot.capture(rgbaBytes(width, height), width, height, sequence);
    }

    private static byte[] rgbaBytes(int width, int height) {
        byte[] bytes = new byte[width * height * Integer.BYTES];
        for (int index = 0; index < bytes.length; index++) {
            bytes[index] = (byte) index;
        }
        return bytes;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static RuntimeException expectFailure(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected failure");
    }
}
