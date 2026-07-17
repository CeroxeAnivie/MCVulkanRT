package top.ceroxe.mcvulkanrt.renderer.scene;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** Dependency-free transport checks for cross-JVM headless Oracle inputs. */
public final class SectionVoxelSnapshotCodecSelfTest {
    private SectionVoxelSnapshotCodecSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        roundTripsCenterAndBoundary();
        rejectsInvalidMagic();
    }

    private static void roundTripsCenterAndBoundary() throws IOException {
        SectionVoxelSnapshot expected = snapshot();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        SectionVoxelSnapshotCodec.write(expected, bytes);
        SectionVoxelSnapshot actual = SectionVoxelSnapshotCodec.read(new ByteArrayInputStream(bytes.toByteArray()));
        require(actual.key().equals(expected.key()), "section key must round-trip");
        require(actual.blockStateIdAt(2, 3, 4) == 12345, "block state must round-trip");
        require(actual.fluidFlowXAt(2, 3, 4) == 7 && actual.fluidFlowZAt(2, 3, 4) == -6,
                "fluid flow must round-trip");
        require(actual.blockTintLayerColorAt(2, 3, 4, 3) == 0x334455,
                "all tint layers must round-trip");
        SectionBoundarySnapshot boundary = actual.capturedBoundary();
        require(boundary != null, "boundary must round-trip");
        require(boundary.blockStateIdAt(-1, 0, 0) == 9876, "boundary state must round-trip");
        require(boundary.packedMapColorAt(-2, 0, 0) == SectionVoxelSnapshot.packMapColorAndLight(0x112233, 14, 3),
                "boundary light must round-trip");
    }

    private static void rejectsInvalidMagic() {
        try {
            SectionVoxelSnapshotCodec.read(new ByteArrayInputStream(new byte[]{0, 1, 2, 3}));
            throw new AssertionError("codec accepted malformed snapshot magic");
        } catch (IOException expected) {
            // Expected.
        }
    }

    private static SectionVoxelSnapshot snapshot() {
        int count = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        int[] states = new int[count];
        int[] fluidStates = new int[count];
        int[] fluidTypes = new int[count];
        byte[] amounts = new byte[count];
        byte[] flowX = new byte[count];
        byte[] flowZ = new byte[count];
        int[] mapColors = new int[count];
        int[] tint0 = filledInts(count, SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR);
        int[] tint1 = filledInts(count, SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR);
        int[] tint2 = filledInts(count, SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR);
        int[] tint3 = filledInts(count, SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR);
        int[] fluidMapColors = new int[count];
        byte[] emissions = new byte[count];
        byte[] materialFlags = new byte[count];
        byte[] shades = new byte[count];
        int index = SectionVoxelSnapshot.localBlockIndex(2, 3, 4);
        states[index] = 12345;
        fluidStates[index] = 12346;
        fluidTypes[index] = 42;
        amounts[index] = 6;
        flowX[index] = 7;
        flowZ[index] = -6;
        mapColors[index] = SectionVoxelSnapshot.packMapColorAndLight(0x010203, 11, 4);
        tint3[index] = 0x334455;
        fluidMapColors[index] = SectionVoxelSnapshot.packMapColorAndLight(0x667788, 10, 5);
        emissions[index] = 12;
        materialFlags[index] = (byte) SectionVoxelSnapshot.FLAG_LIQUID;
        shades[index] = (byte) 200;
        return new SectionVoxelSnapshot(new SectionKey(7, -2, 9), states, fluidStates, fluidTypes,
                amounts, flowX, flowZ, mapColors, tint0, tint1, tint2, tint3, fluidMapColors,
                emissions, materialFlags, shades, false, true, boundary());
    }

    private static SectionBoundarySnapshot boundary() {
        int geometryCount = SectionBoundarySnapshot.geometrySampleCount();
        int[] states = new int[geometryCount];
        int[] fluidStates = new int[geometryCount];
        int[] fluidTypes = new int[geometryCount];
        byte[] amounts = new byte[geometryCount];
        byte[] geometryFlags = new byte[geometryCount];
        states[SectionBoundarySnapshot.geometrySampleIndex(-1, 0, 0)] = 9876;
        int lightCount = SectionBoundarySnapshot.lightSampleCount();
        int[] mapColors = new int[lightCount];
        byte[] emissions = new byte[lightCount];
        byte[] lightFlags = new byte[lightCount];
        byte[] shades = new byte[lightCount];
        mapColors[SectionBoundarySnapshot.lightSampleIndex(-2, 0, 0)] =
                SectionVoxelSnapshot.packMapColorAndLight(0x112233, 14, 3);
        return new SectionBoundarySnapshot(states, fluidStates, fluidTypes, amounts, geometryFlags,
                mapColors, emissions, lightFlags, shades);
    }

    private static int[] filledInts(int count, int value) {
        int[] values = new int[count];
        Arrays.fill(values, value);
        return values;
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
