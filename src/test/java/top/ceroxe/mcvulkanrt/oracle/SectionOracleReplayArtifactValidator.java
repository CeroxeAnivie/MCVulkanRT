package top.ceroxe.mcvulkanrt.oracle;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionOracleReplay;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionOracleReplayBundle;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionOracleReplayCodec;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Standalone validator for a bounded runtime dynamic-oracle artifact. */
public final class SectionOracleReplayArtifactValidator {
    private static final String FILE_PROPERTY = "mcvulkanrt.oracleReplay.file";

    private SectionOracleReplayArtifactValidator() {
    }

    public static void main(String[] args) throws Exception {
        String configured = System.getProperty(FILE_PROPERTY, "").trim();
        if (configured.isEmpty()) {
            throw new IllegalArgumentException("missing -D" + FILE_PROPERTY + "=<absolute .mcor file>");
        }
        Path file = Path.of(configured);
        if (!file.isAbsolute() || !Files.isRegularFile(file)) {
            throw new IllegalArgumentException("oracle replay file must be an existing absolute file: " + file);
        }
        SectionOracleReplayBundle bundle;
        try (InputStream input = Files.newInputStream(file)) {
            bundle = SectionOracleReplayCodec.read(input);
        }
        SectionOracleReplay.Result result = bundle.replay();
        if (!result.accepted()) {
            throw new IllegalStateException(
                    "oracle replay rejected: event=" + result.event()
                            + ", section=" + result.key()
                            + ", contentRevision=" + result.contentRevision()
                            + ", reason=" + result.reason()
                            + ", droppedTracePairs=" + bundle.droppedTracePairs()
                            + ", droppedEvents=" + bundle.droppedEvents()
            );
        }
        System.out.println(
                "oracle replay accepted: session=" + bundle.sessionId()
                        + ", events=" + bundle.events().size()
                        + ", droppedTracePairs=" + bundle.droppedTracePairs()
                        + ", droppedEvents=" + bundle.droppedEvents()
        );
    }
}
