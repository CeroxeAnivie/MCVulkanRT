import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

/** Streaming LDR image measurements. No benchmark/FPS inference; fixed-before is a repeatability control. */
class AnalyzeRtxptHistory {
    record Region(String name, int x, int y, int width, int height) {}
    record Images(String name, int width, int height, int samples, double[] rgb, double[] deviation) {}
    static Region[] regions(int width, int height) {
        return new Region[]{new Region("whole", 0, 0, width, height),
            new Region("terrain", width / 12, height * 5 / 9, width * 5 / 6, height * 10 / 27),
            new Region("middle", width * 5 / 32, height * 5 / 18, width * 11 / 16, height * 7 / 27)};
    }
    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        Path root = Path.of(args[0]), out = args.length > 1 ? Path.of(args[1]) : root.resolve("analysis");
        Files.createDirectories(out);
        var sets = new ArrayList<Images>();
        try (var directories = Files.list(root)) {
            for (var directory : directories.filter(Files::isDirectory).sorted().toList()) {
                if (!directory.getFileName().toString().matches("(?:rr|sr)-.*-(?:fixed-before|fixed-after|ulp-every-frame)")) continue;
                var set = read(directory);
                sets.add(set);
                ImageIO.write(meanImage(set), "png", out.resolve(set.name + "-mean.png").toFile());
            }
        }
        var csv = new StringBuilder("case,region,samples,mean_temporal_luma_std,mean_luma_gradient,mean_rgb_mae_vs_fixed_before\n");
        var markdown = new StringBuilder("# RTXPT history replay image measurements\n\n")
                .append("LDR RGB/luma units are 0..255. Temporal std is the mean per-pixel sample standard deviation; gradients are measured on the sample mean. Fixed-before is a repeatability control, not ground truth. No FPS or throughput conclusion is made.\n\n")
                .append("|Case|ROI|Samples|Temporal luma std|Mean-image luma gradient|Mean RGB MAE vs fixed-before|\n|---|---|---:|---:|---:|---:|\n");
        for (var set : sets) {
            String profile = set.name.substring(0, set.name.indexOf("-fixed") >= 0 ? set.name.indexOf("-fixed") : set.name.indexOf("-ulp"));
            var reference = sets.stream().filter(s -> s.name.equals(profile + "-fixed-before")).findFirst().orElseThrow();
            for (var region : regions(set.width, set.height)) {
                double deviation = 0, gradient = 0, error = 0;
                long pixels = 0, edges = 0;
                for (int y = region.y; y < region.y + region.height; y++) for (int x = region.x; x < region.x + region.width; x++) {
                    int p = y * set.width + x;
                    deviation += set.deviation[p];
                    for (int c = 0; c < 3; c++) error += Math.abs(set.rgb[p * 3 + c] - reference.rgb[p * 3 + c]);
                    if (x + 1 < region.x + region.width) { gradient += Math.abs(luma(set.rgb, p) - luma(set.rgb, p + 1)); edges++; }
                    if (y + 1 < region.y + region.height) { gradient += Math.abs(luma(set.rgb, p) - luma(set.rgb, p + set.width)); edges++; }
                    pixels++;
                }
                deviation /= pixels; gradient /= edges; error /= pixels * 3;
                csv.append(String.format("%s,%s,%d,%.6f,%.6f,%.6f%n", set.name, region.name, set.samples, deviation, gradient, error));
                markdown.append(String.format("|%s|%s|%d|%.6f|%.6f|%.6f|%n", set.name, region.name, set.samples, deviation, gradient, error));
            }
        }
        Files.writeString(out.resolve("image-metrics.csv"), csv);
        Files.writeString(out.resolve("image-metrics.md"), markdown);
        for (var profile : List.of("rr-quality", "rr-dlaa", "sr-relax-quality")) {
            if (sets.stream().noneMatch(s -> s.name.startsWith(profile))) continue;
            comparison(root, out, sets, profile);
        }
        System.out.print(markdown);
    }

    static Images read(Path directory) throws Exception {
        List<Path> files;
        try (var listing = Files.list(directory)) {
            files = listing.filter(p -> p.getFileName().toString().matches("[0-9]{3}\\.png")).sorted().toList();
        }
        if (files.size() != 32) throw new IllegalStateException("Incomplete capture set: " + directory + " count=" + files.size());
        double[] rgb = null, mean = null, m2 = null;
        int width = 0, height = 0, n = 0;
        for (var file : files) {
            var image = ImageIO.read(file.toFile());
            if (rgb == null) {
                width = image.getWidth(); height = image.getHeight();
                rgb = new double[width * height * 3]; mean = new double[width * height]; m2 = new double[width * height];
            }
            if (image.getWidth() != width || image.getHeight() != height) throw new IllegalStateException("Extent changed");
            int[] data = image.getRGB(0, 0, width, height, null, 0, width);
            n++;
            for (int p = 0; p < data.length; p++) {
                int v = data[p];
                int r = (v >>> 16) & 255, g = (v >>> 8) & 255, b = v & 255;
                rgb[p * 3] += r; rgb[p * 3 + 1] += g; rgb[p * 3 + 2] += b;
                double y = .2126 * r + .7152 * g + .0722 * b;
                double delta = y - mean[p]; mean[p] += delta / n; m2[p] += delta * (y - mean[p]);
            }
        }
        for (int p = 0; p < mean.length; p++) m2[p] = Math.sqrt(Math.max(0, m2[p] / (n - 1)));
        for (int p = 0; p < rgb.length; p++) rgb[p] /= n;
        return new Images(directory.getFileName().toString(), width, height, n, rgb, m2);
    }
    static double luma(double[] rgb, int p) { return .2126 * rgb[p * 3] + .7152 * rgb[p * 3 + 1] + .0722 * rgb[p * 3 + 2]; }
    static BufferedImage meanImage(Images images) {
        var result = new BufferedImage(images.width, images.height, BufferedImage.TYPE_INT_RGB);
        int[] pixels = new int[images.width * images.height];
        for (int p = 0; p < pixels.length; p++) pixels[p] = ((int)Math.round(images.rgb[p * 3]) << 16)
                | ((int)Math.round(images.rgb[p * 3 + 1]) << 8) | (int)Math.round(images.rgb[p * 3 + 2]);
        result.setRGB(0, 0, images.width, images.height, pixels, 0, images.width);
        return result;
    }
    static void comparison(Path root, Path out, List<Images> sets, String profile) throws Exception {
        var panel = new BufferedImage(1800, 800, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = panel.createGraphics();
        try {
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 20));
            int column = 0;
            for (var mode : List.of("fixed-before", "ulp-every-frame", "fixed-after")) {
                String name = profile + "-" + mode;
                var set = sets.stream().filter(s -> s.name.equals(name)).findFirst().orElseThrow();
                var single = ImageIO.read(root.resolve(name).resolve("031.png").toFile());
                for (int row = 0; row < 2; row++) {
                    var source = row == 0 ? single : meanImage(set);
                    g.setColor(Color.WHITE);
                    g.drawString(profile + " " + mode + (row == 0 ? " frame 31" : " mean of 32"), column * 600 + 10, row * 400 + 28);
                    // Integer nearest-neighbour enlargement; a display aid, never used for metrics.
                    int x = (source.getWidth() - 300) / 2, y = source.getHeight() * 5 / 9;
                    g.drawImage(source, column * 600, row * 400 + 40, column * 600 + 600, row * 400 + 400,
                            x, y, x + 300, y + 180, null);
                }
                column++;
            }
        } finally { g.dispose(); }
        ImageIO.write(panel, "png", out.resolve(profile + "-comparison.png").toFile());
    }
}
