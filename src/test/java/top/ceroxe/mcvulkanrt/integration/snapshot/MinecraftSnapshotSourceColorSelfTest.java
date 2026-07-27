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
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
