package top.ceroxe.mcvulkanrt.renderer.oracle;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

/** Atomically publishes one failure-only G-buffer and its scene-version join metadata. */
public final class RtGBufferArtifactWriter {
    private RtGBufferArtifactWriter() {
    }

    public static Artifact write(
            Path outputDirectory,
            String reason,
            RtGBufferSnapshot snapshot,
            RtFrameSnapshot frame,
            long dynamicSceneRevision,
            long tlasDynamicSceneRevision,
            Map<SectionKey, Long> sectionContentRevisions
    ) throws IOException {
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(sectionContentRevisions, "sectionContentRevisions");
        if (dynamicSceneRevision < 0L || tlasDynamicSceneRevision < 0L) {
            throw new IllegalArgumentException("scene revisions must not be negative");
        }
        if (snapshot.frameStateSequence() != frame.frameStateSequence()
                || snapshot.width() != frame.width()
                || snapshot.height() != frame.height()) {
            throw new IllegalArgumentException("G-buffer and final color must describe the same frame and extent");
        }
        Path directory = outputDirectory.toAbsolutePath().normalize();
        Files.createDirectories(directory);
        String stem = "frame-" + snapshot.frameStateSequence() + "-rt-gbuffer";
        Path gBuffer = writeGBuffer(directory, stem + ".mcgb", snapshot);
        Path forwardColor = writeForwardColor(directory, stem + ".mcfc", ForwardColorSnapshot.fromRtFrame(frame));
        Path manifest = writeText(directory, stem + ".txt", manifest(
                reason, snapshot, dynamicSceneRevision, tlasDynamicSceneRevision, sectionContentRevisions));
        return new Artifact(gBuffer, forwardColor, manifest);
    }

    private static String manifest(
            String reason,
            RtGBufferSnapshot snapshot,
            long dynamicSceneRevision,
            long tlasDynamicSceneRevision,
            Map<SectionKey, Long> revisions
    ) {
        StringBuilder text = new StringBuilder(256 + revisions.size() * 32);
        text.append("reason=").append(sanitize(reason)).append('\n')
                .append("frameStateSequence=").append(snapshot.frameStateSequence()).append('\n')
                .append("extent=").append(snapshot.width()).append('x').append(snapshot.height()).append('\n')
                .append("dynamicSceneRevision=").append(dynamicSceneRevision).append('\n')
                .append("tlasDynamicSceneRevision=").append(tlasDynamicSceneRevision).append('\n')
                .append("sections=").append(revisions.size()).append('\n');
        revisions.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<SectionKey, Long> entry) -> entry.getKey().x())
                        .thenComparingInt(entry -> entry.getKey().y())
                        .thenComparingInt(entry -> entry.getKey().z()))
                .forEach(entry -> text.append("section=")
                        .append(entry.getKey().x()).append(',')
                        .append(entry.getKey().y()).append(',')
                        .append(entry.getKey().z()).append('@')
                        .append(entry.getValue()).append('\n'));
        return text.toString();
    }

    private static String sanitize(String value) {
        return value.replace('\r', ' ').replace('\n', ' ');
    }

    private static Path writeGBuffer(Path directory, String name, RtGBufferSnapshot snapshot) throws IOException {
        Path target = directory.resolve(name);
        Path temporary = Files.createTempFile(directory, name, ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temporary)) {
                RtGBufferSnapshotCodec.write(snapshot, output);
            }
            return publish(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Path writeText(Path directory, String name, String text) throws IOException {
        Path target = directory.resolve(name);
        Path temporary = Files.createTempFile(directory, name, ".tmp");
        try {
            Files.writeString(temporary, text, StandardCharsets.UTF_8);
            return publish(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Path writeForwardColor(
            Path directory,
            String name,
            ForwardColorSnapshot snapshot
    ) throws IOException {
        Path target = directory.resolve(name);
        Path temporary = Files.createTempFile(directory, name, ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temporary)) {
                ForwardColorSnapshotCodec.write(snapshot, output);
            }
            return publish(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Path publish(Path temporary, Path target) throws IOException {
        try {
            return Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
            return Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public record Artifact(Path gBuffer, Path forwardColor, Path manifest) {
    }
}
