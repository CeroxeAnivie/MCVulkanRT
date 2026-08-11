package top.ceroxe.mcvulkanrt.integration.capture;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/** Host-only proof of Minecraft's padded nearest/clamp atlas blit and fail-closed bounds. */
public final class RtBlockAtlasAssemblerSelfTest {
    private RtBlockAtlasAssemblerSelfTest() {
    }

    public static void main(String[] args) {
        ByteBuffer source = ByteBuffer.allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder());
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                int value = (y * 4 + x) + 1;
                int offset = (y * 4 + x) * 4;
                source.put(offset, (byte) value);
                source.put(offset + 1, (byte) 2);
                source.put(offset + 2, (byte) 3);
                source.put(offset + 3, (byte) 0xff);
            }
        }
        RtResolvedTexture result = RtBlockAtlasAssembler.assemble(
                7L, 1L, 8, 8, 1,
                List.of(new RtBlockAtlasAssembler.Sprite(
                        2, 2, 1, 4, 4, 0, 1,
                        List.of(new RtBlockAtlasAssembler.Mip(4, 4, source)))));
        require(result.width() == 8 && result.height() == 8, "atlas extent changed");
        ByteBuffer pixels = result.rgba8();
        // The padded 6x6 destination starts at (2,2). Its outer ring clamps to the source edges.
        require(channel(pixels, 2, 2, 8) == 1, "top-left padding did not clamp");
        require(channel(pixels, 3, 3, 8) == 1, "first interior pixel diverged");
        require(channel(pixels, 6, 6, 8) == 16, "last interior pixel diverged");
        require(channel(pixels, 7, 7, 8) == 16, "bottom-right padding did not clamp");

        expectFailure(() -> RtBlockAtlasAssembler.assemble(
                7L, 1L, 8, 8, 2,
                List.of(new RtBlockAtlasAssembler.Sprite(
                        2, 2, 1, 4, 4, 0, 1,
                        List.of(new RtBlockAtlasAssembler.Mip(4, 4, source))))),
                "short sprite mip chain accepted");
        System.out.printf("G4_ATLAS_ASSEMBLER_PASS bytes=%d fingerprint=0x%x%n",
                pixels.remaining(), result.contentFingerprint());
    }

    private static int channel(ByteBuffer pixels, int x, int y, int width) {
        return Byte.toUnsignedInt(pixels.get((y * width + x) * 4));
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
