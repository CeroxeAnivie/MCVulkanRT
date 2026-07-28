package top.ceroxe.mcvulkanrt.integration.snapshot;

/** Direct contract checks for the live Minecraft model-tint adaptation boundary. */
public final class MinecraftSnapshotSourceColorSelfTest {
    private MinecraftSnapshotSourceColorSelfTest() {
    }

    public static void verifyArgbToRgbBoundary() {
        check(MinecraftSnapshotSource.rgb24(0xff12_3456) == 0x0012_3456,
                "opaque Minecraft model tint was not normalized to RGB24");
        check(MinecraftSnapshotSource.rgb24(0x7f98_7654) == 0x0098_7654,
                "partial alpha leaked into the immutable model tint payload");
        check(MinecraftSnapshotSource.rgb24(0x0012_3456) == 0x0012_3456,
                "an existing RGB24 value changed during normalization");
        check(MinecraftSectionHalo.ownerOffset(-2) == 0
                        && MinecraftSectionHalo.ownerOffset(-1) == 0
                        && MinecraftSectionHalo.ownerOffset(0) == 1
                        && MinecraftSectionHalo.ownerOffset(15) == 1
                        && MinecraftSectionHalo.ownerOffset(16) == 2
                        && MinecraftSectionHalo.ownerOffset(17) == 2,
                "Section halo did not preserve negative/positive Chunk boundaries");
        boolean rejected = false;
        try {
            MinecraftSectionHalo.ownerOffset(32);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "Section halo accepted an out-of-shape coordinate");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
