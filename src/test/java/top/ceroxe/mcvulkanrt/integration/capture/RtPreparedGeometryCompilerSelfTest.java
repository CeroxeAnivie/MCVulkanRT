package top.ceroxe.mcvulkanrt.integration.capture;

import com.mojang.blaze3d.PrimitiveTopology;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import top.ceroxe.mcvulkanrt.integration.asset.RtStableAssetIdLedger;

/** Direct final-geometry Oracle for topology, coordinates, deltas, bounds, and generations. */
public final class RtPreparedGeometryCompilerSelfTest {
    private static final RtVertexLayout POSITION_ONLY =
            new RtVertexLayout(12, 0, -1, -1, -1, -1);

    private RtPreparedGeometryCompilerSelfTest() {
    }

    public static void main(String[] arguments) {
        topologyOracle();
        malformedInputFailsClosed();
        publicDrawOwnsItsInputs();
        cameraRelativeGeometryBecomesStableWorldGeometry();
        compilerPublishesSelfContainedSnapshots();
        compilerBoundsDrawCount();
        captureDemandIsBoundedAndRecoverable();
        System.out.println("CAPTURE_FIRST_PREPARED_GEOMETRY_PASS topology=true camera=true "
                + "latestWinsClosure=true generation=true bounds=true demand=true");
    }

    private static void topologyOracle() {
        equal(RtPreparedGeometryTopology.triangleIndices(PrimitiveTopology.TRIANGLES, 6),
                0, 1, 2, 3, 4, 5);
        equal(RtPreparedGeometryTopology.triangleIndices(PrimitiveTopology.QUADS, 4),
                0, 1, 2, 0, 2, 3);
        equal(RtPreparedGeometryTopology.triangleIndices(PrimitiveTopology.TRIANGLE_STRIP, 4),
                0, 1, 2, 2, 1, 3);
        equal(RtPreparedGeometryTopology.triangleIndices(PrimitiveTopology.TRIANGLE_FAN, 4),
                0, 1, 2, 0, 2, 3);
        check(RtPreparedGeometryTopology.triangleIndices(PrimitiveTopology.LINES, 4).length == 0,
                "non-triangle topology produced RT indices");
        expectFailure(() -> RtPreparedGeometryTopology.triangleIndices(
                PrimitiveTopology.TRIANGLES, 4));
        expectFailure(() -> RtPreparedGeometryTopology.triangleIndices(
                PrimitiveTopology.QUADS, 5));
    }

    private static void malformedInputFailsClosed() {
        expectFailure(() -> new RtVertexLayout(12, 4, -1, -1, -1, -1));
        expectFailure(() -> new RtPreparedGeometryDraw(
                POSITION_ONLY, vertices(0.0F), new int[]{0, 1, 3}, material(1L), null
        ));
        expectFailure(() -> new RtPreparedGeometryDraw(
                POSITION_ONLY, new byte[13], new int[]{0, 1, 2}, material(1L), null
        ));
    }

    private static void publicDrawOwnsItsInputs() {
        byte[] vertices = vertices(0.0F);
        int[] indices = {0, 1, 2};
        RtPreparedGeometryDraw draw = new RtPreparedGeometryDraw(
                POSITION_ONLY, vertices, indices, material(1L), null
        );
        vertices[0] ^= 0x7f;
        indices[0] = 2;
        check(draw.vertexBytes()[0] != vertices[0] && draw.triangleIndices()[0] == 0,
                "public prepared draw retained caller-owned mutable arrays");
        byte[] exposed = draw.vertexBytes();
        exposed[0] ^= 0x7f;
        check(draw.vertexBytes()[0] != exposed[0],
                "prepared draw exposed its owned vertex storage");
    }

    private static void cameraRelativeGeometryBecomesStableWorldGeometry() {
        RtPreparedGeometryDraw draw = draw(1L, 0.0F);
        RtPreparedGeometryFrame frame = frame(1L, 1L, 100.0D, 64.0D, -50.0D, List.of(draw));
        var mesh = RtPreparedGeometryCompiler.mesh(
                RtStableAssetIdLedger.preparedMesh(1), draw,
                RtStableAssetIdLedger.preparedMaterial(1), frame
        );
        near(mesh.positions().get(0), 100.0F, "world x0");
        near(mesh.positions().get(1), 64.0F, "world y0");
        near(mesh.positions().get(2), -50.0F, "world z0");
        near(mesh.positions().get(3), 101.0F, "world x1");
        near(mesh.positions().get(7), 65.0F, "world y2");
    }

    private static void compilerPublishesSelfContainedSnapshots() {
        RtPreparedGeometryCompiler compiler = new RtPreparedGeometryCompiler();
        try {
            RtPreparedGeometryDraw firstDraw = draw(1L, 0.0F);
            RtPreparedGeometryCompiler.Result first = compiler.compile(
                    frame(1L, 1L, 100.0D, 64.0D, -50.0D, List.of(firstDraw)), 7L
            );
            check(first.status() == RtPreparedGeometryCompiler.Status.READY
                            && first.snapshot().materialCount() == 1
                            && first.snapshot().meshCount() == 1
                            && first.snapshot().instanceCount() == 1,
                    "initial prepared scene was not a complete dependency closure: " + first);

            // Moving the camera while shifting camera-relative vertices by the inverse amount
            // preserves exact world positions and must not rebuild a static mesh.
            RtPreparedGeometryDraw cameraShifted = draw(1L, -1.0F);
            RtPreparedGeometryCompiler.Result unchanged = compiler.compile(
                    frame(2L, 1L, 101.0D, 64.0D, -50.0D, List.of(cameraShifted)), 7L
            );
            check(unchanged.status() == RtPreparedGeometryCompiler.Status.UNCHANGED,
                    "camera-only motion rebuilt final world geometry: " + unchanged);

            RtPreparedGeometryDraw moved = drawWithVertexDelta(1L, -1.0F, 0.25F);
            RtPreparedGeometryCompiler.Result changed = compiler.compile(
                    frame(3L, 1L, 101.0D, 64.0D, -50.0D, List.of(moved)), 7L
            );
            check(changed.status() == RtPreparedGeometryCompiler.Status.READY
                            && changed.snapshot().meshCount() == 1
                            && changed.snapshot().instanceCount() == 1
                            && changed.snapshot().materialCount() == 1
                            && changed.snapshot().material(0) == first.snapshot().material(0)
                            && !changed.snapshot().mesh(0).equals(first.snapshot().mesh(0))
                            && changed.snapshot().instance(0).equals(first.snapshot().instance(0)),
                    "changed geometry did not retain a complete reusable closure: " + changed);

            RtPreparedGeometryDraw reloaded = draw(2L, -0.75F);
            RtPreparedGeometryCompiler.Result generation = compiler.compile(
                    frame(4L, 2L, 101.0D, 64.0D, -50.0D, List.of(reloaded)), 7L
            );
            check(generation.status() == RtPreparedGeometryCompiler.Status.READY
                            && generation.snapshot().materialCount() == 1
                            && generation.snapshot().meshCount() == 1
                            && generation.snapshot().instanceCount() == 1,
                    "resource generation did not publish a complete closure: " + generation);

            RtPreparedGeometryCompiler.Result removed = compiler.compile(
                    frame(5L, 2L, 101.0D, 64.0D, -50.0D, List.of()), 7L
            );
            check(removed.status() == RtPreparedGeometryCompiler.Status.READY
                            && removed.snapshot().textureCount() == 0
                            && removed.snapshot().materialCount() == 0
                            && removed.snapshot().meshCount() == 0
                            && removed.snapshot().instanceCount() == 0,
                    "empty prepared scene was not an authoritative closure: " + removed);
        } finally {
            compiler.close();
        }
    }

    private static void compilerBoundsDrawCount() {
        RtPreparedGeometryDraw draw = draw(1L, 0.0F);
        ArrayList<RtPreparedGeometryDraw> draws = new ArrayList<>(4_097);
        for (int index = 0; index < 4_097; index++) draws.add(draw);
        RtPreparedGeometryCompiler compiler = new RtPreparedGeometryCompiler();
        try {
            RtPreparedGeometryCompiler.Result result = compiler.compile(
                    frame(1L, 1L, 0.0D, 0.0D, 0.0D, draws), 1L
            );
            check(result.status() == RtPreparedGeometryCompiler.Status.BLOCKED,
                    "draw-count overflow did not fail closed");
        } finally {
            compiler.close();
        }
    }

    private static void captureDemandIsBoundedAndRecoverable() {
        RtPreparedCaptureDemand demand = new RtPreparedCaptureDemand();
        check(demand.requested() && demand.tryClaim() && !demand.tryClaim(),
                "initial prepared capture demand was not exactly one permit");
        demand.request();
        demand.request();
        check(demand.tryClaim() && !demand.tryClaim(),
                "duplicate prepared capture requests expanded the bounded permit");
        demand.request();
        demand.close();
        demand.request();
        check(!demand.requested() && !demand.tryClaim(),
                "closed prepared capture demand was reopened by a late Provider callback");
    }

    private static RtPreparedGeometryDraw draw(long generation, float xOffset) {
        return new RtPreparedGeometryDraw(
                POSITION_ONLY, vertices(xOffset), new int[]{0, 1, 2},
                material(generation), null
        );
    }

    private static RtPreparedGeometryDraw drawWithVertexDelta(
            long generation, float xOffset, float thirdVertexX
    ) {
        byte[] values = vertices(xOffset);
        ByteBuffer buffer = ByteBuffer.wrap(values).order(ByteOrder.nativeOrder());
        buffer.putFloat(24, thirdVertexX);
        return new RtPreparedGeometryDraw(
                POSITION_ONLY, values, new int[]{0, 1, 2}, material(generation), null
        );
    }

    private static byte[] vertices(float xOffset) {
        return ByteBuffer.allocate(36).order(ByteOrder.nativeOrder())
                .putFloat(xOffset).putFloat(0.0F).putFloat(0.0F)
                .putFloat(xOffset + 1.0F).putFloat(0.0F).putFloat(0.0F)
                .putFloat(xOffset).putFloat(1.0F).putFloat(0.0F)
                .array();
    }

    private static RtPreparedMaterialDefinition material(long generation) {
        return new RtPreparedMaterialDefinition(
                generation, 0, "oracle", "minecraft:oracle", null,
                RtPreparedBlendMode.OPAQUE, RtPreparedSampler.SOURCE_DEFAULT,
                -1.0F, false, false, false, false, false, false, false, false,
                0, true, true, 0, 0x0f, 0.0F, 0.0F
        );
    }

    private static RtPreparedGeometryFrame frame(
            long frameSequence,
            long resourceGeneration,
            double cameraX,
            double cameraY,
            double cameraZ,
            List<RtPreparedGeometryDraw> draws
    ) {
        long retained = 0L;
        for (RtPreparedGeometryDraw draw : draws) {
            retained = Math.addExact(retained, draw.retainedBytes());
        }
        return new RtPreparedGeometryFrame(
                frameSequence, resourceGeneration, cameraX, cameraY, cameraZ,
                draws, 0, retained
        );
    }

    private static void equal(int[] actual, int... expected) {
        check(Arrays.equals(actual, expected),
                "topology mismatch expected=" + Arrays.toString(expected)
                        + " actual=" + Arrays.toString(actual));
    }

    private static void near(float actual, float expected, String field) {
        check(Math.abs(actual - expected) <= 1.0e-6F,
                field + " expected=" + expected + " actual=" + actual);
    }

    private static void expectFailure(Runnable operation) {
        try {
            operation.run();
            throw new AssertionError("malformed prepared geometry was accepted");
        } catch (IllegalArgumentException expected) {
            // Expected fail-closed contract.
        }
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
