package top.ceroxe.mcvulkanrt.integration.capture;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * Compares a replay backend's resolved frame with the captured IR.
 *
 * <p>This class is the oracle contract, not a claim that a real OpenGL context already exists.
 * Until a concrete OpenGL replay backend supplies the second frame, the result is BLOCKED. A byte
 * exact match is required for the minimal opaque-terrain gate; approximate visual similarity is not
 * sufficient to prove camera, UV, transform, or material fidelity.
 */
public final class RtOpenGlReplayOracle {
    public Result compare(RtRenderIr captured, RtRenderIr replayed) {
        if (captured == null || replayed == null) {
            return Result.blocked("missing captured or replayed frame");
        }
        if (captured.frameSequence() != replayed.frameSequence()
                || captured.sceneRevision() != replayed.sceneRevision()) {
            return Result.mismatch("frame or scene revision diverged");
        }
        if (!captured.camera().sameBits(replayed.camera())) {
            return Result.mismatch("camera matrix or position diverged");
        }
        List<RtRenderIrSection> expected = captured.sections();
        List<RtRenderIrSection> actual = replayed.sections();
        if (expected.size() != actual.size()) {
            return Result.mismatch("section count diverged");
        }
        long comparedBytes = 0L;
        for (int i = 0; i < expected.size(); i++) {
            RtRenderIrSection left = expected.get(i);
            RtRenderIrSection right = actual.get(i);
            if (left.sectionKey() != right.sectionKey()
                    || left.geometryRevision() != right.geometryRevision()
                    || left.layerId() != right.layerId()
                    || left.materialRevision() != right.materialRevision()
                    || left.vertexStride() != right.vertexStride()
                    || !left.vertexLayout().equals(right.vertexLayout())
                    || !left.material().equals(right.material())
                    || left.rasterSemantic() != right.rasterSemantic()
                    || !java.util.Arrays.equals(left.transform().matrix(), right.transform().matrix())
                    || left.vertexCount() != right.vertexCount()
                    || left.indexElementBytes() != right.indexElementBytes()
                    || left.indexCount() != right.indexCount()) {
                return Result.mismatch("section metadata diverged at index " + i);
            }
            if (!sameBytes(left.vertexBytes(), right.vertexBytes())
                    || !sameBytes(left.indexBytes(), right.indexBytes())) {
                return Result.mismatch("section bytes diverged at index " + i);
            }
            comparedBytes += left.totalBytes();
        }
        return Result.pass(expected.size(), comparedBytes);
    }

    private static boolean sameBytes(ByteBuffer left, ByteBuffer right) {
        if (left.remaining() != right.remaining()) return false;
        for (int i = 0; i < left.remaining(); i++) {
            if (left.get(left.position() + i) != right.get(right.position() + i)) return false;
        }
        return true;
    }

    public record Result(Status status, String detail, int sections, long bytes) {
        static Result pass(int sections, long bytes) {
            return new Result(Status.PASS, "byte-exact replay", sections, bytes);
        }

        static Result mismatch(String detail) {
            return new Result(Status.MISMATCH, detail, 0, 0L);
        }

        static Result blocked(String detail) {
            return new Result(Status.BLOCKED, detail, 0, 0L);
        }

        public enum Status { PASS, MISMATCH, BLOCKED }
    }
}
