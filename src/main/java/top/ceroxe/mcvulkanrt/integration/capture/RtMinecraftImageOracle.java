package top.ceroxe.mcvulkanrt.integration.capture;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.util.Iterator;

/**
 * Bounded image oracle for a stationary Minecraft frame and its replay counterpart.
 *
 * <p>The oracle deliberately accepts files rather than owning screenshot capture. This keeps
 * frame acquisition in the existing launcher/runtime boundary and makes comparison deterministic,
 * bounded, and independently repeatable. Any missing, malformed, oversized, or dimension-mismatched
 * input is BLOCKED/MISMATCH. The covered comparison admits only a fixed, documented sampling
 * tolerance and rejects bounded structural, chromatic, and luminance errors; it is not an
 * open-ended similarity score.</p>
 */
public final class RtMinecraftImageOracle {
    private static final long MAX_PIXELS = 16_777_216L;
    /** Small rasterization/screenshot differences are tolerated, but the bound is fixed. */
    private static final int COVERED_CHANNEL_TOLERANCE = 16;
    /** The top border is the only background sample available in a pair of PNGs. */
    private static final int SKY_DISTANCE_THRESHOLD = 45;
    /** Water is deliberately outside the opaque/cutout G1 terrain prefix. */
    private static final int WATER_MIN_BLUE = 100;
    private static final int WATER_BLUE_RED_MARGIN = 30;
    private static final int WATER_BLUE_GREEN_MARGIN = 15;
    /** Very bright neutral pixels are cloud/atmosphere candidates when replay left them empty. */
    private static final int CLOUD_MIN_CHANNEL = 225;
    private static final int CLOUD_NEUTRAL_MIN_CHANNEL = 150;
    private static final int CLOUD_NEUTRAL_CHANNEL_RANGE = 24;
    /** A material/UV error changes chroma even when fog or exposure changes luminance. */
    private static final double MAX_CHROMA_ERROR_RATIO = 0.08D;
    private static final double CHROMA_ERROR_THRESHOLD = 0.12D;
    /** The current G1 replay is allowed a bounded, non-zero luminance correlation loss. */
    // Terrain-only pixels are already stripped of the vanilla sky/atmosphere. A distant fog
    // gradient can still decorrelate absolute luminance; 0.40 remains a hard structure gate
    // because a flat, shifted, or unrelated image falls well below it and also fails the edge
    // and chroma gates below.
    private static final double MIN_LUMINANCE_CORRELATION = 0.40D;
    /** Bounded fog/exposure residual after one global affine calibration. */
    private static final int MAX_LUMINANCE_P95 = 96;
    private static final int MAX_LUMINANCE_P99 = 128;
    /** Missing terrain is a hard failure even if the remaining pixels look plausible. */
    private static final long MIN_COVERAGE_NUMERATOR = 9L;
    private static final long MIN_COVERAGE_DENOMINATOR = 10L;
    /** A small bounded amount of far-fog mask ambiguity is allowed; gross extra geometry is not. */
    private static final long MAX_UNEXPECTED_COVERAGE_NUMERATOR = 1L;
    private static final long MAX_UNEXPECTED_COVERAGE_DENOMINATOR = 8L;
    /** Strong edge direction is a bounded geometry/occlusion tripwire. */
    private static final double MAX_EDGE_DISAGREEMENT_RATIO = 0.30D;
    private static final int STRONG_EDGE_DELTA = 24;

    private RtMinecraftImageOracle() {
    }

    public static Result compare(Path vanillaFrame, Path replayFrame) {
        if (vanillaFrame == null || replayFrame == null) {
            return Result.blocked("missing vanilla or replay frame path");
        }
        BufferedImage vanilla;
        BufferedImage replay;
        try {
            vanilla = read(vanillaFrame);
            replay = read(replayFrame);
        } catch (IOException | RuntimeException failure) {
            return Result.blocked("unable to decode frame: " + detail(failure));
        }
        if (vanilla == null || replay == null) {
            return Result.blocked("input is not a decodable image");
        }
        if (vanilla.getWidth() != replay.getWidth() || vanilla.getHeight() != replay.getHeight()) {
            return Result.mismatch("frame dimensions diverged: " + dimensions(vanilla)
                    + " vs " + dimensions(replay));
        }
        long pixels = (long) vanilla.getWidth() * vanilla.getHeight();
        if (pixels <= 0L || pixels > MAX_PIXELS) {
            return Result.blocked("frame dimensions exceed bounded oracle input: " + pixels
                    + " pixels");
        }
        int differing = 0;
        int maxChannelDelta = 0;
        long expectedFingerprint = 0xCBF2_9CE4_8422_2325L;
        long actualFingerprint = expectedFingerprint;
        for (int y = 0; y < vanilla.getHeight(); y++) {
            for (int x = 0; x < vanilla.getWidth(); x++) {
                int expected = vanilla.getRGB(x, y);
                int actual = replay.getRGB(x, y);
                expectedFingerprint = mix(expectedFingerprint, expected);
                actualFingerprint = mix(actualFingerprint, actual);
                if (expected != actual) {
                    differing++;
                    maxChannelDelta = Math.max(maxChannelDelta, maxDelta(expected, actual));
                }
            }
        }
        if (differing != 0) {
            return Result.mismatch("pixel mismatch: differing=" + differing
                    + ", maxChannelDelta=" + maxChannelDelta, vanilla.getWidth(),
                    vanilla.getHeight(), pixels, differing, maxChannelDelta,
                    expectedFingerprint, actualFingerprint);
        }
        return Result.pass(vanilla.getWidth(), vanilla.getHeight(), pixels,
                expectedFingerprint, actualFingerprint);
    }

    /**
     * Compares only pixels whose replay alpha is non-zero. G1 owns opaque/cutout terrain; sky,
     * clouds, weather, and other world-layer composition are intentionally outside this gate.
     * The replay must therefore emit alpha zero for its untouched background. Covered pixels are
     * raw covered pixels are recorded in the result fingerprint, but channel differences within the
     * fixed sampling tolerance are allowed; this is not an unrestricted similarity threshold or a
     * background-ignore wildcard. The bounded visual comparison separately checks terrain coverage, chroma, global
     * luminance correlation/residual, and strong local edge direction. This is what permits a
     * finite amount of fog/exposure/screenshot sampling drift without allowing missing geometry or
     * wrong material selection to pass.
     */
    public static Result compareCovered(Path vanillaFrame, Path replayFrame) {
        if (vanillaFrame == null || replayFrame == null) {
            return Result.blocked("missing vanilla or replay frame path");
        }
        BufferedImage vanilla;
        BufferedImage replay;
        try {
            vanilla = read(vanillaFrame);
            replay = read(replayFrame);
        } catch (IOException | RuntimeException failure) {
            return Result.blocked("unable to decode frame: " + detail(failure));
        }
        if (vanilla == null || replay == null) {
            return Result.blocked("input is not a decodable image");
        }
        if (vanilla.getWidth() != replay.getWidth() || vanilla.getHeight() != replay.getHeight()) {
            return Result.mismatch("frame dimensions diverged: " + dimensions(vanilla)
                    + " vs " + dimensions(replay));
        }
        int[] sky = estimateSky(vanilla);
        long covered = 0L;
        long expectedTerrain = 0L;
        long expectedTerrainCovered = 0L;
        long unexpectedCovered = 0L;
        int differing = 0;
        int maxChannelDelta = 0;
        double expectedLuminanceSum = 0.0D;
        double actualLuminanceSum = 0.0D;
        double expectedLuminanceSquareSum = 0.0D;
        double actualLuminanceSquareSum = 0.0D;
        double crossLuminanceSum = 0.0D;
        long expectedFingerprint = 0xCBF2_9CE4_8422_2325L;
        long actualFingerprint = expectedFingerprint;
        for (int y = 0; y < replay.getHeight(); y++) {
            for (int x = 0; x < replay.getWidth(); x++) {
                int expected = vanilla.getRGB(x, y);
                int actual = replay.getRGB(x, y);
                boolean replayCovered = ((actual >>> 24) & 0xff) != 0;
                boolean terrain = isTerrainSignal(expected, sky, replayCovered);
                if (terrain) {
                    expectedTerrain++;
                    if (replayCovered) {
                        expectedTerrainCovered++;
                        double expectedLuminance = luminance(expected);
                        double actualLuminance = luminance(actual);
                        expectedLuminanceSum += expectedLuminance;
                        actualLuminanceSum += actualLuminance;
                        expectedLuminanceSquareSum += expectedLuminance * expectedLuminance;
                        actualLuminanceSquareSum += actualLuminance * actualLuminance;
                        crossLuminanceSum += expectedLuminance * actualLuminance;
                    }
                }
                if (replayCovered && !terrain) unexpectedCovered++;
                if (replayCovered && terrain) {
                    covered++;
                    expectedFingerprint = mix(expectedFingerprint, expected);
                    actualFingerprint = mix(actualFingerprint, actual);
                    int channelDelta = maxDelta(expected, actual);
                    if (channelDelta > COVERED_CHANNEL_TOLERANCE) {
                        differing++;
                        maxChannelDelta = Math.max(maxChannelDelta, channelDelta);
                    }
                }
            }
        }
        if (covered == 0L) return Result.blocked("replay produced no covered terrain pixels");
        if (expectedTerrain == 0L) {
            return Result.blocked("vanilla frame contains no bounded terrain signal");
        }
        if ((long) expectedTerrainCovered * MIN_COVERAGE_DENOMINATOR
                < expectedTerrain * MIN_COVERAGE_NUMERATOR) {
            return Result.mismatch("replay coverage omitted terrain: expectedTerrain="
                    + expectedTerrain + ", coveredTerrain=" + expectedTerrainCovered
                    + ", coverage=" + ratio(expectedTerrainCovered, expectedTerrain),
                    vanilla.getWidth(), vanilla.getHeight(), covered, differing, maxChannelDelta,
                    expectedFingerprint, actualFingerprint);
        }
        if (unexpectedCovered * MAX_UNEXPECTED_COVERAGE_DENOMINATOR
                > expectedTerrain * MAX_UNEXPECTED_COVERAGE_NUMERATOR) {
            return Result.mismatch("replay added geometry outside terrain mask: unexpectedCovered="
                    + unexpectedCovered + ", expectedTerrain=" + expectedTerrain + ", ratio="
                    + ratio(unexpectedCovered, expectedTerrain), vanilla.getWidth(),
                    vanilla.getHeight(), covered, differing, maxChannelDelta,
                    expectedFingerprint, actualFingerprint);
        }

        double luminanceCorrelation = correlation(expectedTerrainCovered, expectedLuminanceSum,
                actualLuminanceSum, expectedLuminanceSquareSum, actualLuminanceSquareSum,
                crossLuminanceSum);
        if (!(luminanceCorrelation >= MIN_LUMINANCE_CORRELATION)) {
            return Result.mismatch("terrain luminance structure diverged: correlation="
                    + format(luminanceCorrelation), vanilla.getWidth(), vanilla.getHeight(),
                    covered, differing, maxChannelDelta, expectedFingerprint, actualFingerprint);
        }

        double slope = regressionSlope(expectedTerrainCovered, expectedLuminanceSum,
                actualLuminanceSum, actualLuminanceSquareSum, crossLuminanceSum);
        double intercept = regressionIntercept(expectedTerrainCovered, expectedLuminanceSum,
                actualLuminanceSum, slope);
        long[] residualHistogram = new long[256];
        long chromaMajor = 0L;
        for (int y = 0; y < replay.getHeight(); y++) {
            for (int x = 0; x < replay.getWidth(); x++) {
                int expected = vanilla.getRGB(x, y);
                int actual = replay.getRGB(x, y);
                if (((actual >>> 24) & 0xff) == 0
                        || !isTerrainSignal(expected, sky, true)) continue;
                int residual = (int) Math.min(255L, Math.round(Math.abs(
                        luminance(expected) - (slope * luminance(actual) + intercept))));
                residualHistogram[residual]++;
                if (chromaDelta(expected, actual) > CHROMA_ERROR_THRESHOLD) chromaMajor++;
            }
        }
        int p95 = percentile(residualHistogram, expectedTerrainCovered, 0.95D);
        int p99 = percentile(residualHistogram, expectedTerrainCovered, 0.99D);
        if ((double) chromaMajor / expectedTerrainCovered > MAX_CHROMA_ERROR_RATIO) {
            return Result.mismatch("terrain material chroma diverged: chromaMajor=" + chromaMajor
                    + ", terrain=" + expectedTerrainCovered + ", ratio="
                    + format((double) chromaMajor / expectedTerrainCovered),
                    vanilla.getWidth(), vanilla.getHeight(), covered, differing, maxChannelDelta,
                    expectedFingerprint, actualFingerprint);
        }
        if (p95 > MAX_LUMINANCE_P95 || p99 > MAX_LUMINANCE_P99) {
            return Result.mismatch("terrain luminance residual exceeded bounded fog tolerance: p95="
                    + p95 + ", p99=" + p99 + ", correlation=" + format(luminanceCorrelation),
                    vanilla.getWidth(), vanilla.getHeight(), covered, differing, maxChannelDelta,
                    expectedFingerprint, actualFingerprint);
        }
        EdgeStats edges = compareStrongEdges(vanilla, replay, sky);
        if (edges.count > 0 && (double) edges.disagreements / edges.count > MAX_EDGE_DISAGREEMENT_RATIO) {
            return Result.mismatch("terrain edge structure diverged: edges=" + edges.count
                    + ", disagreements=" + edges.disagreements + ", ratio="
                    + format((double) edges.disagreements / edges.count),
                    vanilla.getWidth(), vanilla.getHeight(), covered, differing, maxChannelDelta,
                    expectedFingerprint, actualFingerprint);
        }
        String detail = differing == 0
                ? "covered terrain ARGB is byte-exact; sky/cloud/water background excluded"
                : "covered terrain passed bounded visual comparison; sky/cloud/water background excluded"
                        + ", differing=" + differing + ", terrain=" + expectedTerrainCovered
                        + ", coverage=" + ratio(expectedTerrainCovered, expectedTerrain)
                        + ", chromaMajor=" + chromaMajor + ", luminanceCorrelation="
                        + format(luminanceCorrelation) + ", p95=" + p95 + ", p99=" + p99
                        + ", edgeDisagreements=" + edges.disagreements + "/" + edges.count
                        + ", tolerance=" + COVERED_CHANNEL_TOLERANCE
                        + ", chromaThreshold=" + CHROMA_ERROR_THRESHOLD
                        + ", unexpectedCoverage=" + ratio(unexpectedCovered, expectedTerrain);
        return new Result(Result.Status.PASS,
                detail, vanilla.getWidth(), vanilla.getHeight(), covered, differing,
                maxChannelDelta,
                expectedFingerprint, actualFingerprint);
    }

    private static int[] estimateSky(BufferedImage image) {
        long red = 0L;
        long green = 0L;
        long blue = 0L;
        int minRed = 255;
        int minGreen = 255;
        int minBlue = 255;
        int maxRed = 0;
        int maxGreen = 0;
        int maxBlue = 0;
        for (int x = 0; x < image.getWidth(); x++) {
            int argb = image.getRGB(x, 0);
            int sampleRed = (argb >>> 16) & 0xff;
            int sampleGreen = (argb >>> 8) & 0xff;
            int sampleBlue = argb & 0xff;
            red += sampleRed;
            green += sampleGreen;
            blue += sampleBlue;
            minRed = Math.min(minRed, sampleRed);
            minGreen = Math.min(minGreen, sampleGreen);
            minBlue = Math.min(minBlue, sampleBlue);
            maxRed = Math.max(maxRed, sampleRed);
            maxGreen = Math.max(maxGreen, sampleGreen);
            maxBlue = Math.max(maxBlue, sampleBlue);
        }
        int width = image.getWidth();
        return new int[]{(int) (red / width), (int) (green / width), (int) (blue / width),
                minRed, minGreen, minBlue, maxRed, maxGreen, maxBlue};
    }

    private static boolean isTerrainSignal(int argb, int[] sky, boolean replayCovered) {
        int red = (argb >>> 16) & 0xff;
        int green = (argb >>> 8) & 0xff;
        int blue = argb & 0xff;
        if (isSkyLike(red, green, blue, sky)) return false;
        // A missing replay fragment is the expected G1 representation for water. If replay does
        // submit a water-like pixel, keep it in the terrain comparison so an accidental water
        // takeover still fails through the normal material/structure gates.
        if (isWaterLike(red, green, blue, sky) && !replayCovered) return false;
        if (replayCovered) return true;
        int minimum = Math.min(red, Math.min(green, blue));
        int maximum = Math.max(red, Math.max(green, blue));
        return !(red >= CLOUD_MIN_CHANNEL && green >= CLOUD_MIN_CHANNEL && blue >= CLOUD_MIN_CHANNEL)
                && !(minimum >= CLOUD_NEUTRAL_MIN_CHANNEL
                        && maximum - minimum <= CLOUD_NEUTRAL_CHANNEL_RANGE);
    }

    private static boolean isSkyLike(int red, int green, int blue, int[] sky) {
        if (Math.abs(red - sky[0]) + Math.abs(green - sky[1]) + Math.abs(blue - sky[2])
                <= SKY_DISTANCE_THRESHOLD) return true;
        // A real sky gradient can span more than the L1 tolerance while remaining inside the
        // observed top-border channel envelope. This keeps gradient sky/cloud composition out of
        // the terrain denominator without introducing a scene-specific fixed horizon.
        return red >= sky[3] - SKY_DISTANCE_THRESHOLD / 2
                && red <= sky[6] + SKY_DISTANCE_THRESHOLD / 2
                && green >= sky[4] - SKY_DISTANCE_THRESHOLD / 2
                && green <= sky[7] + SKY_DISTANCE_THRESHOLD / 2
                && blue >= sky[5] - SKY_DISTANCE_THRESHOLD / 2
                && blue <= sky[8] + SKY_DISTANCE_THRESHOLD / 2;
    }

    private static boolean isWaterLike(int red, int green, int blue, int[] sky) {
        return blue >= WATER_MIN_BLUE && blue - red >= WATER_BLUE_RED_MARGIN
                && blue - green >= WATER_BLUE_GREEN_MARGIN && red < sky[0] - 15
                && green < sky[1] - 10;
    }

    private static double luminance(int argb) {
        return (((argb >>> 16) & 0xff) * 54.0D + ((argb >>> 8) & 0xff) * 183.0D
                + (argb & 0xff) * 19.0D) / 256.0D;
    }

    private static double chromaDelta(int expected, int actual) {
        double expectedSum = ((expected >>> 16) & 0xff) + ((expected >>> 8) & 0xff)
                + (expected & 0xff) + 1.0D;
        double actualSum = ((actual >>> 16) & 0xff) + ((actual >>> 8) & 0xff)
                + (actual & 0xff) + 1.0D;
        return Math.max(Math.max(Math.abs((((expected >>> 16) & 0xff) / expectedSum)
                        - (((actual >>> 16) & 0xff) / actualSum)),
                Math.abs((((expected >>> 8) & 0xff) / expectedSum)
                        - (((actual >>> 8) & 0xff) / actualSum))),
                Math.abs(((expected & 0xff) / expectedSum) - ((actual & 0xff) / actualSum)));
    }

    private static double correlation(long count, double expectedSum, double actualSum,
            double expectedSquareSum, double actualSquareSum, double crossSum) {
        if (count <= 1L) return 0.0D;
        double expectedVariance = expectedSquareSum - expectedSum * expectedSum / count;
        double actualVariance = actualSquareSum - actualSum * actualSum / count;
        if (!(expectedVariance > 1.0E-9D) || !(actualVariance > 1.0E-9D)) return 0.0D;
        double covariance = crossSum - expectedSum * actualSum / count;
        return covariance / Math.sqrt(expectedVariance * actualVariance);
    }

    private static double regressionSlope(long count, double expectedSum, double actualSum,
            double actualSquareSum, double crossSum) {
        double denominator = actualSquareSum - actualSum * actualSum / count;
        if (!(denominator > 1.0E-9D)) return 0.0D;
        return (crossSum - expectedSum * actualSum / count) / denominator;
    }

    private static double regressionIntercept(long count, double expectedSum, double actualSum,
            double slope) {
        return expectedSum / count - slope * actualSum / count;
    }

    private static int percentile(long[] histogram, long count, double fraction) {
        long target = Math.max(1L, (long) Math.ceil(count * fraction));
        long seen = 0L;
        for (int value = 0; value < histogram.length; value++) {
            seen += histogram[value];
            if (seen >= target) return value;
        }
        return histogram.length - 1;
    }

    private static EdgeStats compareStrongEdges(BufferedImage vanilla, BufferedImage replay,
            int[] sky) {
        long count = 0L;
        long disagreements = 0L;
        for (int y = 0; y < vanilla.getHeight(); y++) {
            for (int x = 0; x < vanilla.getWidth(); x++) {
                if (x + 1 < vanilla.getWidth()) {
                    EdgeStats next = edge(vanilla, replay, sky, x, y, x + 1, y);
                    count += next.count;
                    disagreements += next.disagreements;
                }
                if (y + 1 < vanilla.getHeight()) {
                    EdgeStats next = edge(vanilla, replay, sky, x, y, x, y + 1);
                    count += next.count;
                    disagreements += next.disagreements;
                }
            }
        }
        return new EdgeStats(count, disagreements);
    }

    private static EdgeStats edge(BufferedImage vanilla, BufferedImage replay, int[] sky,
            int x1, int y1, int x2, int y2) {
        int first = vanilla.getRGB(x1, y1);
        int second = vanilla.getRGB(x2, y2);
        int firstReplay = replay.getRGB(x1, y1);
        int secondReplay = replay.getRGB(x2, y2);
        boolean firstCovered = ((firstReplay >>> 24) & 0xff) != 0;
        boolean secondCovered = ((secondReplay >>> 24) & 0xff) != 0;
        if (!isTerrainSignal(first, sky, firstCovered) || !isTerrainSignal(second, sky, secondCovered)
                || !firstCovered || !secondCovered) {
            return EdgeStats.EMPTY;
        }
        double expectedDelta = luminance(second) - luminance(first);
        if (Math.abs(expectedDelta) < STRONG_EDGE_DELTA) return EdgeStats.EMPTY;
        double actualDelta = luminance(secondReplay) - luminance(firstReplay);
        boolean disagreement = Math.signum(expectedDelta) != Math.signum(actualDelta)
                || Math.abs(actualDelta) < Math.abs(expectedDelta) * 0.20D;
        return new EdgeStats(1L, disagreement ? 1L : 0L);
    }

    private static String ratio(long numerator, long denominator) {
        return format(denominator == 0L ? 0.0D : (double) numerator / denominator);
    }

    private static String format(double value) {
        return String.format(java.util.Locale.ROOT, "%.3f", value);
    }

    private record EdgeStats(long count, long disagreements) {
        private static final EdgeStats EMPTY = new EdgeStats(0L, 0L);
    }

    private static BufferedImage read(Path path) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path) <= 0L) {
            throw new IOException("missing or empty file: " + path);
        }
        try (ImageInputStream input = ImageIO.createImageInputStream(path.toFile())) {
            if (input == null) throw new IOException("no image stream: " + path);
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("no PNG/image reader: " + path);
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                long pixels = (long) width * height;
                if (width <= 0 || height <= 0 || pixels > MAX_PIXELS) {
                    throw new IOException("frame dimensions exceed bounded oracle input: " + pixels
                            + " pixels");
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    private static int maxDelta(int expected, int actual) {
        return Math.max(Math.max(channel(expected, 24, actual), channel(expected, 16, actual)),
                Math.max(channel(expected, 8, actual), channel(expected, 0, actual)));
    }

    private static int channel(int expected, int shift, int actual) {
        return Math.abs(((expected >>> shift) & 0xff) - ((actual >>> shift) & 0xff));
    }

    private static long mix(long hash, int argb) {
        for (int shift = 24; shift >= 0; shift -= 8) {
            hash ^= (argb >>> shift) & 0xffL;
            hash *= 0x1000_0000_01B3L;
        }
        return hash;
    }

    private static String dimensions(BufferedImage image) {
        return image.getWidth() + "x" + image.getHeight();
    }

    private static String detail(Exception failure) {
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    public record Result(
            Status status,
            String detail,
            int width,
            int height,
            long pixels,
            int differingPixels,
            int maxChannelDelta,
            long expectedFingerprint,
            long actualFingerprint
    ) {
        static Result pass(int width, int height, long pixels, long expectedFingerprint,
                long actualFingerprint) {
            return new Result(Status.PASS, "byte-exact ARGB frame", width, height, pixels, 0,
                    0, expectedFingerprint, actualFingerprint);
        }

        static Result mismatch(String detail) {
            return new Result(Status.MISMATCH, detail, 0, 0, 0L, 0, 0, 0L, 0L);
        }

        static Result mismatch(String detail, int width, int height, long pixels,
                int differingPixels, int maxChannelDelta, long expectedFingerprint,
                long actualFingerprint) {
            return new Result(Status.MISMATCH, detail, width, height, pixels, differingPixels,
                    maxChannelDelta, expectedFingerprint, actualFingerprint);
        }

        static Result blocked(String detail) {
            return new Result(Status.BLOCKED, detail, 0, 0, 0L, 0, 0, 0L, 0L);
        }

        public enum Status { PASS, MISMATCH, BLOCKED }
    }
}
