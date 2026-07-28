package top.ceroxe.mcvulkanrt.integration.asset;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.resources.metadata.animation.AnimationFrame;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.resources.Identifier;
import top.ceroxe.rt.renderer.api.TextureAsset;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

/** Direct CPU oracle against target-26.2 SpriteContents metadata and interpolation shader. */
final class RtSpriteAnimationOracle {
    private static final String SHADER =
            "assets/minecraft/shaders/core/animate_sprite_interpolate.fsh";

    private RtSpriteAnimationOracle() {
    }

    static void verify() {
        verifyTargetShaderContract();
        NativeImage image = new NativeImage(2, 1, false);
        image.setPixel(0, 0, 0xffff_0000);
        image.setPixel(1, 0, 0xff00_00ff);
        AnimationMetadataSection metadata = new AnimationMetadataSection(
                Optional.of(List.of(
                        new AnimationFrame(1, Optional.of(2)),
                        new AnimationFrame(1),
                        new AnimationFrame(0, Optional.of(6))
                )),
                Optional.of(1), Optional.of(1), 4, true
        );
        try (SpriteContents contents = new SpriteContents(
                Identifier.withDefaultNamespace("mcvulkanrt_oracle/animation"),
                new FrameSize(1, 1), image, Optional.of(metadata), List.of(), Optional.empty())) {
            Object animation = field(contents, "animatedTexture");
            check(animation != null && (boolean) field(animation, "interpolateFrames"),
                    "target SpriteContents did not preserve interpolation metadata");
            List<?> targetFrames = (List<?>) field(animation, "frames");
            int[] indices = new int[targetFrames.size()];
            int[] durations = new int[targetFrames.size()];
            for (int index = 0; index < targetFrames.size(); index++) {
                Object frame = targetFrames.get(index);
                indices[index] = (int) field(frame, "index");
                durations[index] = (int) field(frame, "time");
            }
            check(java.util.Arrays.equals(indices, new int[]{1, 1, 0})
                            && java.util.Arrays.equals(durations, new int[]{2, 4, 6}),
                    "target SpriteContents changed frame order, repeated IDs, or default duration");

            RtAnimatedTextureTimeline timeline = RtAnimatedTextureTimeline.create(
                    "test:target-26.2-animation", 73L, 1, 1,
                    indices, durations, true,
                    new byte[][]{
                            {(byte) 255, 0, 0, (byte) 255},
                            {0, 0, (byte) 255, (byte) 255}
                    }
            );
            check(timeline.phaseCount() == 12,
                    "target frame durations did not expand to the exact vanilla tick schedule");
            check(timeline.phase(0) == timeline.phase(1)
                            && timeline.phase(1) == timeline.phase(2),
                    "repeated target frame IDs created a false animation update");
            checkPixel(timeline.phase(3), 64, 0, 191, 255);
            checkPixel(timeline.phase(4), 128, 0, 128, 255);
            checkPixel(timeline.phase(5), 191, 0, 64, 255);
            checkPixel(timeline.phase(7), 213, 0, 42, 255);
            checkPixel(timeline.phase(11), 43, 0, 212, 255);
            for (int phase = 0; phase < timeline.phaseCount(); phase++) {
                check(timeline.phase(phase).id() == 73L,
                        "target animation phase changed its stable texture ID");
            }
            RtAssetAnimationClock clock = new RtAssetAnimationClock(91L, timeline);
            for (int tick = 0; tick < timeline.phaseCount(); tick++) clock.tick();
            check(clock.snapshot().dirtyTextures() == 0,
                    "one complete target animation loop retained false texture debt");
        }
    }

    private static void verifyTargetShaderContract() {
        try (InputStream stream = RtSpriteAnimationOracle.class.getClassLoader()
                .getResourceAsStream(SHADER)) {
            check(stream != null, "target animation interpolation shader is absent from runtime");
            String source = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            check(source.contains("textureLod(CurrentSprite")
                            && source.contains("textureLod(NextSprite")
                            && source.contains("mix(currentColor, nextColor, fAnimationProgress)"),
                    "target interpolation shader no longer implements the audited color mix");
        } catch (IOException failure) {
            throw new AssertionError("target animation shader could not be read", failure);
        }
    }

    private static Object field(Object owner, String name) {
        try {
            Field field = owner.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(owner);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("target animation field changed: " + name, failure);
        }
    }

    private static void checkPixel(
            TextureAsset texture, int red, int green, int blue, int alpha
    ) {
        ByteBuffer pixels = texture.rgba8();
        check(Byte.toUnsignedInt(pixels.get()) == red
                        && Byte.toUnsignedInt(pixels.get()) == green
                        && Byte.toUnsignedInt(pixels.get()) == blue
                        && Byte.toUnsignedInt(pixels.get()) == alpha,
                "RGBA8_UNORM animation output diverged from target-26.2 interpolation");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
