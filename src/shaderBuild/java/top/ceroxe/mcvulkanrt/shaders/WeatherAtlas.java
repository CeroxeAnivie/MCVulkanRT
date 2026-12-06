package top.ceroxe.mcvulkanrt.shaders;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/** Tileable, independently seeded density bands. Generated at build time, never during a game frame. */
final class WeatherAtlas {
    private static final int SIZE = 512;

    static void write(Path path) throws IOException {
        var image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < SIZE; y++) for (int x = 0; x < SIZE; x++) {
            int r = band(x, y, 6, 137), g = band(x, y, 19, 331), b = band(x, y, 49, 819);
            image.setRGB(x, y, r << 16 | g << 8 | b);
        }
        Files.createDirectories(path.getParent());
        ImageIO.write(image, "png", path.toFile());
    }

    private static int band(int x, int y, int cells, int seed) {
        double sum = 0, weight = 1, total = 0;
        for (int octave = 0; octave < 3; octave++, cells *= 2, weight *= .45) {
            double u = x * (double)cells / SIZE, v = y * (double)cells / SIZE;
            int i = (int)u, j = (int)v, ni = (i + 1) % cells, nj = (j + 1) % cells;
            double fx = smooth(u - i), fy = smooth(v - j);
            double a = value(i, j, seed), b = value(ni, j, seed), c = value(i, nj, seed), d = value(ni, nj, seed);
            sum += weight * ((a + fx * (b - a)) * (1 - fy) + (c + fx * (d - c)) * fy);
            total += weight;
        }
        return (int)Math.round(sum / total * 255);
    }

    private static double smooth(double f) { return f * f * (3 - 2 * f); }
    private static double value(int x, int y, int seed) {
        int h = (x * 0x61c88647) ^ (y * 0x632be5ab) ^ seed;
        h ^= h >>> 16; h *= 0x21f0aaad; h ^= h >>> 15; h *= 0x735a2d97; h ^= h >>> 15;
        return Integer.toUnsignedLong(h) * 0x1.0p-32;
    }
}
