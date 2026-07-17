package top.ceroxe.mcvulkanrt.oracle;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceCodec;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceComparator;

/** Read-only cross-process comparator for vanilla and RT MCRT artifacts. */
public final class SectionTraceArtifactComparator {
    private static final String VANILLA_PROPERTY = "mcvulkanrt.oracleTrace.vanillaFile";
    private static final String RT_PROPERTY = "mcvulkanrt.oracleTrace.rtFile";
    private static final String POLICY_PROPERTY = "mcvulkanrt.oracleTrace.policy";

    private SectionTraceArtifactComparator() {
    }

    public static void main(String[] args) throws Exception {
        Path vanillaPath = requiredFile(VANILLA_PROPERTY);
        Path rtPath = requiredFile(RT_PROPERTY);
        SectionRenderTrace vanilla = read(vanillaPath);
        SectionRenderTrace rt = read(rtPath);
        SectionRenderTraceComparator.Result result = SectionRenderTraceComparator.compare(vanilla, rt, policy());
        if (!result.matches()) {
            SectionRenderTraceComparator.Difference difference = result.firstDifference();
            throw new AssertionError("section trace mismatch: field=" + difference.field()
                    + ", quad=" + difference.quadIndex()
                    + ", block=" + blockLocation(difference)
                    + ", faceDirection=" + difference.faceDirection()
                    + ", vertex=" + difference.vertexIndex()
                    + ", expected=" + difference.expected()
                    + ", actual=" + difference.actual());
        }
        System.out.println("section trace match: key=" + vanilla.key() + ", quads=" + result.comparedQuads());
    }

    private static String blockLocation(SectionRenderTraceComparator.Difference difference) {
        if (difference.sourceBlockIndex() == SectionRenderTrace.UNKNOWN) {
            return "unknown";
        }
        return difference.blockX() + "," + difference.blockY() + "," + difference.blockZ();
    }

    private static Path requiredFile(String property) {
        String configured = System.getProperty(property);
        if (configured == null || configured.isBlank()) {
            throw new IllegalArgumentException("set -D" + property + "=<absolute MCRT file>");
        }
        Path path = Path.of(configured);
        if (!path.isAbsolute() || !Files.isRegularFile(path)) {
            throw new IllegalArgumentException(property + " must name an existing absolute file: " + configured);
        }
        return path.toAbsolutePath().normalize();
    }

    private static SectionRenderTrace read(Path path) throws Exception {
        try (InputStream input = Files.newInputStream(path)) {
            return SectionRenderTraceCodec.read(input);
        }
    }

    private static SectionRenderTraceComparator.Policy policy() {
        return switch (System.getProperty(POLICY_PROPERTY, "geometry")) {
            case "geometry" -> SectionRenderTraceComparator.Policy.geometryOnly();
            case "full" -> SectionRenderTraceComparator.Policy.full();
            default -> throw new IllegalArgumentException("unsupported trace comparison policy: "
                    + System.getProperty(POLICY_PROPERTY));
        };
    }
}
