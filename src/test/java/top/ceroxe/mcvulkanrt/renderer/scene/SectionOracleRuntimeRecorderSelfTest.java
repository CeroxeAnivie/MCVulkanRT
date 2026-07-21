package top.ceroxe.mcvulkanrt.renderer.scene;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Dependency-free adversarial checks for bounded runtime oracle capture and replay. */
public final class SectionOracleRuntimeRecorderSelfTest {
    private SectionOracleRuntimeRecorderSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        require(SectionOracleRuntimeRecorder.enabled(), "runtime recorder self-test requires opt-in property");
        recordsIndependentContentBlasAndTlasDomains();
        classifiesOnlySnapshotProvableMutations();
        removesSectionsBeforeLaterPresentation();
        roundTripsBundleAndRejectsCaptureLoss();
        rejectsMalformedAndUnboundedPayloads();
    }

    private static void recordsIndependentContentBlasAndTlasDomains() {
        SectionOracleRuntimeRecorder.reset();
        SectionKey key = new SectionKey(0, 4, 0);
        SectionVoxelSnapshot snapshot = snapshot(key, 12, 0, 0);
        SectionRenderTrace trace = trace(key, 5L, 0);
        SectionOracleRuntimeRecorder.recordTracePair(snapshot, 5L, trace, trace, true);
        SectionOracleRuntimeRecorder.recordBlasActive(key, 5L, 100L);
        SectionOracleRuntimeRecorder.recordTlasBound(key, 5L, 7L);
        SectionOracleRuntimeRecorder.recordPublication(40L, 7L, Map.of(key, 5L));
        SectionOracleRuntimeRecorder.recordDispatch(200L, 40L);
        SectionOracleRuntimeRecorder.recordPresentation(200L, true);

        SectionOracleReplayBundle bundle = SectionOracleRuntimeRecorder.snapshot();
        require(bundle.events().size() == 1, "one accepted presentation must produce one replay event");
        SectionOracleReplay.Event event = bundle.events().getFirst();
        require(event.kind() == SectionOracleReplay.EventKind.LOAD, "first observed content must be a load");
        require(event.updates().getFirst().blasGeneration() == 100L,
                "BLAS generation must remain independent from content revision");
        require(bundle.replay().accepted(), "explicit BLAS/TLAS identities must replay successfully");
    }

    private static void classifiesOnlySnapshotProvableMutations() {
        SectionKey key = new SectionKey(0, 4, 0);
        recordRevision(key, snapshot(key, 12, 7, 0), 6L, 101L, 8L, 41L, 201L);
        SectionOracleReplay.Event fluid = SectionOracleRuntimeRecorder.snapshot().events().getLast();
        require(fluid.kind() == SectionOracleReplay.EventKind.FLUID_TICK,
                "fluid-only snapshot delta must be classified as a fluid tick");

        recordRevision(key, snapshot(key, 13, 7, 0), 7L, 102L, 9L, 42L, 202L);
        SectionOracleReplay.Event unknownSource = SectionOracleRuntimeRecorder.snapshot().events().getLast();
        require(unknownSource.kind() == SectionOracleReplay.EventKind.SOURCE_MUTATION,
                "an unlabelled block-state delta must not be guessed as DIG or PLACE");

        recordRevision(key, snapshot(key, 13, 7, 15), 8L, 103L, 10L, 43L, 203L);
        SectionOracleReplay.Event light = SectionOracleRuntimeRecorder.snapshot().events().getLast();
        require(light.kind() == SectionOracleReplay.EventKind.NEIGHBOR_LIGHT,
                "packed-light-only snapshot delta must be classified as neighbor lighting");
        require(SectionOracleRuntimeRecorder.snapshot().replay().accepted(),
                "classified mutation sequence must preserve replay causality");
    }

    private static void removesSectionsBeforeLaterPresentation() {
        SectionOracleRuntimeRecorder.recordPublication(44L, 11L, Map.of());
        SectionOracleRuntimeRecorder.recordDispatch(204L, 44L);
        SectionOracleRuntimeRecorder.recordPresentation(204L, true);
        SectionOracleReplay.Event unload = SectionOracleRuntimeRecorder.snapshot().events().getLast();
        require(unload.kind() == SectionOracleReplay.EventKind.UNLOAD, "empty publication must emit an unload");
        require(unload.removedSections().size() == 1, "unload must name the removed section exactly once");
        require(SectionOracleRuntimeRecorder.snapshot().replay().accepted(),
                "removed sections must not poison later presentation validation");
    }

    private static void roundTripsBundleAndRejectsCaptureLoss() throws IOException {
        SectionOracleReplayBundle expected = SectionOracleRuntimeRecorder.snapshot();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        SectionOracleReplayCodec.write(expected, bytes);
        SectionOracleReplayBundle actual = SectionOracleReplayCodec.read(
                new ByteArrayInputStream(bytes.toByteArray())
        );
        require(actual.events().size() == expected.events().size(), "codec must preserve event count");
        require(actual.replay().accepted(), "decoded complete evidence must replay");

        SectionOracleReplayBundle incomplete = new SectionOracleReplayBundle(
                SectionOracleReplayBundle.FORMAT_VERSION, 1L, 1L, 0L, List.of()
        );
        require(!incomplete.replay().accepted() && "captureIncomplete".equals(incomplete.replay().reason()),
                "capture loss must be a hard replay failure");
    }

    private static void rejectsMalformedAndUnboundedPayloads() throws IOException {
        expectIoFailure(() -> SectionOracleReplayCodec.read(new ByteArrayInputStream(new byte[]{0, 1, 2, 3})),
                "codec must reject malformed magic");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(bytes);
        data.writeInt(0x4D434F52);
        data.writeInt(SectionOracleReplayBundle.FORMAT_VERSION);
        data.writeLong(1L);
        data.writeLong(0L);
        data.writeLong(0L);
        data.writeInt(4_097);
        expectIoFailure(() -> SectionOracleReplayCodec.read(new ByteArrayInputStream(bytes.toByteArray())),
                "codec must reject an unbounded event count before allocation");
    }

    private static void recordRevision(
            SectionKey key,
            SectionVoxelSnapshot snapshot,
            long contentRevision,
            long blasGeneration,
            long tlasRevision,
            long publicationGeneration,
            long frameSequence
    ) {
        SectionRenderTrace trace = trace(key, contentRevision, (int) contentRevision);
        SectionOracleRuntimeRecorder.recordTracePair(snapshot, contentRevision, trace, trace, true);
        SectionOracleRuntimeRecorder.recordBlasActive(key, contentRevision, blasGeneration);
        SectionOracleRuntimeRecorder.recordTlasBound(key, contentRevision, tlasRevision);
        SectionOracleRuntimeRecorder.recordPublication(
                publicationGeneration, tlasRevision, Map.of(key, contentRevision)
        );
        SectionOracleRuntimeRecorder.recordDispatch(frameSequence, publicationGeneration);
        SectionOracleRuntimeRecorder.recordPresentation(frameSequence, true);
    }

    private static SectionVoxelSnapshot snapshot(SectionKey key, int blockState, int mediumAmount, int skyLight) {
        int count = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        int[] blockStates = new int[count];
        int[] fluidBlockStates = new int[count];
        int[] fluidTypes = new int[count];
        byte[] mediumAmounts = new byte[count];
        byte[] flowX = new byte[count];
        byte[] flowZ = new byte[count];
        int[] mapColors = new int[count];
        int[] tint0 = new int[count];
        int[] tint1 = new int[count];
        int[] tint2 = new int[count];
        int[] tint3 = new int[count];
        int[] fluidColors = new int[count];
        byte[] emissions = new byte[count];
        byte[] flags = new byte[count];
        byte[] shades = new byte[count];
        java.util.Arrays.fill(tint0, SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR);
        java.util.Arrays.fill(tint1, SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR);
        java.util.Arrays.fill(tint2, SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR);
        java.util.Arrays.fill(tint3, SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR);
        blockStates[0] = blockState;
        fluidBlockStates[0] = mediumAmount == 0 ? 0 : blockState;
        fluidTypes[0] = mediumAmount == 0 ? 0 : 1;
        mediumAmounts[0] = (byte) mediumAmount;
        mapColors[0] = SectionVoxelSnapshot.packMapColorAndLight(0x112233, skyLight, 0);
        flags[0] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE;
        return new SectionVoxelSnapshot(
                key, blockStates, fluidBlockStates, fluidTypes, mediumAmounts, flowX, flowZ,
                mapColors, tint0, tint1, tint2, tint3, fluidColors, emissions, flags, shades,
                false, mediumAmount != 0, null
        );
    }

    private static SectionRenderTrace trace(SectionKey key, long revision, int offset) {
        int[] positions = {offset, 0, 0, offset + 1, 0, 0, offset + 1, 1, 0, offset, 1, 0};
        SectionRenderTrace.Quad quad = new SectionRenderTrace.Quad(
                0, 12, 3, 0, positions,
                new int[8], new int[4], new int[4]
        );
        return new SectionRenderTrace(
                SectionRenderTrace.FORMAT_VERSION,
                SectionRenderTrace.Source.RT_PRE_UPLOAD,
                key,
                revision,
                List.of(quad)
        );
    }

    private static void expectIoFailure(IoOperation operation, String message) {
        try {
            operation.run();
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    @FunctionalInterface
    private interface IoOperation {
        void run() throws IOException;
    }
}
