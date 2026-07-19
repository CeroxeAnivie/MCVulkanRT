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
        buildsPackedBoundaryWithoutDenseIngress();
        buildsPackedCapturedBlockStates();
        rejectsInvalidMagic();
    }

    private static void buildsPackedCapturedBlockStates() {
        CapturedSectionBlockStates.Builder builder = CapturedSectionBlockStates.builder();
        builder.setBlockStateId(2, 3, 4, 123);
        builder.setBlockStateId(-1, 3, 4, 456);
        builder.setBlockStateId(-2, 3, 4, 789);
        CapturedSectionBlockStates states = builder.build();

        require(states.blockStateIdAt(2, 3, 4) == 123, "captured center state was not published");
        require(states.blockStateIdAt(-1, 3, 4) == 456, "captured geometry boundary was not published");
        require(states.blockStateIdAt(-2, 3, 4) == 789, "captured AO boundary was not published");
        require(states.blockStateIdAt(0, 0, 0) == 0, "unset center state must retain the default id");

        CapturedSectionBlockStates empty = CapturedSectionBlockStates.builder().build();
        require(empty.estimatedRetainedBytes() == Integer.BYTES * 2L,
                "uniform captured state pages must publish singleton storage");
        try {
            states.blockStateIdAt(18, 18, 18);
            throw new AssertionError("captured state volume accepted an unavailable coordinate");
        } catch (IndexOutOfBoundsException expected) {
            // The worker may only read the center and the declared mesher shell.
        }
        try {
            builder.build();
            throw new AssertionError("captured state builder allowed a second publication");
        } catch (IllegalStateException expected) {
            // One builder owns exactly one immutable publication.
        }
        builder.reset();
        builder.reset();
        builder.setBlockStateId(0, 0, 0, 999);
        CapturedSectionBlockStates reused = builder.build();
        require(reused.blockStateIdAt(0, 0, 0) == 999,
                "reset captured-state builder must publish its new generation");
        require(reused.blockStateIdAt(2, 3, 4) == 0,
                "reset captured-state builder must clear previous center staging");
        require(states.blockStateIdAt(2, 3, 4) == 123,
                        "reusing captured-state staging must not mutate its previous publication");

        CapturedSectionBlockStates.Builder identicalBuilder = CapturedSectionBlockStates.builder();
        identicalBuilder.setBlockStateId(2, 3, 4, 123);
        identicalBuilder.setBlockStateId(-1, 3, 4, 456);
        identicalBuilder.setBlockStateId(-2, 3, 4, 789);
        CapturedSectionBlockStates identical = identicalBuilder.build();
        require(states.sharedPageCount(identical) == 2,
                "stable compact capture must reuse center and boundary page identities");
        CapturedSectionBlockStates.Builder centerChangedBuilder = CapturedSectionBlockStates.builder();
        centerChangedBuilder.setBlockStateId(2, 3, 4, 124);
        centerChangedBuilder.setBlockStateId(-1, 3, 4, 456);
        centerChangedBuilder.setBlockStateId(-2, 3, 4, 789);
        CapturedSectionBlockStates centerChanged = centerChangedBuilder.build();
        require(states.sharedPageCount(centerChanged) == 1,
                "changing only compact center content must retain the stable boundary page identity");
    }

    private static void buildsPackedBoundaryWithoutDenseIngress() {
        SectionBoundarySnapshot.Builder builder = SectionBoundarySnapshot.builder();
        int geometryIndex = SectionBoundarySnapshot.geometrySampleIndex(-1, 5, 7);
        int lightIndex = SectionBoundarySnapshot.lightSampleIndex(-2, 5, 7);
        builder.setBlockStateId(geometryIndex, 77);
        builder.setFluidBlockStateId(geometryIndex, 78);
        builder.setFluidTypeId(geometryIndex, 9);
        builder.setFluidAmount(geometryIndex, (byte) 6);
        builder.setGeometryMaterialFlags(geometryIndex, (byte) 3);
        builder.setPackedMapColor(lightIndex, 0x1234_5678);
        builder.setLightEmission(lightIndex, (byte) 12);
        builder.setLightMaterialFlags(lightIndex, (byte) 5);
        builder.setShadeBrightness(lightIndex, (byte) 201);
        SectionBoundarySnapshot boundary = builder.build();

        require(boundary.blockStateIdAt(-1, 5, 7) == 77, "packed builder lost block state");
        require(boundary.fluidBlockStateIdAt(-1, 5, 7) == 78, "packed builder lost fluid state");
        require(boundary.fluidTypeIdAt(-1, 5, 7) == 9, "packed builder lost fluid family");
        require(boundary.fluidAmountAt(-1, 5, 7) == 6, "packed builder lost fluid amount");
        require(boundary.geometryMaterialFlagsAt(-1, 5, 7) == 3, "packed builder lost material flags");
        require(boundary.packedMapColorAt(-2, 5, 7) == 0x1234_5678, "packed builder lost light payload");
        require(boundary.lightEmissionAt(-2, 5, 7) == 12, "packed builder lost emission");
        require(boundary.lightMaterialFlagsAt(-2, 5, 7) == 5, "packed builder lost light flags");
        require(boundary.shadeBrightnessAt(-2, 5, 7) == 201, "packed builder lost shade");

        int[] aliasedStates = new int[SectionBoundarySnapshot.geometrySampleCount()];
        byte[] aliasedGeometryBytes = new byte[SectionBoundarySnapshot.geometrySampleCount()];
        int[] aliasedLightInts = new int[SectionBoundarySnapshot.lightSampleCount()];
        byte[] aliasedLightBytes = new byte[SectionBoundarySnapshot.lightSampleCount()];
        aliasedStates[geometryIndex] = 912;
        SectionBoundarySnapshot defensive = new SectionBoundarySnapshot(
                aliasedStates, aliasedStates, aliasedStates, aliasedGeometryBytes, aliasedGeometryBytes,
                aliasedLightInts, aliasedLightBytes, aliasedLightBytes, aliasedLightBytes
        );
        aliasedStates[geometryIndex] = 0;
        require(defensive.blockStateIdAt(-1, 5, 7) == 912,
                "public boundary construction must not expose raw-array ownership transfer");

        SectionBoundarySnapshot empty = SectionBoundarySnapshot.builder().build();
        require(empty.estimatedRetainedBytes() == Integer.BYTES * 4L + 5L,
                "uniform boundary lanes must publish singleton storage");
        try {
            builder.build();
            throw new AssertionError("boundary builder allowed a second publication");
        } catch (IllegalStateException expected) {
            // One builder owns exactly one immutable publication.
        }
        builder.reset();
        builder.reset();
        builder.setBlockStateId(geometryIndex, 177);
        builder.setFluidAmount(geometryIndex, (byte) 9);
        SectionBoundarySnapshot reused = builder.build();
        require(reused.blockStateIdAt(-1, 5, 7) == 177 && reused.fluidAmountAt(-1, 5, 7) == 9,
                "reset boundary builder must publish its new generation");
        require(reused.fluidBlockStateIdAt(-1, 5, 7) == 0
                        && reused.packedMapColorAt(-2, 5, 7) == 0,
                "reset boundary builder must clear all previous page staging");
        require(boundary.blockStateIdAt(-1, 5, 7) == 77
                        && boundary.fluidAmountAt(-1, 5, 7) == 6
                        && boundary.packedMapColorAt(-2, 5, 7) == 0x1234_5678,
                "reusing boundary staging must not mutate its previous publication");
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
