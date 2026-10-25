package top.ceroxe.mcvulkanrt.renderer;

import java.nio.file.Path;
import java.util.List;

/** Command-line adapter used by the smoke harness before launching Minecraft. */
public final class G3PreflightCli {
    private G3PreflightCli() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || args[0].isBlank()) {
            System.err.println("usage: G3PreflightCli <published-g2-package>");
            System.exit(64);
            return;
        }
        G3Preflight.Report report = G3Preflight.inspectPublications(List.of(Path.of(args[0])));
        System.out.println(report.format());
        if (!report.clear()) System.exit(2);
    }
}
