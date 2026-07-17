package top.ceroxe.mcvulkanrt.renderer.scene;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

/** Writes one atomically-published, replayable vanilla/RT trace pair after an explicit diagnostic failure. */
public final class SectionTraceFailureArtifactWriter {
    private SectionTraceFailureArtifactWriter() {
    }

    public static Artifact write(
            Path outputDirectory,
            SectionRenderTrace vanilla,
            SectionRenderTrace rt,
            SectionRenderTraceComparator.Difference difference
    ) throws IOException {
        return writeInternal(outputDirectory, null, vanilla, rt, difference);
    }

    /**
     * Writes a trace failure together with the immutable input that produced the RT mesh.
     *
     * <p>The caller deliberately opts into this heavier artifact.  A snapshot is the only
     * sufficient input for the separate vanilla JVM to rebuild the same section, including
     * its occlusion and light boundary shells; the two traces alone can only describe the
     * already-observed mismatch.</p>
     */
    public static Artifact write(
            Path outputDirectory,
            SectionVoxelSnapshot snapshot,
            SectionRenderTrace vanilla,
            SectionRenderTrace rt,
            SectionRenderTraceComparator.Difference difference
    ) throws IOException {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!snapshot.key().equals(vanilla.key())) {
            throw new IllegalArgumentException("artifact snapshot and vanilla trace must share a section key");
        }
        return writeInternal(outputDirectory, snapshot, vanilla, rt, difference);
    }

    private static Artifact writeInternal(
            Path outputDirectory,
            SectionVoxelSnapshot snapshot,
            SectionRenderTrace vanilla,
            SectionRenderTrace rt,
            SectionRenderTraceComparator.Difference difference
    ) throws IOException {
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Objects.requireNonNull(vanilla, "vanilla");
        Objects.requireNonNull(rt, "rt");
        Objects.requireNonNull(difference, "difference");
        if (!vanilla.key().equals(rt.key())) {
            throw new IllegalArgumentException("artifact traces must share a section key");
        }
        Path directory = outputDirectory.toAbsolutePath().normalize();
        Files.createDirectories(directory);
        String stem = "section-" + vanilla.key().x() + '_' + vanilla.key().y() + '_' + vanilla.key().z()
                + "-v" + Math.max(vanilla.contentRevision(), rt.contentRevision());
        Path vanillaPath = writeTrace(directory, stem + "-vanilla.mcrt", vanilla);
        Path rtPath = writeTrace(directory, stem + "-rt.mcrt", rt);
        Path snapshotPath = snapshot == null ? null : writeSnapshot(directory, stem + "-input.mcvs", snapshot);
        Path reportPath = writeText(directory, stem + "-difference.txt", difference.field() + '\n'
                + "quad=" + difference.quadIndex() + '\n'
                + "block=" + location(difference) + '\n'
                + "faceDirection=" + difference.faceDirection() + '\n'
                + "vertex=" + difference.vertexIndex() + '\n'
                + "expected=" + difference.expected() + '\n'
                + "actual=" + difference.actual() + '\n');
        return new Artifact(vanillaPath, rtPath, reportPath, snapshotPath);
    }

    private static String location(SectionRenderTraceComparator.Difference difference) {
        if (difference.sourceBlockIndex() == SectionRenderTrace.UNKNOWN) {
            return "unknown";
        }
        return difference.blockX() + "," + difference.blockY() + "," + difference.blockZ();
    }

    private static Path writeTrace(Path directory, String name, SectionRenderTrace trace) throws IOException {
        Path target = directory.resolve(name);
        Path temporary = Files.createTempFile(directory, name, ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temporary)) {
                SectionRenderTraceCodec.write(trace, output);
            }
            return publish(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Path writeText(Path directory, String name, String content) throws IOException {
        Path target = directory.resolve(name);
        Path temporary = Files.createTempFile(directory, name, ".tmp");
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            return publish(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Path writeSnapshot(Path directory, String name, SectionVoxelSnapshot snapshot) throws IOException {
        Path target = directory.resolve(name);
        Path temporary = Files.createTempFile(directory, name, ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temporary)) {
                SectionVoxelSnapshotCodec.write(snapshot, output);
            }
            return publish(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Path publish(Path temporary, Path target) throws IOException {
        try {
            return Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException atomicFailure) {
            return Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public record Artifact(Path vanillaTrace, Path rtTrace, Path differenceReport, Path snapshot) {
    }
}
