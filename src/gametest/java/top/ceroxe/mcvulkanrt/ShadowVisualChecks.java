package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/** Pixel evidence from an isolated, static flat world, independent of the RT shader implementation. */
final class ShadowVisualChecks {
    private ShadowVisualChecks() {}
    static void compareMovement(Path start, Path end) {
        try {
            var a = ImageIO.read(start.toFile());
            var b = ImageIO.read(end.toFile());
            long changed = 0, total = 0;
            // Exclude HUD and sky: verify actual world pixels changed, not just telemetry.
            for (int y = a.getHeight() / 3; y < a.getHeight() - 20; y += 2) {
                for (int x = 20; x < a.getWidth() - 20; x += 2) {
                    int before = a.getRGB(x, y), after = b.getRGB(x, y), difference = 0;
                    for (int shift = 0; shift <= 16; shift += 8) {
                        difference = Math.max(difference, Math.abs(((before >>> shift) & 255) - ((after >>> shift) & 255)));
                    }
                    if (difference > 12) changed++;
                    total++;
                }
            }
            if (changed < total / 5) throw new AssertionError("World image remained static during motion");
            MCVulkanRTClient.LOG.info("MOTION_WORLD_PIXELS_OK: changed={}, checked={}, excluding HUD/sky", changed, total);
        } catch (IOException failure) { throw new IllegalStateException("Could not verify world movement", failure); }
    }
    static void compare(Path nativeImage, Path shadowImage, boolean expectShadow) {
        try {
            var nativePixels = ImageIO.read(nativeImage.toFile());
            var shadowPixels = ImageIO.read(shadowImage.toFile());
            int width = nativePixels.getWidth(), height = nativePixels.getHeight();
            if (shadowPixels.getWidth() != width || shadowPixels.getHeight() != height) {
                throw new AssertionError("RT/native screenshot extents differ");
            }
            long darkened = 0, brightened = 0, unchanged = 0;
            for (int y = Math.max(120, height / 4); y < height - 20; y++) for (int x = 10; x < width - 10; x++) {
                int before = nativePixels.getRGB(x, y), after = shadowPixels.getRGB(x, y);
                int difference = 0, increase = 0;
                for (int shift = 0; shift <= 16; shift += 8) {
                    int delta = ((after >>> shift) & 255) - ((before >>> shift) & 255);
                    difference = Math.max(difference, -delta); increase = Math.max(increase, delta);
                }
                if (increase > 2) brightened++;
                else if (difference > 4) darkened++;
                else unchanged++;
            }
            // The top-right corner is unobstructed sky in this deliberately fixed test camera.
            for (int y = 4; y < 12; y++) for (int x = width - 100; x < width - 10; x++) {
                if (nativePixels.getRGB(x, y) != shadowPixels.getRGB(x, y)) {
                    throw new AssertionError("Native sky changed at " + x + "," + y);
                }
            }
            if (expectShadow && darkened < 40) throw new AssertionError("No visible geometric shadow: " + darkened);
            if (!expectShadow && darkened > 10) throw new AssertionError("Unexpected shadow with all celestial direct light absent: " + darkened);
            if (brightened > 10) throw new AssertionError("Native colors were brightened: " + brightened);
            MCVulkanRTClient.LOG.info("RT_VISUAL_CONTRACT_OK: sunlight={}, darkened={}, unchanged={}, brightened={}, native sky exact",
                    expectShadow, darkened, unchanged, brightened);
        } catch (IOException failure) { throw new IllegalStateException("Could not compare screenshots", failure); }
    }
}
