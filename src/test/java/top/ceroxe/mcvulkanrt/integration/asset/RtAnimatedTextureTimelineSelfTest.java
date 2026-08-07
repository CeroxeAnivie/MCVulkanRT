package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.rt.renderer.api.TextureAsset;

import java.nio.ByteBuffer;

/** Exact schedule, interpolation and fixed-memory checks for the detached animation timeline. */
final class RtAnimatedTextureTimelineSelfTest {
    private RtAnimatedTextureTimelineSelfTest() {
    }

    static void verify() {
        byte[][] frames = {
                {(byte) 255, 0, 0, (byte) 255},
                {0, 0, (byte) 255, (byte) 255}
        };
        RtAnimatedTextureTimeline interpolated = RtAnimatedTextureTimeline.create(
                "test:animated", 7L, 1, 1,
                new int[]{1, 0}, new int[]{2, 1}, true, frames);
        check(interpolated.phaseCount() == 3 && interpolated.retainedPixelBytes() == 12L,
                "interpolated animation retained the wrong bounded phase inventory");
        checkPixel(interpolated.phase(0), 0, 0, 255, 255);
        checkPixel(interpolated.phase(1), 128, 0, 128, 255);
        checkPixel(interpolated.phase(2), 255, 0, 0, 255);
        for (int phase = 0; phase < interpolated.phaseCount(); phase++) {
            check(interpolated.phase(phase).id() == 7L,
                    "animation phase changed the stable public texture ID");
        }

        RtAnimatedTextureTimeline stepped = RtAnimatedTextureTimeline.create(
                "test:stepped", 8L, 1, 1,
                new int[]{0, 1}, new int[]{3, 2}, false, frames);
        check(stepped.phaseCount() == 5 && stepped.retainedPixelBytes() == 8L,
                "stepped animation duplicated unchanged frame payload");
        check(stepped.phase(0) == stepped.phase(1) && stepped.phase(1) == stepped.phase(2),
                "stepped duration did not reuse one immutable texture asset");
        verifyClockCoalescing(stepped);

        RtAnimatedTextureTimeline quantized = RtAnimatedTextureTimeline.create(
                "test:vanilla-progress-quantization", 9L, 1, 1,
                new int[]{0, 1}, new int[]{6, 1}, true, frames);
        checkPixel(quantized.phase(1), 213, 0, 42, 255);
        checkPixel(quantized.phase(5), 43, 0, 212, 255);

        byte[][] mipFrames = {solidMipChain((byte) 0xff, (byte) 0x00),
                solidMipChain((byte) 0x00, (byte) 0xff)};
        RtAnimatedTextureTimeline mipmapped = RtAnimatedTextureTimeline.create(
                "test:mipmapped", 11L, 2, 2, 2,
                new int[]{0, 1}, new int[]{2, 1}, true, mipFrames
        );
        check(mipmapped.initialTexture().mipLevelCount() == 2
                        && mipmapped.initialTexture().rgba8().remaining() == 20,
                "animated sprite lost its complete mip chain");

        expectInvalid(() -> RtAnimatedTextureTimeline.create(
                "test:unbounded", 10L, 1, 1,
                new int[]{0, 1}, new int[]{RtAnimatedTextureTimeline.MAX_PHASES, 1},
                false, frames));
    }

    private static byte[] solidMipChain(byte red, byte blue) {
        byte[] pixels = new byte[20];
        for (int offset = 0; offset < pixels.length; offset += 4) {
            pixels[offset] = red;
            pixels[offset + 2] = blue;
            pixels[offset + 3] = (byte) 0xff;
        }
        return pixels;
    }

    private static void verifyClockCoalescing(RtAnimatedTextureTimeline timeline) {
        RtAssetAnimationClock clock = new RtAssetAnimationClock(11L, timeline);
        clock.tick();
        clock.tick();
        check(clock.snapshot().dirtyTextures() == 0,
                "unchanged stepped phase created texture-update debt");
        clock.tick();
        check(clock.snapshot().dirtyTextures() == 1,
                "real frame transition did not create texture-update debt");
        check(clock.drainTo((generation, texture) -> false, 1) == 0
                        && clock.snapshot().dirtyTextures() == 1,
                "sink backpressure consumed animation debt");
        clock.tick();
        clock.tick();
        check(clock.snapshot().dirtyTextures() == 0
                        && clock.snapshot().coalescedChanges() == 1L,
                "animation cycle did not cancel an update that returned to the published phase");

        clock.tick();
        clock.tick();
        clock.tick();
        long[] accepted = new long[2];
        check(clock.drainTo((generation, texture) -> {
            accepted[0] = generation;
            accepted[1] = texture.id();
            return true;
        }, 1) == 1 && accepted[0] == 11L && accepted[1] == 8L
                        && clock.snapshot().dirtyTextures() == 0,
                "latest animation phase did not hand off exactly once");
    }

    private static void checkPixel(
            TextureAsset texture,
            int red,
            int green,
            int blue,
            int alpha
    ) {
        ByteBuffer pixels = texture.rgba8();
        check(Byte.toUnsignedInt(pixels.get()) == red
                        && Byte.toUnsignedInt(pixels.get()) == green
                        && Byte.toUnsignedInt(pixels.get()) == blue
                        && Byte.toUnsignedInt(pixels.get()) == alpha,
                "animation phase pixels diverged from the vanilla tick blend");
    }

    private static void expectInvalid(Runnable action) {
        try {
            action.run();
            throw new AssertionError("invalid animation timeline was accepted");
        } catch (IllegalArgumentException expected) {
            // Expected fail-closed path.
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
