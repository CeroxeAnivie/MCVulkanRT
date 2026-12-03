package top.ceroxe.mcvulkanrt;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

/** Checks the visible bank marker in the two final screenshots, in display RGB code values. */
final class AtmosphericBankImage {
    // X offsets from the optical axis are in image heights to preserve the projection across aspect ratios.
    // Sample interiors estimated from the level and refracted up-looking camera projections.
    private static final View AIR = new View("air-to-bank", .45, .56, .055, .17, .25, .36, .44);
    private static final View SUBMERGED = new View("submerged-to-bank", .42, .53, .055, .21, .28, .41, .49);

    private static final int MIN_IMAGE_HEIGHT = 120; // Keep the narrowest sample at least nine pixels wide.
    private static final int RED_CHANNEL_FLOOR = 45;
    private static final int RED_LEAD_THRESHOLD = 26;
    private static final double MIN_RED_COVERAGE = .60;
    private static final int MIN_RED_LEAD_OVER_BACKGROUND = 18;
    private static final int MIN_LAMP_LUMA = 80;
    private static final int MIN_LAMP_LUMA_OVER_RED = 24;
    private static final int MIN_LAMP_RGB_DISTANCE_FROM_BACKGROUND = 18;

    private AtmosphericBankImage() {}

    // Replay the GameTest gate with the JDK source launcher and two saved PNGs.
    public static void main(String[] args) {
        if (args.length != 2) throw new IllegalArgumentException("Expected air-to-bank and submerged-to-bank PNG paths");
        verify(Path.of(args[0]), Path.of(args[1])).forEach(System.out::println);
    }

    static List<String> verify(Path air, Path submerged) {
        var readings = List.of(inspect(AIR, air), inspect(SUBMERGED, submerged));
        var descriptions = readings.stream().map(Reading::description).toList();
        if (readings.stream().anyMatch(reading -> !reading.passed())) {
            throw new AssertionError("ATMOSPHERIC_FOG_BANK_IMAGE_FAIL\n" + String.join("\n", descriptions));
        }
        return descriptions;
    }

    private static Reading inspect(View view, Path path) {
        String source = view.name() + " " + path.toAbsolutePath();
        BufferedImage image;
        try {
            image = ImageIO.read(path.toFile());
        } catch (IOException failure) {
            return new Reading(source + " cannot read screenshot: " + failure, false);
        }
        if (image == null) return new Reading(source + " cannot decode screenshot", false);

        int width = image.getWidth(), height = image.getHeight();
        int top = (int) Math.round(height * view.top());
        int bottom = (int) Math.round(height * view.bottom());
        // All five regions must be present, including the areas outside the marker on both sides.
        if (height < MIN_IMAGE_HEIGHT || width / 2.0 <= height * view.backgroundFar()) {
            return new Reading(source + " cannot fit sample regions in " + width + "x" + height, false);
        }

        var lamp = sample(image, top, bottom, -view.lampHalfWidth(), view.lampHalfWidth());
        var leftRed = sample(image, top, bottom, -view.redFar(), -view.redNear());
        var rightRed = sample(image, top, bottom, view.redNear(), view.redFar());
        var leftBackground = sample(image, top, bottom, -view.backgroundFar(), -view.backgroundNear());
        var rightBackground = sample(image, top, bottom, view.backgroundNear(), view.backgroundFar());

        var failures = new ArrayList<String>();
        if (lamp.luma() < MIN_LAMP_LUMA) failures.add("center lamp luma < " + MIN_LAMP_LUMA);
        checkSide("left", lamp, leftRed, leftBackground, failures);
        checkSide("right", lamp, rightRed, rightBackground, failures);
        return new Reading(source + " " + width + "x" + height
                + " leftBackground=" + leftBackground + " leftRed=" + leftRed + " lamp=" + lamp
                + " rightRed=" + rightRed + " rightBackground=" + rightBackground
                + (failures.isEmpty() ? " PASS" : " FAIL: " + String.join(", ", failures)), failures.isEmpty());
    }

    private static void checkSide(String side, Region lamp, Region red, Region background, List<String> failures) {
        if (red.redCoverage() < MIN_RED_COVERAGE) failures.add(side + " red coverage < " + Math.round(100 * MIN_RED_COVERAGE) + "%");
        if (red.redLead() - background.redLead() < MIN_RED_LEAD_OVER_BACKGROUND) {
            failures.add(side + " red lead over background < " + MIN_RED_LEAD_OVER_BACKGROUND);
        }
        if (lamp.luma() - red.luma() < MIN_LAMP_LUMA_OVER_RED) {
            failures.add("lamp luma over " + side + " red < " + MIN_LAMP_LUMA_OVER_RED);
        }
        if (lamp.rgbDistance(background) < MIN_LAMP_RGB_DISTANCE_FROM_BACKGROUND) {
            failures.add("lamp RGB distance from " + side + " background < " + MIN_LAMP_RGB_DISTANCE_FROM_BACKGROUND);
        }
    }

    private static Region sample(BufferedImage image, int top, int bottom, double leftOffset, double rightOffset) {
        int left = (int) Math.round(image.getWidth() / 2.0 + image.getHeight() * leftOffset);
        int right = (int) Math.round(image.getWidth() / 2.0 + image.getHeight() * rightOffset);
        int[] red = new int[256], green = new int[256], blue = new int[256], luma = new int[256];
        int redPixels = 0;
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                int rgb = image.getRGB(x, y);
                int r = (rgb >>> 16) & 255, g = (rgb >>> 8) & 255, b = rgb & 255;
                red[r]++;
                green[g]++;
                blue[b]++;
                luma[(2126 * r + 7152 * g + 722 * b + 5000) / 10000]++;
                if (r >= RED_CHANNEL_FLOOR && r - Math.max(g, b) >= RED_LEAD_THRESHOLD) redPixels++;
            }
        }
        int pixels = (right - left) * (bottom - top);
        return new Region(median(red, pixels), median(green, pixels), median(blue, pixels), median(luma, pixels),
                (double) redPixels / pixels);
    }

    private static int median(int[] histogram, int pixels) {
        int remaining = pixels / 2;
        for (int value = 0; value < histogram.length; value++) {
            remaining -= histogram[value];
            if (remaining < 0) return value;
        }
        throw new AssertionError("Empty bank screenshot sample");
    }

    private record View(String name, double top, double bottom, double lampHalfWidth,
                        double redNear, double redFar, double backgroundNear, double backgroundFar) {}

    private record Reading(String description, boolean passed) {}

    private record Region(int red, int green, int blue, int luma, double redCoverage) {
        int redLead() {
            return red - Math.max(green, blue);
        }

        int rgbDistance(Region other) {
            return Math.max(Math.abs(red - other.red), Math.max(Math.abs(green - other.green), Math.abs(blue - other.blue)));
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "[RGB=%d,%d,%d luma=%d red=%.1f%%]", red, green, blue, luma, 100 * redCoverage);
        }
    }
}
