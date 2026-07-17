package top.ceroxe.mcvulkanrt.renderer.oracle;

import java.util.Objects;

/** First-pixel final-color comparison with an explicit per-channel tolerance. */
public final class ForwardColorComparator {
    private ForwardColorComparator() {
    }

    public static Result compare(
            ForwardColorSnapshot expected,
            ForwardColorSnapshot actual,
            int channelTolerance
    ) {
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(actual, "actual");
        if (channelTolerance < 0 || channelTolerance > 255) {
            throw new IllegalArgumentException("channelTolerance must be in [0, 255]");
        }
        if (expected.width() != actual.width() || expected.height() != actual.height()) {
            return Result.difference("extent", -1, -1,
                    expected.width() + "x" + expected.height(), actual.width() + "x" + actual.height());
        }
        int[] expectedPixels = expected.rgba8();
        int[] actualPixels = actual.rgba8();
        for (int pixel = 0; pixel < expectedPixels.length; pixel++) {
            for (int channel = 0; channel < 4; channel++) {
                int shift = channel * 8;
                int expectedValue = expectedPixels[pixel] >>> shift & 0xff;
                int actualValue = actualPixels[pixel] >>> shift & 0xff;
                if (Math.abs(expectedValue - actualValue) > channelTolerance) {
                    return Result.difference(channelName(channel), pixel, channel,
                            Integer.toString(expectedValue), Integer.toString(actualValue));
                }
            }
        }
        return new Result(true, null);
    }

    private static String channelName(int channel) {
        return switch (channel) {
            case 0 -> "red";
            case 1 -> "green";
            case 2 -> "blue";
            case 3 -> "alpha";
            default -> throw new IllegalArgumentException("invalid channel");
        };
    }

    public record Result(boolean matches, Difference firstDifference) {
        private static Result difference(String field, int pixel, int channel, String expected, String actual) {
            return new Result(false, new Difference(field, pixel, channel, expected, actual));
        }
    }

    public record Difference(String field, int pixelIndex, int channelIndex, String expected, String actual) {
    }
}
